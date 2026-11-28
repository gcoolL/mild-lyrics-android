package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * What a document actually is, judged by its data rather than its Type field.
 *
 * Ported from `quality` in `aligner/lyric_sources.py`. A document can claim
 * "Syllable" and carry no timed syllables at all.
 *
 * MOST of the lines, though, not one of them: Apple ships line-synced TTML
 * carrying a single timed span -- the one line with a backing vocal, whose lead
 * has to be wrapped in a span so the x-bg can hang off it. Read as word timing
 * that is a 38-line document declaring itself word-synced on the strength of
 * line 36, leaving the other 37 to light in one lump.
 */

const val WORDED_SHARE = 0.5

val RANK = mapOf("none" to 0, "static" to 1, "line" to 2, "syllable" to 3)

fun quality(body: JsonObject?): String {
    val doc = payload(body)
    val rows = items(doc)
    if (rows.isEmpty()) return "none"
    val worded = rows.count { item ->
        val syls = (item["Lead"] as? JsonObject)?.get("Syllables") as? JsonArray
        syls?.filterIsInstance<JsonObject>()
            ?.any { (it["StartTime"] as? JsonPrimitive)?.doubleOrNull != null } == true
    }
    if (worded >= WORDED_SHARE * rows.size) return "syllable"
    if (rows.any { lineStart(it) != null }) return "line"
    return if (rows.any { lineText(it).isNotBlank() }) "static" else "none"
}

fun rankOf(doc: JsonObject?): Int = if (doc == null) 0 else RANK[quality(doc)] ?: 0

/**
 * A word-timed document dropped back to its line stamps.
 *
 * Not a loss of information so much as a refusal to claim some: a source that
 * times words by dividing a line across its syllables produces a document
 * shaped exactly like a real word sync, and the view has no way to tell them
 * apart -- it just highlights the wrong syllable very confidently.
 */
fun deword(doc: JsonObject): JsonObject {
    val key = if (doc.textOf("Type") == "Static") "Lines" else "Content"
    val rows = (doc[key] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
    val out = mutableListOf<JsonObject>()
    for (it in rows) {
        val lead = it["Lead"] as? JsonObject
        val fresh = it.filterKeys { k -> k != "Lead" }.toMutableMap()
        for (a in listOf("StartTime", "EndTime")) {
            if ((fresh[a] as? JsonPrimitive)?.doubleOrNull == null) {
                (lead?.get(a) as? JsonPrimitive)?.doubleOrNull?.let { v -> fresh[a] = JsonPrimitive(v) }
            }
        }
        val flat = mutableListOf<JsonObject>()
        for (g in (fresh["Background"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()) {
            val text = (g["Text"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                ?: sylRun(g["Syllables"] as? JsonArray)
            val kept = g.filterKeys { k -> k != "Syllables" }.toMutableMap()
            if (text.isNotBlank()) {
                kept["Text"] = JsonPrimitive(text)
                flat.add(JsonObject(kept))
            }
        }
        if (flat.isNotEmpty()) fresh["Background"] = JsonArray(flat) else fresh.remove("Background")
        out.add(JsonObject(fresh))
    }
    val typed = if (out.any { it.containsKey("StartTime") }) "Line" else "Static"
    val head = doc.filterKeys { it !in setOf("Type", "Content", "Lines") }.toMutableMap()
    head["Type"] = JsonPrimitive(typed)
    head[if (typed == "Static") "Lines" else "Content"] = JsonArray(out)
    return JsonObject(head)
}

private fun sylRun(syls: JsonArray?): String {
    val out = StringBuilder()
    for (s in syls?.filterIsInstance<JsonObject>() ?: emptyList()) {
        val t = (s["Text"] as? JsonPrimitive)?.content ?: ""
        if ((s["IsPartOfWord"] as? JsonPrimitive)?.booleanOrNull == true) out.append(t)
        else out.append(t.trim()).append(' ')
    }
    return out.toString().trim()
}

