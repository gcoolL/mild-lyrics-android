package lyrics.document

import kotlinx.serialization.json.*

/**
 * What a line says, and when it starts.
 *
 * Ported from `line_text`, `syllables_text` and `line_start` in
 * `aligner/spicy_lyrics.py`. They live here rather than beside the providers
 * because they are facts about a document, and everything downstream -- the
 * chain, the renderers, every export -- asks them of the same shape.
 */

/** A number, or null where the field is absent or not one. */
internal fun JsonObject.number(key: String): Double? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

/** This line's group list, however many ways the Background was written. */
fun groupsOf(bg: JsonElement?): List<JsonObject> = when (bg) {
    is JsonArray -> bg.filterIsInstance<JsonObject>()
    is JsonObject -> listOf(bg)
    else -> emptyList()
}

/**
 * The words a run of syllables spells.
 *
 * The space between two words is added HERE, from IsPartOfWord -- so a
 * syllable that also carries one of its own inside its text spells the line
 * with a double space in it. Plenty of documents do carry one, and every one
 * of those lines was drawn with a gap twice as wide as the rest. Only the
 * EDGES are trimmed; a syllable holding two words really does have a space in
 * the middle of it.
 */
fun syllablesText(syls: JsonElement?): String {
    val out = StringBuilder()
    val all = (syls as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    for ((i, s) in all.withIndex()) {
        val text = (s["Text"] as? JsonPrimitive)?.content ?: ""
        val nxt = (all.getOrNull(i + 1)?.get("Text") as? JsonPrimitive)?.content
        if ((s["IsPartOfWord"] as? JsonPrimitive)?.booleanOrNull == true && !opensApart(text, nxt)) out.append(text)
        else out.append(trim(text)).append(' ')
    }
    return out.toString().trim()
}

/**
 * The words a line spells, from its own Text or from its syllables.
 *
 * A line that carries its own Text is written as it stands, minus anything
 * invisible: line-timed sources hand back whole lines, and NetEase's are full
 * of zero-width spaces where a word ends -- which is a boundary the line
 * already spells with a real space, so it says nothing here and only rides
 * along into whatever this line is written into.
 */
fun lineText(item: JsonObject, background: Boolean = false): String {
    val own = item["Text"] as? JsonPrimitive
    // A Text that is present but empty is still a Text: the line says nothing,
    // and reading its syllables instead would put words back on a line the
    // document deliberately left blank.
    var text = if (own != null && own.isString) unzwsp(own.content, true).trim()
               else syllablesText((item["Lead"] as? JsonObject)?.get("Syllables"))
    if (background) {
        val parts = mutableListOf<String>()
        for (b in groupsOf(item["Background"])) {
            val bt = b["Text"] as? JsonPrimitive
            val t = if (bt != null && bt.isString) unzwsp(bt.content, true).trim()
                    else syllablesText(b["Syllables"])
            if (t.isNotEmpty()) parts.add(t)
        }
        if (parts.isNotEmpty())
            text = (text + " " + parts.joinToString(" ") { "($it)" }).trim()
    }
    return text
}

/** Start time in seconds, or null for an unsynced line. */
fun lineStart(item: JsonObject): Double? =
    item.number("StartTime") ?: (item["Lead"] as? JsonObject)?.number("StartTime")

/** End time in seconds, the group's if the line itself carries none. */
fun lineEnd(item: JsonObject?): Double? {
    if (item == null) return null
    return item.number("EndTime") ?: (item["Lead"] as? JsonObject)?.number("EndTime")
}
