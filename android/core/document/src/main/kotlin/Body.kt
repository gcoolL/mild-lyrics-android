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

/**
 * [body] with the sender's own document fields laid into its payload: what
 * Mild Connect sends beside the TTML (source, writers, maker, `_spicy`), which
 * TTML has no room for -- the desktop's `on_lyrics` does the same.
 */
fun withDocMeta(body: JsonObject, meta: JsonObject): JsonObject {
    if (meta.isEmpty()) return body
    val extra = meta.filterKeys { it != "Content" && it != "Lines" }
    val inner = body["Content"]
    return if (inner is JsonObject) JsonObject(body + ("Content" to JsonObject(inner + extra)))
           else JsonObject(body + extra)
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

/** Syllables without the pieces that are only a zero-width space: each ends the word before it and is none of its own. */
private fun withoutMarks(raw: List<JsonObject>): List<JsonObject> {
    val out = mutableListOf<JsonObject>()
    for (y in raw) {
        val text = y.text("Text")
        if (ZWSP in text && text.replace(ZWSP, "").isBlank()) {
            if (out.isNotEmpty()) out[out.size - 1] = JsonObject(out.last() + ("IsPartOfWord" to JsonPrimitive(false)))
        } else out.add(y)
    }
    return out
}

/** A voice without a reading that only repeats its syllables' own. Spaced or capitalised otherwise it is kept: that is Genius', or typed. */
private fun Group.once(): Group = if (roman.isNotEmpty() && roman == romanOfSyls()) copy(roman = "") else this

/**
 * One group -- a lead or a backing run -- as syllables.
 *
 * [leadAt] is when the lead starts, passed only for backing runs: a run that
 * begins more than [BG_LEAD] before its lead is a lead-in, and is drawn first.
 */
internal fun groupIn(g: JsonObject, leadAt: Double? = null): Group {
    val raw = withoutMarks(g.arr("Syllables")?.filterIsInstance<JsonObject>() ?: emptyList())
    var syls = raw.mapIndexed { i, y ->
        val next = if (i + 1 < raw.size) raw[i + 1].text("Text") else ""
        // The flag alone is not enough: some sources carry the word break in
        // the text instead, and the text is about to be trimmed.
        val part = y.flag("IsPartOfWord") && !wordEnds(y.text("Text"), next)
        Syl(trim(y.text("Text")), y.num("StartTime"), y.num("EndTime"), part, trim(y.text("TransliteratedText")))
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
    return Group(syls, leadIn, cleanLine(g.text("TransliteratedText")))
}

/** A Spicy Lyrics / parsed-TTML document as something editable. */
fun fromBody(body: JsonObject?): Doc {
    val doc = payload(body)
    val lines = mutableListOf<Line>()

    for (item in items(doc)) {
        val leadObj = item.obj("Lead")
        var lead = if (leadObj != null && (leadObj.arr("Syllables")?.isNotEmpty() == true))
            groupIn(leadObj)
        else
            Group(wordsIn(cleanLine(item.text("Text"))).map { Syl(it) })
        for (src in listOf(leadObj, item))
            if (lead.roman.isEmpty() && src != null) lead = lead.copy(roman = cleanLine(src.text("TransliteratedText")))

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
            lead = lead.once(),
            bg = bg.map { it.once() },
            agent = if (item.flag("OppositeAligned")) "v2" else "v1",
            start = start,
            end = end,
        )
        if (line.lead.syls.isNotEmpty() || line.bg.isNotEmpty()) lines.add(line)
    }

    // `_spicy`/`_spicy_at` ride along so a document edited or re-rendered still
    // says it is Spicy Lyrics' (never saved, never handed out as a file).
    val want = listOf("SongWriters", "LanguageISO2", "Language", "id",
                      "SyncedBy", "source", "Title", "Artist", "Album", "_spicy", "_spicy_at", "_lang_settled")
    val meta = linkedMapOf<String, Any?>()
    for (k in want) {
        val v = doc[k]
        if (v != null && v !is JsonNull) meta[k] = unzwspIn(v)
    }
    val maker = doc["_maker"]
    if (maker != null && maker !is JsonNull && meta["SyncedBy"] == null) {
        meta["SyncedBy"] = unzwspIn(maker)
    }
    return Doc(lines, meta)
}

/** [v] with every zero-width space in it taken out. */
private fun unzwspIn(v: JsonElement): JsonElement = when (v) {
    is JsonPrimitive -> if (v.isString && '\u200b' in v.content) JsonPrimitive(v.content.replace("\u200b", "")) else v
    is JsonArray -> JsonArray(v.map(::unzwspIn))
    is JsonObject -> JsonObject(v.mapValues { unzwspIn(it.value) })
}
