package lyrics.edit

import lyrics.document.cleanLine
import lyrics.document.fromText
import lyrics.document.unzwsp
import lyrics.document.wordsIn
import java.text.Normalizer

/**
 * Text rewritten under the times: edit-as-text, find and replace, and ad-libs
 * written inside a line -- `editor/ops.py`'s `rewrite_line`, `time_pool`,
 * `take_times`, the find/replace block and `inline_adlibs`/`gather_adlibs`.
 *
 * A syllable respelled loses its reading, as on the desktop: it was the old
 * spelling's.
 */

// ------------------------------------------------------------------ helpers

private fun normWord(t: String) = t.lowercase().filter { it.isLetterOrDigit() }

/** A word as a repeat is recognised by: letters and digits only, any case. */
internal fun bareWord(text: String) = unzwsp(text).lowercase().filter { it.isLetterOrDigit() }

internal fun wordKeys(g: WGroup) = g.words().map { bareWord(g.wordText(it)) }

/** Each line's start/end follow its words again, where it had them. */
private fun respan(ln: WLine) {
    if (ln.start == null) return
    val (lo, hi) = ln.span()
    if (lo != null) { ln.start = lo; ln.end = hi }
}

/** One parsed row of text as a working line, or null for nothing. */
internal fun parseRow(row: String): WLine? {
    val d = fromText(row)
    val ln = d.lines.firstOrNull() ?: return null
    return d.copy(lines = listOf(ln)).working().lines[0]
}

// ------------------------------------------------------------ text, re-read

/** One entry of a time pool: a word's spelling, its syllables, whether taken, which old line. */
class Pooled(val key: String, val syls: List<WSyl>, var used: Boolean, val from: Int)

/** Every word of these lines with its timed syllables, for [takeTimes]. */
fun timePool(lines: List<WLine>): MutableList<Pooled> {
    val pool = mutableListOf<Pooled>()
    for ((n, ln) in lines.withIndex()) for (g in ln.groups()) for (run in g.words())
        pool.add(Pooled(normWord(g.wordText(run)), run.map { g.syls[it].copy() }, false, n))
    return pool
}

/**
 * Give each word of [line] the times of the same word in the pool, in order --
 * from line [prefer] first. A word whose spelling only changed in case or
 * punctuation keeps them too; one that is really new stays untimed.
 */
fun takeTimes(pool: MutableList<Pooled>, line: WLine, prefer: Int? = null) {
    for (g in line.groups()) {
        val out = mutableListOf<WSyl>()
        for (s in g.syls) {
            val want = normWord(s.text)
            val free = pool.filter { !it.used && it.key == want }
            val hit = free.firstOrNull { it.from == prefer } ?: free.firstOrNull()
            if (hit == null || want.isEmpty()) { out.add(s); continue }
            hit.used = true
            val olds = hit.syls.map { it.copy() }
            if (olds.sumOf { it.text.length } == s.text.length) {
                var at = 0
                for (o in olds) {
                    o.text = s.text.substring(at, at + o.text.length); at += o.text.length
                    o.part = true
                }
                olds.last().part = false
                out.addAll(olds)
            } else {
                s.start = olds.first().start
                s.end = olds.last().end ?: olds.last().start
                out.add(s)
            }
        }
        g.syls = out
    }
    val (a, b) = line.span()
    line.start = a; line.end = b
}

/** Replace a line with what was typed, keeping the times of each word still there. */
fun Ops.rewriteLine(doc: WDoc, idx: Int, text: String): String? {
    if (idx !in doc.lines.indices) return null
    if (fromText(text).lines.size != 1) return null
    val line = parseRow(text) ?: return null
    val old = doc.lines[idx]
    takeTimes(timePool(listOf(old)), line)
    line.agent = old.agent
    if (line.start == null) { line.start = old.start; line.end = old.end }
    doc.lines[idx] = line
    return "rewrote the line"
}

/** The row as the text view writes it, for comparing (`M.text_row`). */
private fun textRow(ln: WLine): String {
    var row = ln.text()
    for (g in ln.bg) {
        val piece = "(${g.text()})"
        row = if (g.leadIn) "$piece $row" else (if (row.isNotEmpty()) "$row " else "") + piece
    }
    return (if (ln.agent != "v1") ">" else "") + row
}

/**
 * Take edited text back into the document row by row (`Editor.apply_text`):
 * unchanged rows kept as they were, changed ones re-read with each word's old
 * times.
 */
fun Ops.applyText(doc: WDoc, text: String): String? {
    fun key(row: String) = row.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    val old = doc.lines.map { key(textRow(it)) }
    val rows = text.replace("\r\n", "\n").split("\n").filter { it.isNotBlank() }
    val new = rows.map { key(it) }
    if (old == new) return null
    val out = mutableListOf<WLine>()
    var kept = 0
    for (op in Matcher(old, new).opcodes()) {
        if (op.tag == "equal") {
            out.addAll(doc.lines.subList(op.i1, op.i2)); kept += op.i2 - op.i1
            continue
        }
        val was = doc.lines.subList(op.i1, op.i2).toList()
        val pool = timePool(was)
        for ((n, row) in rows.subList(op.j1, op.j2).withIndex()) {
            val ln = parseRow(row) ?: continue
            takeTimes(pool, ln, prefer = n)
            val own = n < was.size && was[n].lead.syls.isEmpty()
            if (ln.lead.syls.isEmpty() && out.isNotEmpty() && !own) out.last().bg.addAll(ln.bg)
            else out.add(ln)
        }
    }
    doc.lines = out
    return "${out.size} lines, $kept unchanged"
}

// ------------------------------------------------------------ find / replace

private const val APOS = "'’‘`"

/** [text] as find compares it (case, accents and punctuation aside), and where each folded char came from. */
fun foldMap(text: String): Pair<String, List<Int>> {
    val out = StringBuilder()
    val at = mutableListOf<Int>()
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val ch = String(Character.toChars(cp))
        for (c in Normalizer.normalize(ch.lowercase(), Normalizer.Form.NFKD)) {
            if (Character.getType(c) == Character.NON_SPACING_MARK.toInt() ||
                Character.getType(c) == Character.ENCLOSING_MARK.toInt() ||
                Character.getType(c) == Character.COMBINING_SPACING_MARK.toInt() || c in APOS) continue
            val d = if (c.isLetterOrDigit()) c else ' '
            if (d == ' ' && (out.isEmpty() || out.last() == ' ')) continue
            out.append(d); at.add(i)
        }
        i += Character.charCount(cp)
    }
    if (out.isNotEmpty() && out.last() == ' ') { out.setLength(out.length - 1); at.removeAt(at.size - 1) }
    return out.toString() to at
}

fun fold(text: String) = foldMap(text).first

private fun combining(c: Char) = Character.getType(c).let {
    it == Character.NON_SPACING_MARK.toInt() || it == Character.ENCLOSING_MARK.toInt() ||
        it == Character.COMBINING_SPACING_MARK.toInt()
}

/** Where [query] is in [text], folded, as (from, to) in [text] itself. */
fun findSpans(text: String, query: String): List<Pair<Int, Int>> {
    val (folded, at) = foldMap(text)
    val want = fold(query)
    val raw = query.trim()
    val out = mutableListOf<Pair<Int, Int>>()
    if (want.isEmpty()) {
        if (raw.isEmpty()) return out
        var p = text.indexOf(raw)
        while (p >= 0) { out.add(p to p + raw.length); p = text.indexOf(raw, p + raw.length) }
        return out
    }
    val inner = raw.indices.filter { raw[it].isLetterOrDigit() }
    val head = if (inner.isNotEmpty()) raw.substring(0, inner.first()) else ""
    val tail = if (inner.isNotEmpty()) raw.substring(inner.last() + 1) else ""
    var p = folded.indexOf(want)
    while (p >= 0) {
        var a = at[p]
        var b = at[p + want.length - 1] + 1
        while (b < text.length && combining(text[b])) b++
        if (tail.isNotEmpty() && text.startsWith(tail, b)) b += tail.length
        if (head.isNotEmpty() && a >= head.length && text.substring(0, a).endsWith(head)) a -= head.length
        if (out.isEmpty() || a >= out.last().second) out.add(a to b)
        p = folded.indexOf(want, p + want.length)
    }
    return out
}

/** The group written out, and each syllable's (from, to) in it. */
internal fun flatGroup(g: WGroup): Pair<String, List<Pair<Int, Int>>> {
    val flat = StringBuilder()
    val where = mutableListOf<Pair<Int, Int>>()
    for ((k, s) in g.syls.withIndex()) {
        val t = if (s.part) s.text else s.text.trimEnd()
        where.add(flat.length to flat.length + t.length)
        flat.append(t)
        if (!s.part && k < g.syls.size - 1) flat.append(' ')
    }
    return flat.toString() to where
}

fun rowHas(g: WGroup, query: String) = findSpans(flatGroup(g).first, query).isNotEmpty()

/** [new] cut into as many pieces as [oldPieces], where they were cut. */
internal fun sharePieces(oldPieces: List<String>, new: String): List<String>? {
    if (new.length < oldPieces.size) return null
    if (oldPieces.size == 1) return listOf(new)
    val old = oldPieces.joinToString("")
    val ops = Matcher.chars(old.lowercase(), new.lowercase()).opcodes()
    fun where(p: Int): Int {
        for (o in ops) if (o.tag == "insert" && o.i1 == p) {
            val add = new.substring(o.j1, o.j2).lowercase()
            val nxt = new.substring(o.j2, minOf(o.j2 + 1, new.length)).lowercase()
            return if (add.any { it in "aeiou" } || add.takeLast(1) == nxt ||
                (add == "n" && (nxt.isEmpty() || nxt[0] !in "aeiouy"))) o.j2 else o.j1
        }
        for (o in ops) if ((p in o.i1 until o.i2) || (p == o.i2 && o.tag != "insert")) {
            if (o.tag == "equal") return o.j1 + (p - o.i1)
            if (o.i2 == o.i1) return o.j1
            return o.j1 + Math.round((p - o.i1).toDouble() * (o.j2 - o.j1) / (o.i2 - o.i1)).toInt()
        }
        return new.length
    }
    fun doubled(sm: Int): Int {
        val low = new.lowercase()
        return if (sm > 0 && sm < low.length - 1 && low[sm] !in "aeiou" &&
            (low[sm + 1] == low[sm] || low.startsWith("tch", sm))) sm + 1 else sm
    }
    val seams = mutableListOf<Int>()
    var at = 0
    for (piece in oldPieces.dropLast(1)) { at += piece.length; seams.add(doubled(where(at))) }
    val fixed = mutableListOf<Int>()
    var lo = 1
    for ((n, sm0) in seams.withIndex()) {
        val hi = new.length - (seams.size - n)
        val sm = maxOf(lo, minOf(sm0, hi))
        fixed.add(sm); lo = sm + 1
    }
    val cuts = listOf(0) + fixed + listOf(new.length)
    val pieces = cuts.zipWithNext { a, b -> if (a <= b) new.substring(a, b) else "" }
    return if (pieces.all { it.isNotEmpty() }) pieces else null
}

/** A word respelled over its own syllables. */
private fun reword(old: List<WSyl>, new: String): List<WSyl> {
    val was = old.joinToString("") { it.text }
    if (was == new) return old
    val alike = Matcher.chars(was.lowercase(), new.lowercase()).ratio() >= 0.6
    val pieces = if (alike) sharePieces(old.map { it.text }, new) else null
    if (pieces != null) {
        for ((s, p) in old.zip(pieces)) if (s.text != p) { s.text = p; s.roman = "" }
        return old
    }
    val starts = old.mapNotNull { it.start }
    val ends = old.filter { it.start != null }.map { it.end ?: it.start!! }
    return listOf(WSyl(new, starts.minOrNull(), ends.maxOrNull()))
}

private fun replaceSpan(g: WGroup, a: Int, b: Int, new: String) {
    val (flat, where) = flatGroup(g)
    val runs = g.words().filter { where[it.first()].first < b && where[it.last()].second > a }
    if (runs.isEmpty()) return
    val lo = where[runs.first().first()].first
    val hi = where[runs.last().last()].second
    val words = wordsIn(cleanLine(flat.substring(lo, a) + new + flat.substring(b, hi)))
    val olds = runs.map { r -> r.map { g.syls[it] } }
    val made = mutableListOf<List<WSyl>>()
    if (words.size == olds.size) {
        olds.zip(words).forEach { (o, w) -> made.add(reword(o, w)) }
    } else {
        val was = olds.map { o -> normWord(o.joinToString("") { it.text }) }
        val now = words.map { normWord(it) }
        for (op in Matcher(was, now).opcodes()) {
            if (op.tag == "equal") for (n in 0 until op.i2 - op.i1) made.add(reword(olds[op.i1 + n], words[op.j1 + n]))
            else for (w in words.subList(op.j1, op.j2)) made.add(listOf(WSyl(w)))
        }
    }
    for (syls in made) { syls.dropLast(1).forEach { it.part = true }; syls.last().part = false }
    val from = runs.first().first()
    val to = runs.last().last() + 1
    g.syls.subList(from, to).clear()
    g.syls.addAll(from, made.flatten())
}

/** Replace every [query] in one row with [new]; how many were. */
fun Ops.replaceIn(doc: WDoc, idx: Int, voice: Int, query: String, new: String): Int {
    val g = doc.group(idx, voice) ?: return 0
    val spans = findSpans(flatGroup(g).first, query)
    if (spans.isEmpty()) return 0
    for ((a, b) in spans.reversed()) replaceSpan(g, a, b, new)
    tidy(g)
    val ln = doc.lines[idx]
    if (g.syls.isEmpty()) {
        if (voice > 0 && voice - 1 < ln.bg.size) ln.bg.removeAt(voice - 1)
        else if (ln.bg.isNotEmpty()) ln.lead = ln.bg.removeAt(0)
        else { doc.lines.removeAt(idx); return spans.size }
    }
    respan(ln)
    return spans.size
}

/** [replaceIn] over [rows], last first so a removed row moves nobody else. */
fun Ops.replaceAll(doc: WDoc, rows: List<Pair<Int, Int>>, query: String, new: String): String? {
    var done = 0
    for ((i, v) in rows.toSortedSet(compareBy({ it.first }, { it.second })).reversed())
        done += replaceIn(doc, i, v, query, new)
    return if (done > 0) "replaced $done" else null
}

/** Every row holding [query], in order. */
fun findRows(doc: lyrics.document.Doc, query: String): List<Pair<Int, Int>> {
    if (query.isBlank()) return emptyList()
    val w = doc.working()
    val out = mutableListOf<Pair<Int, Int>>()
    for ((i, ln) in w.lines.withIndex()) for ((v, g) in ln.groups().withIndex()) if (rowHas(g, query)) out.add(i to v)
    return out
}

// ------------------------------------------------- ad-libs written in a line

/** Bracketed runs sitting inside a line's lead, as (first word, last word). */
fun inlineAdlibs(doc: WDoc, idx: Int): List<Pair<Int, Int>> {
    val g = doc.group(idx, 0) ?: return emptyList()
    val words = g.words().map { g.wordText(it) }
    val runs = mutableListOf<Pair<Int, Int>>()
    var i = 0
    while (i < words.size) {
        if (words[i].take(1) !in setOf("(", "（")) { i++; continue }
        var depth = 0
        var j = i
        while (j < words.size) {
            depth += words[j].count { it == '(' || it == '（' }
            depth -= words[j].count { it == ')' || it == '）' }
            if (depth <= 0) break
            j++
        }
        if (j < words.size && depth == 0) { runs.add(i to j); i = j + 1 } else i++
    }
    if (runs.sumOf { it.second - it.first + 1 } >= words.size) return emptyList()
    return runs
}

/** Take a line's bracketed runs out of its lead as ad-libs: "gather" (one) or "separate". */
fun Ops.gatherAdlibs(doc: WDoc, idx: Int, how: String = "gather"): String? {
    val runs = inlineAdlibs(doc, idx)
    if (runs.isEmpty()) return null
    val ln = doc.lines[idx]
    val g = ln.lead
    val words = g.words()
    val pieces = mutableListOf<MutableList<WSyl>>()
    val drop = HashSet<WSyl>()
    for ((a, b) in runs) {
        var syls = (a..b).flatMap { w -> words[w].map { g.syls[it] } }
        drop.addAll(syls)
        syls[0].text = syls[0].text.trimStart('(', '（').trimStart()
        val tail = syls.last().text
        val body = tail.trimEnd(',', ';')
        val commas = tail.substring(body.length)
        syls.last().text = body.trimEnd(')', '）').trimEnd()
        if (commas.isNotEmpty() && a > 0) {
            val prev = g.syls[words[a - 1].last()]
            if (prev !in drop && !prev.text.endsWith(",")) prev.text += ","
        }
        syls = syls.filter { it.text.isNotBlank() }
        if (syls.isNotEmpty()) { syls.last().part = false; pieces.add(syls.toMutableList()) }
    }
    g.syls = g.syls.filter { it !in drop }.toMutableList()
    tidy(g)
    if (pieces.isEmpty()) return null
    if (how == "separate") {
        var at = ln.bg.indexOfFirst { !it.leadIn }.let { if (it < 0) ln.bg.size else it }
        for (syls in pieces) { ln.bg.add(at, WGroup(syls)); at++ }
    } else {
        val old = ln.bg.firstOrNull { !it.leadIn }
        if (old != null) { ln.bg.remove(old); pieces.add(old.syls.toMutableList()) }
        for ((n, syls) in pieces.withIndex()) {
            val t0 = syls[0].text
            if (n > 0 && t0 != "I" && !t0.startsWith("I'") && !t0.startsWith("I’"))
                syls[0].text = t0.take(1).lowercase() + t0.drop(1)
            if (n < pieces.size - 1 && syls.last().text.takeLast(1) !in setOf(",", ";", ".", "!", "?", "…", "—", "-"))
                syls.last().text += ","
        }
        ln.bg.add(WGroup(pieces.flatten()))
    }
    respan(ln)
    return "moved the bracketed words into ad-libs"
}

/** [gatherAdlibs] over every line that has them. */
fun Ops.gatherAllAdlibs(doc: WDoc, how: String = "gather"): String? {
    var n = 0
    for (i in doc.lines.indices) if (gatherAdlibs(doc, i, how) != null) n++
    return if (n > 0) "ad-libs taken out of $n line(s)" else null
}
