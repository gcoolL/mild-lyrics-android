package lyrics.render

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Shared ground for the renderers that do not scroll.
 *
 * Ported from `Pinned` in `aligner/renderers.py`. The stack is a column taller
 * than the window that slides past a focus band. These are not: they show one
 * or two lines, in a place they choose, and the line being sung changes what
 * is drawn rather than where the window is looking. So the scroll stays at 0.
 *
 * They also draw every word live. The stack caches an un-sung line as a
 * pre-blurred picture because it has thirty of them on screen; two lines at a
 * size of their own would miss that cache on every frame it mattered.
 */
abstract class Pinned(protected val v: View) : Renderer() {

    override val scrolls = false

    /** The air between a line and the ad-libs written into it. */
    protected val adlibGap = 0.22f

    /**
     * Only on the static page, which is the stack's own layout.
     *
     * These renderers set their own type and lay their own rows out, so
     * nothing outside can work out where a word of theirs ended up -- which is
     * what `stacked` asks. A document with no clock is drawn by the stack
     * instead, and on that path the layout IS the stack's.
     */
    override val stacked: Boolean get() = !v.synced

    private var pageFlow: Flow? = null

    /**
     * A document with no clock, printed as a page. True if it was.
     *
     * These renderers are about WHERE THE VOICE IS. Take the clock away and
     * there is no voice to be anywhere, and what they did with that was draw
     * nothing at all -- a reader who had chosen one of these and opened a page
     * of untimed lyrics got an empty window.
     *
     * The stack knows how to print a page of text, so this hands over whole
     * rather than reimplementing a static column here.
     */
    protected fun staticPage(c: Canvas, x0: Float, width: Float, h: Int,
                             at: Double): Boolean {
        if (v.synced) return false
        val page = pageFlow ?: Flow(v).also { pageFlow = it }
        page.paint(c, x0, width, h, at)
        lineRects = page.lineRects
        tookHeight(page.contentH)
        return true
    }

    // ---- the document, sorted into lines that own a place and lines that do

    private var indexKey: Any? = null
    private var lead: Map<Int, Int> = emptyMap()
    private var extra: Map<Int, List<Int>> = emptyMap()
    private var heads: List<Int> = emptyList()
    private var ranks: Map<Int, Int> = emptyMap()

    /**
     * A line these renderers have anything to say about.
     *
     * The trailing credits block is a paragraph about the document, not a line
     * of the song -- the stack has room to put it at the end and these do not.
     */
    internal fun singable(i: Int): Boolean = v.lines[i].credits.isEmpty()

    /**
     * `group` is the item a line was written in, so a backing vocal and the
     * line it belongs to still point at each other after the flattening has
     * moved an ad-lib that opens early ahead of its own lead. What comes out
     * of that is a HEAD -- a line one of these gives a place of its own: every
     * lead line, plus an ad-lib whose lead is missing, which is the whole
     * document in a source that is nothing but backing vocals.
     */
    private fun index() {
        val key = System.identityHashCode(v.lines) to v.lines.size
        if (indexKey == key) return
        val ld = HashMap<Int, Int>()
        val ex = HashMap<Int, MutableList<Int>>()
        for ((i, ln) in v.lines.withIndex()) {
            if (!singable(i)) continue
            val g = ln.group ?: continue
            if (ln.background) ex.getOrPut(g) { mutableListOf() }.add(i)
            else ld.putIfAbsent(g, i)
        }
        val hs = v.lines.indices.filter {
            singable(it) && (!v.lines[it].background || ld[v.lines[it].group] == null)
        }
        indexKey = key
        lead = ld
        extra = ex
        heads = hs
        ranks = hs.withIndex().associate { (k, i) -> i to k }
        forget()
    }

    /**
     * The document under the renderer has been replaced.
     *
     * Anything one of these remembers between frames is remembered as a LINE
     * NUMBER, and a line number means nothing once the next song is on: at
     * best it is a different line, at worst it is past the end of a shorter
     * document.
     */
    protected open fun forget() {}

    /** The line an ad-lib hangs off, or the line itself. */
    internal fun headOf(i: Int): Int {
        index()
        val ln = v.lines[i]
        return if (ln.background) lead[ln.group] ?: i else i
    }

    /** The backing vocals written into a line, in the order they sound. */
    internal fun adlibsOf(i: Int): List<Int> {
        index()
        if (v.lines[i].background) return emptyList()
        return extra[v.lines[i].group] ?: emptyList()
    }

    /**
     * Which head this is, counting from the top of the document.
     *
     * Not the line's own index. With an ad-lib between them two lines sung one
     * after the other are two apart, and anything alternating on the index
     * alone then puts both of them in the same place.
     */
    internal fun rank(i: Int): Int { index(); return ranks[i] ?: i }

    /** Every line sounding at [pos] that these renderers can draw. */
    protected fun liveNow(): List<Int> =
        if (!v.synced) emptyList() else v.sounding.filter { singable(it) }

    /** How much of a line is on: sounding, or easing out of having been. */
    protected fun actOf(i: Int, live: List<Int>): Float =
        if (i in live) 1.0f else v.activation(i)

    /**
     * The line to build the frame around, and the head after it.
     *
     * The view's own answer to where the song is, not the first thing
     * sounding: the document stretches a line's end over its backing vocal, so
     * a renderer that drew the first live line sat on the finished one and
     * would not move on until the ad-lib let go.
     */
    internal fun current(pos: Double): Pair<Int?, Int?> {
        index()
        val live = liveNow()
        if (live.isEmpty()) return null to null
        var cur = v.focusLine(pos)
        if (cur < 0 || cur >= v.lines.size || !singable(cur)) {
            cur = live.firstOrNull { !v.lines[it].background } ?: headOf(live[0])
        }
        return cur to after(cur)
    }

    /**
     * The next line that gets a place of its own -- never an ad-lib of this
     * one, which is part of the line being sung and not what is next.
     */
    internal fun after(cur: Int?): Int? {
        if (cur == null) return null
        index()
        val k = ranks[cur] ?: return heads.firstOrNull { it > cur }
        return heads.getOrNull(k + 1)
    }

    /** The line before the one being sung, if there is one to show. */
    internal fun before(cur: Int?): Int? {
        if (cur == null) return null
        index()
        val k = ranks[cur] ?: return heads.lastOrNull { it < cur }
        return if (k > 0) heads[k - 1] else null
    }

    // ---- the credits -----------------------------------------------------

    private var spanKey: Any? = null
    private var sungFrom: Double? = null
    private var sungTo: Double? = null

    /** When the document's first word starts and its last one ends; worked out once per document. */
    private fun span() {
        val key = System.identityHashCode(v.lines) to v.lines.size
        if (key == spanKey) return
        spanKey = key
        val mine = v.lines.filter { it.credits.isEmpty() && !it.dots }
        sungFrom = mine.mapNotNull { it.start }.minOrNull()
        sungTo = mine.flatMap { listOfNotNull(it.start, it.end) }.maxOrNull()
    }

    /** Whether the credits belong on the screen: once the song is over, or before its first line with them on top. */
    internal fun creditsDue(pos: Double): Boolean {
        span()
        return if (v.creditsTop) sungFrom?.let { pos < it } ?: false else sungTo?.let { pos >= it } ?: false
    }

    /**
     * The credit block at [top], this renderer's place for it, once it is due
     * -- and with Pin credits on, held at the screen's edge until then. Kept
     * inside the screen, and centred as everything here is.
     */
    protected fun creditsHere(c: Canvas, x0: Float, width: Float, top: Float, height: Int, pos: Double) {
        val due = creditsDue(pos)
        if (!due && !v.creditsPin) return
        val ln = v.lines.lastOrNull { it.credits.isNotEmpty() } ?: return
        val step = v.creditFace().height() * 1.4f
        val h = step * creditRows(ln.credits, v.creditFace(), width).size
        val at = when {
            v.creditsTop -> height * PIN_INSET
            due -> kotlin.math.min(top, height - h)
            else -> height * (1f - PIN_INSET) - h
        }
        drawCredits(c, v, ln, x0, at + step * 0.7f, width, "center")
    }

    // ---- drawing ---------------------------------------------------------

    /** A line's rows at this renderer's own size. */
    protected fun rowsOf(ln: Line, fm: Face, width: Float,
                         align: String = "center"): List<List<Stamped>> =
        stampRows(wrapShape(ln.syls, fm, width, align), ln.syls)

    /** Ease in and out. */
    private fun smooth(t: Double): Float {
        val x = t.coerceIn(0.0, 1.0)
        return (x * x * (3.0 - 2.0 * x)).toFloat()
    }

    /**
     * How far each fragment has lifted, one map per row.
     *
     * The same schedule the stack uses and for the same reason: the rise is
     * cut for the whole LINE rather than run off each syllable's own clock, so
     * what crosses it is an incline and not a step. Asked for the line and not
     * for a row at a time because the incline does not stop at a row break --
     * the head of row two is the next thing after the tail of row one, and it
     * should be on its way up before the voice gets there.
     */
    protected fun lineLifts(rows: List<List<Stamped>>, fm: Face, pos: Double,
                            act: Float): List<Map<Int, Float>> {
        if (v.rise <= 0f || act <= 0.01f) return rows.map { emptyMap() }
        val full = fm.height() * 0.055f * v.rise * act
        val out = rows.map { HashMap<Int, Float>() }
        var cap = 1.0f
        var last: Double? = null
        for ((ri, row) in rows.withIndex()) {
            for ((fi, f) in row.withIndex()) {
                val st = f.start ?: continue
                if (f.text.isBlank()) continue
                last = if (last == null) st else max(st, last!!)
                cap = min(cap, smooth((pos - (last!! - 0.06)) / 0.30))
                val lift = cap * full
                if (lift > 0.01f) out[ri][fi] = lift
            }
        }
        return out
    }

    private val ink = Paint().apply { isAntiAlias = true }
    private val haloPaint = Paint().apply { isAntiAlias = true; isFilterBitmap = true }

    /**
     * Glow: the halo behind the syllable being sung, on the stack's curve, in
     * the Glow colour (the desktop's `sung_halo`, 2026-12-13). Drawn under the
     * word's own scale, before its letters, so they sit over the light.
     */
    private fun sungHalo(c: Canvas, text: String, fm: Face, px: Float, ry: Float, s: Double, e: Double,
                         pos: Double, act: Float, lift: Float, glow: Int) {
        val k = v.glowScale
        val core = text.trim()
        if (k <= 0f || act <= 0.01f || core.isEmpty() || pos < s || pos >= e) return
        val held = ((e - s - 0.18) / 1.1).coerceIn(0.0, 1.0).toFloat()
        if (held <= 0.02f) return
        val cache = v.halos ?: return
        val (radius, strength) = glowOf(core, fm, held)
        val pm = cache.get(core, fm, radius) ?: return
        val frac = ((pos - s) / max(1e-6, e - s)).toFloat()
        val swell = sin(Math.PI * frac).toFloat().pow(0.7f)
        val shimmer = 0.86f + 0.14f * sin(v.now * 6.5 + s * 4.0).toFloat()
        val big = 1.0f + 0.38f * swell * strength
        val pad = radius * 3
        val gw = pm.width.toFloat()
        val gh = pm.height.toFloat()
        val ccx = px + fm.advance(text.takeWhile { it.isWhitespace() }) - pad + gw / 2
        val ccy = ry - fm.ascent() - pad + gh / 2 - lift
        haloPaint.alpha = (min(1.0f, act * (0.16f + 0.66f * strength) * swell * shimmer * k) * 255).toInt()
        haloPaint.colorFilter = android.graphics.PorterDuffColorFilter(glow, android.graphics.PorterDuff.Mode.SRC_IN)
        c.drawBitmap(pm, android.graphics.Rect(0, 0, pm.width, pm.height),
            android.graphics.RectF(ccx - gw * big / 2, ccy - gh * big / 2, ccx + gw * big / 2, ccy + gh * big / 2),
            haloPaint)
    }

    /**
     * One wrapped row of a line, filled to the clock.
     *
     * Un-sung text first and the fill over it, both at whatever the pop and
     * the rise have put on the word -- so a word that lifts takes all of
     * itself with it. Nothing is cached and nothing is clipped, which is why
     * these renderers never had the stack's trouble of a cut rectangle biting
     * a neighbouring glyph.
     */
    protected fun drawRow(c: Canvas, row: List<Stamped>, ox: Float, ry: Float,
                          fm: Face, pos: Double, act: Float, alpha: Float,
                          sung: Int, base: Int, lifts: Map<Int, Float>) {
        for ((fi, f) in row.withIndex()) {
            val px = ox + f.x
            var lift = lifts[fi] ?: 0f
            var grow = 1.0f
            val s = f.start
            val e = f.end
            var frac = 0.0f
            if (s != null && e != null) {
                frac = when {
                    pos >= e -> 1.0f
                    pos <= s -> 0.0f
                    else -> ((pos - s) / max(1e-6, e - s)).toFloat()
                }
                val gate = if (v.popMin <= 0f) 1.0f
                           else min(1.0f, ((e - s - v.popMin) / 0.2).toFloat())
                if (v.pop > 0f && pos >= s && pos < e && gate > 0f) {
                    val k = sin(Math.PI * frac).toFloat() * act * gate
                    grow = 1.0f + k * v.pop * 0.035f
                    lift += k * v.pop * fm.height() * 0.055f
                }
            }
            val cx = px + f.w * 0.5f
            val cy = ry - fm.ascent() * 0.35f
            c.save()
            if (grow != 1.0f) {
                c.translate(cx, cy); c.scale(grow, grow); c.translate(-cx, -cy)
            }
            if (s != null && e != null) sungHalo(c, f.text, fm, px, ry, s, e, pos, act, lift, glowInk(v, sung))
            val paint = fm.paint
            paint.shader = null
            paint.color = withAlpha(base, alpha)
            c.drawText(f.text, px, ry - lift, paint)
            if (frac > 0f) {
                if (frac >= 1.0f || snap) {
                    paint.shader = null
                    paint.color = withAlpha(sung, act)
                } else {
                    val rtl = rowRtl(row)
                    val edge = px + f.w * (if (rtl) 1f - frac else frac)
                    val soft = max(0.75f, v.edge * fm.height() * 0.22f)
                    paint.shader = LinearGradient(edge - soft, 0f, edge + soft, 0f,
                                                  if (rtl) sung and 0x00FFFFFF else sung,
                                                  if (rtl) sung else sung and 0x00FFFFFF,
                                                  Shader.TileMode.CLAMP)
                    paint.color = withAlpha(sung, act)
                }
                c.drawText(f.text, px, ry - lift, paint)
                paint.shader = null
            }
            c.restore()
        }
    }

    /** A whole line's rows, laid down from [top]. Returns its height. */
    protected fun drawBlock(c: Canvas, ln: Line, rows: List<List<Stamped>>,
                            fm: Face, x0: Float, width: Float, top: Float,
                            pos: Double, act: Float, alpha: Float): Float {
        val sung = v.sungColor(ln)
        val base = v.baseColor(ln)
        val lifts = lineLifts(rows, fm, pos, act)
        val reads = readsIn(ln, rows, fm, width)
        var ry = top + fm.ascent()
        for ((ri, row) in rows.withIndex()) {
            val gy = ry + (reads?.lead(ri) ?: 0f)
            reads?.each(ri, x0, gy, fm) { m, x, y, w ->
                val paint = reads.face.paint
                val at = readAt(m, reads.face, reads.place)
                val lift = row.indexOfFirst { at >= it.x && at < it.x + it.w }.let { lifts[ri][it] } ?: 0f
                paint.shader = null
                paint.color = withAlpha(base, alpha)
                c.drawText(m.text, x, y - lift, paint)
                val s = m.start
                val e = m.end
                if (s != null && e != null && pos > s && act > 0f) {
                    if (pos < e && !snap) {
                        val edge = x + w * ((pos - s) / max(1e-6, e - s)).toFloat()
                        val soft = max(0.75f, v.edge * reads.face.height() * 0.22f)
                        paint.shader = LinearGradient(edge - soft, 0f, edge + soft, 0f, sung, sung and 0x00FFFFFF, Shader.TileMode.CLAMP)
                    }
                    paint.color = withAlpha(sung, act)
                    c.drawText(m.text, x, y - lift, paint)
                    paint.shader = null
                }
            }
            drawRow(c, row, x0, gy, fm, pos, act, alpha, sung, base, lifts[ri])
            ry += fm.height() * 1.06f + (reads?.band(ri) ?: 0f)
        }
        return blockH(ln, rows, fm, width)
    }

    private val readKept = HashMap<Any, Reads?>()
    private var readOf: List<Line>? = null

    /** A line's readings at this size, kept: the rows are made again every frame. */
    private fun readsIn(ln: Line, rows: List<List<Stamped>>, fm: Face, width: Float): Reads? {
        if (!Periodic.reads(v.periodic) && ln.ruby.isEmpty() || ln.dots) return null
        val key = listOf(System.identityHashCode(ln), fm.paint.textSize, width.toInt(), rows.size, v.periodic, v.rubyFace(false) != null)
        // As many as the song has lines, at a few sizes each: with fewer, a page that shows them all makes each again every frame.
        if (readOf !== v.lines || readKept.size > max(64, v.lines.size * 4)) { readKept.clear(); readOf = v.lines }
        return readKept.getOrPut(key) { readsFor(v, ln, rows, fm, fm.paint.textSize) }
    }

    /** How tall [drawBlock] will draw a line, its readings included. */
    protected fun blockH(ln: Line, rows: List<List<Stamped>>, fm: Face, width: Float): Float {
        val reads = readsIn(ln, rows, fm, width)
        return rows.size * fm.height() * 1.06f + rows.indices.sumOf { (reads?.band(it) ?: 0f).toDouble() }.toFloat()
    }

    /**
     * How much room [drawAdlibs] is going to want under a line.
     *
     * Asked before anything is drawn, because a renderer that centres a block
     * has to know how tall the block is first.
     */
    protected fun adlibsH(of: Int, live: List<Int>, fm: Face, width: Float): Float {
        var h = 0f
        for (j in adlibsOf(of)) {
            if (actOf(j, live) > 0.02f)
                h += fm.height() * adlibGap + blockH(v.lines[j], rowsOf(v.lines[j], fm, width), fm, width)
        }
        return h
    }

    /**
     * The backing vocals of one line, small, under it. Returns the drop.
     *
     * They are drawn INSIDE the block of the line they belong to rather than
     * given a place of their own, because that is what they are: a second
     * voice on this line, sung across it. A renderer that handed them a slot
     * of their own had them taking the place of the line coming next, which is
     * the one thing the reader needs to be able to see.
     */
    protected fun drawAdlibs(c: Canvas, of: Int, live: List<Int>, fm: Face,
                             x0: Float, width: Float, top: Float, pos: Double,
                             fade: Float = 1.0f): Float {
        var drop = 0f
        for (j in adlibsOf(of)) {
            val act = actOf(j, live)
            if (act <= 0.02f) continue
            val rows = rowsOf(v.lines[j], fm, width)
            drop += fm.height() * adlibGap
            val h = drawBlock(c, v.lines[j], rows, fm, x0, width, top + drop,
                              pos, act, act * 0.34f * fade)
            mark(j, top + drop, h, x0, width, v.scroll)
            drop += h
        }
        return drop
    }

    /**
     * An instrumental break, drawn the same way the stack draws it.
     *
     * [align] is for the renderers that set their own: the stack follows the
     * reader's alignment setting, but one that centres every line it draws
     * would otherwise leave the dots hanging off to the left of it.
     */
    protected fun drawDots(c: Canvas, ln: Line, fm: Face, x0: Float, y: Float,
                           width: Float, pos: Double, act: Float, alpha: Float,
                           align: String = "center") {
        val start = ln.start ?: return
        val end = ln.end ?: return
        val r = fm.height() * 0.19f
        val gap = r * 3.4f
        val t = ((pos - start) / max(1e-6, end - start)).coerceIn(0.0, 1.0).toFloat()
        val run = gap * 2
        val slack = when (align) {
            "center" -> (width - run) / 2
            "right" -> width - run - r
            else -> 0f
        }
        val cx = x0 + r + slack
        val cy = y + fm.height() * 0.55f
        val cue = if (t > 0.88f) max(0f, (t - 0.88f) / 0.12f) else 0f
        for (k in 0 until 3) {
            val fill = (t * 3 - k).coerceIn(0f, 1f)
            val breathe = 1.0f + 0.10f * sin(v.now * 2.4 + k * 0.8).toFloat() * act
            val rad = r * (0.62f + 0.40f * fill + 0.25f * cue) * breathe
            val a = (alpha * (0.22f + 0.78f * fill) * (0.30f + 0.70f * act))
                .coerceIn(0f, 1f)
            ink.color = (((255 * a).toInt() shl 24) or 0x00EAEAEA)
            c.drawCircle(cx + k * gap, cy, rad, ink)
        }
    }

    protected fun withAlpha(color: Int, a: Float): Int {
        val alpha = ((color ushr 24) * a.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (color and 0x00FFFFFF)
    }
}
