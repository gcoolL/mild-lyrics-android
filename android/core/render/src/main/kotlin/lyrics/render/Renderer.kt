package lyrics.render

import android.graphics.Canvas

/**
 * How the lyric column is drawn.
 *
 * Ported from the contract at the top of `aligner/renderers.py`. A renderer
 * owns the lyric column and nothing else. The background, the cover panel, the
 * header and every overlay belong to the screen around it.
 *
 * Two things every renderer must leave behind, because the rest of the screen
 * reads them and there is no default that works:
 *
 *  * [lineRects] -- one per line drawn, `top` in CONTENT space, which is screen
 *    y plus [scroll]. The scroll aims at it and a tap is turned into a seek
 *    through it. A renderer that pins its lines keeps `scroll` at 0, and then
 *    content space and screen space are the same thing.
 *  * [contentH] -- how tall the column came out, for the scroll clamp. Pinned
 *    renderers leave it 0.
 *
 * One thing a renderer may say about itself: [stacked], whether its lines are
 * laid out at the screen's own lyric size. The stack is; the pinned ones are
 * not. It is not about drawing -- it is about whether anything OUTSIDE the
 * column can work out where a word ended up.
 */
abstract class Renderer {

    /** The name the reader picks it by. */
    abstract val name: String

    /** Whether its lines are laid out at the screen's own lyric size. */
    open val stacked: Boolean = false

    /** Whether the column scrolls at all. */
    open val scrolls: Boolean = true

    /**
     * Whether a word takes the sung colour whole rather than filling.
     *
     * The fill is what a word-timed document is FOR, so this is off by
     * default; `snap` is the renderer that turns it off and says so in its
     * name.
     */
    open val snap: Boolean = false

    /**
     * Whether a renderer that moves its own column looks away under Lost
     * scrolling (see [Troll.shift]). One that scrolls is moved by the screen.
     */
    open val hunts: Boolean = false

    /** What the Troll page keeps between frames. */
    val troll = Troll()

    /**
     * Where to draw a credit block whose own top is [y]: there, unless Pin
     * credits is on and that is past the screen's edge, then at the edge.
     * Once the lyrics end (or before they start, on top) its own place is
     * inside and wins, so it settles where it would have been unpinned.
     */
    protected fun pinCredits(v: View, y: Float, h: Float, height: Int): Float {
        if (height <= 0 || !v.creditsPin) return y
        val inset = height * PIN_INSET
        // The page under a reader's finger is moved whole; the edge is not.
        val seen = y + v.pinnedShift
        return (if (v.creditsTop) kotlin.math.max(seen, inset) else kotlin.math.min(seen, height - inset - h)) - v.pinnedShift
    }

    /**
     * The footer under the last line, its first baseline at [y].
     *
     * Dim and unanimated -- it is not part of the song and should never look
     * like the next thing to be sung. The songwriters are the song's own
     * credit and are drawn brighter than the rest, however many lines of them
     * there are.
     */
    protected fun drawCredits(c: Canvas, v: View, ln: Line, x0: Float, y: Float, width: Float, align: String) {
        val cfm = v.creditFace()
        val paint = cfm.paint
        val was = paint.color
        paint.shader = null
        var ry = y
        for ((row, part) in creditRows(ln.credits, cfm, width)) {
            val alpha = if (part == 0) 120 else 88
            paint.color = (alpha shl 24) or 0x00EAEAEA
            val w = cfm.advance(row)
            val x = when (align) {
                "center" -> x0 + (width - w) / 2
                "right" -> x0 + width - w
                else -> x0
            }
            c.drawText(row, x, ry, paint)
            drawCreditLinks(c, row, part, x, ry, cfm, alpha, v.creditLinks, v.creditHot)
            drawCreditFaces(c, row, x, ry, cfm, v.creditFaces)
            ry += cfm.height() * 1.4f
        }
        paint.color = was
    }

    /** Where each line was drawn, in content space. */
    var lineRects: List<LineRect> = emptyList()
        protected set

    /** Publish a line's box so a tap on it seeks there. */
    protected fun mark(i: Int, top: Float, h: Float, x0: Float, width: Float,
                       scroll: Float) {
        // In the space the stack publishes in: screen y plus the scroll, which
        // is 0 for everything that pins its lines. `lineAt` subtracts the
        // anchor from the tap and from the box alike, so it cancels and must
        // not be added in here.
        lineRects = lineRects + LineRect(i, top + scroll, h, x0, x0 + width)
    }

    /** The same, for a renderer that already has both edges of the box. */
    protected fun markAt(i: Int, top: Float, h: Float, lo: Float, hi: Float) {
        lineRects = lineRects + LineRect(i, top, h, lo, hi)
    }

    /** Start a frame's worth of boxes. */
    protected fun clearMarks() { lineRects = emptyList() }

    /** How tall this frame's column came out. */
    protected fun tookHeight(h: Float) { contentH = h }

    /** How tall the column came out. */
    var contentH: Float = 0f
        protected set

    abstract fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double)

    /**
     * Which line a tap at ([px], [py]) landed on, or -1.
     *
     * Ported from `line_at` in `aligner/lyrics_gui.py`. Screen y is taken back
     * into content space, and both sides have the anchor subtracted -- which
     * is what lets a renderer that PINS its lines, and keeps the scroll at 0,
     * use this unchanged.
     *
     * The horizontal test is against the line's own ink, widened by half a
     * line height either side, and not against the column: a tap in the empty
     * half of a short line is a tap on the background, and the reader who
     * meant to seek aimed at words.
     *
     * A line with no stamp is never the answer, because there is nowhere to
     * seek to.
     */
    fun lineAt(px: Float, py: Float, scroll: Float, anchor: Float,
               timed: (Int) -> Boolean): Int {
        val y = py + scroll - anchor
        for (r in lineRects) {
            val base = r.top - anchor
            if (y in base..(base + r.h) && px in r.lo..r.hi && timed(r.i)) return r.i
        }
        return -1
    }

    /**
     * What line [i] was last drawn scaled by, about its own centre.
     *
     * 1.0 unless a renderer says otherwise. A renderer that scales a line has
     * to answer here, because anything marking the line puts its marks where
     * the LAYOUT says the words are and nothing else can tell it the ink moved.
     */
    open fun lineScale(i: Int): Float = 1.0f

    companion object {
        /** Pinned credits stand this share of the height off the edge. */
        const val PIN_INSET = 0.08f

        /**
         * Put the canvas under line [i]'s scale. The caller has saved.
         *
         * Written once and called from both sides -- the renderer drawing the
         * line and whatever marks it -- because the two have to agree about
         * the CENTRE to the pixel, or the marks sit off the words by a
         * fraction that grows with the distance from it.
         */
        fun scaleAbout(c: Canvas, s: Float, x0: Float, width: Float,
                       y: Float, h: Float, cx: Float = x0 + width * 0.5f) {
            val cy = y + h * 0.5f
            c.translate(cx, cy)
            c.scale(s, s)
            c.translate(-cx, -cy)
        }

        /**
         * A wrapped row's fragments, grouped back into the words they spell.
         *
         * The wrapping drops the flag that said which fragments belonged
         * together, but leaves the mark that matters: the last fragment of a
         * word is the one carrying the trailing space. So a word is the run up
         * to and including the next fragment that ends in one.
         *
         * A TRAILING HYPHEN ends a run too, and that is the whole difference
         * between two shapes that reach here looking identical -- both are
         * fragments joined with no space between them, and they are not the
         * same thing at all:
         *
         *  * "wor" + "ry,", "a" + "po" + "lo" + "gize" -- one written word,
         *    cut up because the timing needed it. Nothing in the text says
         *    where the pieces meet, and a word whose halves rise at their own
         *    speeds tears in two.
         *  * "fuck-" five times, "F-" "R-" "I-" "E-" "N-" "D-" "S" -- a
         *    stutter or a spell-out. Each piece is a whole utterance with a
         *    boundary somebody PRINTED, and the voice arrives at each one
         *    separately. Grouped into one word they rise as a single slab.
         *
         * The hyphen is the discriminator because it is ink. Measured across
         * this collection the two never overlap: of 279 hyphen-joined runs not
         * one is a mid-word split, and of 1356 plain ones not one carries a
         * hyphen. The dashes are deliberately not included -- an en or em dash
         * between words is punctuation and comes with its own spaces.
         */
        fun wordsOf(row: List<Stamped>): List<List<Pair<Int, Stamped>>> {
            val out = mutableListOf<List<Pair<Int, Stamped>>>()
            var run = mutableListOf<Pair<Int, Stamped>>()
            for ((k, frag) in row.withIndex()) {
                run.add(k to frag)
                val txt = frag.text
                if (txt.endsWith(" ") ||
                    txt.trimEnd().let { it.endsWith("-") || it.endsWith("‐") ||
                                        it.endsWith("‑") }) {
                    out.add(run); run = mutableListOf()
                }
            }
            if (run.isNotEmpty()) out.add(run)
            return out
        }

        /**
         * How long the word was SUNG, which is not how long it lasted.
         *
         * A word dated from its first start to its last end includes whatever
         * silence a source left between its syllables, and a gate asking "was
         * this held" has to be asking about the singing.
         */
        fun voicedOf(run: List<Pair<Int, Stamped>>): Double? {
            var total = 0.0
            var any = false
            for ((_, f) in run) {
                val s = f.start ?: continue
                val e = f.end ?: continue
                if (e > s) { total += e - s; any = true }
            }
            return if (any) total else null
        }

        /** When a word starts and stops, out of the syllables that spell it. */
        fun spanOf(run: List<Pair<Int, Stamped>>): Pair<Double?, Double?> =
            run.mapNotNull { it.second.start }.minOrNull() to
                run.mapNotNull { it.second.end }.maxOrNull()
    }
}

/** Every renderer there is, in the order the desktop lists them. */
val RENDER_MODES: List<String> =
    listOf("flow", "amll", "snap", "spotlight", "karaoke", "word", "cards", "spicy", "braccato")

/** One by name, or the stack where the name is not one. */
/**
 * Every renderer, in the order the desktop lists them.
 *
 * `flow` first because it is the default; the rest as `RENDERERS` has them.
 * One list, so a picker cannot offer a name [rendererNamed] does not know.
 */
val RENDERERS: List<String> =
    listOf("flow", "amll", "snap", "spotlight", "karaoke", "word", "cards", "spicy", "braccato")

fun rendererNamed(name: String, v: View): Renderer = when (name) {
    "amll" -> Amll(v)
    "snap" -> Snap(v)
    "spotlight" -> Spotlight(v)
    "karaoke" -> Karaoke(v)
    "word" -> Word(v)
    "cards" -> Cards(v)
    "spicy" -> Spicy(v)
    "braccato" -> Braccato(v)
    else -> Flow(v)
}

/** One line's box, in content space. */
data class LineRect(val i: Int, val top: Float, val h: Float,
                    val lo: Float, val hi: Float)
