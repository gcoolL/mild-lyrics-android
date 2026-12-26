package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import android.util.Log
import kotlinx.serialization.json.*
import lyrics.clock.Reading
import lyrics.document.fromBody
import lyrics.media.YT_APPS
import lyrics.player.YouTubeVideos
import lyrics.sources.YtCaptions
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The lyrics on a YouTube video's clock, as the desktop's `yt_retime`: where a
 * video plays (the YouTube app, or an upload in Mild Lyrics' own player), its
 * captions say where each stretch of the song sits in it -- the 40 s of film
 * before Superhero, the skit in the middle of a video -- and the lines move by
 * that much. The words keep the source's own timing.
 *
 * The moved copy is only ever shown: [Lyrics.Held.unmoved] keeps the answer as
 * it came for edits and saves, and the same song on Spotify keeps the album clock.
 */
object YtTime {
    private const val TAG = "MildCaptions"
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "yt-captions").apply { isDaemon = true } }

    /** The link of what Mild Lyrics' own player plays, set by whoever holds the queue. */
    @Volatile var ownUri: () -> String? = { null }

    /** A session's (app, heading, channel) -> its video id; "" where none was found. */
    private val vids = ConcurrentHashMap<String, String>()
    /** A video's captions, in memory as on disk. */
    private val caps = ConcurrentHashMap<String, YtCaptions.Caps>()
    /** "tid#vid" -> (the answer it was moved from, the moved answer or null for "nothing to move"). */
    private val moved = ConcurrentHashMap<String, Pair<Lyrics.Held, Lyrics.Held?>>()
    private val asked = ConcurrentHashMap.newKeySet<String>()

    /**
     * [h] on the video's clock where [r] is a video whose captions place it;
     * [h] itself until that is known (the work goes on off this thread).
     */
    fun over(context: Context, r: Reading?, h: Lyrics.Held?): Lyrics.Held? {
        if (r == null || h?.body == null || h.unmoved != null) return h
        val vid = videoOf(r) ?: return h
        val key = "${h.tid}#$vid"
        moved[key]?.let { (from, to) -> if (from === h) return to ?: h }
        if (waiting(key)) return h
        if (asked.add(key)) pool.execute {
            try {
                val c = captionsOf(context, vid) ?: run { failed(key); return@execute }
                val out = runCatching { YtCaptions.retime(h.body, c) }.getOrNull()
                if (out != null) Log.i(TAG, "$vid: ${out["_yt_shift"] ?: (out["Content"] as? JsonObject)?.get("_yt_shift")}")
                if (moved.size > 32) moved.clear()
                moved[key] = h to out?.let { h.copy(body = it, doc = runCatching { fromBody(it) }.getOrNull() ?: h.doc, unmoved = h) }
            } finally { asked.remove(key) }
        }
        return h
    }

    /** The video id of what plays, where that is a YouTube upload; null while it is still being looked up. */
    private fun videoOf(r: Reading): String? {
        if (r.meta.video.isNotEmpty()) return r.meta.video
        val own = r.source == "local"
        if (own) return ownUri()?.let { YouTubeVideos.idOf(it) }?.takeIf { "youtu" in (ownUri() ?: "") }
        if (r.who !in YT_APPS) return null
        return videoOf(r.who, r.meta.heading, r.meta.channel, r.meta.length, "")
    }

    /** Failed asks: (how many, when the next may be made, elapsedRealtime ms). */
    private val fails = ConcurrentHashMap<String, Pair<Int, Long>>()

    /**
     * Backed off: 30 s after a first failure, doubling to half an hour. YouTube
     * answers a burst of asks from one address with "sign in to confirm you're
     * not a bot" for a while, and asking on through it only keeps that going.
     */
    private fun failed(key: String) {
        val n = (fails[key]?.first ?: 0) + 1
        val wait = minOf(30_000L shl minOf(n - 1, 6), 30 * 60_000L)
        fails[key] = n to android.os.SystemClock.elapsedRealtime() + wait
        Log.i(TAG, "$key: asked again in ${wait / 1000} s")
    }

    private fun waiting(key: String) = fails[key]?.let { android.os.SystemClock.elapsedRealtime() < it.second } == true

    /** A video's two json3 tracks as fetched ("uploaded", "auto"), in memory as on disk. */
    private val raw = ConcurrentHashMap<String, Map<String, String>>()
    private val shown = ConcurrentHashMap<String, List<YtCaptions.Cue>>()

    /** A video's captions, kept for a week in the cache (that it has none included). */
    private fun captionsOf(context: Context, vid: String): YtCaptions.Caps? {
        caps[vid]?.let { return it }
        val t = tracksOf(context, vid) ?: return null
        return YtCaptions.caps(t["uploaded"], t["auto"]).also {
            Log.i(TAG, "$vid: ${it.words.size} caption words, ${it.lines.size} subtitle lines")
            if (caps.size > 16) caps.clear()
            caps[vid] = it
        }
    }

    /** The two tracks' texts ("" for none); null where YouTube could not be asked (not kept: asked again later). */
    private fun tracksOf(context: Context, vid: String): Map<String, String>? {
        raw[vid]?.let { return it }
        // .3: the .2 files kept the empty answers YouTube gave while it bot-blocked (a link with no
        // body) as "no captions" for a week; those are left behind, and an empty body is never kept.
        val file = File(context.cacheDir, "youtube-captions/$vid.3.json3s")
        runCatching {
            val o = Json.parseToJsonElement(file.readText()).jsonObject
            if (System.currentTimeMillis() / 1000 - o["at"]!!.jsonPrimitive.long < YtCaptions.KEEP_FOR) {
                val got = mapOf("uploaded" to o["uploaded"]!!.jsonPrimitive.content, "auto" to o["auto"]!!.jsonPrimitive.content)
                raw[vid] = got
                return got
            }
        }
        val links = YouTubeVideos.captionLinks(vid) ?: return null
        val got = HashMap<String, String>()
        for ((kind, url) in links) got[kind] = if (url.isEmpty()) "" else YouTubeVideos.fetch(url)?.takeIf { it.isNotBlank() } ?: run {
            Log.i(TAG, "$vid: the $kind captions came back empty")
            return null
        }
        runCatching {
            file.parentFile?.mkdirs()
            file.writeWhole(buildJsonObject {
                put("at", System.currentTimeMillis() / 1000)
                put("uploaded", got["uploaded"].orEmpty()); put("auto", got["auto"].orEmpty())
            }.toString())
        }
        if (raw.size > 16) raw.clear()
        raw[vid] = got
        return got
    }

    /**
     * The captions to show for a video: its uploaded subtitles, else its
     * automatic captions; empty where it has none, null while they are fetched.
     */
    fun cuesOf(context: Context, vid: String): List<YtCaptions.Cue>? {
        shown[vid]?.let { return it }
        val key = "cues#$vid"
        if (waiting(key)) return null
        if (asked.add(key)) pool.execute {
            try {
                val t = tracksOf(context, vid)
                if (t != null) {
                    val up = YtCaptions.cues(t["uploaded"])
                    val c = up.ifEmpty { YtCaptions.cues(t["auto"]) }
                    Log.i(TAG, "$vid: ${c.size} captions to show (${if (up.isNotEmpty()) "uploaded" else "automatic"})")
                    if (shown.size > 16) shown.clear()
                    shown[vid] = c
                    fails.remove(key)
                } else failed(key)               // YouTube could not be asked: again later, never in a loop
            } finally { asked.remove(key) }
        }
        return null
    }

    /** The video a YouTube app's session is: the id it names, else the search's; null while looked up or not found. */
    fun videoOf(pkg: String, heading: String, channel: String, length: Double, mediaId: String): String? {
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(mediaId)) return mediaId
        if (heading.isBlank()) return null
        val key = "$pkg|$heading|$channel"
        vids[key]?.let { return it.ifEmpty { null } }
        if (waiting(key)) return null
        if (asked.add(key)) pool.execute {
            try {
                val id = YouTubeVideos.find(heading, channel, length)
                Log.i(TAG, "\"$heading\" is ${id?.ifEmpty { "no video found" } ?: "not known: YouTube could not be asked"}")
                if (id != null) {
                    if (vids.size > 64) vids.clear()
                    vids[key] = id
                    fails.remove(key)
                } else failed(key)               // a failed ask is not "no video": asked again, later
            } finally { asked.remove(key) }
        }
        return null
    }
}
