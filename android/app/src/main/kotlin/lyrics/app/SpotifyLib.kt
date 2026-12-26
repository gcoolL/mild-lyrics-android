package lyrics.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import kotlinx.serialization.json.*
import lyrics.sources.SpotifyPartner
import java.util.concurrent.ConcurrentHashMap

/** A song as Spotify lists it. */
data class SpTrack(val uri: String, val title: String, val artist: String, val album: String,
                   val art: String, val length: Double,
                   /** On an album's page: its disc (0 where unknown) and its number on that disc. */
                   val disc: Int = 0, val no: Int = 0)

/** A playlist or album Spotify suggests. */
data class SpItem(val uri: String, val name: String, val sub: String, val art: String)

/** One of Spotify's home shelves: "Made for you", "Recently played", … */
data class SpShelf(val title: String, val items: List<SpItem>)

/**
 * What logging in with Spotify brings in: the charts, the reader's Liked
 * Songs, and Spotify's own suggestions -- asked the way the web player asks,
 * with its own token, and to Spotify only. The chart works logged out; the
 * library and suggestions are the logged-in account's.
 *
 * The replies are read loosely, by what a track or a playlist looks like
 * wherever it sits, so a reshuffle of the web player's reply shape does not
 * empty the shelves.
 */
object SpotifyLib {
    /** Spotify's "Top 50 - Global". */
    const val GLOBAL_TOP = "spotify:playlist:37i9dQZEVXbMDoHDwVN2tF"
    const val LIKED = "liked"

    private var partner: SpotifyPartner? = null
    private val held = ConcurrentHashMap<String, Pair<Long, Any>>()
    private const val KEEP_MS = 15 * 60_000L

    private fun partner(ctx: Context) = partner ?: SpotifyPartner { SpotifySession.token(ctx.applicationContext) }.also { partner = it }

    /** Whether the hidden web player is logged in, so the account's own shelves can be asked. */
    fun loggedIn(ctx: Context) = lyrics.viewer.Settings(ctx).let { it.spotifyDc.isNotBlank() }

    @Suppress("UNCHECKED_CAST")
    private fun <T> kept(key: String, ask: () -> T?): T? {
        held[key]?.let { (at, v) -> if (System.currentTimeMillis() - at < KEEP_MS) return v as T }
        val got = ask() ?: return null
        held[key] = System.currentTimeMillis() to (got as Any)
        return got
    }

    fun forget() = held.clear()

    /** The tracks of a playlist, an album, or the reader's Liked Songs. Blocking. */
    fun tracks(ctx: Context, uri: String, limit: Int = 100): List<SpTrack>? = kept("t:$uri:$limit") {
        val p = partner(ctx)
        val data = when {
            uri == LIKED -> p.query("fetchLibraryTracks", buildJsonObject { put("offset", 0); put("limit", limit) })
            uri.startsWith("spotify:album:") -> p.query("queryAlbumTracks", buildJsonObject {
                put("uri", uri); put("offset", 0); put("limit", limit) })
            else -> p.query("fetchPlaylist", buildJsonObject {
                put("uri", uri); put("offset", 0); put("limit", limit); put("enableWatchFeedEntrypoint", false) })
        }
        if (data == null) Log.w("MildLyrics", "spotify $uri: ${p.lastFault}")
        else Log.i("MildLyrics", "spotify $uri: answered")
        data?.let { d ->
            val albumArt = firstImage(d)
            val albumName = if (uri.startsWith("spotify:album:")) findName(d, "spotify:album:") else ""
            trackObjects(d).map { it.copy(album = it.album.ifEmpty { albumName }, art = it.art.ifEmpty { albumArt }) }
                .distinctBy { it.uri }.take(limit)
        }
    }

    /** Spotify's home shelves, for the logged-in account. Blocking. */
    fun home(ctx: Context): List<SpShelf>? = kept("home") {
        val p = partner(ctx)
        val data = p.query("home", buildJsonObject {
            put("timeZone", java.util.TimeZone.getDefault().id); put("sp_t", ""); put("facet", ""); put("sectionItemsLimit", 10)
            // Required since 2026-11 (HTTP 400 "missing variable $homeEndUserIntegration"); the desktop sends the same.
            put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER")
        })
        if (data == null) { Log.w("MildLyrics", "spotify home: ${p.lastFault}"); return@kept null }
        val sections = mutableListOf<SpShelf>()
        walk(data) { o ->
            val items = (o["sectionItems"] as? JsonObject) ?: return@walk false
            val title = ((o["data"] as? JsonObject)?.get("title") as? JsonObject)?.let { t ->
                t["text"]?.jsonPrimitive?.contentOrNull ?: (t["transformedLabel"] as? JsonPrimitive)?.contentOrNull
            }.orEmpty()
            val found = mutableListOf<SpItem>()
            walk(items) { i -> itemOf(i)?.let { found.add(it) }; false }
            if (title.isNotBlank() && found.isNotEmpty()) sections.add(SpShelf(title, found.distinctBy { it.uri }))
            true
        }
        Log.i("MildLyrics", "spotify home: ${sections.size} shelves")
        sections
    }

    // ---- reading the replies --------------------------------------------

    /** Visit every object; [f] returns true to stop going deeper there. */
    private fun walk(e: JsonElement, f: (JsonObject) -> Boolean) {
        when (e) {
            is JsonObject -> if (!f(e)) e.values.forEach { walk(it, f) }
            is JsonArray -> e.forEach { walk(it, f) }
            else -> {}
        }
    }

    private fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun imageOf(o: JsonObject?): String {
        if (o == null) return ""
        var best = ""
        var bestW = Int.MAX_VALUE
        walk(o) { x ->
            val url = str(x, "url")
            if (url.startsWith("https://")) {
                val w = (x["width"] as? JsonPrimitive)?.intOrNull ?: 300
                // The smallest at or over 160 px: a row thumb, not a poster.
                if (best.isEmpty() || (w in 160 until bestW)) { best = url; bestW = if (w >= 160) w else bestW }
            }
            false
        }
        return best
    }

    private fun firstImage(d: JsonObject): String {
        var got = ""
        walk(d) { o -> if (got.isEmpty() && (o["coverArt"] is JsonObject)) got = imageOf(o["coverArt"] as JsonObject); got.isNotEmpty() }
        return got
    }

    private fun findName(d: JsonObject, prefix: String): String {
        var got = ""
        walk(d) { o -> if (got.isEmpty() && str(o, "uri").startsWith(prefix) && str(o, "name").isNotEmpty()) got = str(o, "name"); got.isNotEmpty() }
        return got
    }

    private fun trackObjects(d: JsonObject): List<SpTrack> {
        val out = mutableListOf<SpTrack>()
        walk(d) { o ->
            val uri = str(o, "uri")
            if (!uri.startsWith("spotify:track:") || str(o, "name").isEmpty()) return@walk false
            val artists = ((o["artists"] as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapNotNull {
                str((it as? JsonObject)?.get("profile") as? JsonObject, "name").ifEmpty { null }
            }
            val ms = listOf("trackDuration", "duration").firstNotNullOfOrNull { k ->
                ((o[k] as? JsonObject)?.get("totalMilliseconds") as? JsonPrimitive)?.longOrNull
            } ?: 0L
            val album = o["albumOfTrack"] as? JsonObject
            fun num(k: String) = (o[k] as? JsonPrimitive)?.intOrNull ?: 0
            out.add(SpTrack(uri, str(o, "name"), artists.joinToString(", "), str(album, "name"),
                            imageOf(album?.get("coverArt") as? JsonObject), ms / 1000.0,
                            num("discNumber"), num("trackNumber")))
            true
        }
        return out
    }

    private fun itemOf(o: JsonObject): SpItem? {
        val uri = str(o, "uri")
        if (!(uri.startsWith("spotify:playlist:") || uri.startsWith("spotify:album:"))) return null
        val name = str(o, "name").ifEmpty { return null }
        val sub = if (uri.startsWith("spotify:album:"))
            ((o["artists"] as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapNotNull {
                str((it as? JsonObject)?.get("profile") as? JsonObject, "name").ifEmpty { null } }.joinToString(", ")
        else str(o, "description").replace(Regex("<[^>]+>"), "")
        val art = imageOf((o["images"] as? JsonObject) ?: (o["coverArt"] as? JsonObject))
        return SpItem(uri, name, sub, art)
    }

    /**
     * Spotify's radio for a song, as the desktop asks it (`JS_RADIO`): the
     * song found on Spotify, its "inspired by" mix, and that mix's tracks.
     * Null when logged out or when Spotify does not answer. Blocking.
     */
    fun radio(ctx: Context, title: String, artist: String): List<lyrics.player.Autoplay.Cand>? {
        if (!loggedIn(ctx)) return null
        return kept("radio:" + lyrics.player.Autoplay.songKey(title, artist)) {
            val want = lyrics.player.Autoplay.titleOf(title)
            val who = lyrics.player.Autoplay.artistOf(artist)
            val hit = partner(ctx).search("$title ${artist.substringBefore(",")}".trim())?.firstOrNull { r ->
                lyrics.player.Autoplay.titleOf(str(r, "name")) == want &&
                    (r["artists"] as? JsonArray).orEmpty().any { a -> lyrics.player.Autoplay.norm(str(a as? JsonObject, "name")) == who }
            } ?: return@kept null
            val tok = SpotifySession.token(ctx).ifEmpty { return@kept null }
            val mix = runCatching {
                val c = java.net.URL("https://spclient.wg.spotify.com/inspiredby-mix/v2/seed_to_playlist/" +
                                     str(hit, "uri") + "?response-format=json").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("Authorization", "Bearer $tok")
                c.setRequestProperty("Accept", "application/json")
                val o = c.inputStream.use { Json.parseToJsonElement(it.readBytes().decodeToString()) as JsonObject }
                str((o["mediaItems"] as? JsonArray)?.firstOrNull() as? JsonObject, "uri")
            }.getOrNull().orEmpty()
            if (!mix.startsWith("spotify:playlist:")) return@kept null
            tracks(ctx, mix, 60)?.map {
                lyrics.player.Autoplay.Cand(it.title, it.artist, it.album, it.art, it.length,
                                            spotify = it.uri.substringAfterLast(':'))
            }
        }
    }

    // ---- playing ---------------------------------------------------------

    private const val SPOTIFY = "com.spotify.music"

    /**
     * Play [t]: in Spotify through its own session where it is running, by
     * opening it in Spotify where it is installed, and otherwise from YouTube
     * Music in the built-in player (where streaming is on).
     */
    @UnstableApi
    /**
     * Play [list] from [at] the way the desktop's `play_by_name` does: the
     * phone's own file where there is one; else Spotify or Mild Lyrics' own
     * player, as [playIn] says ("Auto": here while this player is going,
     * Spotify where it is installed, here otherwise). Here, the whole list is
     * queued and each song found on YouTube Music as it comes up. Says what
     * happened, or null.
     */
    fun play(ctx: Context, nowPlaying: lyrics.media.NowPlaying, queue: Queue, playIn: String,
             list: List<SpTrack>, at: Int, active: Boolean): String? {
        val t = list.getOrNull(at) ?: return null
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val local = queue.localNamed(t.title, t.artist)
        if (Offline.now && local == null && !Offline.spotifyPlays && Offline.away(Offline.named(t.title, t.artist, t.length)))
            return "Not on this phone, and you're offline"
        val installed = runCatching { ctx.packageManager.getPackageInfo(SPOTIFY, 0); true }.getOrDefault(false)
        val session = nowPlaying.sessions().firstOrNull { it.packageName == SPOTIFY }
        val here = when (playIn) {
            "Mild Lyrics" -> true
            "Spotify" -> !installed && session == null
            else -> active || (!installed && session == null)
        }
        // The phone's own file: with the rest of its list where the list plays here too, else alone.
        if (local != null && !here) { main.post { queue.play(local) }; return null }
        if (!here && t.uri.startsWith("spotify:")) {
            if (session != null && runCatching { session.transportControls.playFromUri(Uri.parse(t.uri), null); true }.getOrDefault(false))
                return null
            if (installed) {
                runCatching {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(t.uri)).setPackage(SPOTIFY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                return null
            }
        }
        if (queue.finder == null) return "Nothing here can stream that song"
        // Playing here: Spotify stops, as the desktop pauses it.
        session?.let { runCatching { it.transportControls.pause() } }
        val named = list.map { Queue.Named(it.title, it.artist, it.album, it.length, it.art) }
        main.post { queue.playNamed(named, at) }
        return if (playIn == "Spotify") "Playing here, Spotify isn't installed" else null
    }
}
