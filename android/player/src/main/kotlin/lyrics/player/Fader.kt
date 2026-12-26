package lyrics.player

import lyrics.document.writeWhole
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The sleep timer's fade, multiplied into the player's volume by [Fader]. */
object Volume {
    @Volatile var sleep = 1f
    /** A stop after this song is set: no crossfade into the next. */
    @Volatile var noFade = false
    /** The song a crossfade just carried out (its media id): its end was heard, not skipped. */
    @Volatile var fadedOut: String? = null
}

/** A few words for the lyrics screen's status pill ("Crossfade 6.4 s"). */
object PlayerNews {
    @Volatile var listener: ((String) -> Unit)? = null
    fun say(text: String) { Handler(Looper.getMainLooper()).post { listener?.invoke(text) } }
}

/**
 * Smart fades -- the desktop's `smart_fade.py`: how long two songs overlap,
 * from how the first ends and the next begins. Each file's ends are read
 * once (the last 40 s and the first 25 s as loudness in 50 ms frames at
 * 8 kHz) and kept.
 */
object Edges {
    const val SR = 8000
    const val FRAME = 0.05
    const val TAIL = 40.0
    const val HEAD = 25.0
    const val SILENT = -55.0
    const val UNDER = 40.0
    const val NEAR = 14.0
    const val SMOOTH = 0.5
    const val LONG = 3.0
    const val HARD = 0.8
    const val QUICK = 0.8
    const val MID = 2.5
    const val MOST = 10.0
    const val SOFT_MOST = 5.0
    const val TRIM_MOST = 12.0
    const val SKIP_KEEP = 0.15
    const val SKIP_LEAST = 0.4
    const val DEFAULT = 4.0

    class Ends(val out: Double, val trim: Double, val into: Double, val skip: Double)

    private fun db(x: FloatArray): DoubleArray {
        val n = (SR * FRAME).toInt()
        val k = x.size / n
        return DoubleArray(k) { f ->
            var s = 0.0
            for (i in f * n until (f + 1) * n) s += x[i].toDouble() * x[i]
            20 * log10(max(sqrt(s / n), 1e-7))
        }
    }

    private fun smooth(d: DoubleArray): DoubleArray {
        val w = max(1, (SMOOTH / FRAME).toInt())
        if (d.size < w) return d
        val pad = DoubleArray(w / 2) { d[0] } + d + DoubleArray(w - 1 - w / 2) { d.last() }
        return DoubleArray(d.size) { i -> var s = 0.0; for (j in i until i + w) s += pad[j]; s / w }
    }

    private fun pct90(d: DoubleArray): Double { val s = d.sorted(); return s[((s.size - 1) * 0.9).toInt()] }

    fun tailOf(x: FloatArray): Pair<Double, Double> {
        val d = db(x)
        if (d.size < (4 / FRAME).toInt()) return 0.0 to 0.0
        val body = pct90(d.copyOfRange(0, max(1, d.size / 2)))
        val floor = max(SILENT, body - UNDER)
        val lastLoud = d.indexOfLast { it > floor }
        if (lastLoud < 0) return 0.0 to 0.0
        val end = lastLoud + 1
        val sm = smooth(d.copyOfRange(0, end))
        val lastFull = sm.indexOfLast { it >= body - NEAR } + 1
        return Math.round((end - lastFull) * FRAME * 100) / 100.0 to Math.round(min(TRIM_MOST, (d.size - end) * FRAME) * 100) / 100.0
    }

    fun headOf(x: FloatArray): Pair<Double, Double> {
        val d = db(x)
        if (d.size < (4 / FRAME).toInt()) return 0.0 to 0.0
        val body = pct90(d.copyOfRange(d.size / 2, d.size))
        val floor = max(SILENT, body - UNDER)
        val start = d.indexOfFirst { it > floor }
        if (start < 0) return 0.0 to 0.0
        val sm = smooth(d.copyOfRange(start, d.size))
        val firstFull = sm.indexOfFirst { it >= body - NEAR }.let { if (it < 0) sm.size else it }
        return firstFull * FRAME to start * FRAME
    }

    /** (seconds the two overlap, seconds of the first song's end left out, why). */
    fun pick(a: Ends?, b: Ends?): Triple<Double, Double, String> {
        if (a == null || b == null) return Triple(DEFAULT, 0.0, "ends not read yet")
        return when {
            a.out >= LONG -> Triple(min(MOST, a.out), a.trim, "fade-out")
            b.into >= LONG -> Triple(min(SOFT_MOST, max(MID, b.into * 0.75)), a.trim, "soft intro")
            a.out < HARD && b.into < HARD -> Triple(QUICK, a.trim, "hard ends")
            else -> Triple(MID, a.trim, "in between")
        }
    }

    fun leadIn(b: Ends?): Double {
        val skip = b?.skip ?: 0.0
        if (skip < SKIP_LEAST) return 0.0
        return min(TRIM_MOST, skip) - SKIP_KEEP
    }

    // ---- read once, kept -------------------------------------------------

    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "mild-fades").apply { isDaemon = true } }
    /** A song's sound as it is kept here: what its ends are filed under, and how to get at it. */
    class Sound(val key: String, val uri: Uri? = null, val copy: ((File) -> Unit)? = null)

    /** What was read of one sound: its ends, or null and when that failed. */
    private class Read(val ends: Ends?, val at: Long = 0L)

    private val known = HashMap<String, Read>()
    private val asked = HashSet<String>()
    private val sounds = HashMap<String, Sound>()
    private val looked = HashMap<String, Long>()
    /** A sound that could not be read is tried again after this (ms). */
    private const val RETRY_MS = 600_000L
    /** A song with no sound here yet (still streaming in) is looked for again after this (ms). */
    private const val LOOK_MS = 3_000L
    private var file: File? = null

    private fun load(ctx: Context) {
        if (file != null) return
        file = File(ctx.filesDir, "fades.json")
        runCatching {
            val o = JSONObject(file!!.readText())
            for (k in o.keys()) o.optJSONObject(k)?.let {
                known[k] = if (it.has("out")) Read(Ends(it.getDouble("out"), it.getDouble("trim"), it.getDouble("in"), it.getDouble("skip")))
                           else Read(null, it.optLong("t"))
            }
        }
    }

    /**
     * The ends of the queued song [id], or null while they are read or cannot be. [find] says what
     * it plays from here, its file or its kept copy; a song still streaming in has neither yet.
     */
    @Synchronized
    fun get(ctx: Context, id: String, find: () -> Sound?): Ends? {
        load(ctx)
        val now = System.currentTimeMillis()
        val sound = sounds[id]
        if (sound == null) {
            if (now - (looked[id] ?: 0L) < LOOK_MS) return null
            if (looked.size > 200) looked.clear()
            looked[id] = now
            pool.execute {
                val got = runCatching(find).getOrNull() ?: return@execute
                synchronized(this) { if (sounds.size > 200) sounds.clear(); sounds[id] = got }
            }
            return null
        }
        known[sound.key]?.let { if (it.ends != null || now - it.at < RETRY_MS) return it.ends }
        if (!asked.add(sound.key)) return null
        val app = ctx.applicationContext
        pool.execute {
            val got = runCatching { read(app, sound) }.getOrNull()
            synchronized(this) {
                asked.remove(sound.key)
                // Looked for again as well: what it plays from may have changed since.
                if (got == null) sounds.remove(id)
                known[sound.key] = Read(got, System.currentTimeMillis())
                runCatching {
                    val o = JSONObject()
                    for ((key, r) in known) o.put(key, r.ends.let { e -> if (e == null) JSONObject().put("t", r.at) else
                        JSONObject().put("out", e.out).put("trim", e.trim).put("in", e.into).put("skip", e.skip) })
                    file?.writeWhole(o.toString())
                }
            }
        }
        return null
    }

    private fun read(ctx: Context, sound: Sound): Ends? {
        sound.uri?.let { return read(ctx, it) }
        val copy = sound.copy ?: return null
        val tmp = File(ctx.cacheDir, "fade-read.tmp")
        return try { copy(tmp); read(ctx, Uri.fromFile(tmp)) } finally { tmp.delete() }
    }

    /** [secs] from [from] as RMS at 8 kHz (loudness only), binned as it decodes. */
    private fun mono8k(ctx: Context, uri: Uri, from: Double, secs: Double): FloatArray? {
        val out = FloatArray((secs * SR).toInt() + SR)
        var n = 0
        var acc = 0.0; var cnt = 0; var carry = 0.0
        val gotRate = decodeMono(ctx, uri, from, secs) { buf, k, r ->
            val step = r.toDouble() / SR
            for (i in 0 until k) {
                acc += buf[i].toDouble() * buf[i]; cnt++; carry += 1.0
                if (carry >= step) {
                    carry -= step
                    if (n < out.size) out[n++] = sqrt(acc / cnt).toFloat()
                    acc = 0.0; cnt = 0
                }
            }
            n < out.size
        }
        if (gotRate <= 0 || n < SR * 4) return null
        return out.copyOf(n)
    }

    private fun read(ctx: Context, uri: Uri): Ends? {
        val dur = durationOf(ctx, uri) ?: return null
        val tail = mono8k(ctx, uri, max(0.0, dur - TAIL), TAIL) ?: return null
        val head = mono8k(ctx, uri, 0.0, HEAD) ?: return null
        val (out, trim) = tailOf(tail)
        val (into, skip) = headOf(head)
        return Ends(out, trim, into, skip)
    }

    private fun durationOf(ctx: Context, uri: Uri): Double? = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try { r.setDataSource(ctx, uri); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDouble()?.div(1000) }
        finally { r.release() }
    }.getOrNull()
}

/**
 * Crossfades and even volume for the app's own player -- the desktop's
 * `home_fade` and `home_level`.
 *
 * The session keeps ONE player. When a fade is due, a second, short-lived
 * player takes over the end of the song that is finishing (same item, same
 * place, already buffered), fading out, while the session's player moves on
 * to the next song and fades in: the queue, the notification and the lyrics
 * all see an ordinary change of song. Equal-power volumes, stepped every
 * 30 ms; a seek, a pause or a skip during the blend drops it.
 */
class Fader(private val ctx: Context, private val main: ExoPlayer,
            /** What a queued song plays from on this phone, for [Edges]; asked on a worker. */
            private val soundOf: (String, Uri?) -> Edges.Sound?,
            private val makeTail: () -> ExoPlayer) {
    private val prefs = ctx.getSharedPreferences("mild-settings", Context.MODE_PRIVATE)
    private val ui = Handler(Looper.getMainLooper())
    private var tail: ExoPlayer? = null
    private var tailFor: String? = null
    private var fading = false
    private var fadeFrom = 0L
    private var fadeLen = 0.0
    private var ours = false
    /** The song the fade moved on to: a change to any other is a hand, and drops the blend. */
    private var fadeTo: String? = null
    /** Even out volume: this song's cut in dB, and the cut now (gliding 3 dB/s). */
    private var cutWant = 0.0
    private var cutNow = 0.0
    private var cutAt = 0L

    private fun fadeSetting(): String = prefs.getString("home_fade", "off") ?: "off"
    private fun levelOn(): Boolean = prefs.getBoolean("home_level", false)

    /** Whether a fade is near or running: then the volume is stepped every 30 ms, else four times a second. */
    private var near = false
    private val tick = object : Runnable {
        override fun run() {
            step()
            // Stopped, nothing fades and nothing glides: once a second, and
            // woken at once when playing starts (the listener below).
            ui.postDelayed(this, if (fading || near) 30L else if (main.isPlaying) 250L else 1000L)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            // Only a seek of the listener's own drops a blend. A seek
            // adjustment is the player settling the fade's own move into the
            // next song (its real start resolved once it opens), and it came
            // a moment after the move -- which cut the old song dead. A seek
            // in the first half second is the fade's own too, however late
            // the player tells of it.
            if (fading && !ours && reason == Player.DISCONTINUITY_REASON_SEEK &&
                System.nanoTime() - fadeFrom > 500_000_000L) drop()
            if (!fading) dropTail()
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // A pause drops it; the next song loading (or anything else the
            // player holds playing back for) does not.
            if (!isPlaying && fading && !main.playWhenReady) drop()
            if (isPlaying) { ui.removeCallbacks(tick); ui.post(tick) }
        }
        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            if (fading && !ours && item?.mediaId != fadeTo) drop()
            if (!fading) dropTail()
            levelFor(item)
        }
    }

    fun start() { main.addListener(listener); ui.post(tick); levelFor(main.currentMediaItem) }

    fun stop() { ui.removeCallbacks(tick); main.removeListener(listener); dropTail(); main.volume = 1f }

    /** Only when it changes: every set reaches the session and its controllers. */
    private fun setMain(v: Float) { if (Math.abs(main.volume - v) > 0.002f) main.volume = v }

    private fun endsOf(item: MediaItem): Edges.Ends? {
        val uri = item.localConfiguration?.uri
        return Edges.get(ctx, item.mediaId) { soundOf(item.mediaId, uri) }
    }

    private fun lenFixed(f: String): Double? = f.removeSuffix(" s").toDoubleOrNull()

    private fun step() {
        val f = fadeSetting()
        val gain = 10.0.pow(cutNow / 20.0).toFloat() * Volume.sleep
        // The level glide.
        val now = System.nanoTime()
        if (cutNow != cutWant) {
            val most = 3.0 * min(0.5, (now - cutAt) / 1e9)
            cutNow = if (cutNow < cutWant) min(cutWant, cutNow + most) else max(cutWant, cutNow - most)
        }
        cutAt = now
        if (fading) {
            val t = ((now - fadeFrom) / 1e9 / fadeLen).coerceIn(0.0, 1.0)
            setMain((sin(t * PI / 2) * gain).toFloat())
            tail?.volume = (cos(t * PI / 2) * gain).toFloat()
            if (t >= 1.0) { fading = false; dropTail(); setMain(gain) }
            return
        }
        setMain(gain)
        near = cutNow != cutWant
        if (f == "off" || Volume.noFade || !main.isPlaying || main.repeatMode == Player.REPEAT_MODE_ONE || !main.hasNextMediaItem()) { dropTail(); return }
        val dur = main.duration
        if (dur <= 0) return
        val pos = main.currentPosition / 1000.0
        val cur = main.currentMediaItem ?: return
        val next = main.getMediaItemAt(main.nextMediaItemIndex)
        val (len, trim, why) = if (f == "smart") Edges.pick(endsOf(cur), endsOf(next))
                               else Triple(lenFixed(f) ?: return, 0.0, "")
        val endAt = dur / 1000.0 - trim
        val at = endAt - len
        near = pos >= at - 5.0
        if (len <= 0.05 || at < pos - 1.0 || at < 5.0) return
        // Ready the tail a few seconds ahead, paused at the fade's start.
        if (pos >= at - 4.0 && tailFor != cur.mediaId) {
            dropTail()
            tail = makeTail().apply {
                setMediaItem(cur, (at * 1000).toLong())
                volume = 0f
                playbackParameters = main.playbackParameters
                prepare()
                playWhenReady = false
            }
            tailFor = cur.mediaId
        }
        if (pos >= at) begin(len, why, if (f == "smart") Edges.leadIn(endsOf(next)) else 0.0)
    }

    private fun begin(len: Double, why: String, leadIn: Double) {
        val t = tail ?: return
        if (t.playbackState != Player.STATE_READY) return
        t.volume = main.volume
        t.play()
        // Fading before the move, so the listener takes the change as ours.
        fading = true; fadeFrom = System.nanoTime(); fadeLen = len
        fadeTo = main.getMediaItemAt(main.nextMediaItemIndex).mediaId
        Volume.fadedOut = main.currentMediaItem?.mediaId
        ours = true
        main.volume = 0f
        main.seekToNextMediaItem()
        if (leadIn > 0) main.seekTo((leadIn * 1000).toLong())
        ours = false
        PlayerNews.say("Crossfade %.1f s".format(len))
    }

    private fun drop() {
        fading = false
        dropTail()
        main.volume = 10.0.pow(cutNow / 20.0).toFloat() * Volume.sleep
    }

    private fun dropTail() {
        tail?.release(); tail = null; tailFor = null
    }

    // ---- even out volume (Deezer's gain) ----------------------------------

    private val gains = HashMap<String, Double?>()
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "mild-level").apply { isDaemon = true } }

    private fun levelFor(item: MediaItem?) {
        if (!levelOn() || item == null) { cutWant = 0.0; return }
        val title = item.mediaMetadata.title?.toString().orEmpty()
        val artist = item.mediaMetadata.artist?.toString().orEmpty().split(",")[0].trim()
        val k = "$title|$artist".lowercase()
        if (gains.containsKey(k)) { cutWant = cutOf(gains[k]); return }
        cutWant = 0.0
        if (title.isBlank() || artist.isBlank()) return
        net.execute {
            val g = runCatching { deezerGain(title, artist) }.getOrNull()
            ui.post {
                gains[k] = g
                if (main.currentMediaItem?.mediaMetadata?.title?.toString() == title) cutWant = cutOf(g)
            }
        }
    }

    /** -14 dB is the level; a louder song is cut by the difference, at most 10 dB. */
    private fun cutOf(g: Double?) = if (g == null) 0.0 else min(0.0, max(-10.0, -14.0 - g))

    private fun deezerGain(title: String, artist: String): Double? {
        fun get(u: String) = JSONObject(java.net.URL(u).openStream().use { it.readBytes().decodeToString() })
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val q = java.net.URLEncoder.encode("artist:\"$artist\" track:\"$title\"", "UTF-8")
        val data = get("https://api.deezer.com/search?limit=10&q=$q").optJSONArray("data") ?: return null
        for (i in 0 until data.length()) {
            val r = data.getJSONObject(i)
            if (norm(r.optString("title_short").ifEmpty { r.optString("title") }) == norm(title) &&
                norm(r.optJSONObject("artist")?.optString("name").orEmpty()).contains(norm(artist))) {
                val got = get("https://api.deezer.com/track/${r.getLong("id")}")
                return got.optDouble("gain").takeIf { !it.isNaN() && it != 0.0 }
            }
        }
        return null
    }
}
