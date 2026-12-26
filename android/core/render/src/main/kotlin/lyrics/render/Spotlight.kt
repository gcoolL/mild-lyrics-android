package lyrics.render

import android.graphics.Canvas

/**
 * The line being sung, alone and large, between the two either side of it.
 *
 * Ported from `Spotlight` in `aligner/renderers.py`. Nothing moves up the
 * window: a line arrives where the last one was and the two cross-fade.
 *
 * That fade is on a clock of this renderer's own, and not on the activations
 * the view eases, because those say what is SOUNDING. A line whose last word
 * is held under the start of the next one goes on sounding through it, and
 * every line written that way -- a trade, a chorus with a tail, anything with
 * an ad-lib in it -- was drawn at full strength straight through its
 * replacement for as long as the document said it lasted. Lines here are
 * stacked in one place, so what that reads as is not a line leaving: it is two
 * lyrics printed over each other.
 *
 * The neighbours are set small and dim, and hung off the top and bottom of
 * whatever the middle line actually came out to be rather than off a guess at
 * how tall one line is -- a couplet that wraps to three rows would otherwise
 * be printed through.
 */
class Spotlight(v: View) : Pinned(v) {

    override val name = "spotlight"

    /** How long a line has to get out of the way of its replacement. */
    private val fade = 0.22

    private var cur: Int? = null
    private val gone = HashMap<Int, Double>()

    override fun forget() { cur = null; gone.clear() }

    /**
     * How much is left of the line on its way out.
     *
     * One at a time, and always the last one there was. A drag along the
     * progress bar changes the line under the clock on every frame, and a fade
     * that kept all of them had a second of song dissolving on top of itself.
     */
    private fun leaving(now: Int?): Map<Int, Float> {
        val t = v.now
        if (now != null && now != cur) {
            gone.clear()
            cur?.let { gone[it] = t }
            cur = now
        }
        val out = HashMap<Int, Float>()
        for ((i, at) in gone.toList()) {
            val f = 1.0 - (t - at) / fade
            if (f <= 0.02 || i == now) gone.remove(i)
            else out[i] = (f * f * (3.0 - 2.0 * f)).toFloat()
        }
        return out
    }

    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        if (staticPage(c, x0, width, height, at)) return
        clearMarks()
        tookHeight(0f)
        val (now, nxt) = current(at)
        val prv = before(now)
        val live = liveNow()
        val big = v.faceAt(v.lyricPx * 1.5f)
        val small = v.faceAt(v.lyricPx * 0.62f)
        val out = leaving(now)

        var head = height * 0.46f
        var foot = head
        // The leaving lines first, faintest first, then the one being sung.
        val order = out.keys.sortedBy { out[it] } + listOfNotNull(now)
        for (i in order) {
            val ln = v.lines[i]
            val act = if (i == now) 1.0f else out[i] ?: 0f
            if (ln.dots) {
                drawDots(c, ln, big, x0, height * 0.42f, width, at, act, act * 0.9f)
                continue
            }
            val rows = rowsOf(ln, big, width)
            val h = blockH(ln, rows, big, width)
            val top = height * 0.46f - h / 2
            drawBlock(c, ln, rows, big, x0, width, top, at, act, act * 0.34f)
            if (i == now) {
                head = top
                foot = top + h
                mark(i, top, h, x0, width, v.scroll)
            }
        }
        val mid = now ?: return
        foot += drawAdlibs(c, mid, live, small, x0, width, foot, at)
        var under = foot
        for ((i, below) in listOf(prv to false, nxt to true)) {
            if (i == null || v.lines[i].dots) continue
            val rows = rowsOf(v.lines[i], small, width)
            val h = blockH(v.lines[i], rows, small, width)
            val top = if (below) foot + small.height() * 0.9f
                      else head - small.height() * 0.9f - h
            drawBlock(c, v.lines[i], rows, small, x0, width, top, at, 0f, 0.30f)
            mark(i, top, h, x0, width, v.scroll)
            if (below) under = top + h
        }
        creditsHere(c, x0, width, under + small.height() * 0.5f, height, at)
    }
}
