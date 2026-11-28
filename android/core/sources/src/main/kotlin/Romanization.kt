package lyrics.sources

import kotlinx.serialization.json.*
import java.net.URLEncoder

/**
 * Finding somebody's romanisation of a song on Genius.
 *
 * Ported from `find_romanization` in `aligner/genius_roman.py`, including two
 * corrections made after a screen showed them: a page has to be for the right
 * ARTIST, and where no romanisation page is in the results the song's own
 * record is asked where its romanisation lives.
 */

private val ROMAN_HINT = Regex("romani[sz]ed|romani[sz]ation|\\bromaji\\b",
                               RegexOption.IGNORE_CASE)
private val BRACKETED_ALL = Regex("[\\(\\[{].*?[\\)\\]}]")

private fun q(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/** A song entry, not an album or an artist. */
internal fun isSong(hit: JsonObject): Boolean {
    val t = (hit["_type"] ?: hit["type"]) as? JsonPrimitive
    return t == null || t.content == "song"
}

/**
 * Only accept entries that actually claim to be romanisations.
 *
 * Genius happily returns the original Japanese first, and importing that as
 * romaji would be worse than useless.
 */
internal fun isRomanization(hit: JsonObject): Boolean {
    if ((hit["language"] as? JsonPrimitive)?.content?.lowercase()
            in listOf("romanization", "romanized")) return true
    val fields = listOf(hit.textOf("title"), hit.textOf("full_title"),
                        hit.textOf("title_with_featured"),
                        (hit["primary_artist"] as? JsonObject)?.textOf("name") ?: "")
    return fields.any { ROMAN_HINT.containsMatchIn(it) }
}

/**
 * Who a Genius romanisation page says the song is by.
 *
 * These are filed under a Genius account, so the primary artist field never
 * names the musician. The title does, in front of a dash.
 */
internal fun pageArtist(title: String): String {
    val bare = ROMAN_HINT.replace(title, "").trim(' ', '-', '(', ')', '[', ']')
    return if (" - " in bare) bare.substringBefore(" - ").trim() else ""
}

/**
 * Whether a romanisation page is for the artist that was asked about.
 *
 * Ado's song searched under its ROMANISED name returns a parody page --
 * somebody else's, filed as a romanisation -- first, and the genuine page not
 * at all. Taken on the "is it a romanisation" test alone, that parody became
 * the song's romanisation on screen.
 *
 * Compared with [norm] and not with the Latin-only key: the key form keeps
 * only ASCII letters, so it reads a Japanese artist name as the empty string
 * and would throw away every page whose artist is written in the script the
 * song is in, which is most of them.
 */
internal fun byUs(hit: JsonObject, artist: String): Boolean {
    if (artist.isEmpty()) return true
    val head = pageArtist(hit.textOf("title"))
    if (head.isEmpty()) return true
    val ours = norm(artist)
    val theirs = norm(head)
    if (ours.isEmpty() || theirs.isEmpty()) return true
    return ours in theirs || theirs in ours
}

/**
 * Whether a search hit is the song that was asked for.
 *
 * The byline does most of the work, so the title test is looser than
 * [sameSong] -- that one will not let a name shorter than four letters be
 * contained in a longer one, which is right when the title is all there is and
 * wrong here: "Odo" is three letters and Genius files the song as "踊 (Odo)".
 *
 * [sameCut] still stands, so a remix cannot answer for the recording asked
 * about.
 */
internal fun isOurSong(hit: JsonObject, title: String, artist: String): Boolean {
    val theirs = hit.textOf("title")
    val who = (hit["primary_artist"] as? JsonObject)?.textOf("name") ?: ""
    if (artist.isNotEmpty() && who.isNotEmpty() && !sameArtist(who, artist).second) return false
    if (!(sameCut(theirs, title) && sameCut(title, theirs))) return false
    val a = norm(theirs)
    val b = norm(title)
    return a.isNotEmpty() && b.isNotEmpty() && (a == b || a in b || b in a)
}

/**
 * The romanisation Genius itself files against a song, if there is one.
 *
 * A song's own record lists its translations, and a page reached that way
 * cannot be the wrong song -- Genius is saying the two belong together. Worth
 * more than any comparison of titles, and the only thing that finds a
 * romanisation when the song was asked for under its romanised name.
 */
internal fun linkedRomanization(token: String, songId: Long, http: Http): JsonObject? {
    val song = songOf(token, songId, http) ?: return null
    for (tr in (song["translation_songs"] as? JsonArray)?.filterIsInstance<JsonObject>()
        ?: emptyList()) {
        if (tr.textOf("language").lowercase() in listOf("romanization", "romanized")) return tr
    }
    return null
}

/** Genius searched four ways, romanisation pages first. */
internal fun romanSearch(token: String, title: String, artist: String,
                         http: Http): List<JsonObject> {
    val hits = mutableListOf<JsonObject>()
    val seen = mutableSetOf<Long>()
    val cleanTitle = BRACKETED_ALL.replace(title, "").trim()
    val cleanArtist = BRACKETED_ALL.replace(artist, "").trim()
    val queries = listOf(
        "$title $artist",
        "$cleanTitle $cleanArtist Romanized",
        "$cleanTitle Romanized",
        "$title Genius Romanizations",
    )
    val head = if (token.isNotEmpty()) mapOf("Authorization" to "Bearer $token") else emptyMap()

    for (query in queries) {
        if (query.isBlank()) continue
        val enc = q(query.trim())

        if (token.isNotEmpty()) {
            http.get("$GENIUS_API/search?q=$enc", "*/*", head)?.let { blob ->
                runCatching {
                    ((Json.parseToJsonElement(blob.decodeToString()) as JsonObject)["response"]
                        as? JsonObject)?.get("hits") as? JsonArray
                }.getOrNull()?.filterIsInstance<JsonObject>()?.forEach { item ->
                    val res = item["result"] as? JsonObject ?: return@forEach
                    val id = (res["id"] as? JsonPrimitive)?.longOrNull ?: return@forEach
                    if (seen.add(id)) hits.add(res)
                }
            }
        }

        // The site's own multi-search finds pages the API does not.
        http.get("https://genius.com/api/search/multi?q=$enc", "*/*")?.let { blob ->
            runCatching {
                ((Json.parseToJsonElement(blob.decodeToString()) as JsonObject)["response"]
                    as? JsonObject)?.get("sections") as? JsonArray
            }.getOrNull()?.filterIsInstance<JsonObject>()?.forEach { sec ->
                if (sec.textOf("type") !in listOf("top_hit", "song")) return@forEach
                for (h in (sec["hits"] as? JsonArray)?.filterIsInstance<JsonObject>()
                    ?: emptyList()) {
                    val res = h["result"] as? JsonObject ?: continue
                    val id = (res["id"] as? JsonPrimitive)?.longOrNull ?: continue
                    // An ALBUM named "<song> (Romanized)" passes every test
                    // below and its id is a different id space, so following
                    // it fetches whatever song holds that number.
                    if (seen.add(id) && isSong(res)) hits.add(res)
                }
            }
        }
        if (hits.any { isRomanization(it) }) break
    }
    return hits.sortedBy { if (isRomanization(it)) 0 else 1 }
}

/** The romanised lines for a song, and the page they came from. */
fun findRomanization(token: String, title: String, artist: String,
                     http: Http): Pair<List<String>, JsonObject>? {
    val hits = romanSearch(token, title, artist, http)

    // A page that calls itself a romanisation, where it is also for the right
    // artist. It used to be taken on the first half alone.
    for (hit in hits) {
        if (!isRomanization(hit) || !byUs(hit, artist)) continue
        val id = (hit["id"] as? JsonPrimitive)?.longOrNull ?: continue
        val lines = cleanLines(lyricsFor(id, http))
        if (lines.size >= 4) return lines to hit
    }
    // Otherwise find the SONG and ask it what it has been translated into.
    for (hit in hits) {
        if (isRomanization(hit) || !isOurSong(hit, title, artist)) continue
        val id = (hit["id"] as? JsonPrimitive)?.longOrNull ?: continue
        val tr = linkedRomanization(token, id, http) ?: continue
        val trId = (tr["id"] as? JsonPrimitive)?.longOrNull ?: continue
        val lines = cleanLines(lyricsFor(trId, http))
        if (lines.size >= 4) return lines to tr
    }
    return null
}
