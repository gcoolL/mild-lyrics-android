package lyrics.edit

import lyrics.document.Doc
import lyrics.document.isHead
import lyrics.document.isTail
import lyrics.document.peel
import lyrics.document.scriptOf
import lyrics.document.trim
import lyrics.document.wordsIn
import java.util.Locale

/**
 * Every edit the buttons make, as plain functions over a document --
 * `editor/ops.py`, in its own order.
 *
 * Each one answers a short sentence saying what it did, or null when it could
 * not do anything. That null IS the undo protocol: [History.apply] drops the
 * snapshot it just took when an op answers null, so a button that did nothing
 * leaves nothing to undo.
 *
 * Two rules hold throughout, as on the desktop: the last syllable of a group
 * is never `part`, and times are never invented.
 *
 * Left out on purpose: the snapping-to-a-vocal family (`claims`, `stranded`,
 * `speed`, `from_first` and their helpers). They read onsets out of the audio,
 * and the brief for the phone is no acoustic model -- drag sync is the answer
 * instead. `fill_gaps` needs no audio and is here.
 */

/** A selected row: a line, and which voice in it (null = whole line / lead). */
data class Row(val line: Int, val voice: Int? = null)

/** A selected word: the line, the voice, and which word in that voice. */
data class Pick(val line: Int, val voice: Int, val word: Int)

/** What an op did: the new document and the sentence to show. */
data class Edit(val doc: Doc, val said: String)

/** Run [op] on a working copy of [doc]; null when it changed nothing. */
fun edit(doc: Doc, op: (WDoc) -> String?): Edit? {
    val w = doc.working()
    // A line's reading that only spaces or capitalises its syllables' goes when the words change: it can't be typed
    // over here, and the player reads the new words by itself.
    val spelt = w.lines.flatMap { it.groups() }.filter { it.roman.isNotEmpty() && bareWord(it.roman) == bareWord(it.spelt()) }
        .map { Triple(it, it.roman, bareWord(it.text())) }
    val said = op(w) ?: return null
    for ((g, roman, words) in spelt) if (g.roman == roman && bareWord(g.text()) != words) g.roman = ""
    return Edit(w.frozen(), said)
}

/** The syllables' readings run together, the text of one without. */
private fun WGroup.spelt() = syls.joinToString("") { it.roman.ifBlank { it.text } }

object Ops {

    internal fun tidy(g: WGroup): WGroup {
        g.syls = g.syls.filter { it.text.isNotBlank() }.toMutableList()
        g.syls.lastOrNull()?.part = false
        return g
    }

    private fun WDoc.at(idx: Int, voice: Int = 0) = group(idx, voice)

    private fun <T> MutableList<T>.replace(lo: Int, hi: Int, with: List<T>) {
        subList(lo, hi).clear()
        addAll(lo, with)
    }

    // ------------------------------------------------------------------ words

    /** Cut one syllable in two at character [cut], keeping them one word. */
    fun splitWord(doc: WDoc, idx: Int, voice: Int, syl: Int, cut: Int): String? {
        val g = doc.at(idx, voice) ?: return null
        if (syl !in g.syls.indices) return null
        val s = g.syls[syl]
        if (cut !in 1 until s.text.length) return null
        val left = s.text.substring(0, cut)
        val right = s.text.substring(cut)
        var a: Double? = null
        if (s.timed && s.end != null && s.end!! > s.start!!) {
            a = s.start!! + (s.end!! - s.start!!) * cut / maxOf(s.text.length, 1)
        }
        val first = WSyl(left, s.start, a ?: s.end, true, s.roman)
        val second = WSyl(right, a ?: s.start, s.end, s.part)
        g.syls.replace(syl, syl + 1, listOf(first, second))
        return "split $left|$right"
    }

    /** Cut one syllable at the given character offsets, all at once. */
    fun splitAt(doc: WDoc, idx: Int, voice: Int, syl: Int, cuts: List<Int>): String? {
        val g = doc.at(idx, voice) ?: return null
        if (syl !in g.syls.indices) return null
        val s = g.syls[syl]
        val want = cuts.filter { it in 1 until s.text.length }.toSortedSet()
        if (want.isEmpty()) return null
        val pieces = mutableListOf<String>()
        var prev = 0
        for (c in want) {
            pieces.add(s.text.substring(prev, c))
            prev = c
        }
        pieces.add(s.text.substring(prev))
        val made = spread(pieces, s)
        made.last().part = s.part
        g.syls.replace(syl, syl + 1, made)
        return "split ${pieces.joinToString("|")}"
    }

    /** Spell every other copy of this word the same way. Returns how many. */
    fun splitEverywhere(doc: WDoc, word: String, pieces: List<String>,
                        skip: Triple<Int, Int, Int>? = null): Int {
        if (pieces.joinToString("").isEmpty() || word.isEmpty()) return 0
        val bits = Splits.barePieces(word, pieces) ?: return 0
        val key = peel(word).second.lowercase()
        val lens = bits.map { it.length }
        var done = 0
        for ((i, ln) in doc.lines.withIndex()) {
            for ((v, g) in ln.groups().withIndex()) {
                for (w in g.words().size - 1 downTo 0) {
                    var run = g.words()[w]
                    if (skip != null && Triple(i, v, run[0]) == skip) continue
                    val here = g.wordText(run)
                    val (head, core, tail) = peel(here)
                    if (core.lowercase() != key) continue
                    if (run.size > 1) {
                        mergeSyllables(doc, i, v, run[0], run.last())
                        run = listOf(run[0])
                    }
                    val s = g.syls[run[0]]
                    if (s.text.length != here.length || core.length != lens.sum()) continue
                    var at = head.length
                    val made = mutableListOf<String>()
                    for (n in lens) {
                        made.add(s.text.substring(at, at + n))
                        at += n
                    }
                    made[0] = head + made[0]
                    made[made.size - 1] = made.last() + tail
                    if (made.joinToString("") != s.text || made.any { it.isEmpty() }) continue
                    val got = spread(made, s)
                    got.last().part = s.part
                    g.syls.replace(run[0], run[0] + 1, got)
                    done++
                }
            }
        }
        return done
    }

    /** Cut whole words into syllables by the sung rule and the kept corrections. */
    fun syllabify(doc: WDoc, idx: Int, voice: Int, words: List<Int>? = null,
                  splits: Splits = Splits(), resplit: Boolean = false): String? {
        val g = doc.at(idx, voice) ?: return null
        val got = g.words()
        val want = words?.filter { it in got.indices } ?: got.indices.toList()
        var done = 0
        val ja = japanese(doc)
        val lang = lyrics.document.languageOf(tag(doc), doc.lines.take(80).joinToString(" ") { it.text() })
        for (wi in want.sortedDescending()) {
            var run = got[wi]
            // Cut only after its hyphens: still whole to Auto split, every hyphen cut kept.
            val past = if (run.size > 1 && !resplit) pastHyphens(run.map { g.syls[it].text }, splits, ja, lang).also {
                if (it == null) done += joinRuby(doc, idx, voice, g, run)
            } ?: continue else null
            var was: List<WSyl>? = null
            if (run.size > 1) {
                if (past == null && splits.isAccepted(g.wordText(run), run.map { g.syls[it].text })) continue
                was = run.map { g.syls[it] }
                mergeSyllables(doc, idx, voice, run[0], run.last())
                run = listOf(run[0])
            }
            val s = g.syls[run[0]]
            val pieces = past ?: splits.split(s.text, ja, lang)
            if (pieces.size < 2) continue
            g.syls.replace(run[0], run[0] + 1, was?.let { recut(pieces, it, s) } ?: spread(pieces, s))
            done++
        }
        return if (done > 0) "cut $done word(s) into syllables" else null
    }

    private fun tag(doc: WDoc): String =
        (doc.meta["LanguageISO2"] ?: doc.meta["Language"])?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content ?: it.toString() } ?: ""

    /** Whether the lyric is Japanese, which is what decides how kanji read. */
    private fun japanese(doc: WDoc): Boolean {
        return tag(doc).substringBefore('-').lowercase() == "ja" ||
            doc.lines.any { ln -> ln.groups().any { g -> g.syls.any { scriptOf(it.text) == "ja" } } }
    }

    /** Pieces cutting through a kanji's reading in brackets, glued back: it is sung as one syllable with it. */
    private fun joinRuby(doc: WDoc, idx: Int, voice: Int, g: WGroup, run: List<Int>): Int {
        val starts = run.runningFold(0) { at, k -> at + g.syls[k].text.length }
        var joined = 0
        for ((k0, _, p1) in rubyBlocks(g.wordText(run)).reversed()) {
            val hit = run.filterIndexed { n, _ -> starts[n] < p1 && starts[n + 1] > k0 }
            if (hit.size > 1 && mergeSyllables(doc, idx, voice, hit.first(), hit.last()) != null) joined++
        }
        return joined
    }

    /**
     * A word cut only after its hyphens ("n-|n-|nothing") cut further by the
     * rule; null for any other cut, or where there is nothing more to cut.
     */
    private fun pastHyphens(texts: List<String>, splits: Splits, ja: Boolean, lang: String): List<String>? {
        val word = texts.joinToString("")
        if (texts != lyrics.document.hyphenCut(word)) return null
        val pieces = splits.split(word, ja, lang)
        if (pieces.size <= texts.size || pieces.joinToString("") != word) return null
        fun seams(of: List<String>) = of.dropLast(1).runningFold(0) { at, p -> at + p.length }.drop(1)
        return pieces.takeIf { seams(it).containsAll(seams(texts)) }
    }

    /**
     * A timed word cut again: every boundary it already had keeps its times,
     * and only a new cut inside an old syllable shares that syllable's time by
     * letters. Null where the pieces do not spell the old syllables.
     */
    private fun recut(pieces: List<String>, was: List<WSyl>, s: WSyl): MutableList<WSyl>? {
        if (pieces.joinToString("") != was.joinToString("") { it.text }) return null
        /** The time at letter [p], as a piece's start or as its end. */
        fun at(p: Int, opening: Boolean): Double? {
            var a = 0
            for (y in was) {
                val b = a + y.text.length
                if (if (opening) p in a until b else p in (a + 1)..b) {
                    if (!y.timed) return null
                    val end = y.end
                    if (p == (if (opening) a else b)) return if (opening || end == null) y.start else end
                    return if (end != null && end > y.start!!) y.start!! + (end - y.start!!) * (p - a) / (b - a) else y.start
                }
                a = b
            }
            return null
        }
        val out = mutableListOf<WSyl>()
        var from = 0
        for ((i, p) in pieces.withIndex()) {
            val a = at(from, true)
            var b = if (a == null) null else at(from + p.length, false)
            if (a != null && (b == null || b < a)) b = a
            from += p.length
            val ends = p != p.trimEnd() && p.isNotBlank()
            out.add(WSyl(if (ends) p.trimEnd() else p, a, b, if (ends) false else if (i < pieces.size - 1) true else s.part))
        }
        return out.filter { it.text.isNotEmpty() }.toMutableList().ifEmpty { null }
    }

    /** One syllable's text and time shared out over the pieces it spells. */
    internal fun spread(pieces: List<String>, s: WSyl): MutableList<WSyl> {
        val out = mutableListOf<WSyl>()
        val total = pieces.sumOf { it.length }.takeIf { it > 0 } ?: 1
        var at = 0
        for ((i, p) in pieces.withIndex()) {
            var a: Double? = null
            var b: Double? = null
            if (s.timed && s.end != null && s.end!! > s.start!!) {
                a = s.start!! + (s.end!! - s.start!!) * at / total
                b = s.start!! + (s.end!! - s.start!!) * (at + p.length) / total
            } else if (s.timed) {
                a = s.start; b = s.start
            }
            at += p.length
            var text = p
            var part = if (i < pieces.size - 1) true else s.part
            if (p != p.trimEnd() && p.isNotBlank()) {
                text = p.trimEnd(); part = false
            }
            out.add(WSyl(text, a, b, part))
        }
        val kept = out.filter { it.text.isNotEmpty() }.toMutableList()
        // Its reading stays whole on the first piece: the seams of one are the romaniser's to find.
        kept.firstOrNull()?.roman = s.roman
        return kept.ifEmpty { mutableListOf(WSyl(s.text, s.start, s.end, s.part, s.roman)) }
    }

    /** Glue syllables lo..hi (inclusive) back into one timed piece. */
    fun mergeSyllables(doc: WDoc, idx: Int, voice: Int, lo: Int, hi: Int): String? {
        val g = doc.at(idx, voice) ?: return null
        if (!(0 <= lo && lo < hi && hi < g.syls.size)) return null
        val run = g.syls.subList(lo, hi + 1).toList()
        val text = run.dropLast(1).joinToString("") { it.text + if (it.part) "" else " " } + run.last().text
        val timed = run.filter { it.timed }
        val start = timed.minOfOrNull { it.start!! }
        val end = if (timed.isEmpty()) null else timed.maxOf { it.end ?: it.start!! }
        g.syls.replace(lo, hi + 1, listOf(WSyl(text, start, end, run.last().part, readingOf(run))))
        return "merged into $text"
    }

    /** Several syllables' readings as one, spaced where their words part. */
    private fun readingOf(run: List<WSyl>): String = if (run.all { it.roman.isBlank() }) "" else
        (run.dropLast(1).joinToString("") { it.roman.trim() + if (it.part) "" else " " } + run.last().roman.trim()).trim()

    /** Fold [run]'s text and time onto the last syllable of [prev]. */
    private fun glue(prev: List<WSyl>, run: List<WSyl>, gap: String) {
        val tail = prev.last()
        tail.text += gap + run.joinToString("") { it.text }
        val timed = run.filter { it.timed }
        if (timed.isEmpty()) return
        val lo = timed.minOf { it.start!! }
        val hi = timed.maxOf { it.end ?: it.start!! }
        tail.start = if (!tail.timed) lo else minOf(tail.start!!, lo)
        tail.end = if (tail.end == null) hi else maxOf(tail.end!!, hi)
    }

    /** Take every lone ? ! : ; » back onto the word in front of it. */
    fun absorbMarks(doc: WDoc, indices: List<Int>? = null, gap: String = " "): String? {
        val rows = indices ?: doc.lines.indices.toList()
        var done = 0
        for (i in rows) {
            if (i !in doc.lines.indices) continue
            for (g in doc.lines[i].groups()) {
                val runs = g.words().map { run -> run.map { g.syls[it] } }
                val out = mutableListOf<List<WSyl>>()
                var hit = 0
                for (run in runs) {
                    val said = run.joinToString("") { it.text }
                    val back = out.isNotEmpty() && isTail(said)
                    val fore = out.isNotEmpty() && isHead(out.last().joinToString("") { it.text })
                    if (back || fore) {
                        glue(out.last(), run, gap)
                        hit++
                    } else out.add(run)
                }
                if (hit == 0) continue
                done += hit
                g.syls = mutableListOf()
                for (run in out) for ((k, s) in run.withIndex()) {
                    s.part = k < run.size - 1
                    g.syls.add(s)
                }
                tidy(g)
            }
        }
        return if (done > 0) "put $done mark(s) back on their word" else null
    }

    /** Take the space out between a word and the one after it. */
    fun joinWords(doc: WDoc, idx: Int, voice: Int, word: Int): String? {
        val g = doc.at(idx, voice) ?: return null
        val got = g.words()
        if (!(0 <= word && word < got.size - 1)) return null
        g.syls[got[word].last()].part = true
        return "joined ${g.wordText(got[word])}${g.wordText(got[word + 1])}"
    }

    // ------------------------------------------------- the same, over a selection

    private fun byGroup(doc: WDoc, picks: List<Pick>): LinkedHashMap<Pair<Int, Int>, List<Int>> {
        val out = LinkedHashMap<Pair<Int, Int>, MutableList<Int>>()
        for (p in picks) {
            val g = doc.group(p.line, p.voice)
            if (g == null || p.word !in g.words().indices) continue
            out.getOrPut(p.line to p.voice) { mutableListOf() }.add(p.word)
        }
        val done = LinkedHashMap<Pair<Int, Int>, List<Int>>()
        for ((k, v) in out) done[k] = v.toSortedSet().toList()
        return done
    }

    /** Take the spaces out between the selected words. */
    fun joinRun(doc: WDoc, picks: List<Pick>): String? {
        var done = 0
        for ((key, words) in byGroup(doc, picks)) {
            val g = doc.group(key.first, key.second)!!
            for (w in words.sortedDescending()) {
                val runs = g.words()
                if (w + 1 >= runs.size || (w + 1) !in words) continue
                g.syls[runs[w].last()].part = true
                done++
            }
        }
        return if (done > 0) "joined ${done + 1} words" else null
    }

    /** This word and the next, sung on one note, with the space kept. */
    fun joinAsOne(doc: WDoc, idx: Int, voice: Int, word: Int): String? {
        val g = doc.at(idx, voice) ?: return null
        val got = g.words()
        if (!(0 <= word && word < got.size - 1)) return null
        val lo = got[word][0]
        mergeSyllables(doc, idx, voice, lo, got[word + 1].last()) ?: return null
        return "sung as one: ${g.syls[lo].text}"
    }

    /** Each selected run of neighbouring words, sung on one note. */
    fun joinRunAsOne(doc: WDoc, picks: List<Pick>): String? {
        val glued = mutableListOf<String>()
        for ((key, words) in byGroup(doc, picks)) {
            val (line, voice) = key
            val runs = mutableListOf<MutableList<Int>>()
            for (w in words.sorted()) {
                if (runs.isNotEmpty() && runs.last().last() == w - 1) runs.last().add(w)
                else runs.add(mutableListOf(w))
            }
            for (run in runs.filter { it.size > 1 }.reversed()) {
                val g = doc.group(line, voice)!!
                val got = g.words()
                if (run.last() >= got.size) continue
                val lo = got[run[0]][0]
                if (mergeSyllables(doc, line, voice, lo, got[run.last()].last()) != null) {
                    glued.add(g.syls[lo].text)
                }
            }
        }
        return if (glued.isNotEmpty()) "sung as one: ${glued.size} run(s) of words" else null
    }

    /** Put the spaces back inside each selected word -- the inverse of [joinRun]. */
    fun breakWords(doc: WDoc, picks: List<Pick>): String? {
        var done = 0
        val groups = byGroup(doc, picks)
        for ((key, words) in groups) {
            val g = doc.group(key.first, key.second)!!
            for (w in words.sortedDescending()) {
                val runs = g.words()
                if (w !in runs.indices || runs[w].size < 2) continue
                for (k in runs[w]) g.syls[k].part = false
                done++
            }
        }
        for ((line, voice) in byGroup(doc, picks).keys) doc.group(line, voice)?.let { tidy(it) }
        return if (done > 0) "broke $done word(s) apart" else null
    }

    /** Glue each selected word's syllables back into one timed piece. */
    fun mergeWords(doc: WDoc, picks: List<Pick>): String? {
        var done = 0
        for ((key, words) in byGroup(doc, picks)) {
            for (w in words.sortedDescending()) {
                val g = doc.group(key.first, key.second)!!
                val runs = g.words()
                if (w !in runs.indices || runs[w].size < 2) continue
                if (mergeSyllables(doc, key.first, key.second, runs[w][0], runs[w].last()) != null) done++
            }
        }
        return if (done > 0) "merged $done word(s) back together" else null
    }

    /** Put a space back after this syllable: two words where there was one. */
    fun endWord(doc: WDoc, idx: Int, voice: Int, syl: Int): String? {
        val g = doc.at(idx, voice) ?: return null
        if (!(0 <= syl && syl < g.syls.size - 1) || !g.syls[syl].part) return null
        g.syls[syl].part = false
        return "split after ${g.syls[syl].text}"
    }

    /** Rewrite one syllable, keeping its times. */
    fun setText(doc: WDoc, idx: Int, voice: Int, syl: Int, text: String): String? {
        val g = doc.at(idx, voice) ?: return null
        if (syl !in g.syls.indices) return null
        val old = g.syls[syl]
        val parts = wordsIn(trim(text))
        if (parts.isEmpty()) {
            g.syls.removeAt(syl)
            tidy(g)
            return "removed a syllable"
        }
        if (parts.size == 1) {
            val was = old.text
            old.text = parts[0]
            return if (parts[0] == was) null else "edited"
        }
        val made = spread(parts, old)
        for (s in made.dropLast(1)) s.part = false
        made.last().part = old.part
        g.syls.replace(syl, syl + 1, made)
        return "edited"
    }

    // ------------------------------------------------------------------ lines

    /** Break a line in two before word [word] of its lead. */
    fun splitLine(doc: WDoc, idx: Int, word: Int): String? {
        if (idx !in doc.lines.indices) return null
        val ln = doc.lines[idx]
        val got = ln.lead.words()
        if (!(0 < word && word < got.size)) return null
        val cut = got[word][0]
        val first = WLine(tidy(WGroup(ln.lead.syls.subList(0, cut).toList())), emptyList(), ln.agent)
        val second = WLine(tidy(WGroup(ln.lead.syls.subList(cut, ln.lead.syls.size).toList())), emptyList(), ln.agent)
        val read = ln.lead.roman.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (read.size == got.size) {            // a whole line's reading, word for word
            first.lead.roman = read.take(word).joinToString(" ")
            second.lead.roman = read.drop(word).joinToString(" ")
        }
        val edge = second.lead.span().first
        for (g in ln.bg) {
            val gs = g.span().first
            (if (edge != null && gs != null && gs >= edge) second else first).bg.add(g)
        }
        first.span().let { first.start = it.first; first.end = it.second }
        second.span().let { second.start = it.first; second.end = it.second }
        doc.lines.replace(idx, idx + 1, listOf(first, second))
        return "split the line"
    }

    /** Run [count] lines together from [idx], in the order they are written. */
    fun mergeLines(doc: WDoc, idx: Int, count: Int = 2): String? {
        if (idx !in doc.lines.indices || count < 2) return null
        val run = doc.lines.subList(idx, minOf(idx + count, doc.lines.size)).toList()
        if (run.size < 2) return null
        val lead = WGroup(run.flatMap { it.lead.syls })
        // A reading typed for a whole line has no syllable to come along with.
        if (run.any { it.lead.roman.isNotBlank() })
            lead.roman = run.map { it.lead.readAs() }.filter { it.isNotEmpty() }.joinToString(" ")
        val out = WLine(tidy(lead), run.flatMap { it.bg }, run[0].agent)
        out.span().let { out.start = it.first; out.end = it.second }
        if (out.start == null) {
            out.start = run.firstOrNull { it.start != null }?.start
            out.end = run.lastOrNull { it.end != null }?.end
        }
        doc.lines.replace(idx, idx + run.size, listOf(out))
        return "merged ${run.size} lines"
    }

    /** Copy lines in place, keeping their times. */
    fun duplicateLines(doc: WDoc, indices: List<Int>): String? {
        val idx = indices.filter { it in doc.lines.indices }.sorted()
        if (idx.isEmpty()) return null
        for (i in idx.reversed()) doc.lines.add(i + 1, doc.lines[i].deep())
        return "duplicated ${idx.size} line(s)"
    }

    private fun wanted(doc: WDoc, rows: List<Row>): Map<Int, Set<Int>> {
        val want = LinkedHashMap<Int, MutableSet<Int>>()
        for (r in rows) if (r.line in doc.lines.indices) want.getOrPut(r.line) { mutableSetOf() }.add(r.voice ?: 0)
        return want
    }

    /** Copy what is selected, in place: a backing voice on its own, a lead with its whole line. */
    fun duplicateRows(doc: WDoc, rows: List<Row>): String? {
        val want = wanted(doc, rows)
        if (want.isEmpty()) return null
        var lines = 0
        var voices = 0
        for (line in want.keys.sortedDescending()) {
            val picked = want.getValue(line)
            if (0 in picked) {
                doc.lines.add(line + 1, doc.lines[line].deep())
                lines++
                continue
            }
            val ln = doc.lines[line]
            for (voice in picked.sortedDescending()) {
                if (voice in 1..ln.bg.size) {
                    ln.bg.add(voice, ln.bg[voice - 1].deep())
                    voices++
                }
            }
        }
        val said = mutableListOf<String>()
        if (lines > 0) said.add("duplicated $lines line(s)")
        if (voices > 0) said.add("duplicated $voices backing vocal(s)")
        return said.joinToString(", ").ifEmpty { null }
    }

    /** Delete what is selected -- rows, not lines. */
    fun deleteRows(doc: WDoc, rows: List<Row>): String? {
        val want = wanted(doc, rows)
        if (want.isEmpty()) return null
        var lines = 0
        var gone = 0
        for (line in want.keys.sortedDescending()) {
            val voices = want.getValue(line)
            if (0 in voices) {
                doc.lines.removeAt(line)
                lines++
                continue
            }
            val ln = doc.lines[line]
            for (voice in voices.sortedDescending()) {
                if (voice in 1..ln.bg.size) {
                    ln.bg.removeAt(voice - 1)
                    gone++
                }
            }
            if (ln.lead.syls.isEmpty() && ln.bg.isEmpty()) {
                doc.lines.removeAt(line)
                lines++
            }
        }
        val said = mutableListOf<String>()
        if (lines > 0) said.add("deleted $lines line(s)")
        if (gone > 0) said.add("deleted $gone backing vocal(s)")
        return said.joinToString(", ").ifEmpty { null }
    }

    fun deleteLines(doc: WDoc, indices: List<Int>): String? {
        val idx = indices.filter { it in doc.lines.indices }.sortedDescending()
        if (idx.isEmpty()) return null
        for (i in idx) doc.lines.removeAt(i)
        return "deleted ${idx.size} line(s)"
    }

    fun insertLine(doc: WDoc, at: Int, text: String = ""): String? {
        val to = at.coerceIn(0, doc.lines.size)
        doc.lines.add(to, WLine(WGroup(wordsIn(text).map { WSyl(it) })))
        return "new line"
    }

    /** A new ad-lib under a line: its last backing voice, drawn below it. */
    fun insertAdlib(doc: WDoc, line: Int, text: String = ""): String? {
        if (line !in doc.lines.indices) return null
        doc.lines[line].bg.add(WGroup(wordsIn(text).map { WSyl(it) }))
        return "new ad-lib"
    }

    fun moveLines(doc: WDoc, indices: List<Int>, delta: Int): String? {
        val idx = indices.filter { it in doc.lines.indices }.sorted()
        if (idx.isEmpty() || delta == 0) return null
        if (delta < 0 && idx[0] + delta < 0) return null
        if (delta > 0 && idx.last() + delta >= doc.lines.size) return null
        val order = if (delta < 0) idx else idx.reversed()
        for (i in order) {
            val t = doc.lines[i]
            doc.lines[i] = doc.lines[i + delta]
            doc.lines[i + delta] = t
        }
        return "moved"
    }

    fun setAgent(doc: WDoc, indices: List<Int>, agent: String): String? {
        var hit = 0
        for (i in indices) {
            if (i in doc.lines.indices && doc.lines[i].agent != agent) {
                doc.lines[i].agent = agent
                hit++
            }
        }
        return if (hit > 0) "$hit line(s) -> $agent" else null
    }

    /** Put every line on the other side: main becomes duet, duet becomes main. */
    fun swapAgents(doc: WDoc, indices: List<Int>? = null): String? {
        val rows = indices?.filter { it in doc.lines.indices } ?: doc.lines.indices.toList()
        var hit = 0
        for (i in rows) {
            val ln = doc.lines[i]
            ln.agent = if (ln.agent != "v1") "v1" else "v2"
            hit++
        }
        return if (hit > 0) "swapped the voices on $hit line(s)" else null
    }

    /** Move a run of the lead's syllables into a backing voice of its own. */
    fun toBackground(doc: WDoc, idx: Int, lo: Int, hi: Int): String? {
        if (idx !in doc.lines.indices) return null
        val ln = doc.lines[idx]
        if (!(0 <= lo && lo <= hi && hi < ln.lead.syls.size)) return null
        val run = ln.lead.syls.subList(lo, hi + 1).toList()
        ln.lead.syls.subList(lo, hi + 1).clear()
        tidy(ln.lead)
        ln.bg.add(tidy(WGroup(run)))
        if (ln.lead.syls.isEmpty() && ln.bg.size == 1) {
            ln.lead = ln.bg[0]
            ln.bg = mutableListOf()
            return "made it a backing line"
        }
        return "moved to backing vocals"
    }

    /** Fold a backing voice back into the words the lead sings. */
    fun toLead(doc: WDoc, idx: Int, which: Int): String? {
        if (idx !in doc.lines.indices) return null
        val ln = doc.lines[idx]
        if (which !in ln.bg.indices) return null
        val g = ln.bg.removeAt(which)
        ln.lead.syls.addAll(g.syls)
        // Python's sort is stable, and so is sortedWith.
        ln.lead.syls = ln.lead.syls.sortedWith(compareBy<WSyl>({ it.start == null }, { it.start ?: 0.0 })).toMutableList()
        tidy(ln.lead)
        return "moved into the lead"
    }

    // ----------------------------------------------------------------- timing

    fun setTime(doc: WDoc, idx: Int, voice: Int, syl: Int,
                start: Double? = null, end: Double? = null): String? {
        val g = doc.at(idx, voice) ?: return null
        if (syl !in g.syls.indices) return null
        val s = g.syls[syl]
        if (start != null) {
            s.start = maxOf(0.0, start)
            if (s.end == null || s.end!! < s.start!!) s.end = s.start
        }
        if (end != null) s.end = maxOf(end, s.start ?: 0.0)
        return "timed"
    }

    /**
     * Stamp the syllables crossed between two moments of one drag. [to] is left
     * OPEN: it starts at [tTo] and ends there too, until the drag crosses out.
     */
    fun sweep(doc: WDoc, idx: Int, voice: Int, from: Int, to: Int,
              tFrom: Double, tTo: Double): String? {
        val g = doc.at(idx, voice) ?: return null
        if (from !in g.syls.indices || to !in g.syls.indices) return null
        if (to <= from) return null
        val n = to - from
        val span = maxOf(0.0, tTo - tFrom)
        for (j in 1..n) {
            val at = tFrom + span * j / n
            setTime(doc, idx, voice, from + j - 1, null, at)
            setTime(doc, idx, voice, from + j, at, at)
        }
        return "timed"
    }

    /** Forget the times of named syllables, leaving the rest of the row alone. */
    fun untime(doc: WDoc, idx: Int, voice: Int, syls: List<Int>): String? {
        val g = doc.at(idx, voice) ?: return null
        var hit = 0
        for (k in syls) if (k in g.syls.indices) {
            g.syls[k].start = null
            g.syls[k].end = null
            hit++
        }
        return if (hit > 0) "cleared" else null
    }

    private fun groupsOf(ln: WLine, voice: Int?): List<WGroup> = when {
        voice == null -> ln.groups()
        voice < ln.groups().size -> listOf(ln.groups()[voice])
        else -> emptyList()
    }

    /** Move lines in time, syllables and all; a (line, voice) moves ONE voice. */
    fun shift(doc: WDoc, rows: List<Row>, delta: Double): String? {
        var hit = 0
        for (r in rows) {
            if (r.line !in doc.lines.indices) continue
            val ln = doc.lines[r.line]
            for (g in groupsOf(ln, r.voice)) for (s in g.syls) if (s.timed) {
                s.start = maxOf(0.0, s.start!! + delta)
                s.end?.let { s.end = maxOf(0.0, it + delta) }
                hit++
            }
            if (r.voice == null || r.voice == 0) {
                ln.start?.let { ln.start = maxOf(0.0, it + delta) }
                ln.end?.let { ln.end = maxOf(0.0, it + delta) }
            }
        }
        return if (hit > 0) String.format(Locale.ROOT, "%+.2fs", delta) else null
    }

    /** Share a line's span out evenly over its syllables, by letters. */
    fun spread(doc: WDoc, idx: Int, voice: Int = 0): String? {
        val g = doc.at(idx, voice)
        val ln = doc.lines.getOrNull(idx)
        if (g == null || g.syls.isEmpty() || ln == null) return null
        var (a, b) = g.span()
        if (a == null) { a = ln.start; b = ln.end }
        if (a == null || b == null || b <= a) return null
        val weights = g.syls.map { maxOf(it.text.length, 1) }
        val total = weights.sum()
        var at: Double = a
        for ((s, w) in g.syls.zip(weights)) {
            s.start = at
            at += (b - a) * w / total
            s.end = at
        }
        g.syls.last().end = b
        return "spread ${g.syls.size} syllables"
    }

    /** Forget times. A whole row clears the line; a voice clears that voice only. */
    fun clearTimes(doc: WDoc, rows: List<Row>): String? {
        var hit = 0
        for (r in rows) {
            if (r.line !in doc.lines.indices) continue
            val ln = doc.lines[r.line]
            for (g in groupsOf(ln, r.voice)) for (s in g.syls) {
                s.start = null; s.end = null
                hit++
            }
            if (r.voice == null || r.voice == 0) { ln.start = null; ln.end = null }
        }
        return if (hit > 0) "cleared $hit syllable(s)" else null
    }

    /** Stop every LEAD line before the next one starts; ad-libs ring on. */
    fun snapLineEnds(doc: WDoc): String? {
        var hit = 0
        for (i in 0 until doc.lines.size - 1) {
            val ln = doc.lines[i]
            val (a, b) = ln.lead.span()
            val nxt = doc.lines[i + 1].lead.span().first ?: doc.lines[i + 1].start
            if (a == null || b == null || nxt == null || nxt <= a || b <= nxt) continue
            for (s in ln.lead.syls) {
                if (s.end != null && s.end!! > nxt) {
                    s.end = maxOf(s.start ?: nxt, nxt)
                    hit++
                }
            }
            if (ln.end != null && ln.end!! > nxt) ln.end = nxt
        }
        return if (hit > 0) "pulled $hit ending(s) back" else null
    }

    // ------------------------------------------------------------------ chips

    /** A new untimed syllable at position [at], its own word. */
    fun insertSyllable(doc: WDoc, idx: Int, voice: Int, at: Int, text: String = "word"): String? {
        val g = doc.at(idx, voice) ?: return null
        if (text.isBlank()) return null
        val to = at.coerceIn(0, g.syls.size)
        if (to > 0) g.syls[to - 1].part = false
        g.syls.add(to, WSyl(text.trim()))
        tidy(g)
        return "inserted ${text.trim()}"
    }

    /** Remove syllables lo..hi (inclusive); an emptied voice goes with them. */
    fun deleteSyllables(doc: WDoc, idx: Int, voice: Int, lo: Int, hi: Int): String? {
        val g = doc.at(idx, voice) ?: return null
        if (!(0 <= lo && lo <= hi && hi < g.syls.size)) return null
        val gone = hi - lo + 1
        // Taking the last syllable off a word leaves the one before it ending
        // the word, or what is left of it runs straight on into the next one.
        if (lo > 0 && !g.syls[hi].part) g.syls[lo - 1].part = false
        g.syls.subList(lo, hi + 1).clear()
        tidy(g)
        val ln = doc.lines[idx]
        if (g.syls.isEmpty()) {
            if (voice != 0 && voice - 1 < ln.bg.size) ln.bg.removeAt(voice - 1)
            else if (ln.bg.isNotEmpty()) ln.lead = ln.bg.removeAt(0)
            if (ln.lead.syls.isEmpty() && ln.bg.isEmpty()) {
                doc.lines.removeAt(idx)
                return "deleted $gone syllable(s) and the line with them"
            }
        }
        return "deleted $gone syllable(s)"
    }

    /** Send a word to the end of the line above, or the start of the one below. */
    fun moveWord(doc: WDoc, idx: Int, voice: Int, word: Int, delta: Int): String? {
        if (idx !in doc.lines.indices || (delta != -1 && delta != 1)) return null
        val to = idx + delta
        if (to !in doc.lines.indices) return null
        val g = doc.at(idx, voice) ?: return null
        val runs = g.words()
        if (word !in runs.indices) return null
        val run = runs[word]
        val moving = g.syls.subList(run[0], run.last() + 1).toList()
        g.syls.subList(run[0], run.last() + 1).clear()
        tidy(g)
        val dest = doc.lines[to].lead
        if (delta < 0) dest.syls.addAll(moving) else dest.syls.addAll(0, moving)
        tidy(dest)
        if (g.syls.isEmpty() && voice == 0 && doc.lines[idx].bg.isEmpty()) {
            doc.lines.removeAt(idx)
            return "moved the last word out, and the line with it"
        }
        return "moved ${moving.joinToString("") { it.text }} to line ${to + 1}"
    }

    // ---------------------------------------------------------- moving things

    /** Move the selected lines so the first of them lands at [to]. */
    fun reorderLines(doc: WDoc, indices: List<Int>, to: Int): String? {
        val idx = indices.filter { it in doc.lines.indices }.toSortedSet().toList()
        if (idx.isEmpty() || to !in 0..doc.lines.size) return null
        val picked = idx.map { doc.lines[it] }
        val set = idx.toSet()
        val rest = doc.lines.filterIndexed { j, _ -> j !in set }
        val at = (to - idx.count { it < to }).coerceIn(0, rest.size)
        val next = rest.subList(0, at) + picked + rest.subList(at, rest.size)
        if (next.indices.all { next[it] === doc.lines[it] }) return null
        doc.lines = next.toMutableList()
        return "moved ${picked.size} line(s)"
    }

    /** Move a backing voice to another line, or to another place on this one. */
    fun moveBacking(doc: WDoc, line: Int, voice: Int, toLine: Int, at: Int? = null): String? {
        if (line !in doc.lines.indices || voice < 1) return null
        val ln = doc.lines[line]
        val k = voice - 1
        if (k >= ln.bg.size || toLine !in doc.lines.indices) return null
        val g = ln.bg.removeAt(k)
        val dest = doc.lines[toLine]
        val to = at?.coerceIn(0, dest.bg.size) ?: dest.bg.size
        dest.bg.add(to, g)
        var said = if (toLine == line) "reordered the backing vocals" else "moved it to line ${toLine + 1}"
        if (ln.lead.syls.isEmpty() && ln.bg.isEmpty() && line != toLine) {
            doc.lines.removeAt(line)
            said += ", and the line it left was empty"
        }
        return said
    }

    /** Give a backing voice a line of its own, still a backing voice. */
    fun splitOffBacking(doc: WDoc, line: Int, voice: Int): String? {
        if (line !in doc.lines.indices || voice < 1) return null
        val ln = doc.lines[line]
        val k = voice - 1
        if (k >= ln.bg.size) return null
        val g = ln.bg.removeAt(k)
        val made = WLine(WGroup(), listOf(g), ln.agent)
        g.span().let { made.start = it.first; made.end = it.second }
        doc.lines.add(if (g.leadIn) line else line + 1, made)
        return "gave the backing vocal its own line"
    }

    /** Make a backing voice an ordinary line of its own. */
    fun adlibToLine(doc: WDoc, line: Int, voice: Int): String? {
        if (line !in doc.lines.indices || voice < 1) return null
        val ln = doc.lines[line]
        val k = voice - 1
        if (k >= ln.bg.size) return null
        val g = ln.bg.removeAt(k)
        g.leadIn = false
        val made = WLine(tidy(g), emptyList(), ln.agent)
        made.span().let { made.start = it.first; made.end = it.second }
        val leadAt = ln.lead.span().first
        val at = if (made.start != null && (leadAt == null || made.start!! < leadAt)) line else line + 1
        doc.lines.add(at, made)
        if (ln.lead.syls.isEmpty() && ln.bg.isEmpty()) {
            doc.lines.removeAt(if (at > line) line else line + 1)
            return "made it a line of its own"
        }
        return "made it an ordinary line"
    }

    /** Cut one backing voice into several, wherever it is punctuated. */
    fun splitBackingOn(doc: WDoc, line: Int, voice: Int, sep: String = ";"): String? {
        if (line !in doc.lines.indices || voice < 1) return null
        val ln = doc.lines[line]
        val k = voice - 1
        if (k >= ln.bg.size) return null
        val g = ln.bg[k]
        val runs = mutableListOf<MutableList<WSyl>>()
        var cur = mutableListOf<WSyl>()
        for (syl in g.syls) {
            var text = syl.text
            val cut = sep in text
            if (cut) text = text.replace(sep, "").trimEnd()
            if (text.isNotEmpty()) cur.add(WSyl(text, syl.start, syl.end, syl.part, syl.roman))
            if (cut && cur.isNotEmpty()) {
                cur.last().part = false
                runs.add(cur)
                cur = mutableListOf()
            }
        }
        if (cur.isNotEmpty()) runs.add(cur)
        if (runs.size < 2) return null
        val made = runs.map { tidy(WGroup(it, g.leadIn)) }.filter { it.syls.isNotEmpty() }
        if (made.size < 2) return null
        ln.bg.replace(k, k + 1, made)
        return "split it into ${made.size} backing vocals"
    }

    /** Make a whole line into a backing voice of another line. */
    fun toBacking(doc: WDoc, line: Int, voice: Int, toLine: Int): String? {
        if (line !in doc.lines.indices || toLine !in doc.lines.indices) return null
        if (line == toLine || voice != 0) return null
        val ln = doc.lines[line]
        if (ln.lead.syls.isEmpty()) return null
        val g = ln.lead
        val a = g.span().first
        val dest = doc.lines[toLine]
        val b = dest.lead.span().first
        g.leadIn = a != null && b != null && a < b
        dest.bg.add(g)
        dest.bg.addAll(ln.bg)
        doc.lines.removeAt(line)
        return "made it a backing vocal of line ${toLine + (if (toLine < line) 0 else -1) + 1}"
    }

    // ------------------------------------------ the same, over a row selection

    private fun rowsNow(doc: WDoc, rows: List<Row>): List<Pair<WLine, WGroup>> {
        val out = mutableListOf<Pair<WLine, WGroup>>()
        for (r in rows) {
            if (r.line !in doc.lines.indices) continue
            val ln = doc.lines[r.line]
            val got = ln.groups()
            val v = r.voice ?: 0
            if (v in got.indices) out.add(ln to got[v])
        }
        return out
    }

    /** Where a remembered row sits NOW, or null if it has gone. */
    private fun where(doc: WDoc, ln: WLine, g: WGroup): Pair<Int, Int>? {
        for ((i, other) in doc.lines.withIndex()) {
            if (other === ln) {
                for ((v, grp) in other.groups().withIndex()) if (grp === g) return i to v
                return null
            }
        }
        return null
    }

    fun spreadRows(doc: WDoc, rows: List<Row>): String? {
        var done = 0
        for (r in rows) if (spread(doc, r.line, r.voice ?: 0) != null) done++
        return if (done > 0) "spread $done row(s)" else null
    }

    /** Run each unbroken stretch of the selected lines together. */
    fun mergeRuns(doc: WDoc, lines: List<Int>): String? {
        val idx = lines.filter { it in doc.lines.indices }.toSortedSet()
        val runs = mutableListOf<MutableList<Int>>()
        for (i in idx) {
            if (runs.isNotEmpty() && runs.last().last() == i - 1) runs.last().add(i)
            else runs.add(mutableListOf(i))
        }
        val real = runs.filter { it.size > 1 }
        if (real.isEmpty()) return null
        var done = 0
        for (run in real.reversed()) if (mergeLines(doc, run[0], run.size) != null) done += run.size
        return if (real.size == 1) "merged $done lines" else "merged $done lines into ${real.size}"
    }

    /** Move what is selected, up or down: ad-libs among their line's voices, else lines. */
    fun moveRows(doc: WDoc, rows: List<Row>, delta: Int): String? {
        val picks = rows.filter { it.line in doc.lines.indices }.map { it.line to (it.voice ?: 0) }
        if (picks.isEmpty() || delta == 0) return null
        if (picks.all { it.second != 0 }) {
            val (line, voice) = picks[0]
            return moveBacking(doc, line, voice, line, if (delta < 0) voice - 2 else voice)
        }
        return moveLines(doc, picks.map { it.first }.toSortedSet().toList(), delta)
    }

    private fun eachBacking(doc: WDoc, rows: List<Row>, op: (Int, Int) -> String?): Int {
        var done = 0
        for ((ln, g) in rowsNow(doc, rows).reversed()) {
            val at = where(doc, ln, g) ?: continue
            if (at.second == 0) continue
            if (op(at.first, at.second) != null) done++
        }
        return done
    }

    fun adlibsToLines(doc: WDoc, rows: List<Row>): String? {
        val done = eachBacking(doc, rows) { l, v -> adlibToLine(doc, l, v) }
        return if (done > 0) "made $done ad-lib(s) ordinary lines" else null
    }

    fun splitOffBackings(doc: WDoc, rows: List<Row>): String? {
        val done = eachBacking(doc, rows) { l, v -> splitOffBacking(doc, l, v) }
        return if (done > 0) "gave $done ad-lib(s) a row of their own" else null
    }

    fun splitBackingsOn(doc: WDoc, rows: List<Row>, sep: String = ";"): String? {
        val done = eachBacking(doc, rows) { l, v -> splitBackingOn(doc, l, v, sep) }
        return if (done > 0) "split $done backing vocal(s)" else null
    }

    /** Make each selected LEAD line an ad-lib of its neighbour, walked outwards. */
    fun linesToBacking(doc: WDoc, lines: List<Row>, delta: Int): String? {
        var got = rowsNow(doc, lines).filter { (ln, g) -> g === ln.lead }
        if (delta > 0) got = got.reversed()
        var done = 0
        for ((ln, g) in got) {
            val at = where(doc, ln, g) ?: continue
            if (at.second != 0) continue
            if (toBacking(doc, at.first, 0, at.first + delta) != null) done++
        }
        return if (done > 0) "made $done line(s) backing vocals" else null
    }

    /** Fold each selected line's first backing voice into its lead. */
    fun toLeads(doc: WDoc, lines: List<Row>): String? {
        var done = 0
        for ((ln, _) in rowsNow(doc, lines)) {
            val at = where(doc, ln, ln.lead) ?: continue
            if (ln.bg.isEmpty()) continue
            if (toLead(doc, at.first, 0) != null) done++
        }
        return if (done > 0) "folded $done backing vocal(s) into the lead" else null
    }

    // ------------------------------------------------------------------ words

    private fun wordSyls(doc: WDoc, line: Int, voice: Int, word: Int): Pair<WGroup?, List<Int>?> {
        val g = doc.group(line, voice) ?: return null to null
        val runs = g.words()
        return if (word in runs.indices) g to runs[word] else g to null
    }

    /**
     * Those of [lines] whose lead has words. The others are an ad-lib's own
     * row, and stay one whatever is taken out of them.
     */
    private fun withLead(doc: WDoc, lines: Collection<Int>): Set<Int> =
        lines.filter { it in doc.lines.indices && doc.lines[it].lead.syls.isNotEmpty() }.toSet()

    /**
     * Take the emptied voices off [lines], and the lines left with none; in
     * [led] ([withLead], before) the first ad-lib takes an emptied lead's place.
     */
    private fun settle(doc: WDoc, lines: Collection<Int>, led: Set<Int>) {
        for (line in lines.toSortedSet().reversed()) {
            if (line !in doc.lines.indices) continue
            val ln = doc.lines[line]
            ln.bg = ln.bg.filter { it.syls.isNotEmpty() }.toMutableList()
            if (ln.lead.syls.isEmpty() && ln.bg.isNotEmpty()) {
                if (line !in led) continue
                ln.lead = ln.bg[0]
                ln.bg = ln.bg.drop(1).toMutableList()
            } else if (ln.lead.syls.isEmpty() && ln.bg.isEmpty()) {
                doc.lines.removeAt(line)
            }
        }
    }

    private val backToFront = compareBy<Pick>({ -it.line }, { -it.voice }, { -it.word })

    /** Remove whole words, wherever they are; an emptied voice or line goes too. */
    fun deleteWords(doc: WDoc, picks: List<Pick>): String? {
        val want = picks.toSet().sortedWith(backToFront)
        val led = withLead(doc, want.map { it.line })
        var gone = 0
        for (p in want) {
            val (g, run) = wordSyls(doc, p.line, p.voice, p.word)
            if (g == null || run.isNullOrEmpty()) continue
            g.syls.subList(run[0], run.last() + 1).clear()
            tidy(g)
            gone++
        }
        settle(doc, want.map { it.line }, led)
        return if (gone > 0) "deleted $gone word(s)" else null
    }

    /** Move whole words to a place among another group's words, times and all. */
    fun moveWords(doc: WDoc, picks: List<Pick>, toLine: Int, toVoice: Int, at: Int): String? {
        val want = picks.toSet().sortedWith(compareBy({ it.line }, { it.voice }, { it.word }))
        val dest = doc.group(toLine, toVoice)
        if (dest == null || want.isEmpty()) return null
        val touched = want.map { it.line } + toLine
        val led = withLead(doc, touched)
        val runs = dest.words()
        val to = at.coerceIn(0, runs.size)
        var anchor = if (to < runs.size) runs[to][0] else dest.syls.size
        val taken = mutableListOf<List<WSyl>>()
        for (p in want.sortedWith(backToFront)) {
            val (g, run) = wordSyls(doc, p.line, p.voice, p.word)
            if (g == null || run.isNullOrEmpty()) continue
            if (g === dest && run[0] < anchor) anchor -= run.size
            taken.add(0, g.syls.subList(run[0], run.last() + 1).toList())
            g.syls.subList(run[0], run.last() + 1).clear()
            tidy(g)
        }
        if (taken.isEmpty()) return null
        val flat = taken.flatten()
        for (s in flat) s.part = true
        for (run in taken) run.last().part = false
        dest.syls.addAll(anchor, flat)
        tidy(dest)
        settle(doc, touched, led)
        return "moved ${taken.size} word(s)"
    }

    // ------------------------------------------------------ closing small holes

    const val MAX_GAP = 0.35

    private fun scope(doc: WDoc, rows: List<Row>): List<WGroup> {
        val out = mutableListOf<WGroup>()
        for (r in rows) {
            if (r.line !in doc.lines.indices) continue
            for ((v, g) in doc.lines[r.line].groups().withIndex()) {
                if (r.voice == null || v == r.voice) out.add(g)
            }
        }
        return out
    }

    /** Close the small holes between words; leave the rests alone. */
    fun fillGaps(doc: WDoc, rows: List<Row>, maxGap: Double = MAX_GAP): String? {
        var closed = 0
        for (g in scope(doc, rows)) {
            val runs = g.words().filter { g.syls[it[0]].timed }
            for (n in 0 until runs.size - 1) {
                val a = g.syls[runs[n].last()]
                val b = g.syls[runs[n + 1][0]]
                if (a.end == null || b.start == null) continue
                val gap = b.start!! - a.end!!
                if (gap > 1e-6 && gap <= maxGap) {
                    a.end = b.start
                    closed++
                }
            }
        }
        return if (closed > 0) String.format(Locale.ROOT, "closed %d gap(s) under %.2fs", closed, maxGap) else null
    }
}
