package lyrics.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Artists and albums from Deezer's public catalogue, as the desktop's search
 * and its artist and album pages read them (`dz_search`, `dz_artist`,
 * `dz_album`): no key, no account. Songs from here play by name, routed as
 * every other named song is -- the phone's file first.
 *
 * Blocking calls; null where Deezer could not be asked.
 */
object Catalogue {
    data class Artist(val id: Long, val name: String, val art: String, val fans: Int)
    data class Album(val id: Long, val title: String, val artist: String, val artistId: Long,
                     val year: String, val art: String, val type: String)
    data class ArtistPage(val artist: Artist, val top: List<SpTrack>, val albums: List<Album>, val related: List<Artist>)
    data class AlbumPage(val album: Album, val label: String, val tracks: List<SpTrack>)
    data class Found(val artists: List<Artist>, val albums: List<Album>)

    private const val DZ = "https://api.deezer.com"
    private const val KEEP_MS = 30 * 60_000L
    private val held = ConcurrentHashMap<String, Pair<Long, Any>>()
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "catalogue").apply { isDaemon = true } }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> kept(key: String, ask: () -> T?): T? {
        held[key]?.let { (at, v) -> if (System.currentTimeMillis() - at < KEEP_MS) return v as T }
        val got = runCatching { ask() }.getOrNull() ?: return null
        held[key] = System.currentTimeMillis() to got
        return got
    }

    private fun get(url: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Accept", "application/json")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if (o.has("error")) throw java.io.IOException(o.optJSONObject("error")?.optString("message"))
            return o
        } finally { c.disconnect() }
    }

    private fun rows(o: JSONObject?, key: String = "data") =
        o?.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

    private fun artistOf(a: JSONObject) = Artist(a.optLong("id"), a.optString("name"),
        a.optString("picture_xl").ifEmpty { a.optString("picture_big") }, a.optInt("nb_fan"))

    private fun albumOf(a: JSONObject, by: JSONObject? = null): Album {
        val ar = a.optJSONObject("artist") ?: by
        return Album(a.optLong("id"), a.optString("title"), ar?.optString("name").orEmpty(), ar?.optLong("id") ?: 0L,
                     a.optString("release_date").take(4), a.optString("cover_xl").ifEmpty { a.optString("cover_big") },
                     a.optString("record_type").lowercase())
    }

    private fun trackOf(t: JSONObject, album: JSONObject? = null): SpTrack? {
        val title = t.optString("title").ifEmpty { return null }
        val al = t.optJSONObject("album") ?: album
        val names = rows(t, "contributors").map { it.optString("name") }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(t.optJSONObject("artist")?.optString("name").orEmpty()) }
        return SpTrack("", title, names.joinToString(", "), al?.optString("title").orEmpty(),
                       al?.optString("cover_xl")?.ifEmpty { al.optString("cover_big") }.orEmpty(),
                       t.optDouble("duration", 0.0), t.optInt("disk_number"), t.optInt("track_position"))
    }

    private fun norm(s: String) = lyrics.player.Autoplay.norm(s)

    /**
     * Artists and albums for [q]. The artist spelt as typed leads, then the
     * most followed -- "Men" is not Of Mice & Men.
     */
    fun search(q: String): Found? = kept("s:" + q.trim().lowercase()) {
        val qq = URLEncoder.encode(q.trim(), "UTF-8")
        val fa = pool.submit<JSONObject> { get("$DZ/search/artist?q=$qq&limit=12") }
        val fb = pool.submit<JSONObject> { get("$DZ/search/album?q=$qq&limit=12") }
        val want = norm(q)
        val artists = rows(fa.get()).map { artistOf(it) }.filter { it.id > 0 }
            .sortedWith(compareBy<Artist> { norm(it.name) != want }.thenByDescending { it.fans })
        val albums = rows(fb.get()).map { albumOf(it) }.filter { it.id > 0 }
        Found(artists, albums)
    }

    /** The catalogue's artist for a name: the one spelt so, else the most followed hit. */
    fun findArtist(name: String): Artist? = search(name)?.artists?.firstOrNull()

    /**
     * The catalogue's album for a title and artist: the one whose title is
     * this one (a "Deluxe" or "Remastered" tag aside) by this artist.
     */
    fun findAlbum(title: String, artist: String): Album? {
        val want = norm(title); val who = norm(artist.substringBefore(","))
        val found = search("$artist $title".trim())?.albums.orEmpty() + search(title)?.albums.orEmpty()
        fun sameTitle(a: Album) = norm(a.title) == want
        fun byThem(a: Album) = who.isEmpty() || norm(a.artist) == who || who in norm(a.artist)
        return found.firstOrNull { sameTitle(it) && byThem(it) } ?: found.firstOrNull { byThem(it) &&
            (norm(it.title).startsWith(want) || want.startsWith(norm(it.title))) }
    }

    /** A song's cover, by its title and artist: Deezer's first match by that artist, else none. */
    fun cover(title: String, artist: String): String? = kept("c:" + title.lowercase() + "|" + artist.lowercase()) {
        val who = norm(artist.substringBefore(","))
        val q = URLEncoder.encode("artist:\"${artist.substringBefore(",").trim()}\" track:\"${title.trim()}\"", "UTF-8")
        val hit = rows(get("$DZ/search/track?q=$q&limit=5")).firstOrNull { t ->
            val by = norm(t.optJSONObject("artist")?.optString("name").orEmpty())
            who.isEmpty() || by == who || who in by
        } ?: return@kept null
        hit.optJSONObject("album")?.let { it.optString("cover_medium").ifEmpty { it.optString("cover_big") } }?.ifEmpty { null }
    }

    /** An artist's page: their top songs, their albums and singles, and artists like them. */
    fun artist(id: Long): ArtistPage? = kept("a:$id") {
        val fa = pool.submit<JSONObject> { get("$DZ/artist/$id") }
        val ft = pool.submit<JSONObject> { get("$DZ/artist/$id/top?limit=10") }
        val fb = pool.submit<JSONObject> { get("$DZ/artist/$id/albums?limit=50") }
        val fr = pool.submit<JSONObject> { get("$DZ/artist/$id/related?limit=12") }
        val a = fa.get()
        ArtistPage(artistOf(a), rows(ft.get()).mapNotNull { trackOf(it) },
                   rows(fb.get()).map { albumOf(it, a) }.filter { it.id > 0 }.sortedByDescending { it.year },
                   runCatching { rows(fr.get()).map { artistOf(it) } }.getOrDefault(emptyList()))
    }

    /**
     * An album's page: its songs in order, disc by disc.
     *
     * From the album's own track list, not the songs the album object
     * carries: those stop at 25 (a 57-song deluxe edition showed under half)
     * and leave out which disc each is on.
     */
    fun album(id: Long): AlbumPage? = kept("al:$id") {
        val ft = pool.submit<List<JSONObject>> {
            val out = mutableListOf<JSONObject>()
            var url: String? = "$DZ/album/$id/tracks?limit=200"
            while (url != null && out.size < 1000) {
                val o = get(url)
                out.addAll(rows(o))
                url = o.optString("next").takeIf { it.startsWith(DZ) }
            }
            out
        }
        val a = get("$DZ/album/$id")
        val all = runCatching { ft.get() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: rows(a.optJSONObject("tracks"))
        val tracks = all.mapNotNull { trackOf(it, a) }.withIndex()
            .sortedWith(compareBy({ it.value.disc.coerceAtLeast(1) }, { if (it.value.no > 0) it.value.no else it.index }))
            .map { it.value }
        AlbumPage(albumOf(a), a.optString("label"), tracks)
    }
}
