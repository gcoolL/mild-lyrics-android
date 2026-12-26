package lyrics.render

import android.graphics.Canvas

/**
 * One word at a time, very large, in the middle of the window.
 *
 * Ported from `Word` in `aligner/renderers.py`. A word, not a syllable.
 * Word-timed documents are timed per syllable and the layout keeps them that
 * way -- which is what lets the fill sweep through a held note -- so the
 * syllables are put back together here and the word takes the span of the ones
 * that spell it. Otherwise a line of Apple Music TTML reads out as "you", "'",
 * "re" rather than as the words being sung.
 *
 * An ad-lib sung across the line gets a word of its own underneath, small. Two
 * voices cannot share one slot in the middle of the window: it used to take
 * whichever came first in the document and drop the other, so a chorus
 * answered by its own backing vocals came out as either the chorus or the
 * answer, never both -- and which one came down to how the source happened to
 * have written them down.
 *
 * A line with no word timing under it has nothing to take apart, so it is
 * drawn whole instead, which is why this degrades rather than going blank.
 */
class Word(v: View) : Pinned(v) {

    override val name = "word"

    /** One word and the span of the syllables that spell it. */
    private data class Said(val text: String, val start: Double, val end: Double)

    /**
     * A line's whole words, each with the span of what spells it.
     *
     * Laid out against a width nothing can wrap at, so the line comes back as
     * one row and every word in it is whole.
     */
    private fun timedWords(ln: Line, fm: Face, width: Float): List<Said> {
        val flat = rowsOf(ln, fm, width * 8)
        val out = mutableListOf<Said>()
        for (run in wordsOf(flat.firstOrNull() ?: emptyList())) {
            val (s, e) = spanOf(run)
            val txt = run.joinToString("") { it.second.text }.trim()
            if (s != null && e != null && txt.isNotEmpty()) out.add(Said(txt, s, e))
        }
        return out
    }

    /**
     * The word sounding, or the last one the clock went past.
     *
     * Never the one coming: this renderer says where the song IS.
     */
    private fun pick(said: List<Said>, pos: Double): Said? {
        var got: Said? = null
        for (w in said) {
            if (w.start <= pos) got = w
            if (w.start <= pos && pos < w.end) break
        }
        return got
    }

    /** One word, centred on [mid]. Returns where it landed. */
    private fun showWord(c: Canvas, ln: Line, word: Said, x0: Float, width: Float,
                         mid: Float, px: Float, pos: Double,
                         alpha: Float): Triple<Float, Float, Float> {
        val fm = v.faceAt(px)
        val w = fm.advance(word.text)
        val ox = x0 + (width - w) / 2
        drawRow(c, listOf(Stamped(0f, w, word.text, word.start, word.end)),
                ox, mid + fm.ascent() / 2, fm, pos, 1.0f, alpha,
                v.sungColor(ln), v.baseColor(ln), emptyMap())
        return Triple(ox, w, fm.height())
    }

    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        if (staticPage(c, x0, width, height, at)) return
        clearMarks()
        tookHeight(0f)
        val (cur, _n) = current(at)
        if (cur == null) return
        val ln = v.lines[cur]
        val fmLine = v.faceAt(v.lyricPx * 1.1f)
        if (ln.dots) {
            drawDots(c, ln, fmLine, x0, height * 0.46f, width, at, 1.0f, 0.9f)
            return
        }

        val live = liveNow()
        val timed = timedWords(ln, fmLine, width)
        if (timed.isEmpty()) {
            // Nothing to take apart -- a line-synced source, or a line the
            // document never cut up. Drawn whole rather than not at all.
            val rows = rowsOf(ln, fmLine, width)
            val h = blockH(ln, rows, fmLine, width)
            val top = height * 0.46f - h / 2
            drawBlock(c, ln, rows, fmLine, x0, width, top, at, 1.0f, 0.34f)
            mark(cur, top, h, x0, width, v.scroll)
            creditsHere(c, x0, width, top + h + fmLine.height() * 0.35f, height, at)
            return
        }

        val subs = mutableListOf<Pair<Int, Said>>()
        for (j in adlibsOf(cur)) {
            if (j !in live) continue
            val said = timedWords(v.lines[j], fmLine, width)
            (pick(said, at) ?: said.firstOrNull())?.let { subs.add(j to it) }
        }
        var big = pick(timed, at)
        var of = cur
        if (big == null && subs.isNotEmpty()) {
            val took = subs.removeAt(0)
            of = took.first
            big = took.second
        }
        if (big == null) { big = timed[0]; of = cur }

        val mid = if (subs.isEmpty()) height * 0.46f else height * 0.42f
        val (ox, w, h) = showWord(c, v.lines[of], big, x0, width, mid,
                                  v.lyricPx * 2.6f, at, 0.34f)
        mark(of, mid - h / 2, h, ox, w, v.scroll)
        val subPx = v.lyricPx * 1.15f
        val subH = v.faceAt(subPx).height()
        var y = mid + h * 0.55f
        for ((j, word) in subs) {
            val (sx, sw, _h) = showWord(c, v.lines[j], word, x0, width,
                                        y + subH / 2, subPx, at, 0.30f)
            mark(j, y, subH, sx, sw, v.scroll)
            y += subH * 1.15f
        }
        creditsHere(c, x0, width, y + subH * 0.35f, height, at)
    }
}
