package lyrics.player

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import lyrics.player.Autoplay.Cand

/**
 * Where autoplay's songs come from, as the desktop asks them
 * (`stream_source.py`): YouTube Music's own "Start radio" for a song, and
 * Deezer's artist radio, related artists and their top songs. No key, no
 * account. Every call is blocking (the station's network thread), may fail,
 * and answers null for "could not ask" as against an empty list.
 */
object AutoSources {
    private const val YTM_NEXT = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
    private const val YTM_SEARCH = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    private const val YTM_SONGS = "EgWKAQIIAWoMEA4QChADEAQQCRAF"
    private const val DZ = "https://api.deezer.com"
    private const val KEEP_MS = 30 * 60_000L

    private val held = ConcurrentHashMap<String, Pair<Long, Any>>()

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> kept(key: String, ask: () -> T?): T? {
        held[key]?.let { (at, v) -> if (System.currentTimeMillis() - at < KEEP_MS) return v as T }
        val got = runCatching { ask() }.getOrNull() ?: return null
        held[key] = System.currentTimeMillis() to got
        return got
    }

    private fun client() = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20241023.01.00").put("hl", "en")

    private fun post(url: String, body: JSONObject): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            c.setRequestProperty("Origin", "https://music.youtube.com")
            c.setRequestProperty("Referer", "https://music.youtube.com/")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }

    private fun get(url: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Accept", "application/json")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }

    /** Every [key] object in a YouTube Music answer, in order. */
    private fun find(o: Any?, key: String, out: MutableList<JSONObject>) {
        when (o) {
            is JSONObject -> {
                if (o.has(key)) { o.optJSONObject(key)?.let { out.add(it) }; return }
                for (k in o.keys()) find(o.opt(k), key, out)
            }
            is JSONArray -> for (i in 0 until o.length()) find(o.opt(i), key, out)
        }
    }

    private fun runs(o: JSONObject?, key: String): List<JSONObject> {
        val a = o?.optJSONObject(key)?.optJSONArray("runs") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun pageOf(run: JSONObject) = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
        ?.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")
        ?.optString("pageType").orEmpty()

    /** The YouTube video id in a watch link, or "". */
    fun vidOf(uri: String): String = VID.find(uri)?.groupValues?.get(1).orEmpty()
    private val VID = Regex("(?:v=|youtu\\.be/|/shorts/)([A-Za-z0-9_-]{11})")

    fun watchUrl(vid: String) = "https://www.youtube.com/watch?v=$vid"

    /**
     * YouTube Music's radio for one song (its "Start radio", RDAMVM<id>):
     * about 50 songs from co-listening, the song itself left out. Art Tracks
     * only -- the studio audio, not a music video with its skits.
     */
    fun ytRadio(vid: String): List<Cand>? = kept("yt:$vid") {
        val got = post(YTM_NEXT, JSONObject().put("context", JSONObject().put("client", client()))
            .put("videoId", vid).put("playlistId", "RDAMVM$vid").put("isAudioOnly", true))
        val rows = mutableListOf<JSONObject>()
        find(got, "playlistPanelVideoRenderer", rows)
        if (rows.isEmpty()) return@kept null      // a refusal or a changed page: not kept as "no songs"
        rows.mapNotNull { it ->
            val v = it.optString("videoId")
            val kind = it.optJSONObject("navigationEndpoint")?.toString().orEmpty()
            if (v.isEmpty() || v == vid || "MUSIC_VIDEO_TYPE_ATV" !in kind) return@mapNotNull null
            val by = runs(it, "longBylineText")
            val artists = by.filter { r -> pageOf(r) == "MUSIC_PAGE_TYPE_ARTIST" }.map { r -> r.optString("text") }
                .ifEmpty { listOf(by.joinToString("") { r -> r.optString("text") }.substringBefore(" • ")) }
            val album = by.firstOrNull { r -> pageOf(r) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty()
            val title = runs(it, "title").joinToString("") { r -> r.optString("text") }
            var secs = 0
            for (x in runs(it, "lengthText").joinToString("") { r -> r.optString("text") }.split(":"))
                x.trim().toIntOrNull()?.let { n -> secs = secs * 60 + n }
            val thumbs = it.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val art = thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty()
                .ifEmpty { "https://i.ytimg.com/vi/$v/hqdefault.jpg" }
            Cand(title, artists.filter { a -> a.isNotEmpty() }.joinToString(", "), album, art, secs.toDouble(), yt = v)
        }
    }

    /**
     * The YouTube Music song (Art Track) for a title and artist, as a video id,
     * or "" when it has none: what a local file or a Deezer song is asked
     * about, so its own song radio can lead.
     */
    fun ytSongOf(title: String, artist: String): String? = kept("ytsong:${Autoplay.songKey(title, artist)}") {
        val got = post(YTM_SEARCH, JSONObject().put("context", JSONObject().put("client", client()))
            .put("query", "$title ${artist.substringBefore(",")}".trim()).put("params", YTM_SONGS))
        val rows = mutableListOf<JSONObject>()
        find(got, "musicResponsiveListItemRenderer", rows)
        val want = Autoplay.titleOf(title); val who = Autoplay.artistOf(artist)
        for (r in rows.take(5)) {
            val vid = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            if (vid.isEmpty()) continue
            val cols = mutableListOf<JSONObject>()
            find(r.opt("flexColumns"), "musicResponsiveListItemFlexColumnRenderer", cols)
            val name = runs(cols.getOrNull(0), "text").joinToString("") { it.optString("text") }
            val sub = runs(cols.getOrNull(1), "text").joinToString("") { it.optString("text") }
            if (Autoplay.titleOf(name) == want && (who.isEmpty() || who in Autoplay.norm(sub))) return@kept vid
        }
        ""
    }

    /**
     * YouTube Music's song search, as its own app shows it: title, artists,
     * album, length and cover. The cover is asked for at 544 px rather than
     * the 60 px the list is drawn with. Null when it could not be asked.
     */
    fun ytSearch(q: String): List<Cand>? = kept("yts:${q.trim().lowercase()}") {
        val got = post(YTM_SEARCH, JSONObject().put("context", JSONObject().put("client", client()))
            .put("query", q).put("params", YTM_SONGS))
        val rows = mutableListOf<JSONObject>()
        find(got, "musicResponsiveListItemRenderer", rows)
        rows.mapNotNull { r ->
            val vid = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            if (vid.isEmpty()) return@mapNotNull null
            val cols = mutableListOf<JSONObject>()
            find(r.opt("flexColumns"), "musicResponsiveListItemFlexColumnRenderer", cols)
            val title = runs(cols.getOrNull(0), "text").joinToString("") { it.optString("text") }
            val sub = runs(cols.getOrNull(1), "text")
            val artists = sub.filter { pageOf(it) == "MUSIC_PAGE_TYPE_ARTIST" }.map { it.optString("text") }
                .ifEmpty { listOf(sub.joinToString("") { it.optString("text") }.substringBefore(" • ")) }
            val album = sub.firstOrNull { pageOf(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty()
            var secs = 0
            sub.lastOrNull()?.optString("text")?.takeIf { Regex("^\\d+(:\\d{2})+$").matches(it.trim()) }
                ?.split(":")?.forEach { secs = secs * 60 + (it.trim().toIntOrNull() ?: 0) }
            val arr = r.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val art = arr?.optJSONObject(arr.length() - 1)?.optString("url").orEmpty()
                .replace(Regex("=w\\d+-h\\d+"), "=w544-h544")
            Cand(title, artists.filter { it.isNotEmpty() }.joinToString(", "), album, art, secs.toDouble(), yt = vid)
        }.filter { it.title.isNotEmpty() }
    }

    private fun dzTrack(o: JSONObject?): Cand? {
        o ?: return null
        val title = o.optString("title").ifEmpty { return null }
        val al = o.optJSONObject("album")
        return Cand(title, o.optJSONObject("artist")?.optString("name").orEmpty(), al?.optString("title").orEmpty(),
                    al?.optString("cover_medium").orEmpty(), o.optDouble("duration", 0.0))
    }

    private fun dzList(url: String): List<Cand> {
        val a = get(url).optJSONArray("data") ?: return emptyList()
        return (0 until a.length()).mapNotNull { dzTrack(a.optJSONObject(it)) }
    }

    /**
     * Deezer's id for a song's artist: the first credited name it knows
     * exactly, else its first hit, else none (0).
     */
    fun dzArtist(artist: String): Long? = kept("dza:${Autoplay.norm(artist)}") {
        val names = artist.split(Regex("\\s*(?:,|&| feat\\.? | ft\\.? | x )\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
        for (who in names.ifEmpty { listOf(artist) }) {
            val a = get("$DZ/search/artist?limit=5&q=" + URLEncoder.encode(who, "UTF-8")).optJSONArray("data") ?: continue
            val all = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            val exact = all.firstOrNull { Autoplay.norm(it.optString("name")) == Autoplay.norm(who) }
            (exact ?: all.firstOrNull())?.optLong("id")?.takeIf { it > 0 }?.let { return@kept it }
        }
        0L
    }

    /** Deezer's radio for an artist: their songs and ones like them. */
    fun dzRadio(id: Long): List<Cand>? = kept("dzr:$id") { dzList("$DZ/artist/$id/radio?limit=40") }

    /** An artist's top songs alone. */
    fun dzTop(id: Long): List<Cand>? = kept("dzt:$id") { dzList("$DZ/artist/$id/top?limit=10") }

    /** The artists Deezer relates to this one. */
    fun dzRelated(id: Long): List<Long>? = kept("dzrel:$id") {
        val a = get("$DZ/artist/$id/related?limit=12").optJSONArray("data") ?: JSONArray()
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optLong("id")?.takeIf { x -> x > 0 } }
    }
}
