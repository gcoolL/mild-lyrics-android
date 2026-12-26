package lyrics.document

import kotlinx.serialization.json.*

/**
 * LRC and eLRC into the same document shape as everything else.
 *
 * Ported from `parse_lrc` in `aligner/lyric_sources.py`. An LRC carries line
 * stamps and nothing finer, so what comes out is Line-timed -- or Static,
 * where the file turns out to be plain words with one stamp repeated.
 */

private val LRC_TAG = Regex("\\[(\\d+):(\\d+(?:[.:]\\d+)?)]")

/** Scripts written without spaces between words -- CJK, plus Hangul. */
private val SCRIPTED = Regex(
    "[぀-ヿ⺀-⿟㐀-䶿一-鿿" +
        "ᄀ-ᇿㄱ-ㆎ가-힣ힰ-ퟻ]")

/** How long a line stays up when nothing follows it to end it. */
private const val LAST_LINE = 6.0

/** The longest a line is held when the next one is a long way off. */
private const val HELD = 10.0

fun parseLrc(text: String?, plain: String = ""): JsonObject? {
    val rows = mutableListOf<Pair<Double, String>>()
    for (raw in (text ?: "").lines()) {
        val stamps = LRC_TAG.findAll(raw).toList()
        if (stamps.isEmpty()) continue
        val body = raw.substring(stamps.last().range.last + 1).trim()
        for (m in stamps) {
            val mins = m.groupValues[1].toDouble()
            // A stamp may use either separator before the hundredths.
            val secs = m.groupValues[2].replace(":", ".").toDoubleOrNull() ?: continue
            rows.add((mins * 60 + secs) to body)
        }
    }
    rows.sortBy { it.first }

    // One stamp repeated is not a timing: some providers hand plain lyrics
    // back in a timed shape with everything at 00:00.
    var plainText = plain
    var timed = rows
    if (rows.map { it.first }.toSet().size < 2) {
        if (plainText.isEmpty()) plainText = rows.joinToString("\n") { it.second }
        timed = mutableListOf()
    }

    if (timed.isNotEmpty()) {
        val items = mutableListOf<JsonObject>()
        for ((i, row) in timed.withIndex()) {
            val (t, body) = row
            if (body.isEmpty()) continue
            val next = (i + 1 until timed.size).firstOrNull { timed[it].first > t }?.let { timed[it].first }     // the same stamp: sung together
            val end = if (next != null) minOf(next, t + HELD) else t + LAST_LINE
            items.add(buildJsonObject {
                put("Text", body)
                put("StartTime", t)
                put("EndTime", end)
            })
        }
        if (items.isNotEmpty()) {
            return buildJsonObject {
                put("Type", "Line")
                put("Content", JsonArray(items))
                put("HasTransliterations",
                    items.any { SCRIPTED.containsMatchIn(it["Text"]!!.jsonPrimitive.content) })
            }
        }
    }

    val lines = plainText.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    return buildJsonObject {
        put("Type", "Static")
        put("Lines", JsonArray(lines.map { buildJsonObject { put("Text", it) } }))
        put("HasTransliterations", lines.any { SCRIPTED.containsMatchIn(it) })
    }
}
