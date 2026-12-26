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
    data class Found(val artists: List<Artist>, val albums: List<Album>, val lines: List<lyrics.sources.SungLine> = emptyList(), val whole: Boolean = true)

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
            lyrics.sources.Shop.pace()
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Accept", "application/json")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if (o.has("error")) throw java.io.IOException(o.optJSONObject("error")?.optString("message"))
            return o
        } finally { c.disconnect() }
    }

    /** A recording as Deezer has it: the desktop's `deezer_row`. */
    class Recording(val title: String, val album: String, val art: String, val isrc: String, val length: Double)

    /**
     * Deezer's row for a recording, by title, artist and length, in Deezer's own order (the artist's
     * album before a compilation); null where no song there is it. Blocking.
     */
    fun recording(title: String, artist: String, length: Double): Recording? {
        val by = artist.substringBefore(",").trim()
        val q = java.net.URLEncoder.encode("artist:\"$by\" track:\"$title\"", "UTF-8")
        val want = lyrics.player.Filing.plain(title)
        val same = rows(get("https://api.deezer.com/search?limit=10&q=$q")).filter { r ->
            lyrics.player.Filing.plain(r.optString("title")) == want && length > 0 && Math.abs(r.optDouble("duration", 0.0) - length) <= 2 &&
                lyrics.player.Filing.plain(by) in lyrics.player.Filing.plain(r.optJSONObject("artist")?.optString("name").orEmpty())
        }
        val own = same.take(3).firstOrNull { !onSet(it) }
        return (own ?: same.firstOrNull())?.let { r ->
            val al = r.optJSONObject("album")
            if (own == null) ownRelease(title, artist, length)?.let {
                return Recording(r.optString("title"), it.album, it.art, r.optString("isrc"), r.optDouble("duration", 0.0))
            }
            Recording(r.optString("title"), al?.optString("title").orEmpty(), al?.optString("cover_xl")?.ifEmpty { al.optString("cover_big") }.orEmpty(),
                      r.optString("isrc"), r.optDouble("duration", 0.0))
        }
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

    /** The catalogue in Apple Music's order; given the kept Apple key by [start]. */
    @Volatile private var shop = lyrics.sources.Shop()
    fun start(ctx: android.content.Context) {
        shop = lyrics.sources.Shop(lyrics.sources.FileStore(java.io.File(ctx.cacheDir, "sources")))
    }

    private fun lyrics.sources.DzArtist.here() = Artist(id, name, art, fans)
    private fun lyrics.sources.DzAlbum.here() = Album(id, title, artist, artistId, date.take(4), art, type)

    /** Artists, albums and songs with that line for [q], as Apple Music orders them; Deezer's order where Apple does not answer. */
    fun search(q: String): Found? {
        val key = "s:" + q.trim().lowercase()
        val got = kept(key) {
            shop.search(q).let { f -> Found(f.artists.map { it.here() }, f.albums.map { it.here() }, f.lines, f.whole) }
        }
        // Without Apple's order: asked again in a minute.
        if (got?.whole == false) held.computeIfPresent(key) { _, v -> minOf(v.first, System.currentTimeMillis() - KEEP_MS + 60_000L) to v.second }
        return got
    }

    /** The catalogue's artist for a name: the one spelt so, else the most followed hit. */
    fun findArtist(name: String): Artist? = kept("n:" + name.trim().lowercase()) { shop.artistNamed(name)?.here() }

    /** The picture of the [name] who sings [titles], "" for none; null where nobody could be asked. Blocking. */
    fun portrait(name: String, titles: List<String>): String? = runCatching { shop.portrait(name, titles) }.getOrNull()

    private fun albumsNamed(q: String): List<Album> = kept("an:" + q.lowercase()) { shop.albumsNamed(q).map { it.here() } }.orEmpty()

    /** Whether the album called [album] is a various-artists compilation, by Deezer. Blocking. */
    fun isSet(album: String): Boolean = albumsNamed(album).filter { norm(it.title) == norm(album) }.take(3).let { all ->
        all.isNotEmpty() && all.all { norm(it.artist) == "various artists" && runCatching { shop.othersSet(it.id, 0L) }.getOrDefault(false) }
    }

    /** Song rows, those on somebody's compilation under their own album instead. */
    private fun atHome(songs: List<JSONObject>): List<SpTrack> =
        songs.map { t -> t to pool.submit<Boolean> { onSet(t) } }.mapNotNull { (t, set) ->
            val s = trackOf(t) ?: return@mapNotNull null
            if (!set.get()) return@mapNotNull s
            val own = ownRelease(s.title, s.artist, s.length) ?: return@mapNotNull s
            s.copy(album = own.album, art = own.art)
        }

    /** Whether a song row of Deezer's is on a compilation by other hands than its artist's. */
    private fun onSet(t: JSONObject): Boolean = runCatching {
        shop.othersSet(t.optJSONObject("album")?.optLong("id") ?: 0L, t.optJSONObject("artist")?.optLong("id") ?: 0L)
    }.getOrDefault(false)

    /** The song's own release where all Deezer has is a compilation: its album and cover, or null. */
    private fun ownRelease(title: String, artist: String, length: Double) =
        home(title, artist, length)?.takeIf { it.album.isNotEmpty() && it.art.isNotEmpty() }

    /** Where Apple Music has the song at home, and the sets it is on; null where it could not say. Blocking. */
    fun home(title: String, artist: String, length: Double): lyrics.sources.SongHome? = runCatching {
        shop.home(lyrics.sources.Track(title = title, artist = artist, length = length))
    }.getOrNull()

    /**
     * The catalogue's album for a title and artist: the one whose title is
     * this one (a "Deluxe" or "Remastered" tag aside) by this artist.
     */
    fun findAlbum(title: String, artist: String): Album? {
        val want = norm(title); val who = norm(artist.substringBefore(","))
        val found = albumsNamed("$artist $title".trim()) + albumsNamed(title)
        fun sameTitle(a: Album) = norm(a.title) == want
        fun byThem(a: Album) = who.isEmpty() || norm(a.artist) == who || who in norm(a.artist)
        return found.firstOrNull { sameTitle(it) && byThem(it) } ?: found.firstOrNull { byThem(it) &&
            (norm(it.title).startsWith(want) || want.startsWith(norm(it.title))) }
    }

    /** A song's cover, by its title and artist: Deezer's first match by that artist, else none. */
    fun cover(title: String, artist: String): String? = kept("c:" + title.lowercase() + "|" + artist.lowercase()) {
        val who = norm(artist.substringBefore(","))
        val q = URLEncoder.encode("artist:\"${artist.substringBefore(",").trim()}\" track:\"${title.trim()}\"", "UTF-8")
        val hit = rows(get("$DZ/search/track?q=$q&limit=5")).filter { t ->
            val by = norm(t.optJSONObject("artist")?.optString("name").orEmpty())
            who.isEmpty() || by == who || who in by
        }.let { same ->
            same.take(3).firstOrNull { !onSet(it) } ?: same.firstOrNull()?.also { t ->
                ownRelease(title, artist, t.optDouble("duration", 0.0))?.let { return@kept it.art }
            }
        } ?: return@kept null
        hit.optJSONObject("album")?.let { it.optString("cover_medium").ifEmpty { it.optString("cover_big") } }?.ifEmpty { null }
    }

    /** The songs of the artist of this very name, the best known first; null where there is no such artist. */
    fun songsBy(name: String): List<SpTrack>? = kept("by:" + name.trim().lowercase()) {
        val a = findArtist(name)?.takeIf { norm(it.name) == norm(name) } ?: return@kept null
        rows(get("$DZ/artist/${a.id}/top?limit=100")).mapNotNull { trackOf(it) }
    }

    /**
     * An artist's page: their top songs, their albums and singles, and artists like them. Deezer keeps
     * artists of one name on one page: what is another's is taken off, [heard] (titles by them on this
     * phone) saying who is meant.
     */
    fun artist(id: Long, heard: List<String> = emptyList()): ArtistPage? {
        var told = true
        val got = kept("a:$id") {
            val fa = pool.submit<JSONObject> { get("$DZ/artist/$id") }
            val ft = pool.submit<JSONObject> { get("$DZ/artist/$id/top?limit=10") }
            val fb = pool.submit<JSONObject> { get("$DZ/artist/$id/albums?limit=100") }
            val fr = pool.submit<JSONObject> { get("$DZ/artist/$id/related?limit=12") }
            val a = artistOf(fa.get())
            val tops = rows(ft.get())
            val sets = rows(fb.get()).filter { it.optLong("id") > 0 }
            val split = runCatching {
                shop.namesakes(lyrics.sources.DzArtist(a.id, a.name, a.art, a.fans),
                    sets.map { lyrics.sources.DzAlbum(it.optLong("id"), it.optString("title"), a.name, a.id, it.optString("release_date"), "", "") },
                    tops.map { t -> lyrics.sources.DzSong(t.optLong("id"), t.optString("title"), a.id, a.name,
                        t.optJSONObject("album")?.optString("title").orEmpty(), t.optJSONObject("album")?.optLong("id") ?: 0L, "", 0.0, "") }, heard)
            }.onFailure { told = false }.getOrNull()
            val others = split?.others.orEmpty()
            val face = split?.art?.ifEmpty { null } ?: shop.faceOf(id).ifEmpty { null }
            ArtistPage(if (face != null) a.copy(art = face) else a,
                       atHome(tops.filter { (it.optJSONObject("album")?.optLong("id") ?: 0L) !in others }),
                       sets.filter { it.optLong("id") !in others }.map { albumOf(it, fa.get()) }.sortedByDescending { it.year }.take(50),
                       runCatching { rows(fr.get()).map { artistOf(it) } }.getOrDefault(emptyList()))
        }
        // Apple could not be asked: as Deezer has it, for a minute.
        if (!told) held.computeIfPresent("a:$id") { _, v -> (System.currentTimeMillis() - KEEP_MS + 60_000L) to v.second }
        return got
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
