package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.syllablesText

/**
 * Word-stamped lines, as KRC (Kugou), YRC (NetEase), QRC (QQ) and LYS files
 * write them: the desktop's `_stamped_rows` and `_stamped_items`, one reader
 * for the sources and for files opened from the phone ([Formats]).
 */

/** How a format stamps a word: before it or after it, from the song or from the line. */
internal class Stamp(val stamp: Regex, val before: Boolean = false, val relative: Boolean = false, val unescape: Boolean = false)

internal val YRC = Stamp(Regex("\\((\\d+),(\\d+),\\d+\\)"))                                    // (start,length,0)word
internal val KRC = Stamp(Regex("<(\\d+),(\\d+),\\d+>"), relative = true, unescape = true)      // <offset,length,0>word
internal val QRC = Stamp(Regex("\\((\\d+),(\\d+)\\)"), before = true)                          // word(start,length)

private val STAMPED = Regex("^\\[(\\d+),(\\d+)]")

/** One line: where it starts and ends, and its (word, start, end)s, in seconds from the song. */
internal class StampedRow(val start: Double, val end: Double, val words: List<Triple<String, Double, Double>>)

/**
 * (word, stamp) for a line's stamps, each word after its stamp or [before] it.
 * Read between the stamps rather than matched as tokens, so a word may hold a
 * bracket -- KiiiKiii's "Phone (" did.
 */
internal fun wordsBetween(raw: String, start: Int, stamp: Regex, before: Boolean): List<Pair<String, MatchResult>> {
    val all = stamp.findAll(raw, start).toList()
    return all.mapIndexed { k, m ->
        if (before) raw.substring(if (k > 0) all[k - 1].range.last + 1 else start, m.range.first) to m
        else raw.substring(m.range.last + 1, if (k + 1 < all.size) all[k + 1].range.first else raw.length) to m
    }
}

internal fun stampedRows(text: String?, how: Stamp): List<StampedRow> = (text ?: "").lines().mapNotNull { line ->
    val raw = line.trimStart('\ufeff')
    val m = STAMPED.find(raw) ?: return@mapNotNull null
    val at = m.groupValues[1].toDouble() / 1000.0
    val base = if (how.relative) at else 0.0
    val words = wordsBetween(raw, m.range.last + 1, how.stamp, how.before).map { (word, s) ->
        val from = base + s.groupValues[1].toDouble() / 1000.0
        Triple(if (how.unescape) plainHtml(word) else word, from, from + s.groupValues[2].toDouble() / 1000.0)
    }
    if (words.isEmpty()) null else StampedRow(at, at + m.groupValues[2].toDouble() / 1000.0, words)
}

/** Timed items from [rows], and whoever the credit lines named; [credit] says a line is one. */
internal fun stampedItems(rows: List<StampedRow>, credit: (String) -> Boolean): Pair<List<JsonObject>, List<String>> {
    val items = mutableListOf<JsonObject>()
    val wrote = mutableListOf<String>()
    for (r in rows) {
        val body = r.words.joinToString("") { it.first }.trim()
        if (body.isEmpty() || credit(body)) {
            neWrote(body)?.let { said ->
                for (name in creditNames(said)) name.trim().let { if (it.isNotEmpty() && it !in wrote) wrote.add(it) }
            }
            continue
        }
        stampedItem(r.start, r.end, r.words)?.let { items.add(it) }
    }
    return items to wrote
}

/**
 * One timed line from its (word, start, end)s, a trailing space ending a word:
 * bracketed backing vocals split off, null where no word is left.
 */
internal fun stampedItem(start: Double, end: Double, words: List<Triple<String, Double, Double>>): JsonObject? {
    val syls = mutableListOf<Syl>()
    for ((word, s, e) in words) {
        val got = word.trimEnd()
        if (got.isEmpty()) {
            if (syls.isNotEmpty()) syls[syls.size - 1] = syls.last().copy(part = false)
            continue
        }
        syls.add(Syl(got, s, e, word == got))
    }
    if (syls.isEmpty()) return null
    var (lead, bg) = splitBacking(syls)
    if (lead.isEmpty()) { lead = syls; bg = emptyList() }
    val run = lead.toMutableList().also { it[it.size - 1] = it.last().copy(part = false) }
    val last = maxOf(end, run.last().end, bg.maxOfOrNull { it["EndTime"]!!.jsonPrimitive.double } ?: Double.NEGATIVE_INFINITY)
    val said = JsonArray(run.map { it.toJson() })
    return buildJsonObject {
        put("Text", syllablesText(said))
        put("StartTime", start)
        put("EndTime", last)
        put("Lead", buildJsonObject { put("StartTime", start); put("EndTime", end); put("Syllables", said) })
        if (bg.isNotEmpty()) put("Background", JsonArray(bg))
    }
}
