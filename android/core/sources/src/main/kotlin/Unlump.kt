package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload

/**
 * One timing covering several words, shared out among them.
 *
 * Ported from `unlump` and `_unlump` in `aligner/lyric_sources.py`. `relay`
 * does this to what it lays down, but a document has words in it the relay
 * never touched: the base's own syllables where the donor had nothing to say
 * about that line, its backing vocals, and every line of a document that won
 * outright and was never blended at all. The donors carry them -- "or ​am",
 * "I ​am ​a", two words joined with a zero-width space and given one timing
 * between them -- and they read exactly like the ones the relay used to make.
 */

private val LUMP_PARTS = Regex("[^\\s​]+[\\s​]*")

/** A number, or null where the field is absent or not one. */
internal fun JsonObject.numOrNull(key: String): Double? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

/** This object with [edits] applied; a null value removes the field. */
internal fun JsonObject.edit(vararg edits: Pair<String, JsonElement?>): JsonObject {
    val made = LinkedHashMap<String, JsonElement>(this)
    for ((k, v) in edits) if (v == null) made.remove(k) else made[k] = v
    return JsonObject(made)
}

/**
 * [syls] with no syllable holding two words.
 *
 * The share is by character count, which is the same guess `cut` makes and
 * wrong in the same small way. It cannot move a word's onset earlier than the
 * donor put the group, and it cannot push one past the group's end, so the
 * error it can introduce is bounded by the length of the lump.
 */
internal fun unlumpSyls(syls: List<JsonObject>): List<JsonObject> {
    val out = mutableListOf<JsonObject>()
    for (y in syls) {
        val text = y.textOf("Text")
        var parts = LUMP_PARTS.findAll(text).map { it.value }.toList()
        val s = y.numOrNull("StartTime")
        val e = y.numOrNull("EndTime")
        if (parts.size < 2 || s == null || e == null) { out.add(y); continue }
        // Punctuation that words alone is not a word -- it belongs to the one
        // in front of it, the way the donor wrote it.
        val joined = mutableListOf<String>()
        for (piece in parts) {
            if (joined.isNotEmpty() && piece.none { it.isLetterOrDigit() })
                joined[joined.size - 1] = joined.last() + piece
            else joined.add(piece)
        }
        parts = joined
        if (parts.size < 2) { out.add(y); continue }
        val span = maxOf(0.0, e - s)
        val total = parts.sumOf { it.trim().length }.takeIf { it > 0 } ?: 1
        var at: Double = s
        for ((k, piece) in parts.withIndex()) {
            val body = piece.trimEnd()
            val last = k == parts.size - 1
            val end = if (last) e else at + span * body.length / total
            out.add(y.edit(
                "Text" to JsonPrimitive(if (last) body else piece),
                "StartTime" to JsonPrimitive(at),
                "EndTime" to JsonPrimitive(maxOf(end, at)),
                "IsPartOfWord" to JsonPrimitive(
                    if (last) y.flagOf("IsPartOfWord") else piece == body),
                "Guess" to (if (k > 0) JsonPrimitive(true) else y["Guess"]),
            ))
            at = end
        }
    }
    return out
}

/** Every group in [doc], with no syllable holding two words. */
fun unlump(doc: JsonObject?): JsonObject? {
    val body = payload(doc)
    val its = items(body)
    if (its.isEmpty()) return doc
    var touched = false
    val out = mutableListOf<JsonObject>()
    for (it in its) {
        var got = it
        val lead = it["Lead"] as? JsonObject
        val leadSyls = (lead?.get("Syllables") as? JsonArray)?.mapNotNull { s -> s as? JsonObject }
        if (lead != null && !leadSyls.isNullOrEmpty()) {
            val fresh = unlumpSyls(leadSyls)
            if (fresh.size != leadSyls.size) {
                touched = true
                got = got.edit("Lead" to lead.edit(
                    "Syllables" to JsonArray(fresh)))
            }
        }
        val bg = got["Background"] as? JsonArray
        if (bg != null && bg.isNotEmpty()) {
            val rows = mutableListOf<JsonElement>()
            for (g in bg) {
                var one = g
                val obj = g as? JsonObject
                val gs = (obj?.get("Syllables") as? JsonArray)
                    ?.mapNotNull { s -> s as? JsonObject }
                if (obj != null && !gs.isNullOrEmpty()) {
                    val fresh = unlumpSyls(gs)
                    if (fresh.size != gs.size) {
                        touched = true
                        one = obj.edit("Syllables" to JsonArray(fresh))
                    }
                }
                rows.add(one)
            }
            got = got.edit("Background" to JsonArray(rows))
        }
        out.add(got)
    }
    if (!touched) return doc
    // The rebuilt document is always Content-keyed: a body with syllables in
    // it is not the Static shape, whichever key it arrived under.
    return body.edit("Content" to null, "Lines" to null)
        .edit("Content" to JsonArray(out))
}
