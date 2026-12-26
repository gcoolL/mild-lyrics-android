package lyrics.sources

import kotlinx.serialization.json.*
import java.text.Normalizer
import java.time.LocalDate
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

data class DzArtist(val id: Long, val name: String, val art: String, val fans: Int, val albums: Int = -1)
data class DzAlbum(val id: Long, val title: String, val artist: String, val artistId: Long, val date: String, val art: String, val type: String)
data class DzSong(val id: Long, val title: String, val artistId: Long, val artist: String, val album: String, val albumId: Long,
                  val art: String, val length: Double, val isrc: String)

/** A song Apple found the typed words in the lyrics of; [sure] where they are a line of it. */
data class SungLine(val title: String, val artist: String, val album: String, val art: String, val length: Double,
                    val line: String, val sure: Boolean)

/** A typed search's artists and albums, best first, and the songs with that line. [whole]: Apple's order is in it. */
class ShopFound(val artists: List<DzArtist>, val albums: List<DzAlbum>, val lines: List<SungLine>, val whole: Boolean)

/** One row of Apple's search. */
internal class AppleHit(val id: String, val type: String, val name: String, val artist: String = "", val album: String = "",
                        val isrc: String = "", val ms: Double = 0.0, val clean: Boolean = false, val date: String = "",
                        val upc: String = "", val art: String = "", val line: String = "")

internal class AppleFound(val songs: List<AppleHit>, val artists: List<AppleHit>, val albums: List<AppleHit>, val top: List<AppleHit>)

/** What of an artist's page is someone else's of that name: their releases, and the artist's own picture where Deezer's may be another's. */
class Namesakes(val others: Set<Long>, val art: String)

/**
 * The online catalogue as the desktop reads it: Deezer's pages, in Apple Music's
 * order (`apple_search.py`), without what is a namesake's (`namesakes.py`), and
 * with each artist's picture told by their songs (`artist_looks.Portraits`).
 *
 * Apple's search refuses an address for minutes after many asks, and the lyrics
 * ask it too: one search here is one ask, never one per row.
 */
class Shop(private val store: Store = NoStore, private val http: () -> Http = { OkHttp(Walk()) }) {
    private val pool = Executors.newFixedThreadPool(6) { r -> Thread(r, "catalogue").apply { isDaemon = true } }
    private val faces = ConcurrentHashMap<Long, String>()
    @Volatile private var appleRest = 0L
    @Volatile private var itunesRest = 0L

    // ------------------------------------------------------------- the asks

    /** Deezer's answer; throws where it gave none. */
    fun deezer(path: String): JsonObject {
        pace()
        val raw = http().get("$DZ/$path", "application/json") ?: throw java.io.IOException("Deezer did not answer")
        val o = Json.parseToJsonElement(raw.decodeToString()).jsonObject
        (o["error"] as? JsonObject)?.let { throw java.io.IOException(it.textOf("message")) }
        return o
    }

    private fun apple(path: String): JsonObject {
        val search = path.startsWith("search?")
        if (search && now() < appleRest) throw java.io.IOException("Apple Music's search is left alone")
        return appleAsk(http(), store, path) ?: run {
            if (search) appleRest = now() + REST_MS
            throw java.io.IOException("Apple Music did not answer")
        }
    }

    private fun itunes(term: String, entity: String, limit: Int): List<JsonObject> {
        if (now() < itunesRest) throw java.io.IOException("iTunes is left alone")
        val raw = http().get("https://itunes.apple.com/search?media=music&country=US&" +
            qs("entity" to entity, "limit" to limit, "term" to term), "application/json")
        if (raw == null) { itunesRest = now() + REST_MS; throw java.io.IOException("iTunes did not answer") }
        return Json.parseToJsonElement(raw.decodeToString()).jsonObject.rows("results")
    }

    private fun <T> later(f: () -> T): Future<T> = pool.submit(Callable { f() })
    private fun <T> Future<T>.within(secs: Double): T? = runCatching { get((secs * 1000).toLong(), TimeUnit.MILLISECONDS) }.getOrNull()

    // ------------------------------------------------------------- a typed search

    /** Artists, albums and lyric lines for [q]. Throws where Deezer does not answer. Blocking. */
    fun search(q: String): ShopFound {
        val typed = q.trim()
        val asked = later { theirs(typed) }
        val dq = qs("q" to DZ_NOISE.replace(typed, " ").trim().ifEmpty { typed })
        val ft = later { deezer("search?$dq&limit=50").rows().mapNotNull(::songOf) }
        val fa = later { deezer("search/artist?$dq&limit=25").rows().map(::artistOf).filter { it.id > 0 } }
        val fb = later { deezer("search/album?$dq&limit=25").rows().map { albumOf(it) }.filter { it.id > 0 } }
        val artists = fa.get()
        val albums = fb.get()
        val tracks = runCatching { ft.get() }.getOrDefault(emptyList())
        val got = asked.within(APPLE_WAIT)
        if (got == null && !asked.isDone) appleRest = now() + REST_MS
        val (a, b) = got?.let { inApplesOrder(typed, it, tracks, artists, albums, ::byCode, ::byUpc) } ?: thoseMeant(typed, tracks, artists.take(12), albums.take(12))
        val seen = got?.let { withFaces(it, tracks, a) } ?: a
        return ShopFound(got?.let { inApplesCapitals(it, tracks, seen) } ?: seen,
                         got?.let { g -> b.map { it.copy(artist = capitalsOf(g)[it.artist.lowercase()] ?: it.artist) } } ?: b,
                         got?.let { linesOf(typed, it) }.orEmpty(), got != null)
    }

    private fun theirs(q: String): AppleFound = try {
        appleFound(apple("search?types=songs,artists,albums&with=topResults,lyrics&limit=25$FIELDS&${qs("term" to q)}"))
    } catch (e: Exception) {
        itunesFound(q, itunes(q, "song", 50))
    }

    private fun byCode(code: String): DzSong? = runCatching { songOf(deezer("track/isrc:$code")) }.getOrNull()
    private fun byUpc(code: String): DzAlbum? = runCatching { albumOf(deezer("album/upc:$code")).takeIf { it.id > 0 } }.getOrNull()

    /** The first artists' pictures as Apple has them, each known by songs of theirs alone; Deezer's may be a namesake's. */
    private fun withFaces(got: AppleFound, tracks: List<DzSong>, artists: List<DzArtist>): List<DzArtist> {
        val songs = LinkedHashMap<Long, MutableList<String>>()
        for (s in got.songs) {
            val t = sameSongOf(s, tracks) ?: continue
            if (faces.containsKey(t.artistId) || artists.none { it.id == t.artistId } || nameKey(t.artist) != nameKey(s.artist)) continue
            songs.getOrPut(t.artistId) { mutableListOf() }.let { if (it.size < 3) it.add(s.id) }
        }
        if (songs.isNotEmpty()) later {
            val by = singers(apple("songs?ids=${songs.values.flatten().distinct().joinToString(",")}&include=artists" +
                "&fields[songs]=artists&fields[artists]=name,artwork")) { it.textOf("id") }
            for ((id, of) in songs) faces[id] = mostly(of.mapNotNull { by[it]?.firstOrNull() })?.third.orEmpty()
        }.within(FACE_WAIT)
        return artists.map { a -> faces[a.id]?.takeIf { it.isNotEmpty() }?.let { a.copy(art = it) } ?: a }
    }

    // ------------------------------------------------------------- an artist by name

    /** Deezer's artist called [name]: spelt so first, then the most followed; null where there is none. Not Apple's search: it is for typed ones. */
    fun artistNamed(name: String): DzArtist? {
        val all = deezer("search/artist?${qs("q" to name)}&limit=25").rows().map(::artistOf).filter { it.id > 0 }
        return bestArtist(all, name) ?: all.maxByOrNull { it.fans }
    }

    fun albumsNamed(q: String): List<DzAlbum> =
        deezer("search/album?${qs("q" to q)}&limit=25").rows().map { albumOf(it) }.filter { it.id > 0 }

    /** An artist's picture kept from a search ([withFaces]), or "". */
    fun faceOf(id: Long): String = faces[id].orEmpty()

    /**
     * The picture of the [name] who sings [titles]: by the songs' codes, so not a namesake's. Deezer's
     * where Apple has none, "" where neither does; null where they could not be asked. Blocking.
     */
    fun portrait(name: String, titles: List<String>): String? {
        val songs = titles.distinct().take(3).mapNotNull { t ->
            deezer("search?${qs("q" to "artist:\"$name\" track:\"$t\"")}&limit=5").rows().mapNotNull(::songOf)
                .firstOrNull { nameKey(it.artist) == nameKey(name) && titleKey(it.title) == titleKey(t) }
        }
        if (songs.isNotEmpty()) {
            val codes = songs.map { it.isrc }.filter { it.isNotEmpty() }.distinct()
            val by = if (codes.isEmpty()) emptyMap() else singers(apple("songs?filter[isrc]=${codes.joinToString(",")}&include=artists" +
                "&fields[songs]=isrc,artists&fields[artists]=name,artwork")) { (it["attributes"] as? JsonObject)?.textOf("isrc").orEmpty() }
            mostly(codes.flatMap { c -> by[c].orEmpty().filter { nameKey(it.second) == nameKey(name) } })?.third
                ?.takeIf { it.isNotEmpty() }?.let { return it }
            val id = songs.groupingBy { it.artistId }.eachCount().maxByOrNull { it.value }!!.key
            return artistOf(deezer("artist/$id")).art
        }
        return artistNamed(name)?.takeIf { nameKey(it.name) == nameKey(name) }?.art.orEmpty()
    }

    // ------------------------------------------------------------- namesakes

    /**
     * What on [page]'s Deezer page is someone else's, for Deezer keeps artists of one name on one page
     * ("Jades": four of them) and Apple tells them apart. [heard]: titles by them played or kept here,
     * which say who of that name is meant, else their top songs do. Throws where Apple cannot be asked in time.
     */
    fun namesakes(page: DzArtist, albums: List<DzAlbum>, top: List<DzSong>, heard: List<String>): Namesakes =
        later { othersOn(page, albums, top, heard) }.get((NAMESAKE_WAIT * 1000).toLong(), TimeUnit.MILLISECONDS)

    private fun othersOn(page: DzArtist, albums: List<DzAlbum>, top: List<DzSong>, heard: List<String>): Namesakes {
        val nobody = Namesakes(emptySet(), "")
        val same = (try {
            apple("search?types=artists&limit=25&${qs("term" to page.name)}").obj("results")?.obj("artists")?.rows().orEmpty()
                .map { it.textOf("id") to (it.obj("attributes")?.textOf("name").orEmpty()) }
        } catch (e: java.io.IOException) {
            itunes(page.name, "musicArtist", 25).map { (it["artistId"] as? JsonPrimitive)?.content.orEmpty() to it.textOf("artistName") }
        }).filter { it.second.equals(page.name, ignoreCase = true) }.map { it.first }.filter { it.isNotEmpty() }
        if (same.size < 2 || albums.isEmpty()) return nobody
        val got = apple("artists?ids=${same.take(20).joinToString(",")}&include=albums&limit[albums]=100" +
            "&fields[artists]=name,artwork,albums&fields[albums]=name,releaseDate").rows()
        val lists = got.associate { a ->
            a.textOf("id") to a.obj("relationships")?.obj("albums")?.rows().orEmpty().mapNotNull { it.obj("attributes") }
                .map { releaseKey(it.textOf("name")) to dayOf(it.textOf("releaseDate")) }
        }
        val split = apart(albums, top, heard, lists) { unsure -> ownersByCode(unsure) }
        val art = if (split.mixed) got.firstOrNull { it.textOf("id") == split.who }?.obj("attributes")?.obj("artwork") else null
        return Namesakes(split.others, appleArt(art, 1000))
    }

    /** Apple's artists of each release, by the code of its first recording; empty where Apple has it not. */
    private fun ownersByCode(albums: List<DzAlbum>): List<Set<String>> {
        if (albums.isEmpty()) return emptyList()
        val codes = albums.map { a -> later { runCatching { deezer("album/${a.id}/tracks?limit=1").rows().firstOrNull()?.textOf("isrc") }.getOrNull().orEmpty() } }
            .map { it.get() }
        val want = codes.filter { it.isNotEmpty() }.distinct()
        if (want.isEmpty()) return codes.map { emptySet() }
        val by = HashMap<String, MutableSet<String>>()
        for (s in apple("songs?filter[isrc]=${want.joinToString(",")}&include=artists&fields[songs]=isrc,artists&fields[artists]=name").rows())
            by.getOrPut(s.obj("attributes")?.textOf("isrc").orEmpty()) { mutableSetOf() }
                .addAll(s.obj("relationships")?.obj("artists")?.rows().orEmpty().map { it.textOf("id") })
        return codes.map { by[it].orEmpty() }
    }

    // ------------------------------------------------------------- compilations

    /** [songHome], left alone while Apple's search rests. */
    fun home(meta: Track): SongHome? = if (now() < appleRest) null else songHome(meta, http(), store)

    /** Whether Deezer's album [id] is a compilation by other hands than [artistId]'s, and no soundtrack. */
    fun othersSet(id: Long, artistId: Long): Boolean {
        if (id <= 0) return false
        val a = sets.getOrPut(id) {
            val o = deezer("album/$id")
            // Deezer calls many of them plain albums, and has several artists called Various Artists.
            Triple(o.textOf("record_type").lowercase() in setOf("compile", "compilation") ||
                nameKey(o.obj("artist")?.textOf("name").orEmpty()) == "various artists", (o.obj("artist")?.numOf("id") ?: 0.0).toLong(), o.textOf("title"))
        }
        return a.first && a.second != artistId && !soundtrack(a.third)
    }

    private val sets = ConcurrentHashMap<Long, Triple<Boolean, Long, String>>()

    companion object {
        const val DZ = "https://api.deezer.com"
        /** s Deezer's answer waits for Apple's, once it is there itself. */
        private const val APPLE_WAIT = 3.0
        private const val FACE_WAIT = 1.5
        /** s a page's releases wait for Apple, then they are shown as Deezer has them. */
        private const val NAMESAKE_WAIT = 4.0
        /** Apple's search, or iTunes', is not asked for this long once it refused or kept one waiting. */
        private const val REST_MS = 60_000L
        private const val FIELDS = "&fields[songs]=name,artistName,albumName,isrc,durationInMillis,contentRating,releaseDate,artwork" +
            "&fields[artists]=name&fields[albums]=name,artistName,upc,releaseDate,contentRating"

        private fun now() = System.nanoTime() / 1_000_000

        // Deezer allows 50 asks in 5 s per address.
        private val sent = ArrayDeque<Long>()
        fun pace() {
            while (true) {
                val wait = synchronized(sent) {
                    while (sent.isNotEmpty() && now() - sent.first() > 5000) sent.removeFirst()
                    if (sent.size < 40) { sent.addLast(now()); return }
                    5001 - (now() - sent.first())
                }
                Thread.sleep(wait.coerceAtLeast(1))
            }
        }
    }
}

// ------------------------------------------------------------- reading rows

private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.rows(key: String = "data") = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
private fun JsonObject.pic(name: String) = textOf("${name}_xl").ifEmpty { textOf("${name}_big") }
private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull ?: 0L

fun artistOf(a: JsonObject) = DzArtist(a.long("id"), a.textOf("name"), a.pic("picture"), a.long("nb_fan").toInt(),
                                       if ("nb_album" in a) a.long("nb_album").toInt() else -1)

fun albumOf(a: JsonObject, by: JsonObject? = null): DzAlbum {
    val ar = a.obj("artist") ?: by
    return DzAlbum(a.long("id"), a.textOf("title"), ar?.textOf("name").orEmpty(), ar?.long("id") ?: 0L, a.textOf("release_date"),
                   a.pic("cover"), a.textOf("record_type").lowercase())
}

fun songOf(t: JsonObject): DzSong? {
    val title = t.textOf("title").ifEmpty { return null }
    val al = t.obj("album")
    return DzSong(t.long("id"), title, t.obj("artist")?.long("id") ?: 0L, t.obj("artist")?.textOf("name").orEmpty(), al?.textOf("title").orEmpty(),
                  al?.long("id") ?: 0L, al?.pic("cover").orEmpty(), t.numOf("duration"), t.textOf("isrc"))
}

/** An answer of Apple's /songs with its artists: by [key], who sings each, the lead first, as (id, name, picture). */
private fun singers(got: JsonObject, key: (JsonObject) -> String): Map<String, List<Triple<String, String, String>>> =
    got.rows().groupBy(key).mapValues { (_, all) ->
        all.flatMap { s ->
            s.obj("relationships")?.obj("artists")?.rows().orEmpty().map { a ->
                val at = a.obj("attributes")
                Triple(a.textOf("id"), at?.textOf("name").orEmpty(), appleArt(at?.obj("artwork"), 1000))
            }
        }
    }

private fun mostly(who: List<Triple<String, String, String>>) = who.groupBy { it.first }.values.maxByOrNull { it.size }?.first()

internal fun appleFound(got: JsonObject): AppleFound {
    val res = got.obj("results")
    fun rows(kind: String) = res?.obj(kind)?.rows().orEmpty().map { r ->
        val at = r.obj("attributes") ?: JsonObject(emptyMap())
        AppleHit(r.textOf("id"), r.textOf("type"), at.textOf("name"), at.textOf("artistName"), at.textOf("albumName"), at.textOf("isrc"),
                 at.numOf("durationInMillis"), at.textOf("contentRating") == "clean", at.textOf("releaseDate"), at.textOf("upc"),
                 appleArt(at.obj("artwork")),
                 // The line the words were typed in; none for a song found by its name.
                 r.obj("meta")?.rows("snippets").orEmpty().firstOrNull { it.textOf("kind") == "lyric" && it.textOf("text").isNotEmpty() }?.textOf("text").orEmpty())
    }
    return AppleFound(uncut(rows("songs")), rows("artists"), uncut(rows("albums")), rows("topResults"))
}

/**
 * iTunes' songs in the same shape. It names no best result: the artist called just what was typed,
 * unless the first song is too. Its albums are those of that artist's songs, else the first song's.
 */
internal fun itunesFound(q: String, got: List<JsonObject>): AppleFound {
    val rows = got.filter { it.textOf("trackName").isNotEmpty() && it.textOf("artistName").isNotEmpty() }
    fun id(r: JsonObject, k: String) = (r[k] as? JsonPrimitive)?.content.orEmpty()
    val songs = rows.map { t ->
        AppleHit(id(t, "trackId"), "songs", t.textOf("trackName"), t.textOf("artistName"), t.textOf("collectionName"),
                 ms = t.numOf("trackTimeMillis"), clean = t.textOf("trackExplicitness") == "cleaned", date = t.textOf("releaseDate").take(10),
                 art = t.textOf("artworkUrl100").replace("100x100", "600x600"))
    }
    val named = rows.filter { said(q) == said(it.textOf("artistName")) }.take(1).map { AppleHit(id(it, "artistId"), "artists", it.textOf("artistName")) }
    val by = named.firstOrNull()?.name ?: songs.firstOrNull()?.artist.orEmpty()
    val sets = rows.filter { t -> t.textOf("artistName") == by && t.textOf("collectionName").isNotEmpty() && t.textOf("collectionArtistName").let { it.isEmpty() || it == by } }
        .map { AppleHit(id(it, "collectionId"), "albums", it.textOf("collectionName"), by) }.distinctBy { it.id }
    return AppleFound(uncut(songs), named, sets, if (named.isNotEmpty() && said(q) != said(songs[0].name)) named else emptyList())
}

/** The rows without a clean copy of one that is there uncensored too. */
private fun uncut(rows: List<AppleHit>): List<AppleHit> {
    fun key(r: AppleHit) = titleKey(r.name) to nameKey(r.artist)
    val whole = rows.filter { !it.clean }.map(::key).toSet()
    return rows.filter { !it.clean || key(it) !in whole }
}

// ------------------------------------------------------------- names

private val MARKS = Regex("[\u0300-\u036f]")
private val APOSTROPHES = Regex("['\u2019\u2018\u02bc`]")
private val NOT_WORD = Regex("[^\\p{L}\\p{N}_]+")
private val NOT_KEY = Regex("[^\\p{L}\\p{N}]+")
private val FEAT_TAG = Regex("\\s*[(\\[]\\s*(?:feat|ft|featuring|with)\\.?\\s[^)\\]]*[)\\]]|\\s+(?:feat|ft)\\.?\\s.*$", RegexOption.IGNORE_CASE)
private val VERSION_TAG = Regex("^(.*?\\S)\\s*(?:[(\\[]([^)\\]]*)[)\\]]|\\s-\\s(.*))$")
private val KIND_TAIL = Regex("\\s*(?:-\\s*single|(?:-\\s*)?\\bEP)$", RegexOption.IGNORE_CASE)
private val DZ_NOISE = Regex("[\"\u201c\u201d]|\u2026|\\.{2,}|(?<!\\S)-+(?!\\S)")
private val PAIR = Regex("\\s+(?:&|\\+|x|and|with|feat\\.?|ft\\.?|featuring|vs\\.?)\\s+|,\\s+", RegexOption.IGNORE_CASE)

/** A name to compare across services: no case, accents, punctuation, brackets or feat clause -- the desktop's `norm`. */
internal fun nameKey(s: String): String {
    val whole = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFKD).lowercase(), "")
    var t = Regex("[(\\[].*?[)\\]]").replace(whole, " ")
    t = Regex("\\b(feat|ft)\\.?\\b.*").replace(t, " ")
    // A name that is all brackets ("[aether]") keeps them.
    return NOT_WORD.replace(APOSTROPHES.replace(t, ""), " ").trim().ifEmpty { NOT_WORD.replace(APOSTROPHES.replace(whole, ""), " ").trim() }
}

/** A title to compare across catalogues: a feat clause dropped, a remix or version kept. */
internal fun titleKey(title: String): String = NOT_KEY.replace(FEAT_TAG.replace(title, "").lowercase(), "")

/** An album's title as [titleKey], an edition tag dropped, and whether it had one. */
private fun albumBase(name: String): Pair<String, Boolean> {
    val m = VERSION_TAG.find(name)
    return if (m != null && (m.groupValues[2] + m.groupValues[3]).isNotBlank()) titleKey(m.groupValues[1]) to true else titleKey(name) to false
}

/** The words of a name as typed: no case, accents or punctuation, brackets and guests kept. */
private fun said(s: String): List<String> {
    val t = Normalizer.normalize(s, Normalizer.Form.NFKD).lowercase().filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
    return NOT_KEY.split(APOSTROPHES.replace(t, "")).filter { it.isNotEmpty() }
}

/** Whether every word typed is in one of [names], begun at least, or with [whole] in full. */
private fun answers(q: String, vararg names: String, whole: Boolean = false): Boolean {
    val have = said(names.joinToString(" "))
    return said(q).all { w -> have.any { it == w || (!whole && it.startsWith(w)) } }
}

private fun loose(s: String) = titleKey(s).map { c -> "013457".indexOf(c).let { if (it < 0) c else "oieast"[it] } }.joinToString("")

/** [answers] for a song or album row; "voyager starset" is "v 0 y a g e r" by STARSET too. */
private fun rowAnswers(q: String, name: String, by: String, album: String = "", whole: Boolean = false): Boolean {
    if (answers(q, name, by, album, whole = whole)) return true
    val typed = loose(q)
    val n = loose(name)
    val a = loose(by)
    return typed.length >= 4 && listOf(n + a, a + n).any { it == typed || (!whole && it.startsWith(typed)) }
}

/** Whether what was typed is a line of the song: four words at least, all in the line found, or all of that line among them. */
private fun lineAnswers(q: String, line: String): Boolean {
    val typed = said(q)
    val sung = said(line)
    return minOf(typed.size, sung.size) >= 4 && (answers(q, line) || typed.containsAll(sung))
}

/** The artist called [name]: spelt exactly that first, then the best-known of the names that only match without punctuation. */
internal fun bestArtist(artists: List<DzArtist>, name: String): DzArtist? {
    val same = artists.filter { nameKey(it.name) == nameKey(name) }
    val pick = same.maxWithOrNull(compareBy<DzArtist> { it.name.equals(name, ignoreCase = true) }.thenBy { it.fans }) ?: return null
    // An exact spelling with no albums of its own gives way to a better-known namesake that has some.
    if (pick.albums == 0) same.filter { it.albums > 0 && it.fans > pick.fans }.maxByOrNull { it.fans }?.let { return it }
    return pick
}

// ------------------------------------------------------------- Apple's order

private fun byThem(artist: String, by: String) = nameKey(artist).let { it.isNotEmpty() && " $it " in " ${nameKey(by)} " }

/** Apple's song among Deezer's: by its code, else by name, artist and length; off its own album first. */
private fun sameSongOf(s: AppleHit, tracks: List<DzSong>): DzSong? {
    val same = tracks.filter { s.isrc.isNotEmpty() && it.isrc == s.isrc }.ifEmpty {
        val name = titleKey(s.name)
        tracks.filter { titleKey(it.title) == name && byThem(it.artist, s.artist) && (s.ms <= 0 || it.length <= 0 || Math.abs(it.length - s.ms / 1000) <= 3) }
    }
    val home = albumBase(s.album).first
    return same.firstOrNull { albumBase(it.album).first == home } ?: same.firstOrNull()
}

private fun face(id: Long, name: String) = DzArtist(id, name, "${Shop.DZ}/artist/$id/image?size=xl", 0)

/** The artists without the ones Deezer keeps for a pair ("slayr & TJAYY") of a better-known one who is there; one called just like another before goes last. */
private fun notPairs(artists: List<DzArtist>): List<DzArtist> {
    // One who came with a song has no count said: known enough.
    fun fans(a: DzArtist) = if (a.fans > 0) a.fans else Int.MAX_VALUE
    val known = artists.groupBy { nameKey(it.name) }.mapValues { (_, v) -> v.maxOf(::fans) }
    val alone = artists.filter { a -> PAIR.split(a.name).map(::nameKey).let { p -> p.size < 2 || p.none { (known[it] ?: -1) >= a.fans } } }
    val first = alone.distinctBy { it.name.lowercase() }
    return first + (alone - first.toSet())
}

/**
 * Deezer's artists and albums as Apple Music orders them, then the rest of Deezer's that hold what was
 * typed; null where Apple has nothing, or only Deezer has what was typed ("the emptin" is The Emotion to Apple).
 */
internal fun inApplesOrder(q: String, got: AppleFound, tracks: List<DzSong>, artists: List<DzArtist>, albums: List<DzAlbum>,
                           byCode: (String) -> DzSong?, byUpc: (String) -> DzAlbum?): Pair<List<DzArtist>, List<DzAlbum>>? {
    if (got.songs.isEmpty()) return null
    val lead = got.songs.take(3)
    if (lead.none { rowAnswers(q, it.name, it.artist) || lineAnswers(q, it.line) } &&
        lead.mapNotNull { sameSongOf(it, tracks) }.none { rowAnswers(q, it.title, it.artist, it.album) } &&
        tracks.take(3).any { rowAnswers(q, it.title, it.artist, it.album) }) return null

    val found = LinkedHashMap<String, DzSong>()
    for ((n, s) in got.songs.withIndex())
        (sameSongOf(s, tracks) ?: if (n < 3 && s.isrc.isNotEmpty()) byCode(s.isrc) else null)?.let { found[s.id] = it }
    val songs = got.songs.mapNotNull { found[it.id] }
    if (songs.isEmpty()) return null

    val leads = songs + tracks
    fun artistNamed(name: String): DzArtist? {
        val by = leads.firstOrNull { it.artistId > 0 && nameKey(it.artist) == nameKey(name) } ?: return bestArtist(artists, name)
        return artists.firstOrNull { it.id == by.artistId } ?: face(by.artistId, by.artist)
    }
    val byArtist = got.artists.mapNotNull { r -> artistNamed(r.name)?.let { r.id to it } }.toMap()
    val byAlbum = LinkedHashMap<String, DzAlbum>()
    for ((n, r) in got.albums.withIndex()) {
        val name = Regex("\\s+-\\s+(?:Single|EP)$").replace(r.name, "")
        val base = albumBase(name)
        val same = albums.filter { byThem(it.artist, r.artist) && albumBase(it.title) == base }
        val hit = same.firstOrNull { it.title.equals(name, ignoreCase = true) } ?: same.firstOrNull()
            ?: got.songs.firstNotNullOfOrNull { s -> found[s.id]?.takeIf { s.album == r.name && it.albumId > 0 && albumBase(it.album) == base && byThem(it.artist, r.artist) } }
                ?.let { DzAlbum(it.albumId, it.album, it.artist, it.artistId, r.date, it.art,
                                Regex(" - (Single|EP)$").find(r.name)?.groupValues?.get(1)?.lowercase() ?: "album") }
            ?: if (n < 4 && r.upc.isNotEmpty()) byUpc(r.upc) else null
        if (hit != null) byAlbum[r.id] = hit
    }

    // Apple's best that Deezer has: an artist, an album or a song.
    var top: Any = songs[0]
    for (r in got.top) {
        val hit: Any? = when (r.type) {
            "songs" -> found[r.id] ?: sameSongOf(r, songs)
            "artists" -> byArtist[r.id]
            "albums" -> byAlbum[r.id]?.takeIf { nameKey(r.artist) != "various artists" }
            else -> null
        }
        if (hit != null) { top = hit; break }
    }
    if (top is DzSong) artistMeant(q, songs, byArtist.values + artists, artists)?.let { top = it }

    // An artist called just that: nobody whose name only begins with it (Slayyyter for "slay").
    val star = top as? DzArtist
    val whole = star != null && answers(q, star.name, whole = true)
    val typed = " ${nameKey(q)} "
    fun named(name: String) = nameKey(name).let { it.isNotEmpty() && " $it " in typed }
    val first = (listOfNotNull(top as? DzSong) + songs).take(3).map { it.artistId }.toSet()

    val near = artists.filter { answers(q, it.name, whole = whole) || named(it.name) }
    val singer = when (val t = top) { is DzSong -> artistNamed(t.artist); is DzAlbum -> artistNamed(t.artist); else -> star }
    val faces = (listOfNotNull(singer) + byArtist.values + near).distinctBy { it.id }
    var sets = byAlbum.values.filter { it === top || it.artistId in first || rowAnswers(q, it.title, it.artist, whole = whole) } +
        albums.filter { rowAnswers(q, it.title, it.artist, whole = whole) || named(it.title) }
    if (star != null) sets = sets.sortedBy { it.artistId != star.id }       // theirs before the ones they are a guest on
    else (top as? DzAlbum)?.let { sets = listOf(it) + sets }
    return notPairs(faces) to sets.distinctBy { it.title.lowercase() to it.artistId }
}

/**
 * The artist typed under another spelling ("tayler swfit", 米津玄師): Apple leads with a song of theirs,
 * all the first ones are, and none is called what was typed.
 */
private fun artistMeant(q: String, songs: List<DzSong>, faces: List<DzArtist>, artists: List<DzArtist>): DzArtist? {
    val first = songs.take(5)
    if (first.size < 4 || first.map { it.artistId }.toSet().size != 1 || first.any { answers(q, it.title) || answers(it.title, q) }) return null
    val a = faces.firstOrNull { it.id == first[0].artistId } ?: return null
    val alike = seqRatio(said(q).joinToString(" "), said(a.name).joinToString(" "))
    return a.takeIf { alike >= 0.75 || bestArtist(artists, q) != null }
}

/** Deezer's own answer without what only looks like the words typed: "slayr" had Slayyyter's albums. */
internal fun thoseMeant(q: String, tracks: List<DzSong>, artists: List<DzArtist>, albums: List<DzAlbum>): Pair<List<DzArtist>, List<DzAlbum>> {
    val named = bestArtist(artists, q)
    val theirs = tracks.map { named != null && it.artistId == named.id }
    val whole = named != null && (theirs.take(5).count { it } >= 2 || 3 * theirs.count { it } >= maxOf(9, theirs.size))
    val about = tracks.filter { rowAnswers(q, it.title, it.artist, it.album, whole) }.let { if (whole) it else tracks.take(5) + it }
    val leads = if (whole) setOf(named!!.id) else about.map { it.artistId }.toSet()
    val on = if (whole) emptySet() else about.map { it.albumId }.toSet() - 0L
    val typed = " ${nameKey(q)} "
    val sets = albums.filter { it.artistId in leads || it.id in on || rowAnswers(q, it.title, it.artist, whole = whole) }
    val faces = artists.filter { it.id in leads || answers(q, it.name, whole = whole) || " ${nameKey(it.name)} " in typed }
    return notPairs(listOfNotNull(named) + (faces - listOfNotNull(named).toSet())).ifEmpty { artists } to sets.ifEmpty { albums }
}

/** Artists' names as Apple writes them, by their lower case. */
private fun capitalsOf(got: AppleFound): Map<String, String> =
    (got.artists.map { it.name } + (got.songs + got.albums).flatMap { r -> (PAIR.split(r.artist) + r.artist).filter { it.isNotEmpty() }.distinct() })
        .groupBy { it.lowercase() }.mapValues { (_, w) -> w.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key }

/** The artists written as Apple writes them where only the case differs ("zombae" is zombAe), by the songs both have first: Apple may know two of that name. */
private fun inApplesCapitals(got: AppleFound, tracks: List<DzSong>, artists: List<DzArtist>): List<DzArtist> {
    val ways = capitalsOf(got)
    val byId = got.songs.mapNotNull { s ->
        sameSongOf(s, tracks)?.let { t -> (PAIR.split(s.artist) + s.artist).firstOrNull { it.equals(t.artist, ignoreCase = true) }?.let { t.artistId to it } }
    }.groupBy({ it.first }, { it.second })
    return artists.map { a ->
        val best = byId[a.id]?.groupingBy { it }?.eachCount()?.maxByOrNull { it.value }?.key ?: ways[a.name.lowercase()]
        if (best != null && best.equals(a.name, ignoreCase = true)) a.copy(name = best) else a
    }
}

/** The songs Apple found the typed words in, one row a song. */
internal fun linesOf(q: String, got: AppleFound): List<SungLine> =
    got.songs.filter { it.line.isNotEmpty() }.distinctBy { s ->
        titleKey(VERSION_TAG.find(s.name)?.groupValues?.get(1) ?: s.name) to nameKey(s.artist.split(',', '&')[0])
    }.map { SungLine(it.name, it.artist, Regex("\\s+-\\s+(?:Single|EP)$").replace(it.album, ""), it.art, it.ms / 1000, it.line, lineAnswers(q, it.line)) }

// ------------------------------------------------------------- whose release

private fun releaseKey(title: String) = titleKey(KIND_TAIL.replace(title, ""))
private fun dayOf(s: String): LocalDate? = runCatching { LocalDate.parse((s + "-01-01").take(10)) }.getOrNull()

internal class Apart(val who: String, val others: Set<Long>, val mixed: Boolean)

/**
 * [albums] told apart by Apple's [lists] of each namesake's releases. A release is another's when a
 * namesake has one of that title within 45 days and the artist meant has not. Only when there is one,
 * those on neither list are told by a recording's code ([owners], the newest 25).
 */
internal fun apart(albums: List<DzAlbum>, top: List<DzSong>, heard: List<String>, lists: Map<String, List<Pair<String, LocalDate?>>>,
                   owners: (List<DzAlbum>) -> List<Set<String>>): Apart {
    val none = Apart("", emptySet(), false)
    val who = listOf(heard, top.map { it.album.ifEmpty { it.title } }).firstNotNullOfOrNull { titles ->
        val votes = LinkedHashMap<String, Int>()
        for (k in titles.map(::releaseKey).distinct()) for ((id, rows) in lists) if (rows.any { it.first == k }) votes[id] = (votes[id] ?: 0) + 1
        votes.maxByOrNull { it.value }?.key
    } ?: return none
    val of = albums.associate { a ->
        val k = releaseKey(a.title)
        val day = dayOf(a.date)
        a.id to lists.filterValues { rows ->
            rows.any { (n, d) -> n == k && d != null && day != null && Math.abs(java.time.temporal.ChronoUnit.DAYS.between(day, d)) <= 45 }
        }.keys
    }
    val others = of.filterValues { it.isNotEmpty() && who !in it }.keys.toMutableSet()
    if (others.isEmpty()) return none
    val mine = lists.getValue(who).map { it.first }.toSet()
    val unsure = albums.filter { of.getValue(it.id).isEmpty() && releaseKey(it.title) !in mine }.sortedByDescending { it.date }.take(25)
    // Apple not knowing one at all counts only on a page where a quarter is others'.
    val mixed = others.size >= 0.25 * albums.size
    for ((a, by) in unsure.zip(owners(unsure))) if ((by.isNotEmpty() && who !in by) || (by.isEmpty() && mixed)) others.add(a.id)
    return Apart(who, others, mixed)
}
