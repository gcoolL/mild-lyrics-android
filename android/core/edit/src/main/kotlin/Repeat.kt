package lyrics.edit

import lyrics.document.syllabify

/**
 * Timing a line from what is already timed -- `editor/ops.py`'s
 * `repeat_source`/`fill_from_repeat` (a chorus sung again takes the earlier
 * one's times, shifted to its first tapped syllable) and `speed`/`from_first`
 * (the rest of a line guessed from its first word at the song's own pace).
 *
 * `from_first` here is the desktop's with no vocal marks: the phone has no
 * separated vocal to read attacks from, and without marks the desktop's walk
 * keeps every guess where it fell, which is what this does.
 */

const val SPEED_WORDS = 24
const val LAST_WORD = 0.12
const val WALK_STEP = 0.06

/** The nearest earlier fully timed line singing the same words, or null. */
fun repeatSource(doc: WDoc, idx: Int): Int? {
    if (idx !in doc.lines.indices) return null
    val want = wordKeys(doc.lines[idx].lead)
    if (want.none { it.isNotEmpty() }) return null
    for (j in idx - 1 downTo 0) {
        val src = doc.lines[j].lead
        if (src.syls.isNotEmpty() && src.syls.all { it.timed && it.end != null } && wordKeys(src) == want) return j
    }
    return null
}

/** Cut [g]'s words where [src] cuts the same words; false leaves [g] as it was. */
private fun recutLike(g: WGroup, src: WGroup): Boolean {
    val plan = mutableListOf<List<WSyl>>()
    for ((run, srun) in g.words().zip(src.words())) {
        if (run.size == srun.size) { plan.add(run.map { g.syls[it] }); continue }
        val text = g.wordText(run)
        val seams = mutableListOf<Int>()
        var n = 0
        for (k in srun.dropLast(1)) { n += src.syls[k].text.count { it.isLetterOrDigit() }; seams.add(n) }
        val cuts = mutableListOf<Pair<Int, Int>>()
        n = 0
        for ((i, ch) in text.withIndex()) {
            if (n in seams && ch.isLetterOrDigit() && (cuts.isEmpty() || cuts.last().first != n)) cuts.add(n to i)
            if (ch.isLetterOrDigit()) n++
        }
        if (cuts.size != seams.size) return false
        val pieces = mutableListOf<String>()
        var prev = 0
        for ((_, at) in cuts) { pieces.add(text.substring(prev, at)); prev = at }
        pieces.add(text.substring(prev))
        if (pieces.any { it.isEmpty() } || pieces.joinToString("") != text) return false
        val made = pieces.map { WSyl(it, null, null, true) }
        made.last().part = g.syls[run.last()].part
        plan.add(made)
    }
    g.syls = plan.flatten().toMutableList()
    return true
}

/**
 * Time a line that repeats an earlier one from its first timed syllable: the
 * earlier line's times shifted, backing voices too.
 */
fun Ops.fillFromRepeat(doc: WDoc, idx: Int): String? {
    val j = repeatSource(doc, idx) ?: return null
    val lead = doc.lines[idx].lead
    // (word, syllable in it, its start) of the first timed syllable, read before any recut.
    var anchor: Triple<Int, Int, Double>? = null
    for ((w, run) in lead.words().withIndex()) {
        for ((r, k) in run.withIndex()) if (lead.syls[k].timed) { anchor = Triple(w, r, lead.syls[k].start!!); break }
        if (anchor != null) break
    }
    val (w, r0, at) = anchor ?: return null
    val src = doc.lines[j].lead
    val sameCut = lead.syls.size == src.syls.size && lead.words().map { it.size } == src.words().map { it.size }
    if (!sameCut && !recutLike(lead, src)) return null
    val r = if (r0 < src.words()[w].size) r0 else 0
    val delta = at - src.syls[src.words()[w][r]].start!!
    val ln = doc.lines[idx]
    val from = doc.lines[j]
    fun copy(dst: WGroup, frm: WGroup) {
        if (dst.syls.size != frm.syls.size) return
        for ((d, s) in dst.syls.zip(frm.syls)) {
            d.start = s.start?.let { maxOf(0.0, it + delta) }
            d.end = s.end?.let { maxOf(d.start ?: 0.0, it + delta) } ?: d.start
        }
    }
    copy(ln.lead, from.lead)
    for ((g, sg) in ln.bg.zip(from.bg)) {
        if (g.syls.map { bareWord(it.text) } == sg.syls.map { bareWord(it.text) } && sg.syls.all { it.timed }) copy(g, sg)
    }
    from.start?.let { ln.start = maxOf(0.0, it + delta) }
    from.end?.let { ln.end = maxOf(0.0, it + delta) }
    return "line ${idx + 1} timed from line ${j + 1}, ${"%+.2f".format(java.util.Locale.ROOT, delta)}s on"
}

/** How many syllables the singer gets through in this word. */
private fun sungSyls(g: WGroup, run: List<Int>): Int {
    if (run.size > 1) return run.size
    return runCatching { maxOf(syllabify(g.wordText(run).trim()).size, 1) }.getOrDefault(1)
}

/** Seconds per syllable nearest line [idx], from start-to-start steps: (seconds, voters). */
fun speed(doc: WDoc, idx: Int, voice: Int = 0, want: Int = SPEED_WORDS): Pair<Double?, Int> {
    val got = mutableListOf<Double>()
    for (j in doc.lines.indices.sortedBy { kotlin.math.abs(it - idx) }) {
        if (j == idx) continue
        val g = doc.group(j, voice) ?: continue
        if (g.syls.isEmpty()) continue
        val runs = g.words()
        if (runs.size < 2) continue
        var step = mutableListOf<Double>()
        for (n in 0 until runs.size - 1) {
            val here = g.syls[runs[n][0]]
            val nxt = g.syls[runs[n + 1][0]]
            if (!here.timed || !nxt.timed || nxt.start!! <= here.start!!) { step = mutableListOf(); break }
            step.add((nxt.start!! - here.start!!) / sungSyls(g, runs[n]))
        }
        got += step
        if (got.size >= want) break
    }
    if (got.isEmpty()) return null to 0
    val s = got.sorted()
    val med = if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    return med to got.size
}

private fun nextStart(doc: WDoc, i: Int): Double? {
    for (j in i + 1 until doc.lines.size) doc.lines[j].span().first?.let { return it }
    return null
}

/** The hard end: the next timed line, or what the document already says. */
private fun room(doc: WDoc, idx: Int, a: Double): Double? =
    listOfNotNull(doc.lines[idx].end, nextStart(doc, idx)).filter { it > a }.minOrNull()

/** Time the rest of a line from its first word at the song's pace. A first pass, not a placement. */
fun Ops.fromFirst(doc: WDoc, idx: Int, voice: Int = 0, gap: Double = MAX_GAP): String? {
    val g = doc.group(idx, voice) ?: return null
    val ln = doc.lines.getOrNull(idx) ?: return null
    if (g.syls.isEmpty()) return null
    val runs = g.words()
    if (runs.size < 2) return null
    val head = g.syls[runs[0][0]]
    if (!head.timed) return null
    if (runs.drop(1).any { g.syls[it[0]].timed }) return null
    val a = head.start!!
    val least = WALK_STEP * runs.size
    val hard = room(doc, idx, a)
    if (hard != null && hard - a < least) return null
    val rate = speed(doc, idx, voice).first
    var share: MutableList<Double>
    val guess = mutableListOf<Double>()
    val b: Double
    if (rate != null) {
        share = runs.map { rate * sungSyls(g, it) }.toMutableList()
        var at = a
        for (w in share.dropLast(1)) { at += w; guess.add(at) }
        if (hard != null && guess.isNotEmpty() && guess.last() > hard - LAST_WORD) {
            val rm = maxOf(hard - LAST_WORD - a, WALK_STEP)
            if (guess.last() - a <= 0) return null
            val k = rm / (guess.last() - a)
            for (i in guess.indices) guess[i] = a + (guess[i] - a) * k
            share = share.map { it * k }.toMutableList()
        }
        b = maxOf(hard ?: (guess.last() + share.last()), guess.last() + WALK_STEP)
    } else {
        val bound = hard ?: return null
        if (bound - a < least) return null
        val weight = runs.map { r -> maxOf(r.sumOf { g.syls[it].text.trim().length }, 1) }
        val total = weight.sum()
        share = weight.map { (bound - a) * it / total }.toMutableList()
        var at = a
        for (w in share.dropLast(1)) { at += w; guess.add(at) }
        b = bound
    }
    val heads = listOf(a) + guess
    for ((n, run) in runs.withIndex()) {
        val s0 = heads[n]
        val nxt = if (n + 1 < heads.size) heads[n + 1] else b
        var stop = minOf(s0 + share[n], nxt)
        if (nxt - stop <= gap) stop = nxt
        val inner = run.map { maxOf(g.syls[it].text.trim().length, 1) }
        val span = stop - s0
        val cut = inner.sum()
        var t = s0
        for ((k, w) in run.zip(inner)) {
            g.syls[k].start = t
            t += span * w / cut
            g.syls[k].end = t
        }
        g.syls[run.last()].end = stop
    }
    ln.start = a
    val last = g.syls.last().end
    if (ln.end == null || (last != null && ln.end!! < last)) ln.end = last
    return "timed ${runs.size - 1} word(s) from the first" +
        if (rate != null) " at ${"%.2f".format(java.util.Locale.ROOT, rate)}s a syllable" else " as an even share"
}
