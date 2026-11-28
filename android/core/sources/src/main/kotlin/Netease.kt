package lyrics.sources

import kotlinx.serialization.json.*
import java.net.URLEncoder

/**
 * NetEase Cloud Music.
 *
 * Ported from `_netease` in `aligner/lyric_sources.py`. Worth a slot of its
 * own: it is the only source here that ships a human-written romanisation on
 * the same timestamps as the lyrics.
 *
 * Word-level timing is not a property of the song here but of the particular
 * release, so the search's own favourite is not necessarily the copy worth
 * having: take the first candidate stamped word-level, and settle for the
 * best-ranked line-level copy only once the alternates are exhausted.
 */

const val NE_BASE = "https://music.163.com"

private val NE_HEAD = mapOf("User-Agent" to "Mozilla/5.0", "Referer" to NE_BASE)
private const val NE_TRIES = 3
private const val NE_SPREAD = 20.0

private const val WS = " \\t\\n\\u000b\\u000c\\r\\u00a0\\u2000-\\u200a\\u3000"

private val LRC_TAG = Regex("\\[(\\d+):(\\d+(?:[.:]\\d+)?)]")
private val YRC_LINE = Regex("^\\[(\\d+),(\\d+)]")
private val YRC_TOK = Regex("\\((\\d+),(\\d+),\\d+\\)([^(]*)")

/** How evenly spread syllables have to be before they are not real timings. */
private const val FAKE_EVEN = 0.006
private const val FAKE_SHOW = 1.2

private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

private fun Http.ne(url: String): JsonObject? {
    val blob = get(url, "*/*", NE_HEAD) ?: return null
    return runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }
        .getOrNull()
}


/**
 * Whether two names are written in the same kind of script.
 *
 * Two spellings of one artist in one alphabet can be compared, and a
 * disagreement between them means something. "YOASOBI" against a catalogue's
 * katakana is not a disagreement -- it is the same name written the only way
 * that catalogue writes names.
 */
internal fun comparable(a: String, b: String): Boolean {
    fun kinds(text: String): Set<String> {
        val out = mutableSetOf<String>()
        for (ch in text) {
            when {
                ch in '぀'..'ヿ' || ch in '一'..'鿿' -> out.add("cjk")
                ch in '가'..'힯' -> out.add("hangul")
                ch.isLetter() && ch.code < 128 -> out.add("latin")
            }
        }
        return out
    }
    val here = kinds(a)
    val there = kinds(b)
    return here.isNotEmpty() && there.isNotEmpty() && (here intersect there).isNotEmpty()
}

/** A score, compared field by field as Python compares its tuples. */
private class Score(val parts: List<Double>) : Comparable<Score> {
    override fun compareTo(other: Score): Int {
        for (i in parts.indices) {
            val c = parts[i].compareTo(other.parts[i])
            if (c != 0) return c
        }
        return 0
    }
    /** The first five, which is what decides whether two hits truly tie. */
    fun tie() = parts.take(5)
}

/**
 * Plausible NetEase song ids for this track, best first.
 *
 * Search never fails -- it returns a nearest match for anything, including
 * tracks it plainly does not have -- so a hit is only believed when the
 * duration lines up, or failing that when the title matches outright.
 *
 * A list rather than a single winner because NetEase routinely carries the same
 * recording several times over, and only some of those releases are stamped
 * word-level.
 */
internal fun neRank(meta: Track, http: Http): List<Pair<String, List<Double>>> {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return emptyList()

    val q = esc("$title $artist".trim())
    val d = http.ne("$NE_BASE/api/search/get?s=$q&type=1&limit=8")
    val songs = ((d?.get("result") as? JsonObject)?.get("songs") as? JsonArray)
        ?.filterIsInstance<JsonObject>() ?: return emptyList()

    val want = meta.length
    val key = norm(title)
    val akey = norm(artist)
    val scored = mutableListOf<Pair<Score, String>>()

    for (s in songs) {
        val id = (s["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() } ?: continue
        val dur = s.numOf("duration") / 1000.0
        val name = s.textOf("name")
        if (!sameCut(name, title)) continue

        val theirs = norm(name)
        val same = key.isNotEmpty() && (theirs == key ||
            (key.length >= 4 && key in theirs) || (theirs.length >= 4 && theirs in key))
        val isNear = want > 0 && dur > 0 && Math.abs(dur - want) <= 5.0
        val far = want > 0 && dur > 0 && Math.abs(dur - want) > NE_SPREAD

        val mine = ((s["artists"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList())
            .map { norm(it.textOf("name")) }.toSet()
        val byline = akey.isNotEmpty() && mine.any { a ->
            a.isNotEmpty() && (a == akey || (akey.length >= 3 && akey in a) ||
                (a.length >= 3 && a in akey))
        }
        if ((if (same) 1 else 0) + (if (isNear) 1 else 0) + (if (byline) 1 else 0) < 2) continue

        val mismatch = akey.isNotEmpty() && mine.isNotEmpty() && !byline &&
            mine.any { comparable(akey, it) }
        val (extra, missing) = guestHalves(name, ((s["artists"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList())
            .joinToString("/") { it.textOf("name") }, title, artist)

        scored.add(Score(listOf(
            if (far) 0.0 else 1.0,
            if (mismatch) 0.0 else 1.0,
            if (extra) 0.0 else 1.0,
            if (same) 1.0 else 0.0,
            if (byline) 1.0 else 0.0,
            if (isNear) 1.0 else 0.0,
            if (want != 0.0) -Math.abs(dur - want) else 0.0,
            if (missing) 0.0 else 1.0,
        )) to id)
    }
    scored.sortWith(compareByDescending { it.first })
    return scored.map { it.second to it.first.tie() }
}

/** NetEase word-level lyrics into timed items. */
internal fun neYrc(text: String): List<JsonObject> {
    val items = mutableListOf<JsonObject>()
    for (raw in text.lines()) {
        val m = YRC_LINE.find(raw) ?: continue
        val toks = YRC_TOK.findAll(raw.substring(m.range.last + 1)).toList()
        if (toks.isEmpty()) continue
        val body = toks.joinToString("") { it.groupValues[3] }.trim()
        if (body.isEmpty() || neCredit(body)) continue

        val syls = mutableListOf<Syl>()
        for (t in toks) {
            val word = t.groupValues[3]
            val got = word.trimEnd()
            if (got.isEmpty()) {
                if (syls.isNotEmpty()) syls[syls.size - 1] = syls.last().copy(part = false)
                continue
            }
            val s = t.groupValues[1].toDouble() / 1000.0
            val dur = t.groupValues[2].toDouble() / 1000.0
            syls.add(Syl(got, s, s + dur, word == got))
        }
        if (syls.isEmpty()) continue

        var (lead, bg) = splitBacking(syls)
        if (lead.isEmpty()) { lead = syls; bg = emptyList() }
        val leadList = lead.toMutableList()
        leadList[leadList.size - 1] = leadList.last().copy(part = false)

        val start = m.groupValues[1].toDouble() / 1000.0
        val dur = m.groupValues[2].toDouble() / 1000.0
        val end = maxOf(start + dur, leadList.last().end,
            bg.maxOfOrNull { it["EndTime"]!!.jsonPrimitive.double } ?: Double.NEGATIVE_INFINITY)

        items.add(buildJsonObject {
            put("Text", sylText(leadList))
            put("StartTime", start)
            put("EndTime", end)
            put("Lead", buildJsonObject {
                put("StartTime", start); put("EndTime", start + dur)
                put("Syllables", JsonArray(leadList.map { it.toJson() }))
            })
            if (bg.isNotEmpty()) put("Background", JsonArray(bg))
        })
    }
    return items
}

private fun sylText(syls: List<Syl>): String {
    val out = StringBuilder()
    for (s in syls) if (s.part) out.append(s.text) else out.append(s.text.trim()).append(' ')
    return out.toString().trim()
}

internal fun neLrcRows(text: String): List<Pair<Double, String>> {
    val rows = mutableListOf<Pair<Double, String>>()
    for (raw in text.lines()) {
        val stamps = LRC_TAG.findAll(raw).toList()
        if (stamps.isEmpty()) continue
        val body = raw.substring(stamps.last().range.last + 1).trim()
        if (body.isEmpty() || neCredit(body)) continue
        for (m in stamps) {
            val mins = m.groupValues[1].toDouble()
            val secs = m.groupValues[2].replace(":", ".").toDoubleOrNull() ?: continue
            rows.add((mins * 60 + secs) to body)
        }
    }
    return rows.sortedBy { it.first }
}

/** Whether these syllables are a line's span divided by its word count. */
private fun faked(syls: List<JsonObject>): Boolean {
    val spans = mutableListOf<Double>()
    for (y in syls) {
        val a = (y["StartTime"] as? JsonPrimitive)?.doubleOrNull ?: return false
        val b = (y["EndTime"] as? JsonPrimitive)?.doubleOrNull ?: return false
        spans.add(b - a)
    }
    return spans.size >= 2 && (spans.max() - spans.min()) < FAKE_EVEN && spans.min() > FAKE_SHOW
}

/**
 * Divided lines put back to line level, so they light as one.
 *
 * Left alone where the line carries a backing vocal: the lead's text is only
 * recoverable from its syllables, and an untimed lead with a timed background
 * is a shape nothing downstream expects.
 */
private fun unfake(items: List<JsonObject>): List<JsonObject> = items.map { it ->
    val lead = it["Lead"] as? JsonObject
    val syls = (lead?.get("Syllables") as? JsonArray)?.filterIsInstance<JsonObject>()
    if (lead != null && it["Background"] == null && syls != null && faked(syls)) {
        JsonObject(it.filterKeys { k -> k != "Lead" })
    } else it
}

/** One NetEase lyric payload into a document, or null if it is empty. */
internal fun neDoc(d: JsonObject, title: String = "", artist: String = ""): JsonObject? {
    fun lyric(k: String) = ((d[k] as? JsonObject)?.get("lyric") as? JsonPrimitive)?.content ?: ""

    var items = neYrc(lyric("yrc")).toMutableList()
    if (items.isEmpty()) {
        val rows = neLrcRows(lyric("lrc"))
        for ((i, row) in rows.withIndex()) {
            val next = rows.getOrNull(i + 1)?.first
            val end = if (next != null) minOf(next, row.first + 10.0) else row.first + 6.0
            items.add(buildJsonObject {
                put("Text", row.second); put("StartTime", row.first); put("EndTime", end)
            })
        }
    }
    items = furniture(items, title, artist).toMutableList()
    if (items.isEmpty() || instrumental(items)) return null

    @Suppress("UNCHECKED_CAST")
    val settled = unfake(lyrics.document.destampJson(items))

    val roma = neLrcRows(lyric("romalrc"))
    val withRoma = if (roma.isEmpty()) settled else settled.map { it ->
        val s = (it["StartTime"] as? JsonPrimitive)?.doubleOrNull
            ?: return@map it
        val near = roma.minByOrNull { Math.abs(it.first - s) }!!
        if (Math.abs(near.first - s) <= 0.35)
            JsonObject(it + ("TransliteratedText" to JsonPrimitive(near.second)))
        else it
    }

    val typed = when {
        withRoma.any { it.containsKey("Lead") } -> "Syllable"
        withRoma.any { it.containsKey("StartTime") } -> "Line"
        else -> "Static"
    }
    val writers = neWriters(lyric("lrc"))
    return buildJsonObject {
        put("Type", typed)
        put(if (typed == "Static") "Lines" else "Content", JsonArray(withRoma))
        put("HasTransliterations", false)
        if (writers.isNotEmpty()) put("SongWriters", JsonArray(writers.map { JsonPrimitive(it) }))
    }
}

private val WROTE_APART = Regex("[$WS]*[/、,，&][$WS]*")

/** Songwriters out of the credit lines the parse above drops. */
internal fun neWriters(lrc: String): List<String> {
    val out = mutableListOf<String>()
    val seen = mutableSetOf<String>()
    for (raw in lrc.lines()) {
        val stamps = LRC_TAG.findAll(raw).toList()
        val body = if (stamps.isEmpty()) raw.trim()
                   else raw.substring(stamps.last().range.last + 1).trim()
        val m = neWrote(body) ?: continue
        for (name in WROTE_APART.split(m)) {
            val n = name.trim()
            if (n.isNotEmpty() && n.lowercase() !in seen) { seen.add(n.lowercase()); out.add(n) }
        }
    }
    return out
}

internal fun neRomanised(doc: JsonObject): Boolean {
    val items = (if (doc.textOf("Type") == "Static") doc["Lines"] else doc["Content"]) as? JsonArray
    return items?.filterIsInstance<JsonObject>()?.any { it.containsKey("TransliteratedText") } == true
}

fun fromNetease(meta: Track, http: Http): JsonObject? {
    val ranked = neRank(meta, http).take(NE_TRIES)
    if (ranked.isEmpty()) return null
    val top = ranked[0].second

    var fallback: JsonObject? = null
    for ((sid, score) in ranked) {
        if (score != top) continue
        val d = http.ne("$NE_BASE/api/song/lyric?id=$sid&lv=1&kv=1&tv=1&yv=1&rv=1") ?: continue
        val doc = neDoc(d, meta.title.trim(), meta.artist.trim()) ?: continue
        if (doc.textOf("Type") == "Syllable") return doc
        if (fallback == null || (neRomanised(doc) && !neRomanised(fallback!!))) fallback = doc
    }
    return fallback
}
