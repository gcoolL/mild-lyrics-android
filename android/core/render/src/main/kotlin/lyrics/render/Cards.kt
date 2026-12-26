package lyrics.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A card per line, the whole song's worth, scrolling past the window.
 *
 * Ported from `Cards` in `aligner/renderers.py`. Every card takes a tap, over
 * the whole of its rounded rectangle rather than over the text alone -- the
 * card is what the reader is aiming at.
 *
 * This drew three cards and pinned them: the line being sung and one either
 * side, moving past a window that never scrolled. Three cards is all the song
 * a reader can have, and there was no way to look ahead or back. It lays the
 * whole document out now and lets the column scroll like the stack does.
 *
 * An ad-lib is set smaller on a card inset from its line's, so the two read as
 * one thing written together rather than as two lines of the song.
 */
class Cards(v: View) : Pinned(v) {

    override val name = "cards"
    override val scrolls = true

    /** How far an ad-lib's card is pulled in from its line's. */
    private val inset = 0.10f

    private val plate = Paint().apply { isAntiAlias = true; style = Paint.Style.FILL }

    private var shapeKey: Any? = null
    private val shapes = HashMap<Int, List<List<Stamped>>>()

    /**
     * This renderer's wrapped rows for a line, kept between frames.
     *
     * Cards lays out the whole document rather than the two lines around the
     * clock, and wrapping every line of it on every frame is not free.
     */
    private fun rows(i: Int, fm: Face, width: Float): List<List<Stamped>> {
        val key = listOf(System.identityHashCode(v.lines), v.lines.size, v.periodic,
                         width.toInt(), v.lyricPx, v.align)
        if (key != shapeKey) { shapeKey = key; shapes.clear() }
        return shapes.getOrPut(i) { rowsOf(v.lines[i], fm, width) }
    }

    /** Opacity multiplier by vertical distance from the focus band. */
    private fun vfade(y: Float): Float {
        val h = max(1, v.height).toFloat()
        val d = abs(y - h * 0.40f) / (h * 0.62f)
        if (d <= 0.35f) return 1f
        val t = min(1f, (d - 0.35f) / 0.65f)
        val f = max(0f, 1f - t * t * (3 - 2 * t))
        return if (f < 0.62f) f + (0.62f - f) * v.browse else f
    }

    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        clearMarks()
        val live = liveNow()
        val fm = v.faceAt(v.lyricPx)
        val small = v.faceAt(v.lyricPx * 0.66f)
        val pad = fm.height() * 0.55f
        val gap = fm.height() * 0.5f * v.lineSpacing

        val top = v.anchor()
        var y = top - v.scroll
        // A document with no clock is every card at rest rather than every
        // card dimmed as un-sung, which is what it used to be.
        val still = !v.synced
        // Nearby lines shown: cards counted (ad-libs ride with their line) from
        // the one the column is on, the stack's hard edge; all of them while
        // the column is browsed (the desktop's Cards, 2026-12-13).
        val band = v.focus
        val here = v.focusIdx.takeIf {
            band > 0 && v.synced && live.isNotEmpty() && v.browse < 0.5f && it in v.lines.indices }
        val rank = IntArray(v.lines.size)
        if (here != null) {
            var r = -1
            for ((k, ln) in v.lines.withIndex()) {
                if (!(ln.background || ln.credits.isNotEmpty())) r++
                rank[k] = max(0, r)
            }
        }
        for (i in v.lines.indices) {
            val ln = v.lines[i]
            if (!singable(i)) {
                val step = v.creditFace().height() * 1.4f
                val ch = step * (creditRows(ln.credits, v.creditFace(), width).size + 1)
                val at0 = pinCredits(v, y, ch, height)
                if (at0 + ch > -gap && at0 < height + gap) drawCredits(c, v, ln, x0, at0 + step, width, "center")
                mark(i, y, ch, x0, width, v.scroll)
                y += ch + gap
                continue
            }
            val bg = ln.background
            val f = if (bg) small else fm
            val pull = if (bg) width * inset else 0f
            val cx = x0 + pull
            val cw = width - pull * 2
            val rws = rows(i, f, cw - pad * 2)
            val h = blockH(ln, rws, f, cw - pad * 2) + pad * 2
            var act = actOf(i, live)
            var hush = 1f
            if (here != null) {
                val far = abs(rank[i] - rank[here])
                if (far > band + 1) hush = 0f
                else if (far == band + 1) { hush = 0.35f; act = 0f }
            }
            if (hush > 0f && y > -h - gap && y < height + gap) {
                val dist = vfade(y + h / 2)
                val lit = if (still) 1.0f else act
                val fade = (0.38f + 0.62f * lit) * dist
                if (ln.dots) {
                    drawDots(c, ln, f, cx + pad, y + pad, cw - pad * 2, at,
                             act, fade * 0.9f)
                } else {
                    plate.color = (((14 + 16 * lit) * dist * hush).toInt()
                        .coerceIn(0, 255) shl 24) or 0x00FFFFFF
                    c.drawRoundRect(RectF(cx, y, cx + cw, y + h),
                                    pad * 0.7f, pad * 0.7f, plate)
                    drawBlock(c, ln, rws, f, cx + pad, cw - pad * 2, y + pad,
                              at, act, (if (still) 0.82f else 0.34f) * fade * hush)
                }
            }
            mark(i, y, h, cx, cw, v.scroll)
            y += h + gap
        }
        tookHeight(y + v.scroll - top)
    }
}
