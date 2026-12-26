package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.parseLrc
import lyrics.document.parseTtml
import java.net.URLEncoder

/**
 * Unison -- the Better Lyrics community's own database.
 *
 * Ported from `from_unison` in `aligner/lyric_sources.py`. The only source in
 * this chain whose documents were typed in by the people reading them. There
 * is no catalogue behind it and nothing is scraped: a song is there because
 * somebody sat down and timed it, which is exactly why it is worth asking.
 *
 * The same thing makes it the one source that can be somebody's first attempt,
 * so a hit found by searching has to clear a duration check and carry its own
 * votes. A direct hit is trusted as it stands -- the server already matched it
 * -- but its duration is still checked, because the query is name-shaped and
 * names repeat.
 */

const val UNISON_BASE = "https://unison.betterlyrics.org"

/** Unison's site, where its people and songs have pages -- the desktop's `UNISON_SITE`. */
const val UNISON_SITE = "https://unison.betterlyrics.org"

private const val WS = " \\t\\n\\u000b\\u000c\\r\\u00a0\\u2000-\\u200a\\u3000"

private val FEAT_BRACKET = Regex(
    "[$WS]*[(\\[](?:with|feat|ft|featuring|from)\\b[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
private val SOURCE_TAIL = Regex(
    "[$WS]*[-–—][$WS]*(?:from\\b.*|single|ep|bonus track\\b.*)$",
    RegexOption.IGNORE_CASE)
private val LRC_HEAD = Regex("^[$WS]*\\[\\d+:\\d\\d")

/** Whose work a listener will and will not take. See [PeopleRoster]. */
interface Roster {
    fun blocks(who: String): Boolean = false
    fun likes(who: String): Boolean = false
    /** Whether a whole document is refused, by who it credits. */
    fun refuses(body: JsonObject?): Boolean = false
    /** Whether a whole document is preferred on a tie, by who it credits. */
    fun prefers(body: JsonObject?): Boolean = false
    /** The lists as a cache key; empty for nobody. */
    fun key(): String = ""
}

/** Everyone is welcome; nobody is preferred. */
object OpenRoster : Roster

private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

private fun Http.json(url: String): JsonObject? {
    val blob = get(url, "application/json") ?: return null
    return runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }
        .getOrNull()
}


/**
 * The song's name with the packaging off, for a search box.
 *
 * Returns the title unchanged where there is nothing to take off -- the caller
 * uses that to know there is no second question worth asking.
 */
internal fun plainTitle(title: String): String {
    val was = title.trim()
    val got = SOURCE_TAIL.replace(FEAT_BRACKET.replace(was, ""), "")
        .trim(' ', '-', '–', '—')
    // Taking the packaging off must not take a version marker with it, or the
    // search asks about a different recording than the one wanted.
    if ((cutWords(was) - cutWords(got)).isNotEmpty()) return was
    return got.ifEmpty { was }
}

/**
 * A provider's lyric text in whichever of the three shapes it came in.
 *
 * Unison stores TTML, LRC and plain text side by side and says which in a
 * field; the field is believed, but the text is checked anyway, because a
 * document filed under the wrong one is a rendering of nothing.
 */
internal fun written(text: String?, kind: String = ""): JsonObject? {
    val body = (text ?: "").trim()
    if (body.isEmpty()) return null
    val k = kind.lowercase()
    if (k == "ttml" || body.startsWith("<")) return parseTtml(body)
    if (k == "lrc" || k == "elrc" || LRC_HEAD.containsMatchIn(body)) return parseLrc(body)
    return parseLrc("", body)
}

/** Who submitted a record, as the roster asks about them. */
private fun submitter(rec: JsonObject): String {
    val who = rec["submitter"]
    return when (who) {
        is JsonObject -> who.textOf("displayName").ifEmpty { who.textOf("name") }.trim()
        is JsonPrimitive -> who.content.trim()
        else -> ""
    }
}

/**
 * One Unison record as a document, with the person who timed it on it.
 *
 * Unison names its submitter in the record and nowhere in the TTML, so a
 * document that went through the parser alone arrived anonymous -- and on this
 * source, of all of them, that is the credit that matters.
 */
internal fun unisonDoc(rec: JsonObject): JsonObject? {
    val doc = written(rec.textOf("lyrics"), rec.textOf("format")) ?: return null
    val out = doc.toMutableMap()
    // The desktop's `_people_of`: the submitter's name, their page, their
    // picture, and the song's own page for Unison's credit line to point at.
    val name = submitter(rec)
    if (name.isNotEmpty()) {
        out["_maker"] = JsonPrimitive(name)
        out["_maker_url"] = JsonPrimitive("$UNISON_SITE/u/${java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")}")
        (rec["submitter"] as? JsonObject)?.let { who ->
            who.textOf("keyId").trim().takeIf { it.isNotEmpty() }?.let { out["_maker_id"] = JsonPrimitive("unison:$it") }
            who.textOf("avatarUrl").trim().takeIf { it.isNotEmpty() }?.let { out["_maker_avatar"] = JsonPrimitive(it) }
        }
    }
    rec.textOf("videoId").trim().takeIf { it.isNotEmpty() }?.let {
        out["_unison_song"] = JsonPrimitive("$UNISON_SITE/song/${java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")}")
    }
    return JsonObject(out)
}

fun fromUnison(meta: Track, http: Http, rule: Roster = OpenRoster): JsonObject? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return null
    val want = meta.length

    // The direct door first: the server has already matched it.
    val got = http.json("$UNISON_BASE/lyrics?${qs("song" to title, "artist" to artist)}")
    val direct = when (val data = got?.get("data")) {
        is JsonArray -> data.filterIsInstance<JsonObject>().firstOrNull()
        is JsonObject -> data
        else -> null
    }
    if (direct != null && direct.textOf("lyrics").isNotEmpty() &&
        near(direct.numOf("duration"), want) &&
        !rule.blocks(submitter(direct)) &&
        sameArtist(direct.textOf("artist"), artist).second
    ) {
        unisonDoc(direct)?.let { return it }
    }
    if (artist.isEmpty()) return null

    // Then the search, asked once plainly and once with the packaging off.
    val rows = mutableListOf<JsonObject>()
    val asked = mutableSetOf<String>()
    for (ask in listOf(title, plainTitle(title))) {
        if (!asked.add(ask)) continue
        val found = http.json("$UNISON_BASE/lyrics/search?q=${esc("$ask $artist")}")
            ?.get("data") as? JsonArray ?: continue
        rows += found.filterIsInstance<JsonObject>()
    }

    val confidence = mapOf("high" to 2.0, "medium" to 1.0, "low" to 0.0)
    var bestScore: List<Double>? = null
    var bestId = ""
    val done = mutableSetOf<String>()

    for (row in rows) {
        val id = row.textOf("id")
        if (id.isEmpty() || !done.add(id)) continue
        val (lead, anyOf) = sameArtist(row.textOf("artist"), artist)
        if (!(sameSong(row.textOf("song"), title) && near(row.numOf("duration"), want) && anyOf)) continue
        val who = submitter(row)
        if (rule.blocks(who)) continue

        val said = row.numOf("duration")
        val (extra, missing) = guestHalves(row.textOf("song"), row.textOf("artist"), title, artist)
        val score = listOf(
            if (rule.likes(who)) 1.0 else 0.0,
            if (lead) 1.0 else 0.0,
            if (extra) 0.0 else 1.0,
            if (said != 0.0 && want != 0.0) 1.0 else 0.0,
            if (said != 0.0 && want != 0.0) -Math.abs(said - want) else 0.0,
            if (missing) 0.0 else 1.0,
            confidence[row.textOf("confidence").lowercase()] ?: 0.0,
            row.numOf("matchScore"),
            row.numOf("voteCount"),
        )
        if (bestScore == null || bigger(score, bestScore!!)) {
            bestScore = score
            bestId = id
        }
    }
    if (bestScore == null) return null

    val one = http.json("$UNISON_BASE/lyrics/${esc(bestId)}")?.get("data") as? JsonObject
        ?: return null
    return unisonDoc(one)
}

/** Tuple comparison, field by field, as Python does it. */
private fun bigger(a: List<Double>, b: List<Double>): Boolean {
    for (i in a.indices) {
        val c = a[i].compareTo(b[i])
        if (c != 0) return c > 0
    }
    return false
}
