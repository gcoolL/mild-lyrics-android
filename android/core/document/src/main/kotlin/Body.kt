package lyrics.document

import kotlinx.serialization.json.*

/**
 * The envelope the whole project passes around, and the typed model it holds.
 *
 * Ported from `editor/model.py`'s `from_body`, plus the two envelope helpers it
 * leans on -- `spicy_lyrics.payload` and `lyric_sources._items`.
 */

/** Unwrap the cache envelope to the lyrics document. */
fun payload(body: JsonObject?): JsonObject {
    val inner = body?.get("Content")
    return if (inner is JsonObject) inner else (body ?: JsonObject(emptyMap()))
}

/** A document's lines, whichever key this one filed them under. */
fun items(doc: JsonObject?): List<JsonObject> {
    for (k in listOf("Content", "Lines")) {
        val v = doc?.get(k)
        if (v is JsonArray && v.isNotEmpty()) return v.filterIsInstance<JsonObject>()
    }
    return emptyList()
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.text(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""

/** A number, or null where the field is absent, null, or not a number. */
private fun JsonObject.num(key: String): Double? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p is JsonNull || p.isString) return null
    return p.content.toDoubleOrNull()
}

private fun JsonObject.flag(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.let {
        it.booleanOrNull ?: (it.content.toDoubleOrNull()?.let { n -> n != 0.0 } ?: false)
    } ?: false

/**
 * One group -- a lead or a backing run -- as syllables.
 *
 * [leadAt] is when the lead starts, passed only for backing runs: a run that
 * begins more than [BG_LEAD] before its lead is a lead-in, and is drawn first.
 */
internal fun groupIn(g: JsonObject, leadAt: Double? = null): Group {
    val raw = g.arr("Syllables")?.filterIsInstance<JsonObject>() ?: emptyList()
    var syls = raw.mapIndexed { i, y ->
        val next = if (i + 1 < raw.size) raw[i + 1].text("Text") else ""
        // The flag alone is not enough: some sources carry the word break in
        // the text instead, and the text is about to be trimmed.
        val part = y.flag("IsPartOfWord") && !wordEnds(y.text("Text"), next)
        Syl(trim(y.text("Text")), y.num("StartTime"), y.num("EndTime"), part)
    }
    if (syls.isEmpty() && g.text("Text").trim().isNotEmpty()) {
        syls = wordsIn(cleanLine(g.text("Text"))).map { Syl(it) }
    }
    // Whatever the last syllable claims, nothing follows it to be glued to.
    if (syls.isNotEmpty()) {
        syls = syls.toMutableList().also { it[it.size - 1] = it.last().copy(part = false) }
    }

    val first = syls.firstOrNull { it.timed }?.start
    val leadIn = when {
        leadAt != null && first != null -> first < leadAt - BG_LEAD
        first == null -> g.flag("LeadIn")
        else -> false
    }
    return Group(syls, leadIn)
}

/** A Spicy Lyrics / parsed-TTML document as something editable. */
fun fromBody(body: JsonObject?): Doc {
    val doc = payload(body)
    val lines = mutableListOf<Line>()

    for (item in items(doc)) {
        val leadObj = item.obj("Lead")
        val lead = if (leadObj != null && (leadObj.arr("Syllables")?.isNotEmpty() == true))
            groupIn(leadObj)
        else
            Group(wordsIn(cleanLine(item.text("Text"))).map { Syl(it) })

        val leadAt = lead.span().first
        val bg = mutableListOf<Group>()
        val bgField = item["Background"]
        val runs = when (bgField) {
            is JsonArray -> bgField.filterIsInstance<JsonObject>()
            is JsonObject -> listOf(bgField)
            else -> emptyList()
        }
        for (g in runs) {
            if (g.arr("Syllables")?.isNotEmpty() == true || g.text("Text").isNotEmpty()) {
                bg.add(groupIn(g, leadAt))
            }
        }

        // The Lead's own stamps first, then the line's -- the line wins, which
        // is the order the Python loop reads them in.
        var start: Double? = null
        var end: Double? = null
        for (src in listOf(leadObj, item)) {
            if (src == null) continue
            src.num("StartTime")?.let { start = it }
            src.num("EndTime")?.let { end = it }
        }

        val line = Line(
            lead = lead,
            bg = bg,
            agent = if (item.flag("OppositeAligned")) "v2" else "v1",
            start = start,
            end = end,
        )
        if (line.lead.syls.isNotEmpty() || line.bg.isNotEmpty()) lines.add(line)
    }

    val want = listOf("SongWriters", "LanguageISO2", "Language", "id",
                      "SyncedBy", "source", "Title", "Artist", "Album")
    val meta = linkedMapOf<String, Any?>()
    for (k in want) {
        val v = doc[k]
        if (v != null && v !is JsonNull) meta[k] = v
    }
    val maker = doc["_maker"]
    if (maker != null && maker !is JsonNull && meta["SyncedBy"] == null) {
        meta["SyncedBy"] = maker
    }
    return Doc(lines, meta)
}
