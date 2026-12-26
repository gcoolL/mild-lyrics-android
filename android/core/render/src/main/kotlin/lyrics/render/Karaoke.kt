package lyrics.render

import android.graphics.Canvas
import kotlin.math.max
import kotlin.math.min

/**
 * Two lines in the middle of the window: what is being sung, and what is
 * coming.
 *
 * Ported from `Karaoke` in `aligner/renderers.py`. Which of the two bands a
 * line lands in is decided by where it is in the document and not by which
 * band is free, so a line never changes row halfway through being sung -- that
 * is the whole reason the pair alternates rather than scrolling. It counts
 * LINES THAT TAKE A BAND, though, rather than raw indices: a verse with an
 * ad-lib written into every line has its lines two apart, and alternating on
 * the index alone put every one of them in the same band.
 *
 * Ad-libs do not take a band at all. They are drawn small underneath the line
 * they hang off, which is where they are sung from -- handing them a band of
 * their own is handing them the place where the reader looks for what is
 * coming next.
 *
 * The line that has not started yet is dim, and comes up out of that dimness
 * over the couple of seconds before its turn. Being dim says "not this one";
 * getting brighter says when -- and it says it in the one thing every renderer
 * here already uses to mean now, which drawing a bar under it did not.
 */
class Karaoke(v: View) : Pinned(v) {

    override val name = "karaoke"

    /** How long before its turn a line starts coming up out of the dark. */
    private val lead = 2.0

    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        if (staticPage(c, x0, width, height, at)) return
        clearMarks()
        tookHeight(0f)
        val (cur, nxt) = current(at)
        if (cur == null) return
        val fm = v.faceAt(v.lyricPx * 0.94f)
        val small = v.faceAt(v.lyricPx * 0.58f)
        val live = liveNow()

        // One line per band, chosen by where it sits in the document.
        val slots = linkedMapOf<Int, Int>()
        for (i in listOf(cur) + live.filter { headOf(it) == it })
            slots.putIfAbsent(rank(i) % 2, i)
        if (nxt != null && slots.size < 2) slots.putIfAbsent(rank(nxt) % 2, nxt)

        val band = fm.height() * 2.6f
        val low = height * 0.5f
        val divide = fm.height() * 0.35f
        var under = low + divide
        for ((slot, i) in slots.entries.sortedBy { it.key }) {
            val ln = v.lines[i]
            val coming = i !in live
            val act = if (coming) 0f else actOf(i, live)
            val rows = rowsOf(ln, fm, width)
            val own = blockH(ln, rows, fm, width)
            val h = own + adlibsH(i, live, small, width)
            val top = if (slot != 0) max(low + (band - h) / 2, low + divide)
                      else min(low - band + (band - h) / 2, low - divide - h)
            if (ln.dots) {
                drawDots(c, ln, fm, x0, top, width, at, act,
                         if (coming) 0.20f else 0.34f)
                continue
            }
            val alpha = if (coming) 0.18f + 0.14f * runUp(ln, at) else 0.34f
            drawBlock(c, ln, rows, fm, x0, width, top, at, act, alpha)
            mark(i, top, own, x0, width, v.scroll)
            drawAdlibs(c, i, live, small, x0, width, top + own, at,
                       if (coming) 0.6f else 1.0f)
            under = max(under, top + h)
        }
        creditsHere(c, x0, width, under + small.height() * 0.7f, height, at)
    }

    /** How far into its run-up a line that has not started yet is. */
    internal fun runUp(ln: Line, pos: Double): Float {
        val s = ln.start ?: return 1.0f
        if (pos >= s) return 1.0f
        return 1.0f - ((s - pos) / lead).coerceIn(0.0, 1.0).toFloat()
    }
}
