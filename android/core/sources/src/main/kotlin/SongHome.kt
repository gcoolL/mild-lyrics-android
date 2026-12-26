package lyrics.sources

import kotlinx.serialization.json.*

/**
 * Which release a song belongs to -- the desktop's `_past_sets` and `_cover_cut`
 * (sources/apple_catalogue.py): the artist's own album rather than a
 * various-artists compilation that happens to carry it.
 */

/** A song's own release, [album] and [art] "" where only sets have it, and the names of the various-artists [sets] it was seen on. */
class SongHome(val album: String, val art: String, val sets: List<String>, internal val row: JsonObject? = null) {
    /** Whether [name] is one of those sets. */
    fun isSet(name: String): Boolean = name.isNotBlank() && sets.any { albumKey(it) == albumKey(name) }
}

private val SOUNDTRACK = Regex("\\b(soundtrack|o\\.?s\\.?t|original (score|motion picture|game|series|television|cast)" +
    "|music from|songs from|music inspired by|grand theft auto|gta)\\b", RegexOption.IGNORE_CASE)

/** A various-artists album that is a song's real home (a film's or a game's), not a compilation. */
fun soundtrack(album: String): Boolean = SOUNDTRACK.containsMatchIn(album)

private val SINGLE_TAIL = Regex("\\s-\\s(single|ep)$", RegexOption.IGNORE_CASE)

/** An album's name without its edition, to compare: "Hands All Over (Revised International Deluxe)". */
fun albumKey(name: String): String = norm(TAG_BRACKET.replace(SINGLE_TAIL.replace(name, ""), ""))

private val FROM_ALBUM = Regex("[(\\[]\\s*from\\s+(?:the\\s+)?[\"\u201c\u201d'\u2018\u2019]?(.+?)[\"\u201c\u201d'\u2018\u2019]?\\s*[)\\]]",
                               RegexOption.IGNORE_CASE)

private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true

/** Whether a row is on the album its title names as home ("All The Stars (From "Black Panther: The Album")"). */
private fun atHome(at: JsonObject, title: String): Boolean {
    val home = FROM_ALBUM.find(title)?.let { albumKey(it.groupValues[1]) }.orEmpty()
    return home.isNotEmpty() && albumKey(at.textOf("albumName")) == home
}

/** Whether a row is on a compilation that is not the song's artist's own (a Greatest Hits is). */
private fun othersSet(at: JsonObject, artist: String, title: String): Boolean {
    val by = at.textOf("_album_artist")
    return at.flag("_compilation") && !(by.isNotEmpty() && sameArtist(by, artist).second) &&
        !soundtrack(at.textOf("albumName")) && !atHome(at, title)
}

private class Copy(val order: Int, val gap: Double, val missing: Boolean, val at: JsonObject, val rank: Int)

/** Rows of this song within [NEAR] of the length, best first, and the rest. */
private fun copies(reads: List<List<JsonObject>>, title: String, artist: String, want: Double): Pair<List<Copy>, List<Copy>> {
    val hits = mutableListOf<Copy>()
    val loose = mutableListOf<Copy>()
    for ((which, rows) in reads.withIndex()) for ((rank, at) in rows.withIndex()) {
        val (lead, anyone) = sameArtist(at.textOf("artistName"), artist)
        if (!anyone || !sameSong(at.textOf("name"), title)) continue
        val secs = at.numOf("durationInMillis") / 1000.0
        val (extra, missing) = guestHalves(at.textOf("name"), at.textOf("artistName"), title, artist)
        val order = (which * 2 + if (lead) 0 else 1) * 2 + (if (extra) 1 else 0)
        val known = want > 0 && secs > 0
        (if (near(secs, want)) hits else loose).add(Copy(order, if (known) Math.abs(secs - want) else NEAR, missing, at, rank))
    }
    val best = compareBy<Copy>({ it.order }, { it.gap }, { it.missing })
    return hits.sortedWith(best) to loose.sortedWith(best)
}

/** Which copy the cover comes from: no compilation, the album named, the plain title, then the earliest album. */
private fun coverCut(rows: List<Copy>, album: String, title: String): JsonObject? {
    val want = albumKey(album)
    val named = norm(title)
    return rows.minWithOrNull(compareBy<Copy>({ it.order }, { !atHome(it.at, title) },
        { it.at.flag("_compilation") && !soundtrack(it.at.textOf("albumName")) },
        { !(want.isNotEmpty() && albumKey(it.at.textOf("albumName")) == want) },
        { !(named.isNotEmpty() && norm(it.at.textOf("name")) == named) },
        { it.at.textOf("_album_date").ifEmpty { it.at.textOf("releaseDate") }.ifEmpty { "9999" } }, { it.rank }))?.at
}

/** One artwork filled in from Apple's template. */
fun appleArt(art: JsonObject?, side: Int = 600): String =
    (art?.get("url") as? JsonPrimitive)?.contentOrNull.orEmpty()
        .replace("{w}", "$side").replace("{h}", "$side").replace("{c}", "bb").replace("{f}", "jpg")

private const val FEW = 10
/** Rows the second search asks for, past a page of compilations. */
private const val MORE = 25

/**
 * Where the song is at home, by Apple's catalogue; null where Apple could not be asked, or does not
 * have the song. One search, and a second only where the first is a page of sets.
 */
fun songHome(meta: Track, http: Http, store: Store = NoStore): SongHome? {
    val title = meta.title.trim().ifEmpty { return null }
    val artist = meta.artist.trim()
    val reads = mutableListOf(appleRows(http, store, "$artist $title".trim(), "", FEW) ?: return null)
    for (where in nativeStores(title, artist)) appleSearch(http, store, "$artist $title".trim(), where).takeIf { it.isNotEmpty() }?.let { reads.add(it) }
    return homeOf(reads, meta) { appleSearch(http, store, "$artist $it".trim(), "", MORE) }
}

/** [songHome] over the rows in hand; [more] searches again by a barer title. */
internal fun homeOf(reads: List<List<JsonObject>>, meta: Track, more: (String) -> List<JsonObject>): SongHome? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    val want = meta.length
    // Rows titled exactly as asked, where a read has any, with those on the album the title names.
    val plain = norm(title)
    val exact = reads.map { rows -> rows.filter { norm(it.textOf("name")) == plain || atHome(it, title) }.ifEmpty { rows } }
    val (hits, loose) = copies(exact, title, artist, want)
    val cut = coverCut(hits.ifEmpty { loose }, meta.album, title) ?: return null
    fun home(at: JsonObject, sets: List<String> = emptyList()) =
        SongHome(SINGLE_TAIL.replace(at.textOf("albumName"), ""), appleArt(at["artwork"] as? JsonObject), sets, at)
    val rows = reads.flatten().toMutableList()
    fun sets() = rows.filter { othersSet(it, artist, title) && sameSong(it.textOf("name"), title) }.map { it.textOf("albumName") }.distinct()
    if (!othersSet(cut, artist, title)) return home(cut, sets())

    val code = cut.textOf("isrc")
    fun own(reads: List<List<JsonObject>>, anyLength: Boolean = false): JsonObject? {
        val mine = copies(reads, title, artist, want).let { if (anyLength) it.second else it.first }.filter {
            !it.at.flag("_compilation") && sameArtist(it.at.textOf("_album_artist").ifEmpty { artist }, artist).second
        }
        val same = mine.filter { code.isNotEmpty() && it.at.textOf("isrc") == code }
        return coverCut(same.ifEmpty {
            mine.filter { c -> guestHalves(c.at.textOf("name"), c.at.textOf("artistName"), title, artist).let { !it.first && !it.second } }
        }, meta.album, title)
    }
    var got = own(reads)
    val bare = TAG_BRACKET.replace(title, "").trim().ifEmpty { title }
    if (got == null && (bare != title || rows.size >= FEW)) {
        val found = more(bare)
        rows += found
        got = own(listOf(found))
    }
    // A radio edit: the album has the long one (Bitter Sweet Symphony).
    if (got == null) got = own(listOf(rows), anyLength = true)
    return if (got != null) home(got, sets()) else SongHome("", "", sets(), cut)
}
