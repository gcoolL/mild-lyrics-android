package lyrics.document

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The half of `editor/model.py` the viewer never needed: the way back out to
 * a body, the text tab's two conventions, and what the player is shown.
 */

/** The editable document back in the shape the player and renderer read. */
fun toBody(doc: Doc): JsonObject {
    val items = doc.lines.map { ln ->
        buildJsonObject {
            put("Text", ln.text())
            if (ln.lead.roman.isNotBlank()) put("TransliteratedText", ln.lead.roman.trim())
            if (ln.lead.syls.isNotEmpty()) {
                put("Lead", groupOut(ln.lead))
            } else if (ln.start != null) {
                put("Lead", buildJsonObject {
                    put("Syllables", JsonArray(emptyList()))
                    put("StartTime", ln.start)
                    put("EndTime", ln.end)
                })
            }
            val (ls, le) = ln.span()
            if (ls != null) put("StartTime", ls)
            if (le != null) put("EndTime", le)
            val out = ln.bg.filter { it.syls.isNotEmpty() }.map { groupOut(it) }
            if (out.isNotEmpty()) put("Background", JsonArray(out))
            if (ln.agent != "v1") put("OppositeAligned", true)
        }
    }
    val word = doc.lines.any { ln -> ln.lead.syls.any { it.timed } }
    val line = items.any { "StartTime" in it }
    val body = LinkedHashMap<String, JsonElement>()
    for ((k, v) in doc.meta) body[k] = anyToJson(v)
    body["Content"] = JsonArray(items)
    body["Type"] = JsonPrimitive(if (word) "Syllable" else if (line) "Line" else "Static")
    return JsonObject(body)
}

private fun groupOut(g: Group): JsonObject = buildJsonObject {
    put("Syllables", JsonArray(g.syls.map { s ->
        buildJsonObject {
            put("Text", trim(s.text))
            put("IsPartOfWord", s.part)
            if (s.roman.isNotBlank()) put("TransliteratedText", trim(s.roman))
            if (s.start != null) {
                put("StartTime", s.start)
                put("EndTime", s.end ?: s.start)
            }
        }
    }))
    if (g.roman.isNotBlank()) put("TransliteratedText", g.roman.trim())
    val (a, b) = g.span()
    if (a != null) {
        put("StartTime", a)
        put("EndTime", b)
    } else if (g.leadIn) {
        put("LeadIn", true)
    }
}

private fun anyToJson(v: Any?): JsonElement = when (v) {
    null -> kotlinx.serialization.json.JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is List<*> -> JsonArray(v.map { anyToJson(it) })
    is Map<*, *> -> JsonObject(v.entries.associate { it.key.toString() to anyToJson(it.value) })
    else -> JsonPrimitive(v.toString())
}

/**
 * The document as the player can actually draw it: untimed lines are held
 * back, and untimed backing runs inside timed lines with them. The editor
 * keeps every line; this is only what the player is shown.
 */
fun timedOnly(doc: Doc): Doc = Doc(
    doc.lines.filter { it.span().first != null }
        .map { it.copy(bg = it.bg.filter { g -> g.span().first != null }) },
    doc.meta,
)

/**
 * Plain pasted lyrics as an untimed document. A line beginning `>` is the
 * answering voice, a bracketed run at either end is a backing vocal, and a
 * row of brackets alone is the line above's ad-lib -- unless it is one of a
 * run of such rows, which are sung lines.
 */
fun fromText(text: String): Doc {
    val lines = mutableListOf<Line>()
    val rows = text.replace("\r\n", "\n").split("\n").toMutableList()
    for (i in bracketRuns(rows.map { it.trim().trimStart('>').trim().ifEmpty { null } })) {
        val row = rows[i].trim()
        val pre = if (row.startsWith(">")) ">" else ""
        rows[i] = pre + unwrapped(row.substring(pre.length))
    }
    for (raw in rows) {
        var row = raw.trim()
        if (row.isEmpty()) continue
        var agent = "v1"
        if (row.startsWith(">")) {
            agent = "v2"
            row = row.substring(1).trim()
        }
        val (lead, head, tail) = peelBacking(cleanLine(row))
        fun group(s: String, leadIn: Boolean = false) =
            Group(wordsIn(s).map { Syl(trim(it)) }, leadIn)
        val ln = Line(
            lead = group(lead),
            bg = head.map { group(it, true) } + tail.map { group(it) },
            agent = agent,
        )
        if (ln.lead.syls.isEmpty() && ln.bg.isEmpty()) continue
        if (ln.lead.syls.isEmpty() && lines.isNotEmpty()) {
            // A row of brackets alone is the line above's ad-lib, sung after its words.
            val up = lines.removeAt(lines.size - 1)
            lines.add(up.copy(bg = up.bg + ln.bg.map { it.copy(leadIn = false) }))
        } else lines.add(ln)
    }
    return Doc(lines)
}

/** The document as the text tab shows it -- see [fromText] for the rules. */
fun asText(doc: Doc): String = doc.lines.joinToString("\n") { ln ->
    var row = ln.text()
    for (g in ln.bg) {
        val piece = "(${g.text()})"
        row = if (g.leadIn) "$piece $row" else (if (row.isNotEmpty()) "$row " else "") + piece
    }
    (if (ln.agent != "v1") ">" else "") + row
}

private val PAIRS = mapOf('(' to ')', '（' to '）')

private fun bracketed(row: String): Boolean {
    val (lead, head, tail) = peelBacking(cleanLine(row))
    return lead.isEmpty() && (head.isNotEmpty() || tail.isNotEmpty())
}

/** Rows in runs of two or more brackets-only rows; null breaks a run. */
fun bracketRuns(rows: List<String?>): Set<Int> {
    val out = mutableSetOf<Int>()
    val run = mutableListOf<Int>()
    for (i in 0..rows.size) {
        val row = rows.getOrNull(i)
        if (row != null && bracketed(row)) { run.add(i); continue }
        if (run.size > 1) out.addAll(run)
        run.clear()
    }
    return out
}

/** A brackets-only row as the words it holds. */
fun unwrapped(row: String): String {
    val (lead, head, tail) = peelBacking(cleanLine(row))
    return (if (lead.isNotEmpty()) head + lead + tail else head + tail).joinToString(" ")
}

/**
 * Split a line into (lead, ad-libs before it, ad-libs after it). A bracket in
 * the MIDDLE is left alone: there it is far more often part of the lyric.
 */
fun peelBacking(row: String): Triple<String, List<String>, List<String>> {
    var lead = row.trim()
    val head = mutableListOf<String>()
    while (lead.isNotEmpty() && lead[0] in PAIRS) {
        val opening = lead[0]
        val close = PAIRS.getValue(opening)
        var depth = 0
        var cut = -1
        for ((i, ch) in lead.withIndex()) {
            if (ch == opening) depth++
            else if (ch == close) {
                depth--
                if (depth == 0) { cut = i; break }
            }
        }
        if (cut < 0 || lead.substring(cut + 1).isBlank()) break
        val inner = lead.substring(1, cut).trim()
        if (inner.isEmpty()) break
        head.add(inner)
        lead = lead.substring(cut + 1).trim()
    }
    val tail = mutableListOf<String>()
    while (lead.isNotEmpty() && (lead.last() == ')' || lead.last() == '）')) {
        val close = lead.last()
        val opening = if (close == ')') '(' else '（'
        var depth = 0
        var cut = -1
        for (i in lead.indices.reversed()) {
            if (lead[i] == close) depth++
            else if (lead[i] == opening) {
                depth--
                if (depth == 0) { cut = i; break }
            }
        }
        if (cut < 0) break
        val inner = lead.substring(cut + 1, lead.length - 1).trim()
        if (inner.isEmpty()) break
        tail.add(0, inner)
        lead = lead.substring(0, cut).trimEnd()
    }
    return Triple(lead, head, tail)
}
