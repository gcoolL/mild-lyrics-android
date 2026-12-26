package lyrics.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The scrolling stack: the column's own look, and the default.
 *
 * Ported from `Flow` in `aligner/renderers.py`. Lines are all one size.
 * Distance from the line being sung is carried by opacity and, on the desktop,
 * by a blur baked into a cached pixmap per line -- so the only text drawn live
 * is the line actually being sung.
 *
 * The blur is not here yet and its absence is drawn as opacity alone, which is
 * the same ordering of the column with one of its two depth cues missing. See
 * the note in tools/NOTES.md; it is a mip-chain of cached bitmaps and slots in
 * behind [distanceBlur] without moving anything else.
 */
/** The one opacity every line of an unsynced page is drawn at. */
const val STATIC_ALPHA = 0.82f

open class Flow(protected val v: View) : Renderer() {

    /** Whether a halo comes up under the word being sung. */
    protected open val halo: Boolean = true

    /**
     * Which words of this line are being HELD, and how lit each character is.
     *
     * Empty for the stack, whose swell is the pop and the halo and belongs to
     * the word as a whole. The AMLL column answers differently, and it is
     * worked out once for the line rather than per fragment because both the
     * un-sung layer and the fill over it have to read the same one.
     */
    internal open fun emphPlan(rows: List<List<Stamped>>, pos: Double,
                                fm: Face, fade: Float = 1f): Map<Pair<Int, Int>, Emph> = emptyMap()

    override val name = "flow"
    override val stacked = true

    /** How long after its line a held word may keep it sharp, and how fast it lets go after. */
    private val LEAVE_SPAN = 12.0
    private val HOLD_EASE = 0.25

    /** What the moving words' pictures may hold, in bytes. */
    private val MASK_BUDGET = 8L shl 20

    /** The held-word halo, as the AMLL column sizes it on the desktop. */
    private val EMPH_HALO_SIZE = 2.0f
    internal val EMPH_HALO_SCALE = 0.4f

    /** The most the depth blur ever reaches. */
    private val maxBlur = 9.0f

    /** How far ahead of its stamp a fragment starts rising, and for how long. */
    private val riseLead = 0.06
    private val riseTime = 0.30

    private var planKey: Any? = null
    private var planned: Plan? = null
    private var rectKey: Any? = null
    private var rectTop = Float.NaN
    private var rectX0 = Float.NaN

    /** One line's place down the column, and the shape of its words. */
    internal data class Placed(
        val off: Float, val h: Float, val lo: Float, val hi: Float,
        val rows: List<List<Stamped>>, val face: Face,
        val roman: List<List<Stamped>>, val romanFace: Face?,
        /** Per row, the readings set over it: (centre x, text, start, end). */
        val ruby: List<List<Reading>>, val rubyFace: Face?, val rubyH: Float,
        /** Whether the readings stand "over" their row, "under" it, or at each symbol's "corner". */
        val place: String = "over",
        /** The same for the romanisation's rows (the Periodic table troll's own). */
        val romanRuby: List<List<Reading>> = emptyList(), val romanRubyFace: Face? = null, val romanBand: Float = 0f,
    ) {
        /** How far a row's text sits below its top: the readings' band, unless that goes under the row. */
        val lead: Float get() = if (place == "under") 0f else rubyH
        val romanLead: Float get() = if (place == "under") 0f else romanBand

        /** This line as the troll painters take it. */
        fun sheet(): Sheet {
            val first = lead + face.ascent()
            val pitch = face.height() * 1.06f + rubyH
            return Sheet(rows, face, first, pitch, roman, romanFace,
                         rows.size * pitch + face.height() * 0.10f + (romanFace?.ascent() ?: 0f) + romanLead,
                         (romanFace?.height() ?: 0f) * 1.04f + romanBand)
        }
    }

    internal data class Plan(val lines: List<Placed>, val total: Float)

    /**
     * Every line's place down the column, worked out once for the document.
     *
     * Nothing in here answers to the clock or to the scroll. How tall a line
     * is, the air under it and the ink it covers left to right are decided by
     * the words and the size they are set at -- so the whole column is one
     * list, and a frame reads it instead of building it.
     */
    internal fun plan(width: Float): Plan {
        // The LINES are in the key. On the desktop this plan lives in the
        // window's own layout cache, which every new lyric empties; here the
        // renderer holds it, so it has to notice the document changing by
        // itself. Leaving them out drew the previous song's words under the
        // new song's header, which is exactly how it was found.
        val key = listOf("flow", System.identityHashCode(v.lines), v.lines.size, v.periodic,
                         width.toInt(), v.align, v.lineSpacing,
                         v.face(false).paint.textSize, v.face(true).paint.textSize)
        if (key == planKey) planned?.let { return it }
        val out = mutableListOf<Placed>()
        var off = 0f
        val n = v.lines.size
        for ((i, ln) in v.lines.withIndex()) {
            val fm = v.face(ln.background)
            if (ln.credits.isNotEmpty()) {
                val cfm = v.creditFace()
                val ox = lineOx(ln, fm, 0f)
                val ch = fm.height() * 1.4f + creditRows(ln.credits, cfm, width).size * cfm.height() * 1.4f
                out.add(Placed(off, ch, ox, ox, emptyList(), fm, emptyList(),
                               null, emptyList(), null, 0f))
                off += ch
                continue
            }
            val shape = wrapShape(ln.syls, fm, width, alignOf(ln))
            val rows = stampRows(shape, ln.syls)
            val rfm = if (ln.roman.isEmpty()) null else v.romanFace(ln.background)
            val rrows = if (rfm == null) emptyList()
                        else stampRows(wrapShape(ln.roman, rfm, width, romanAlign(ln.syls, alignOf(ln))),
                                       ln.roman)
            // Where each reading sits: over the middle of the characters it
            // reads, which is a slice of the fragment they landed in.
            // Under the Periodic table troll, the elements' numbers instead.
            val table = readsOf(v, rows, fm, v.lyricPx * if (ln.background) 0.26f else 0.34f)
            val rufm = table?.second ?: if (ln.ruby.isEmpty()) null else v.rubyFace(ln.background)
            val ruby = table?.first ?: if (rufm == null) emptyList() else setsOver(rows, ln, fm, rufm)
            val ruh = if (rufm == null || ruby.all { it.isEmpty() }) 0f
                      else rufm.height() * 1.0f
            val place = if (table == null) "over" else if (v.periodic == "top right") "corner" else "under"
            val rtable = rfm?.let { readsOf(v, rrows, it, v.lyricPx * if (ln.background) 0.20f else 0.26f) }
            val rruh = rtable?.second?.height() ?: 0f
            val h = rows.size * (fm.height() * 1.06f + ruh) +
                (if (rfm != null) rrows.size * (rfm.height() * 1.04f + rruh) + fm.height() * 0.10f
                 else 0f)
            val ox = lineOx(ln, fm, 0f)
            val grab = fm.height() * 0.45f
            val ink = rows.filter { it.isNotEmpty() }
                .map { r -> r.minOf { it.x } to r.maxOf { it.x + it.w } }
            val lo = if (ink.isEmpty()) ox else ox + ink.minOf { it.first } - grab
            val hi = if (ink.isEmpty()) ox else ox + ink.maxOf { it.second } + grab
            val nextBg = i + 1 < n && v.lines[i + 1].background
            val gap = fm.height() * (if (ln.background || nextBg) 0.16f else 0.42f)
            out.add(Placed(off, h, lo, hi, rows, fm, rrows, rfm, ruby, rufm, ruh, place,
                           rtable?.first ?: emptyList(), rtable?.second, rruh))
            off += h + gap * v.lineSpacing
        }
        val made = Plan(out, off)
        planKey = key
        planned = made
        return made
    }

    /**
     * The second voice of a duet hangs off the opposite side, whatever the
     * base alignment is -- that contrast is the whole point of the flag.
     */
    internal fun alignOf(ln: Line): String =
        if (!ln.opposite) v.align
        else when (v.align) { "left" -> "right"; "center" -> "right"; else -> "left" }

    /**
     * Left origin the line's row offsets are measured from. A backing-vocal
     * indent pushes inward from whichever edge the line hangs off.
     */
    private fun lineOx(ln: Line, fm: Face, x0: Float): Float {
        val align = alignOf(ln)
        val indent = if (ln.background) fm.height() * 0.55f else 0f
        return x0 + when (align) { "center" -> 0f; "right" -> -indent; else -> indent }
    }

    /**
     * The boxes, in CONTENT space -- the scroll is added back the moment it is
     * taken off -- so the one thing that changes every frame is the one thing
     * they do not depend on.
     */
    private fun rectsOf(p: Plan, top: Float, x0: Float): List<LineRect> {
        if (p !== rectKey || rectTop != top || rectX0 != x0) {
            rectKey = p
            rectTop = top
            rectX0 = x0
            clearMarks()
            for ((i, ln) in p.lines.withIndex())
                markAt(i, top + ln.off, ln.h, x0 + ln.lo, x0 + ln.hi)
        }
        return lineRects
    }

    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        val p = gapped(plan(width), v.position)
        val top = v.anchor()
        rectsOf(p, top, x0)
        tookHeight(p.total)
        val base = top - v.scroll
        val live = v.sounding
        // A loose word is anywhere on the screen, whatever its line's own place.
        val margin = if (adrift) height.toFloat() else 40f
        val loY = -margin - base
        val hiY = height + margin - base
        troll.step(v, x0 * 2 + width, height.toFloat())
        val last = ArrayList<Int>()
        for ((i, ln) in p.lines.withIndex()) {
            if (v.lines[i].credits.isNotEmpty() && v.creditsPin) {
                paintLine(c, i, v.lines[i], ln, x0, pinCredits(v, base + ln.off, ln.h, height), at, live)
                continue
            }
            if (ln.off >= hiY || ln.off + ln.h <= loY || farCloud(i, live)) continue
            // The line being sung goes over the clouds of the rest.
            if (v.clouds > 0f && (i in live || v.activation(i) > 0.02f)) { last.add(i); continue }
            paintLine(c, i, v.lines[i], ln, x0, base + ln.off, at, live)
        }
        for (i in last) paintLine(c, i, v.lines[i], p.lines[i], x0, base + p.lines[i].off, at, live)
    }

    /** Whether No gravity or Clouds has the lines off their places. */
    internal val adrift: Boolean get() = v.zeroG > 0f || v.clouds > 0f

    /** Under Clouds, a line too far from the singing to have one out. */
    internal fun farCloud(i: Int, live: List<Int>): Boolean =
        v.clouds > 0f && live.isNotEmpty() && away(i, live) > 3

    private var leads: Triple<List<Line>, Int, Map<Int, Int>>? = null
    /**
     * {ad-lib line: its lead} -- its group's lead line, or the nearest lead
     * above where it has no group. An ad-lib whose group has no lead never
     * folds, so a document of nothing but backing vocals is still all there.
     */
    internal fun adlibLeads(): Map<Int, Int> {
        val lines = v.lines
        leads?.let { (ls, n, got) -> if (ls === lines && n == lines.size) return got }
        val leadOf = HashMap<Int, Int>()
        for ((i, ln) in lines.withIndex()) if (ln.group != null && !ln.background) leadOf.putIfAbsent(ln.group, i)
        val out = HashMap<Int, Int>()
        var above: Int? = null
        for ((i, ln) in lines.withIndex()) {
            if (!ln.background) {
                if (!ln.dots && ln.credits.isEmpty()) above = i
                continue
            }
            val lead = if (ln.group != null) leadOf[ln.group] else above
            if (lead != null) out[i] = lead
        }
        leads = Triple(lines, lines.size, out)
        return out
    }

    private var placed: Pair<Map<Int, Int>, IntArray>? = null

    /**
     * Each line's place counted in main lines: an ad-lib has that of the line
     * it hangs off, so it puts nothing further from the sung one.
     */
    internal fun places(): IntArray {
        val leads = adlibLeads()
        placed?.let { (of, got) -> if (of === leads) return got }
        var at = -1
        val out = IntArray(v.lines.size) { i ->
            val lead = leads[i]
            if (lead == null) at++
            if (lead == null || lead < i) at else at + 1
        }
        placed = leads to out
        return out
    }

    /**
     * How many main lines [i] is from the sung one -- the desktop's `away`. A
     * sung ad-lib lights itself only, unless nothing else is sung: measured
     * from as well, it lit the lines round it as it started and dimmed them
     * again as it ended.
     */
    internal fun away(i: Int, live: List<Int>): Int {
        val here = v.focusIdx
        if (i in live || i == here) return 0
        val leads = adlibLeads()
        val at = places()
        if (i !in at.indices) return 6
        var near = Int.MAX_VALUE
        for (k in live) if (k in at.indices && k !in leads) near = min(near, abs(at[i] - at[k]))
        if (here in at.indices && here !in leads) near = min(near, abs(at[i] - at[here]))
        if (near == Int.MAX_VALUE) for (k in live) if (k in at.indices) near = min(near, abs(at[i] - at[k]))
        return if (near == Int.MAX_VALUE) 6 else max(1, near)
    }

    private val GAP_EASE = 0.1

    /** How much of its room gap line [ln] takes (the desktop's `gap_open`): 1 unless Hide idle gaps is on. */
    internal fun gapOpen(ln: Line, pos: Double): Float {
        if (!v.hideGaps || !v.synced) return 1f
        val s = ln.start ?: return 1f
        val e = ln.end ?: return 1f
        val t = (minOf(pos - s, e - pos) / GAP_EASE).coerceIn(0.0, 1.0).toFloat()
        return t * t * (3 - 2 * t)
    }
    private var gapKey: Any? = null
    private var gapPlan: Plan? = null

    /**
     * The column with each gap line at the room Hide idle gaps leaves it:
     * none until it starts, none again once it ends, eased over [GAP_EASE] at
     * both ends so the lines under it glide rather than jump. The same plan
     * comes back while nothing is opening or shutting, so the rectangles
     * built on it stay kept. Ported from `plan` and `gap_open`; the amll
     * column takes it too, as on the desktop, where it is `plan` itself.
     * Ad-libs only with their line is the amll column's alone (renderers.md,
     * 2026-10-19): the stack shows every ad-lib.
     */
    internal fun gapped(base: Plan, pos: Double): Plan {
        if (!v.hideGaps) return base
        val opens = v.lines.withIndex().filter { it.value.dots }.map { (i, ln) ->
            val s = ln.start
            val e = ln.end
            val k = if (s == null || e == null) 1f else {
                val t = (minOf(pos - s, e - pos) / GAP_EASE).coerceIn(0.0, 1.0).toFloat()
                t * t * (3 - 2 * t)
            }
            i to k
        }
        val key = listOf(System.identityHashCode(base), opens)
        if (key == gapKey) gapPlan?.let { return it }
        val room = opens.toMap()
        var off = 0f
        val out = base.lines.mapIndexed { i, pl ->
            val step = (if (i + 1 < base.lines.size) base.lines[i + 1].off else base.total) - pl.off
            val k = room[i] ?: 1f
            val moved = pl.copy(off = off, h = pl.h * k)
            off += step * k
            moved
        }
        gapKey = key
        gapPlan = Plan(out, off)
        return gapPlan!!
    }

    /** Opacity multiplier by vertical distance from the focus band. */
    private fun vfade(y: Float): Float {
        val h = max(1, v.height).toFloat()
        val d = abs(y - h * v.focusHeight) / (h * 0.62f)
        if (d <= 0.35f) return 1f
        val t = min(1f, (d - 0.35f) / 0.65f)
        val f = max(0f, 1f - t * t * (3 - 2 * t))
        return if (f < 0.62f) f + (0.62f - f) * v.browse else f
    }

    /** How blurred a line this far from the singing would be drawn. */
    internal fun distanceBlur(dist: Int, act: Float): Float {
        val raw = if (dist == 0) 0f else min(maxBlur, 1.4f * dist.toFloat().pow(1.35f))
        return raw * (1f - act) * v.blurScale * (1f - v.browse)
    }

    /**
     * How far a syllable's pop lifts it this frame: a half-sine over its own
     * span, gated so a syllable gone by in a sixteenth does not twitch. One
     * answer for every pass -- the desktop's `pop_of` -- so the unsung and
     * sung copies of a word never part.
     */
    protected open fun popLiftOf(s: Double?, e: Double?, pos: Double, act: Float, fm: Face): Float {
        if (s == null || e == null || v.pop <= 0f || pos < s || pos >= e) return 0f
        val gate = if (v.popMin <= 0f) 1.0f else min(1.0f, ((e - s - v.popMin) / 0.2).toFloat())
        if (gate <= 0f) return 0f
        val frac = ((pos - s) / max(1e-6, e - s)).toFloat()
        return sin(Math.PI * frac).toFloat() * act * gate * v.pop * fm.height() * 0.055f
    }

    /** Lines the voice has just left: when it left, and when their last held word is back at rest. */
    private val leaving = HashMap<Int, Pair<Double, Double?>>()

    /**
     * (hold, sink) for a line the voice has just left, so a held word still
     * moving finishes before the line blurs and sinks -- `left_hold`. Asked
     * once, the frame the line is first seen left: nothing in it starts after.
     */
    private fun leftHold(idx: Int, ln: Line, placed: Placed, pos: Double, live: List<Int>): Pair<Float, Float> {
        if (idx in live || placed.rows.isEmpty()) { leaving.remove(idx); return 0f to 0f }
        var got = leaving[idx]
        if (got != null && pos < got.first) { leaving.remove(idx); got = null }
        if (got == null) {
            val end = ln.end ?: return 0f to 0f
            if (pos < end || pos > end + LEAVE_SPAN) return 0f to 0f
            val until = emphPlan(placed.rows, pos, placed.face).values.mapNotNull { it.until }.maxOrNull()
            got = pos to until?.takeIf { it > pos }
            if (leaving.size > 64) leaving.clear()
            leaving[idx] = got
        }
        val (left, until) = got
        if (until == null) return 0f to 0f
        if (pos <= until) {
            val x = (pos - left) / max(1e-6, until - left)
            return 1f to (0.5 + 0.5 * kotlin.math.cos(Math.PI * min(1.0, x))).toFloat()
        }
        return max(0.0, 1.0 - (pos - until) / HOLD_EASE).toFloat() to 0f
    }

    internal fun paintLine(c: Canvas, idx: Int, ln: Line, placed: Placed,
                           x0: Float, y0: Float, pos: Double, live: List<Int>) {
        val act = v.activation(idx)
        val fm = placed.face
        val ox = lineOx(ln, fm, x0)

        val dist = away(idx, live)
        // A held word still moving after its line keeps the line sharp -- a
        // blurred line is one still picture -- and its float comes down at
        // `sink` rather than with the activation (the desktop's left_hold).
        val (hold, sink) = leftHold(idx, ln, placed, pos, live)
        val blur = distanceBlur(dist, act) * (1f - hold)

        var hush = 1.0f
        var acted = act
        if (v.focus > 0 && live.isNotEmpty() && v.browse < 0.5f) {
            val trim = focusTrim(dist) ?: return
            hush = trim.first
            if (trim.second) acted = 0f
        }

        // Opacity falls off with distance and comes back with activation.
        var falloff = max(0.10f, 0.32f - 0.055f * max(0, dist - 1)) * hush
        if (falloff < 0.60f) falloff += (0.60f - falloff) * v.browse
        var alpha = (falloff + 0.14f * acted) * (if (ln.background) 0.8f else 1.0f)
        val free = alpha
        alpha *= vfade(y0 + fm.height() * 0.5f)

        // A line that is sounding sits a little higher than one that is not.
        val y = y0 + (1f - act) * 7f * v.lineDrop * (if (idx in live) 1 else 0)

        if (ln.credits.isNotEmpty()) {
            drawCredits(c, v, ln, x0, y0 + placed.face.height() * 1.4f, v.lyricWidth, v.align)
            return
        }
        // An unsynced document: every line the same, flat at 0.82 -- no line
        // lit, none dimmed or blurred by distance -- so a page with no clock
        // reads as one at a glance (renderers.py Flow.paint_line).
        if (!v.synced) {
            if (!ln.dots) blit(c, idx, ln, placed, ox, y0, STATIC_ALPHA, 0)
            return
        }
        if (ln.dots) {
            // Faded by how much of its room the gap takes: with Hide idle gaps
            // one not playing has none, and its dots sat on the next line
            // (the desktop's paint_line, `* gap_open`).
            drawDots(c, ln, fm, ox, y, pos, act, alpha * gapOpen(ln, pos))
            return
        }

        if (adrift) {
            // The window, not the column: the canvas runs a margin past the words on both sides.
            val w = x0 * 2 + v.lyricWidth
            val h = v.height.toFloat()
            val base = v.baseColor(ln)
            val sung = v.sungColor(ln)
            if (v.clouds > 0f) troll.cloud(c, v, idx, ln.text, placed.sheet(), ox, y, pos, acted, free, dist, x0,
                                           v.lyricWidth, w, h, base, sung, snap)
            else troll.loose(c, v, idx, placed.sheet(), ox, y, pos, acted, free, w, h, base, sung, snap)
            return
        }

        // Float away: each syllable flips off as it is sung; a line whose
        // last word has gone is not drawn at all.
        var gone: Map<Triple<Boolean, Int, Int>, Flight> = emptyMap()
        if (v.floatUp > 0f) {
            val last = if (ln.end != null) floatOf(ln.end, pos, ln.end) else floatOf(ln.start, pos)
            if (last != null && last.left <= 0.01f) return
            gone = floatLifts(placed.rows, emptyList(), ln, pos)
        }
        flights = gone
        val lifted = wordLifts(placed.rows, fm, pos, max(acted, sink), blur)
        // The held words, worked out once for every layer: each has to bend
        // the same way, or the un-sung copy sits still under the sung one.
        // Faded out with the line rather than dropped; a line held for its
        // word is not faded, so the word runs to rest.
        val stays = max(acted, hold)
        val emphs = if (stays > 0.01f && blur < 1f)
            emphPlan(placed.rows, pos, fm, min(1f, stays * (1f - blur))) else emptyMap()
        allGlow(c, ln, placed, ox, y, blur.toInt(), acted, pos, lifted, emphs)

        // Only the line being sung is drawn live. Everything else is a picture
        // built once per blur level, because a line with a word lifted out of
        // it cannot use one -- every word in a cached picture is on the
        // baseline -- and nothing but the live line has a word in the air.
        // Drawn rather than blitted when there is no blur to speak of. A
        // picture is an allocation the size of the line -- at a phone's width
        // and this type size, a megabyte and a half -- and at level zero it
        // holds exactly the text that `drawBase` would have drawn anyway. It
        // matters most where it is felt: a finger on the column takes `browse`
        // to one, which takes every line's blur to zero at once, and the
        // column was rebuilding a bitmap for every line on the way past.
        // A popping syllable is drawn live too: a picture of the line cannot
        // carry its lift, and the sung copy rose off the unsung one -- the
        // word twice, one a little under the other.
        val popping = acted > 0.01f && placed.rows.any { row -> row.any { popLiftOf(it.start, it.end, pos, acted, placed.face) > 0f } }
        val ownText = gone.isNotEmpty() || blur < 0.5f || (v.rise > 0f && max(acted, sink) > 0.01f && blur < 1.0f) || emphs.isNotEmpty() || popping
        if (ownText) {
            drawBase(c, ln, placed, ox, y, alpha, lifted,
                     spinFrag(placed.rows, pos), emphs, pos, acted)
        } else {
            val lo = blur.toInt()
            val fracB = blur - lo
            blit(c, idx, ln, placed, ox, y, alpha * (1f - fracB), lo)
            if (fracB > 0.01f) blit(c, idx, ln, placed, ox, y, alpha * fracB, lo + 1)
        }
        if (acted <= 0.01f && gone.isEmpty()) return
        drawFill(c, ln, placed, ox, y, max(acted, if (gone.isEmpty()) 0f else 1f), pos, lifted, emphs)
    }

    /** The flights of the line being painted, keyed (romaji?, row, fragment). */
    private var flights: Map<Triple<Boolean, Int, Int>, Flight> = emptyMap()

    /** Put the canvas under a flying word's lift and (flipping) scale; false when it is gone. */
    private fun fly(c: Canvas, fl: Flight, px: Float, w: Float, gy: Float, fm: Face): Boolean {
        if (fl.left <= 0.01f || abs(fl.grow) < 0.01f) return false
        c.save()
        c.translate(0f, -fl.lift)
        c.scale(fl.grow, fl.grow, px + w * 0.5f, gy - fm.ascent() * 0.35f)
        return true
    }

    /**
     * One line's picture at a level of blur, blitted where the text would go.
     *
     * The two levels either side of a fractional blur are drawn over each
     * other in proportion, so a line moving between them crosses smoothly
     * rather than stepping.
     */
    private fun blit(c: Canvas, idx: Int, ln: Line, placed: Placed, ox: Float,
                     y: Float, alpha: Float, level: Int) {
        if (alpha <= 0.004f) return
        val cache = v.pictures ?: return
        val fm = placed.face
        val key = LineCache.Key(
            ink = listOf(ln.text, ln.background, v.periodic), width = v.lyricWidth.toInt(),
            blur = level.coerceIn(0, LineCache.MAX_BLUR),
            size = fm.paint.textSize, align = alignOf(ln),
            color = v.baseColor(ln))
        val pm = cache.get(key) { bake(ln, placed, level) } ?: return
        // The picture's own padding, not the wanted level's: out of ration, the cache hands back the
        // same line at the nearest level it holds, 6 px more or less padded per level. Placed by the
        // wanted level's, every line under a new one slid right and down for a frame or two, then back.
        val pad = padOf(pm)
        blitPaint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        // On the same pixel grid as the live text: [drawBase] puts each
        // baseline on a whole pixel, and a picture left at a fraction slid
        // smoothly while the live line stepped -- during a scroll the lines
        // drifted against each other, and a line jumped as it changed from
        // one way of drawing to the other.
        val k = placed.lead + fm.ascent()
        c.drawBitmap(pm, ox - pad, onGrid(y + k) - k - pad, blitPaint)
    }

    /** A baked picture's padding, from its size: [bake] makes it the lyric width plus that much each side. */
    private fun padOf(pm: Bitmap): Float = ((pm.width - v.lyricWidth.toInt()) / 2).coerceAtLeast(0).toFloat()

    private val blitPaint = Paint().apply { isAntiAlias = true; isFilterBitmap = true }

    /** The line's un-sung text, drawn once into a bitmap and then blurred. */
    private fun bake(ln: Line, placed: Placed, level: Int,
                     ink: Int = v.baseColor(ln)): Bitmap? {
        val fm = placed.face
        val pad = blurPad(level)
        val w = (v.lyricWidth + pad * 2).toInt()
        val h = (placed.h + pad * 2).toInt()
        if (w <= 0 || h <= 0) return null
        val bmp = runCatching {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null
        val bc = Canvas(bmp)
        val paint = fm.paint
        val wasColor = paint.color
        val wasShader = paint.shader
        paint.shader = null
        paint.color = ink
        var ry = pad + placed.lead + fm.ascent()
        for ((ri, row) in placed.rows.withIndex()) {
            placed.rubyFace?.let { rufm ->
                val up = Paint(rufm.paint).apply { shader = null; color = ink }
                val by = readBase(ry, fm, placed.rubyH, rufm, placed.place)
                for (set in placed.ruby.getOrNull(ri).orEmpty())
                    bc.drawText(set.text,
                                pad + set.cx - rufm.advance(set.text) / 2, by, up)
            }
            for (f in row) bc.drawText(f.text, pad + f.x, ry, paint)
            ry += fm.height() * 1.06f + placed.rubyH
        }
        placed.romanFace?.let { rfm ->
            val rp = rfm.paint
            val rWas = rp.color
            rp.shader = null
            rp.color = ink
            ry += fm.height() * 0.10f - fm.ascent() - placed.lead + rfm.ascent() + placed.romanLead
            for ((ri, row) in placed.roman.withIndex()) {
                for (f in row) bc.drawText(f.text, pad + f.x, ry, rp)
                placed.romanRubyFace?.let { small ->
                    val up = Paint(small.paint).apply { shader = null; color = ink }
                    val by = readBase(ry, rfm, placed.romanBand, small, placed.place)
                    for (set in placed.romanRuby.getOrNull(ri).orEmpty())
                        bc.drawText(set.text, pad + set.cx - small.advance(set.text) / 2, by, up)
                }
                ry += rfm.height() * 1.04f + placed.romanBand
            }
            rp.color = rWas
        }
        paint.color = wasColor
        paint.shader = wasShader
        if (level <= 0) return bmp
        val soft = softScale(bmp, blurFactor(level, fm.paint.textSize))
        if (soft !== bmp) bmp.recycle()
        return soft
    }

    /**
     * When every fragment in the line sets off, in reading order.
     *
     * What is settled here and cannot be settled a fragment at a time is the
     * ORDER. The stamps are not always in it: a line with an ad-lib written
     * into it can have its last word starting before its second-to-last,
     * because the two really are sung across each other. The eye reads the
     * line forwards, so the rise has to travel forwards, and a word yanked up
     * out of turn is a picket fence rather than a wave.
     */
    internal fun risePlan(rows: List<List<Stamped>>): List<Triple<Int, Int, Double>> {
        val out = mutableListOf<Triple<Int, Int, Double>>()
        var last: Double? = null
        for ((ri, row) in rows.withIndex()) {
            for ((fi, f) in row.withIndex()) {
                val s = f.start ?: continue
                if (f.text.isBlank()) continue
                last = if (last == null) s else max(s, last!!)
                out.add(Triple(ri, fi, last!! - riseLead))
            }
        }
        return out
    }

    /** Ease in and out: a linear ramp reads as a slide, a cubic as a snap. */
    private fun smooth(t: Double): Float {
        val x = t.coerceIn(0.0, 1.0)
        return (x * x * (3.0 - 2.0 * x)).toFloat()
    }

    /**
     * A vertical distance rounded onto the screen's own pixel grid.
     *
     * Used for where a rise ENDS, not for where it is along the way, so a word
     * at rest sits exactly on a row of pixels and a word in motion is left
     * between two of them.
     */
    /**
     * Where the light is along one row this frame -- the desktop's `Sweep` --
     * or null where each word fills from its own clock alone (the stack).
     */
    internal open fun sweepOf(row: List<Stamped>, ox: Float, pos: Double): FloatArray? = null

    /**
     * Whether a row keeps one light all along it, its readings and its romanisation included
     * (the AMLL column), rather than each piece filling from its own clock (the stack).
     */
    internal open val sweeps: Boolean = false

    /**
     * Where the fill stands in a piece of a row -- [px], [w] wide, [frac] through -- or
     * infinity for all of it, or NaN for none. A piece the voice has not reached still takes the
     * light spilling over from the one before it, where the row keeps one light: cut at each
     * syllable, every split in a word showed as a seam. The desktop's `fill_shows` and `fill_edge`.
     */
    internal fun fillEdge(sweep: FloatArray?, px: Float, w: Float, frac: Float, soft: Float,
                          rtl: Boolean = false): Float = when {
        frac >= 1f || (snap && frac > 0f) -> Float.POSITIVE_INFINITY
        frac > 0f -> px + w * (if (rtl) 1f - frac else frac)
        sweep == null || snap -> Float.NaN
        else -> nearEdge(sweep, px, w, rtl)?.takeIf { if (rtl) px + w > it - soft else px < it + soft } ?: Float.NaN
    }

    /**
     * The sung colour up to [edge] and nothing past it, across [soft] either side; null where it is all
     * sung. On a right-to-left row the sung side is the right.
     */
    private fun fillTo(edge: Float, soft: Float, sung: Int, rtl: Boolean = false): Shader? =
        if (edge == Float.POSITIVE_INFINITY) null
        else if (rtl) LinearGradient(edge - soft, 0f, edge + soft, 0f, sung and 0x00FFFFFF, sung, Shader.TileMode.CLAMP)
        else LinearGradient(edge - soft, 0f, edge + soft, 0f, sung, sung and 0x00FFFFFF, Shader.TileMode.CLAMP)

    /** How soft the fill's edge is. */
    internal open fun fadeOf(fm: Face): Float = max(0.75f, v.edge * fm.height() * 0.22f)

    /** The light an unreached fragment belongs to: the nearest one behind it, or null. */
    private fun nearEdge(edges: FloatArray, px: Float, w: Float, rtl: Boolean): Float? {
        var best: Float? = null
        val mid = px + w * 0.5f
        for (ed in edges) {
            if (if (rtl) ed < px else ed > px + w) continue
            if (best == null || abs(ed - mid) < abs(best - mid)) best = ed
        }
        return best
    }

    protected fun onGrid(dy: Float): Float {
        val d = v.density
        return if (d > 0) Math.round(dy * d) / d else Math.round(dy).toFloat()
    }

    /**
     * How far each fragment has been lifted, keyed by (row, index in row).
     *
     * One lift per SYLLABLE, on a schedule cut for the whole line at once.
     * A word rising a syllable at a time does not stay torn: the next syllable
     * is already on its way up before the last has settled, so what the eye
     * gets is a wave travelling through the word at the speed it is sung.
     *
     * Held down to whatever the fragment in front of it reached, which keeps
     * the heights in reading order as well as the stamps.
     *
     * The distance is measured off the MAIN lyric face, not the line's own: an
     * ad-lib is set smaller, and scaling its rise with its type made it travel
     * less far, which is not what an amount is.
     */
    internal open fun wordLifts(rows: List<List<Stamped>>, fm: Face, pos: Double,
                           act: Float, blur: Float): Map<Pair<Int, Int>, Float> {
        if (v.rise <= 0f || act <= 0.01f || blur >= 1.0f) return emptyMap()
        val unit = v.face(false).height()
        val full = onGrid(unit * 0.055f * v.rise * act * (1f - blur))
        val out = HashMap<Pair<Int, Int>, Float>()
        var cap = 1.0f
        for ((ri, fi, off) in risePlan(rows)) {
            cap = min(cap, smooth((pos - off) / riseTime))
            val lift = cap * full
            if (lift > 0.01f) out[ri to fi] = lift
        }
        return out
    }

    /**
     * The line's un-sung text.
     *
     * Drawn rather than blitted from a cache, which is what the desktop does
     * for the line being sung and for the same reason: every word in a cached
     * picture is on the baseline, so a line with a word lifted out of it
     * cannot use one. Cutting the lifted word out of the picture is not sound
     * either -- a cut is a rectangle, and a neighbouring glyph is entitled to
     * put ink inside it. The left arm of a "t" reaches back under the space in
     * front of it, and lost that arm every time the word before it finished.
     */
    private fun drawBase(c: Canvas, ln: Line, placed: Placed, ox: Float,
                         y: Float, alpha: Float,
                         lifted: Map<Pair<Int, Int>, Float>,
                         spun: Pair<Int, Int>? = null,
                         emphs: Map<Pair<Int, Int>, Emph> = emptyMap(),
                         pos: Double = 0.0, act: Float = 0f) {
        val fm = placed.face
        val paint = fm.paint
        paint.color = withAlpha(v.baseColor(ln), alpha)
        paint.shader = null
        var ry = y + placed.lead + fm.ascent()
        for ((ri, row) in placed.rows.withIndex()) {
            val gy = onGrid(ry)
            // The reading first, so a lifted word carries it up with it.
            drawSets(c, ln, placed, ri, ox, gy, alpha, lifted, row, null, 0.0)
            for ((fi, f) in row.withIndex()) {
                // The turning word is drawn once, by the fill, about its own
                // centre. Drawn here as well it would be the same word at two
                // angles at the same time.
                if (spun == ri to fi) continue
                // A word on its way out is drawn by the fill alone, sung.
                if (flights.containsKey(Triple(false, ri, fi))) continue
                // Lifted by the pop as the fill is, as the desktop's base pass
                // does (`pop_of` in both): the unsung copy rises with the sung one.
                val lift = (lifted[ri to fi] ?: 0f) + popLiftOf(f.start, f.end, pos, act, fm)
                val em = emphs[ri to fi]
                if (em != null) drawLetters(c, em, f.text, ox + f.x, gy - lift, fm) { null }
                else glide(c, f.text, ox + f.x, gy - lift, fm)
            }
            ry += fm.height() * 1.06f + placed.rubyH
        }
        val rfm = placed.romanFace ?: return
        val rp = rfm.paint
        rp.color = withAlpha(v.baseColor(ln), alpha * 0.85f)
        rp.shader = null
        // The ruby height comes back OFF here, exactly as it does in the bake
        // and in the fill. `ry` has had it added once per row on the way down
        // the line; the romanisation sits under the last row of words, not
        // under the space kept above them for a reading.
        //
        // Left out, this row alone sat one furigana-height low -- and since
        // the glow and the fill put it where it belongs, what the screen
        // showed was the romanisation TWICE, a dim one over a sharp one.
        ry += fm.height() * 0.10f - fm.ascent() - placed.lead + rfm.ascent() + placed.romanLead
        for ((ri, row) in placed.roman.withIndex()) {
            for (f in row) c.drawText(f.text, ox + f.x, ry, rp)
            romanReads(c, placed, ri, ox, ry, withAlpha(v.baseColor(ln), alpha * 0.85f), null)
            ry += rfm.height() * 1.04f + placed.romanBand
        }
    }

    /**
     * The sung half, over the top of the base.
     *
     * A word part way through is drawn with a gradient that goes from the sung
     * colour to nothing across the point the voice has reached, so the
     * boundary is a soft edge rather than a cut between two letters.
     *
     * The pop is the swell as a word is sung: a half-sine over the fragment's
     * own span, gated so that a word gone by in a sixteenth does not twitch.
     */
    private fun drawFill(c: Canvas, ln: Line, placed: Placed, ox: Float,
                         y: Float, act: Float, pos: Double,
                         lifted: Map<Pair<Int, Int>, Float>,
                         emphs: Map<Pair<Int, Int>, Emph>) {
        val spun = spinFrag(placed.rows, pos)
        val fm = placed.face
        val paint = fm.paint
        val sung = v.sungColor(ln)
        var ry = y + placed.lead + fm.ascent()
        val soft = fadeOf(fm)
        for ((ri, row) in placed.rows.withIndex()) {
            val gy = onGrid(ry)
            val rtl = rowRtl(row)
            val sweep = sweepOf(row, ox, pos)
            if (sweeps) sweepSets(c, placed, ri, ox, gy, act, lifted, row, sung, pos, sweep)
            else drawSets(c, ln, placed, ri, ox, gy, act, lifted, row, sung, pos)
            for ((fi, f) in row.withIndex()) {
                val s = f.start
                val e = f.end
                if (s == null || e == null) continue
                val frac = when {
                    pos >= e -> 1.0f
                    pos <= s -> 0.0f
                    else -> ((pos - s) / max(1e-6, e - s)).toFloat()
                }
                val px = ox + f.x
                val edge = fillEdge(sweep, px, f.w, frac, soft, rtl)
                if (edge.isNaN()) continue
                val singing = pos >= s && pos < e
                val rise = (lifted[ri to fi] ?: 0f) + popLiftOf(s, e, pos, act, fm)
                val flight = flights[Triple(false, ri, fi)]
                if (flight != null) {
                    if (!fly(c, flight, px, f.w, gy, fm)) continue
                    paint.shader = null
                    paint.color = withAlpha(sung, flight.left)
                    glide(c, f.text, px, gy, fm)
                    c.restore()
                    continue
                }

                // The halo, under the word and only while it is being sung.
                // `held` is how long the note is: a word gone by in a
                // sixteenth has no time to light up.
                val held = min(1.0f, max(0.0f, ((e - s - 0.18) / 1.1).toFloat()))
                val glowInk = glowInk(v, sung)
                if (halo && v.glowScale > 0f && singing && held > 0.02f)
                    drawHalo(c, f.text.trimEnd(), fm, px, gy, rise, frac, act, held, glowInk)

                val turning = v.spin > 0f && spun == ri to fi
                if (turning) {
                    c.save()
                    val wcx = px + f.w * 0.5f
                    val wcy = gy - fm.ascent() * 0.35f - rise
                    c.rotate(360f * v.spin * frac, wcx, wcy)
                    // The un-sung half has to come round with it, or the word
                    // turns while a copy of itself stays put underneath.
                    paint.shader = null
                    paint.color = withAlpha(v.baseColor(ln), act)
                    c.drawText(f.text, px, gy - rise, paint)
                }
                val shader = fillTo(edge, soft, sung, rtl)
                val em = emphs[ri to fi]
                // How far each letter of a held word stands from its rest place. The fill edge and
                // its light travel WITH the letters: fixed where they sit at rest, the edge fell in
                // the gap the spread opens, a hard line at every syllable split.
                val shifts = em?.let { letterShifts(it, f.text, fm) }
                // A held word's light goes under its letters, so their ink covers it.
                if (em != null) drawEmph(c, em, px, gy - rise, fm, glowInk, act,
                                         edge.takeIf { it != Float.POSITIVE_INFINITY && !rtl }, soft, shifts!!)
                paint.shader = shader
                paint.color = withAlpha(sung, act)
                if (em != null) drawLetters(c, em, f.text, px, gy - rise, fm, shifts) { shader }
                else glide(c, f.text, px, gy - rise, fm)
                paint.shader = null
                if (turning) c.restore()
            }
            ry += fm.height() * 1.06f + placed.rubyH
        }
        val rfm = placed.romanFace ?: return
        val rp = rfm.paint
        ry += fm.height() * 0.10f - fm.ascent() - placed.lead + rfm.ascent() + placed.romanLead
        val rsoft = fadeOf(rfm)
        for ((ri, row) in placed.roman.withIndex()) {
            val rtl = rowRtl(row)
            val sweep = sweepOf(row, ox, pos)
            for (f in row) {
                val s = f.start
                val e = f.end
                if (s == null || e == null) continue
                val frac = when {
                    pos >= e -> 1.0f
                    pos <= s -> 0.0f
                    else -> ((pos - s) / max(1e-6, e - s)).toFloat()
                }
                val px = ox + f.x
                val edge = fillEdge(sweep, px, f.w, frac, rsoft, rtl)
                if (edge.isNaN()) continue
                rp.shader = fillTo(edge, rsoft, sung, rtl)
                rp.color = withAlpha(sung, act * 0.85f)
                c.drawText(f.text, px, ry, rp)
                rp.shader = null
            }
            romanReads(c, placed, ri, ox, ry, withAlpha(sung, act * 0.85f), pos)
            ry += rfm.height() * 1.04f + placed.romanBand
        }
    }

    /**
     * The readings set over one row.
     *
     * Drawn twice like everything else: once in the base colour under the
     * whole line, and once in the sung colour over the part of it the voice
     * has passed -- so a furigana lights with the kanji it reads rather than
     * sitting there in one colour while the word underneath fills.
     *
     * [sung] null means this is the base pass.
     */
    private fun drawSets(c: Canvas, ln: Line, placed: Placed, ri: Int, ox: Float,
                         gy: Float, alpha: Float,
                         lifted: Map<Pair<Int, Int>, Float>,
                         row: List<Stamped>, sung: Int?, pos: Double) {
        val rufm = placed.rubyFace ?: return
        val sets = placed.ruby.getOrNull(ri).orEmpty()
        if (sets.isEmpty()) return
        val paint = rufm.paint
        val was = paint.color
        val wasShader = paint.shader
        paint.shader = null
        val by = readBase(gy, placed.face, placed.rubyH, rufm, placed.place)
        for (set in sets) {
            val s = set.start
            val e = set.end
            if (sung != null && (s == null || pos < s)) continue
            // The reading rides the lift of the fragment it sits over.
            val fi = below(row, set, rufm, placed.place)
            val lift = lifted[ri to fi] ?: 0f
            paint.color = if (sung == null) withAlpha(v.baseColor(ln), alpha)
                else withAlpha(sung, alpha * (if (e != null && pos >= e) 1.0f else 0.55f))
            c.drawText(set.text, ox + set.cx - rufm.advance(set.text) / 2,
                       by - lift, paint)
        }
        paint.color = was
        paint.shader = wasShader
    }

    /** Which fragment of [row] a reading belongs to: the one it stands over, else the nearest. */
    private fun below(row: List<Stamped>, set: Reading, small: Face, place: String): Int {
        val at = readAt(set, small, place)
        val on = row.indexOfFirst { at >= it.x && at < it.x + it.w }
        return if (on >= 0) on else row.indices.minByOrNull { abs((row[it].x + row[it].w / 2) - at) } ?: 0
    }

    /** One romanised row's own readings; with a [pos], only as far as each has been sung. */
    private fun romanReads(c: Canvas, placed: Placed, ri: Int, ox: Float, ry: Float, ink: Int, pos: Double?) {
        val small = placed.romanRubyFace ?: return
        val rfm = placed.romanFace ?: return
        val by = readBase(ry, rfm, placed.romanBand, small, placed.place)
        val paint = small.paint
        for (set in placed.romanRuby.getOrNull(ri).orEmpty()) {
            val w = small.advance(set.text)
            val x = ox + set.cx - w / 2
            paint.shader = null
            if (pos != null) {
                val s = set.start ?: continue
                val e = set.end ?: continue
                if (pos <= s) continue
                if (pos < e) {
                    val edge = x + w * ((pos - s) / max(1e-6, e - s)).toFloat()
                    paint.shader = fillTo(edge, fadeOf(small), ink)
                }
            }
            paint.color = ink
            c.drawText(set.text, x, by, paint)
            paint.shader = null
        }
    }

    /**
     * The sung half of the readings over one row where the row keeps one light: filled where the
     * light stands on the kanji under it, not switched on with it (the desktop's _paint_line_at).
     */
    private fun sweepSets(c: Canvas, placed: Placed, ri: Int, ox: Float, gy: Float, act: Float,
                          lifted: Map<Pair<Int, Int>, Float>, row: List<Stamped>, sung: Int,
                          pos: Double, sweep: FloatArray?) {
        val rufm = placed.rubyFace ?: return
        val sets = placed.ruby.getOrNull(ri).orEmpty()
        if (sets.isEmpty()) return
        val paint = rufm.paint
        val was = paint.color
        val wasShader = paint.shader
        val soft = fadeOf(rufm)
        val by = readBase(gy, placed.face, placed.rubyH, rufm, placed.place)
        for (set in sets) {
            val s = set.start ?: continue
            val e = set.end ?: continue
            val fi = below(row, set, rufm, placed.place)
            val rw = rufm.advance(set.text)
            val rx = ox + set.cx - rw / 2
            var frac = if (pos >= e) 1f else if (pos <= s) 0f else ((pos - s) / max(1e-6, e - s)).toFloat()
            val under = row.getOrNull(fi)
            if (under != null && frac > 0f && frac < 1f)
                frac = ((ox + under.x + under.w * frac - rx) / max(1e-6f, rw)).coerceIn(0f, 1f)
            val edge = fillEdge(sweep, rx, rw, frac, soft)
            if (edge.isNaN()) continue
            paint.shader = fillTo(edge, soft, sung)
            paint.color = withAlpha(sung, act)
            c.drawText(set.text, rx, by - (lifted[ri to fi] ?: 0f), paint)
        }
        paint.color = was
        paint.shader = wasShader
    }

    /**
     * One held word's characters, each at its own brightness.
     *
     * Drawn over the fill rather than instead of it: the fill says where the
     * voice is and this says how hard the note is being held, and a word being
     * held is still a word being sung.
     */
    private fun drawEmph(c: Canvas, emph: Emph, px: Float, baseline: Float,
                         fm: Face, sung: Int, act: Float, edge: Float?, soft: Float,
                         shifts: FloatArray) {
        // The light behind each character of a held word, as the desktop's
        // `emph_glow` draws it: a blurred halo, added, under the letter and
        // only where the fill has reached -- never the letter drawn twice.
        // Faded out across the edge, which each letter carries along with it,
        // and at the word's own light on the letter being reached ([spill]).
        // A null edge is a fragment sung whole.
        val cache = v.halos ?: return
        val xs = letterXs(emph, px, fm)
        emphPaint.colorFilter = android.graphics.PorterDuffColorFilter(sung, android.graphics.PorterDuff.Mode.SRC_IN)
        for ((i, p) in emph.parts.withIndex()) {
            val x = xs[i]
            val at = edge?.plus(shifts[i])
            if (at != null && at + soft <= x) continue
            val radius = haloRadius(p, emph, fm)
            val pad = radius * 3
            val right = haloRight(p, x, radius, fm)
            val light = spill(p.light, emph.lit, at, soft, right)
            if (light <= 0.004f) continue
            val pm = cache.get(p.text, fm, radius) ?: continue
            val gw = pm.width.toFloat(); val gh = pm.height.toFloat()
            val ccx = x - pad + gw / 2
            val ccy = baseline - fm.ascent() - pad + gh / 2 - p.up
            emphPaint.alpha = (min(1f, act * light * EMPH_HALO_SCALE) * 255).toInt()
            val box = android.graphics.RectF(ccx - gw * p.scale / 2, ccy - gh * p.scale / 2,
                                             ccx + gw * p.scale / 2, ccy + gh * p.scale / 2)
            if (at == null || at - soft >= right) {
                c.drawBitmap(pm, android.graphics.Rect(0, 0, pm.width, pm.height), box, emphPaint)
                continue
            }
            // Only the letters the edge is crossing: the halo, faded out to the right of it.
            if (at + soft <= box.left) continue
            val halo = android.graphics.BitmapShader(pm, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            halo.setLocalMatrix(android.graphics.Matrix().apply {
                setScale(box.width() / gw, box.height() / gh); postTranslate(box.left, box.top)
            })
            emphPaint.shader = android.graphics.ComposeShader(halo,
                LinearGradient(at - soft, 0f, at + soft, 0f, -1, 0x00FFFFFF, Shader.TileMode.CLAMP),
                android.graphics.PorterDuff.Mode.DST_IN)
            c.drawRect(box, emphPaint)
            emphPaint.shader = null
        }
    }

    /** How far the light behind one letter is blurred, and where it ends on the right. */
    internal fun haloRadius(p: Lit, emph: Emph, fm: Face): Int =
        max(1, Math.round(glowOf(p.text, fm, emph.held).radius * EMPH_HALO_SIZE * 0.5f))
    internal fun haloRight(p: Lit, x: Float, radius: Int, fm: Face): Float {
        val wide = fm.advance(p.text) + radius * 6
        return x - radius * 3 + wide / 2 + wide * p.scale / 2
    }

    /** How far each letter of a held fragment stands from where it sits at rest -- the desktop's `emph_shifts`. */
    internal fun letterShifts(emph: Emph, text: String, fm: Face): FloatArray {
        val rest = fm.offsets(text.trimEnd(), emph.parts.map { it.text })
        return FloatArray(emph.parts.size) { i -> emph.parts[i].dx.let { if (it.isNaN()) 0f else it - rest[i] } }
    }

    private val emphPaint = Paint().apply {
        isAntiAlias = true; isFilterBitmap = true
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    }

    /** Where each letter of a held fragment stands: its placed spot, or its rest place where none was given. */
    private fun letterXs(emph: Emph, px: Float, fm: Face, text: String? = null): FloatArray {
        val out = FloatArray(emph.parts.size)
        val rest = text?.let { fm.offsets(it.trimEnd(), emph.parts.map { p -> p.text }) }
        var at = px
        for ((i, p) in emph.parts.withIndex()) {
            out[i] = if (!p.dx.isNaN()) px + p.dx else rest?.let { px + it[i] } ?: at
            at += fm.advance(p.text)
        }
        return out
    }

    /** One letter at its own height and its own size, about its own middle. */
    private fun letter(c: Canvas, p: Lit, x: Float, baseline: Float, fm: Face) {
        val y = baseline - p.up
        if (p.scale == 1f) { glide(c, p.text, x, y, fm); return }
        val w = fm.advance(p.text)
        c.save()
        c.scale(p.scale, p.scale, x + w * 0.5f, y - fm.ascent() * 0.35f)
        glide(c, p.text, x, y, fm)
        c.restore()
    }

    /** A word's picture, white on clear, with room round it for the overhang. */
    private class Mask(val bm: android.graphics.Bitmap, val pad: Float)

    private var maskBytes = 0L
    private val masks = object : LinkedHashMap<Any, Mask>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Mask>): Boolean {
            if (maskBytes <= MASK_BUDGET) return false
            maskBytes -= eldest.value.bm.byteCount
            eldest.value.bm.recycle()
            return true
        }
    }
    private val maskPaint = Paint()

    private fun maskOf(text: String, fm: Face): Mask? {
        val key = Triple(text, fm.paint.textSize, System.identityHashCode(fm.paint.typeface))
        masks[key]?.let { return it }
        val pad = kotlin.math.ceil(fm.height() * 0.22f)
        val w = kotlin.math.ceil(fm.advance(text) + 2 * pad).toInt()
        val h = kotlin.math.ceil(fm.height() + 2 * pad).toInt()
        if (w <= 0 || h <= 0 || w.toLong() * h > 4_000_000L) return null
        val bm = runCatching { android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ALPHA_8) }.getOrNull() ?: return null
        maskPaint.set(fm.paint)
        maskPaint.shader = null
        maskPaint.color = android.graphics.Color.WHITE
        Canvas(bm).drawText(text, pad, pad + fm.ascent(), maskPaint)
        val m = Mask(bm, pad)
        maskBytes += bm.byteCount
        masks[key] = m
        return m
    }

    /**
     * Text at a height between two pixel rows -- a rising word, a floating
     * letter -- the way the desktop's `lifted_word` does it: drawn once into a
     * picture and that picture placed at its true height, coloured by the
     * paint as it stands (its colour, its fill gradient). drawText would land
     * it on the nearest row, so a slow rise went up a pixel at a time.
     */
    private fun glide(c: Canvas, text: String, x: Float, baseline: Float, fm: Face) {
        val d = max(1f, v.density)
        if (abs(baseline * d - Math.round(baseline * d)) < 0.02f) { c.drawText(text, x, baseline, fm.paint); return }
        val m = maskOf(text, fm) ?: run { c.drawText(text, x, baseline, fm.paint); return }
        c.drawBitmap(m.bm, x - m.pad, baseline - fm.ascent() - m.pad, fm.paint)
    }

    /**
     * A held fragment drawn a letter at a time, in the paint as it stands (with [shader] for the
     * fill). With [shifts], the fill moves along with each letter, so every one is filled exactly
     * as far as it would be standing still.
     */
    private inline fun drawLetters(c: Canvas, emph: Emph, text: String, px: Float, baseline: Float, fm: Face,
                                   shifts: FloatArray? = null,
                                   shader: () -> android.graphics.Shader?) {
        if (emph.parts.joinToString("") { it.text } != text.trim()) { fm.paint.shader = shader(); c.drawText(text, px, baseline, fm.paint); return }
        val xs = letterXs(emph, px, fm, text)
        val fill = shader()
        fm.paint.shader = fill
        for ((i, p) in emph.parts.withIndex()) {
            val by = if (fill != null && shifts != null) shifts[i] else 0f
            if (abs(by) < 0.01f) { letter(c, p, xs[i], baseline, fm); continue }
            // The gradient sits still in the canvas, so the canvas is what is moved.
            c.save()
            c.translate(by, 0f)
            letter(c, p, xs[i] - by, baseline, fm)
            c.restore()
        }
    }

    /** How much wider than the line's own blur the trailing glow is. */
    private val allGlowSpread = 2

    /** How bright it gets at the sweeping edge. */
    private val allGlowLevel = 0.8f

    /** And how bright it settles to behind that edge. */
    private val allGlowPast = 0.4f

    /** How far back from the edge the brighter part reaches, in line heights. */
    private val allGlowTrail = 1.6f

    private val trailSteps = 7

    private val glowPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
        // Light ADDS. Laid over normally this would be a grey film on the
        // background between the words; added, the gaps take nothing.
        xfermode = android.graphics.PorterDuffXfermode(
            android.graphics.PorterDuff.Mode.ADD)
    }

    /**
     * A halo behind every word the voice has already been through.
     *
     * The halo the fill draws is one word's: it comes up under the syllable
     * being sung and goes out behind it, so exactly one word is lit at a time.
     * This is the other thing a glow can be -- the light STAYS. What travels
     * along the line is the EDGE of it.
     *
     * Three things make it light rather than fog. It is drawn in the line's
     * sung colour and not in the base ink: a blurred copy of the same grey the
     * text is already in, added back over itself, is the line out of focus,
     * which is the depth blur. It stops where the voice has, so it is the
     * fill's own shadow and moves with it. And it is added.
     *
     * Nothing is rasterised twice to get it: the picture already exists.
     * `bake` keeps one drawing of the line per blur level and it takes a
     * colour, so the light is that same drawing in the sung colour at a wider
     * level -- one more entry beside the ones the depth blur is already
     * keeping.
     */
    private fun allGlow(c: Canvas, ln: Line, placed: Placed, ox: Float, y: Float,
                        lo: Int, act: Float, pos: Double,
                        lifted: Map<Pair<Int, Int>, Float> = emptyMap(),
                        emphs: Map<Pair<Int, Int>, Emph> = emptyMap()) {
        if (v.wordGlow <= 0f || act <= 0.01f) return
        val cache = v.pictures ?: return
        val fm = placed.face
        val pitch = fm.height() * 1.06f + placed.rubyH
        val soft = max(0.75f, v.edge * fm.height() * 0.22f)
        val lit = placed.rows.map { sungEdge(it, pos) }
        val last = lit.indexOfLast { it != null }
        if (last < 0) return

        // Never sharper than the text it belongs to: a halo crisper than the
        // line is the ghost copy this avoids, and a distant line is soft.
        val level = min(LineCache.MAX_BLUR, lo + allGlowSpread)
        val sung = v.sungColor(ln)
        val key = LineCache.Key(
            ink = listOf(ln.text, ln.background, v.periodic), width = v.lyricWidth.toInt(),
            blur = level, size = fm.paint.textSize, align = alignOf(ln),
            color = sung)
        val pm = cache.get(key) { bake(ln, placed, level, sung) } ?: return
        val pad = padOf(pm)
        val full = min(1.0f, act * allGlowLevel * v.wordGlow)
        val past = full * allGlowPast
        val trail = allGlowTrail * fm.height()

        fun band(ri: Int): Pair<Float, Float> {
            val top = if (ri == 0) 0f else pad + ri * pitch
            val bot = if (ri < placed.rows.size - 1 || placed.roman.isNotEmpty())
                pad + (ri + 1) * pitch else pm.height.toFloat()
            return top to bot
        }
        fun pass() {
            for ((ri, edgeOrNull) in lit.withIndex()) {
                val edge = edgeOrNull ?: continue
                val (top, bot) = band(ri)
                if (ri < last) {
                    strip(c, pm, ox - pad, y - pad, 0f, pm.width.toFloat(), top, bot, past)
                    continue
                }
                strip(c, pm, ox - pad, y - pad, 0f, pad + edge - trail, top, bot, past)
                ramp(c, pm, ox - pad, y - pad, pad + edge - trail, pad + edge - soft,
                     top, bot, past, full, trailSteps)
                ramp(c, pm, ox - pad, y - pad, pad + edge - soft, pad + edge + soft,
                     top, bot, full, 0f, soft.toInt().coerceIn(1, 8))
            }
        }

        // The light has to stand where the words stand: a word lifted, or a
        // held word bent letter by letter, takes its stretch of the glow with
        // it, cut out of the plain pass -- the desktop's `glow_lifts`. Drawn
        // in place it was a still, blurred copy of the word under the moving one.
        val pieces = ArrayList<FloatArray>()      // row, x0, x1, dy, dx -- in screen x
        for ((ri, row) in placed.rows.withIndex()) for ((fi, f) in row.withIndex()) {
            val lift = lifted[ri to fi] ?: 0f
            val x = ox + f.x
            val em = emphs[ri to fi]
            if (em != null && em.bends) {
                val xs = letterXs(em, x, fm, f.text)
                val rests = fm.offsets(f.text.trimEnd(), em.parts.map { it.text })
                for ((k, p) in em.parts.withIndex()) {
                    val r0 = x + rests[k]
                    val r1 = if (k + 1 < rests.size) x + rests[k + 1] else r0 + fm.advance(p.text)
                    pieces.add(floatArrayOf(ri.toFloat(), r0, r1, lift + p.up, xs[k] - r0))
                }
            } else if (lift >= 0.25f) pieces.add(floatArrayOf(ri.toFloat(), x, x + f.w, lift, 0f))
        }
        // Neighbours that moved alike are one stretch: a whole risen line is
        // a pass or two, not one per syllable.
        val merged = ArrayList<FloatArray>()
        for (p in pieces) {
            val q = merged.lastOrNull()
            if (q != null && q[0] == p[0] && abs(q[3] - p[3]) < 0.25f && abs(q[4] - p[4]) < 0.25f && p[1] - q[2] < 1f)
                q[2] = max(q[2], p[2])
            else merged.add(p.copyOf())
        }
        pieces.clear(); pieces.addAll(merged)
        if (pieces.isEmpty()) { pass(); return }
        val atY = y - pad
        fun rect(p: FloatArray, moved: Boolean): android.graphics.RectF {
            val (top, bot) = band(p[0].toInt())
            val dx = if (moved) p[4] else 0f
            val dy = if (moved) p[3] else 0f
            return android.graphics.RectF(Math.round(p[1] + dx).toFloat(), atY + top - dy - 2f,
                                          Math.round(p[2] + dx).toFloat(), atY + bot - dy)
        }
        c.save()
        for (p in pieces) { c.clipOutRect(rect(p, false)); c.clipOutRect(rect(p, true)) }
        pass()
        c.restore()
        for (p in pieces) {
            c.save()
            c.clipRect(rect(p, true))
            c.translate(p[4], -p[3])
            pass()
            c.restore()
        }
    }

    /** One slice of the glow picture, at one opacity. */
    private fun strip(c: Canvas, pm: Bitmap, atX: Float, atY: Float,
                      x0: Float, x1: Float, top: Float, bot: Float, a: Float) {
        if (a <= 0.004f || x1 <= x0) return
        // Nothing to draw where the clip already shuts it out: a moved word's
        // pass would otherwise draw the whole line's light to show a letter of it.
        if (c.quickReject(atX + x0, atY + top, atX + x1, atY + bot)) return
        c.save()
        c.clipRect(atX + x0, atY + top, atX + x1, atY + bot)
        glowPaint.alpha = (a.coerceIn(0f, 1f) * 255).toInt()
        c.drawBitmap(pm, atX, atY, glowPaint)
        c.restore()
    }

    /** The same, fading from one opacity to another across its width. */
    private fun ramp(c: Canvas, pm: Bitmap, atX: Float, atY: Float,
                     x0: Float, x1: Float, top: Float, bot: Float,
                     a0: Float, a1: Float, steps: Int) {
        if (x1 <= x0) return
        val w = (x1 - x0) / steps
        for (k in 0 until steps) {
            val a = a0 + (a1 - a0) * (k + 0.5f) / steps
            strip(c, pm, atX, atY, x0 + k * w, x0 + (k + 1) * w, top, bot, a)
        }
    }

    /**
     * An instrumental break, the way Apple Music shows it.
     *
     * Three dots that fill across the gap, so a forty-second solo is not just
     * dead air. They breathe on a slow sine while the break is live, and swell
     * once more in the last eighth of it as a cue that the words are coming
     * back.
     */
    private fun drawDots(c: Canvas, ln: Line, fm: Face, ox: Float, y: Float,
                         pos: Double, act: Float, alpha: Float) {
        val start = ln.start ?: return
        val end = ln.end ?: return
        val r = fm.height() * 0.19f
        val gap = r * 3.4f
        val span = max(1e-6, end - start)
        val t = ((pos - start) / span).coerceIn(0.0, 1.0).toFloat()
        val run = gap * 2
        val slack = when (alignOf(ln)) {
            "center" -> (v.lyricWidth - run) / 2
            "right" -> v.lyricWidth - run - r
            else -> 0f
        }
        val cx = ox + r + slack
        val cy = y + fm.height() * 0.55f
        val cue = if (t > 0.88f) max(0f, (t - 0.88f) / 0.12f) else 0f
        for (k in 0 until 3) {
            val fill = (t * 3 - k).coerceIn(0f, 1f)
            val breathe = 1.0f + 0.10f * sin(v.now * 2.4 + k * 0.8).toFloat() * act
            val rad = r * (0.62f + 0.40f * fill + 0.25f * cue) * breathe
            val a = (alpha * (0.22f + 0.78f * fill) * (0.30f + 0.70f * act))
                .coerceIn(0f, 1f)
            dotPaint.color = (((255 * a).toInt() shl 24) or 0x00EAEAEA)
            c.drawCircle(cx + k * gap, cy, rad, dotPaint)
        }
    }

    private val dotPaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.FILL
    }

    /**
     * The halo behind one word, swelling and fading with the note.
     *
     * The swell is a half-sine over the fragment's own span, so the light
     * comes up under the syllable and goes out behind it: at any moment
     * exactly one word in the column is lit. The shimmer is a slow wobble on
     * top, keyed off the word's own start so that two words lit at once do not
     * pulse in lockstep.
     */
    private fun drawHalo(c: Canvas, core: String, fm: Face, px: Float, gy: Float,
                         rise: Float, frac: Float, act: Float, held: Float,
                         sung: Int) {
        if (core.isEmpty()) return
        val cache = v.halos ?: return
        val (radius, strength) = glowOf(core, fm, held)
        val pm = cache.get(core, fm, radius) ?: return
        val swell = sin(Math.PI * frac).toFloat().pow(0.7f)
        val shimmer = 0.86f + 0.14f * sin(v.now * 6.5 + px * 0.05).toFloat()
        val grow = 1.0f + 0.38f * swell * strength
        val pad = radius * 3
        val gw = pm.width.toFloat()
        val gh = pm.height.toFloat()
        val ccx = px - pad + gw / 2
        val ccy = gy - fm.ascent() - pad + gh / 2 - rise
        haloPaint.alpha = (min(1.0f, act * (0.16f + 0.66f * strength) * swell *
                               shimmer * v.glowScale) * 255).toInt()
        haloPaint.colorFilter = android.graphics.PorterDuffColorFilter(
            sung, android.graphics.PorterDuff.Mode.SRC_IN)
        c.drawBitmap(pm,
            android.graphics.Rect(0, 0, pm.width, pm.height),
            android.graphics.RectF(ccx - gw * grow / 2, ccy - gh * grow / 2,
                                   ccx + gw * grow / 2, ccy + gh * grow / 2),
            haloPaint)
    }

    private val haloPaint = Paint().apply { isAntiAlias = true; isFilterBitmap = true }

    private fun withAlpha(color: Int, a: Float): Int {
        val alpha = ((color ushr 24) * a.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (color and 0x00FFFFFF)
    }

    /**
     * The word being sung right now, and where it sits.
     *
     * Only one at a time: whichever fragment the clock is inside. The base
     * layer skips it and the overlay turns it about the same centre, so the
     * word rotates once rather than being drawn twice at two angles.
     */
    internal fun spinFrag(rows: List<List<Stamped>>, pos: Double): Pair<Int, Int>? {
        if (v.spin <= 0f) return null
        for ((ri, row) in rows.withIndex()) {
            for ((fi, f) in row.withIndex()) {
                val s = f.start ?: continue
                val e = f.end ?: continue
                if (pos < s || pos >= e || f.text.isBlank()) continue
                return ri to fi
            }
        }
        return null
    }

    /** Where a word that is on its way out of the window has got to. */
    data class Flight(val lift: Float, val left: Float, val grow: Float)

    /** The flip-out after the word, at speed 1, seconds (renderers.py FLIP). */
    private val FLIP = 0.18
    /** The shrink when there is no sung length to use (FLIP_SHRINK). */
    private val FLIP_SHRINK = 0.14

    /** How long the flip-out lasts, from the word's end to gone. */
    internal fun floatSpan(): Double = FLIP / max(0.25f, v.floatUp).toDouble()

    /**
     * (lift, opacity left, scale) of a word sung from [at] to [end], or null
     * before [at]; song clock. Shrinks in place over its own length, then
     * flips upside down (a negative scale), growing, rising about three lines
     * and fading -- Spicy's flip, the desktop's `float_of` since 2026-11-07.
     *
     * Driven by the clock and not the wall: a pause holds a half-gone word
     * where it had got to, and the same second of the song looks the same twice.
     */
    internal fun floatOf(at: Double?, pos: Double, end0: Double? = null): Flight? =
        flightOf(v.floatUp, at, pos, end0, v.face(false).height())

    /** How far apart the three dots of an interlude let go. */
    private val dotStagger = 0.34

    /**
     * Where each of the three dots of an interlude has got to, or null.
     *
     * The dots are a countdown rather than a lyric, so they do not leave one
     * at a time across the whole of a break the way syllables leave across a
     * line: a dot let go at the third of a forty-second solo would be gone for
     * half a minute of nothing, and what is left behind is a countdown with no
     * numerals in it. They leave at the END, one after another, the last of
     * them landing exactly as the words come back -- so the break finishes on
     * an empty window and the line arrives into it.
     */
    internal fun dotFlights(ln: Line, pos: Double): List<Flight?>? {
        if (v.floatUp <= 0f) return null
        val end = ln.end ?: return null
        // The whole of one flight: the shrink, then the flip (renderers.py dot_flights).
        val span = (FLIP_SHRINK + FLIP) / max(0.25f, v.floatUp).toDouble()
        val start = ln.start
        return (0 until 3).map { k ->
            val at = end - span * (1.0 + (2 - k) * dotStagger)
            floatOf(if (start == null) at else max(start, at), pos)
        }
    }

    /**
     * Every fragment already on its way out, keyed (romaji?, row, index).
     *
     * One flight per SYLLABLE, and each one sets off the moment that syllable
     * is SUNG rather than when its note is over, so the word leaves while the
     * voice is still on it -- the fill sweeps across it on the way up and the
     * halo goes with it. That is the whole of the effect: the line comes apart
     * in the order it is being sung, the front of it already up the window
     * while the last word is still being held.
     *
     * A line-timed document has one fragment to a line and so the line goes up
     * as a slab, which is the only thing it can be given.
     */
    internal fun floatLifts(rows: List<List<Stamped>>, rrows: List<List<Stamped>>,
                            ln: Line, pos: Double): Map<Triple<Boolean, Int, Int>, Flight> {
        if (v.floatUp <= 0f) return emptyMap()
        val out = HashMap<Triple<Boolean, Int, Int>, Flight>()
        for ((isRom, rws) in listOf(false to rows, true to rrows)) {
            for ((ri, row) in rws.withIndex()) {
                for ((fi, f) in row.withIndex()) {
                    (if (f.start != null) floatOf(f.start, pos, f.end) else floatOf(ln.start, pos))?.let {
                        out[Triple(isRom, ri, fi)] = it
                    }
                }
            }
        }
        return out
    }

    /**
     * What focus mode does to a line [dist] lines from the one being sung.
     *
     * Returns (hush, mute) -- a multiplier on the un-sung opacity, and whether
     * the line gives up its sung overlay as well -- or null for a line focus
     * takes off the screen altogether.
     *
     * In a column that SCROLLS the hard edge is never seen: by the time a line
     * is far enough out for the cut to reach it, the viewport gradient has all
     * but finished it off, so what focus deletes is something already
     * invisible and what the reader sees is the periphery blurring away.
     */
    internal open fun focusTrim(dist: Int): Pair<Float, Boolean>? {
        // No guard for focus being off. The caller asks this only when it is
        // on, exactly as the desktop does, and a guard here would be a second
        // copy of that rule -- answering differently from the desktop for a
        // setting neither of them ever asks about.
        val edge = v.focus + 1
        if (dist > edge) return null
        return if (dist == edge) 0.35f to true else 1.0f to false
    }

    /**
     * How far along a row the voice has got, in line-local pixels, or null.
     *
     * The right edge of the longest run of fragments from the START of the row
     * that the clock is level with or past -- so it stops at the first word
     * the voice has not reached, and the word it stops inside contributes its
     * own fraction of itself.
     *
     * Walking a run rather than taking the furthest lit fragment is what keeps
     * this honest where a source stamps a line out of order, which they do:
     * furthest-lit would run the light out to a word the voice is nowhere near
     * because its stamps happen to sit early.
     */
    internal fun sungEdge(row: List<Stamped>, pos: Double): Float? {
        var edge: Float? = null
        for (f in row) {
            val s = f.start
            val e = f.end
            if (s == null || e == null || pos <= s) break
            if (pos >= e) { edge = f.x + f.w; continue }
            edge = f.x + f.w * ((pos - s) / max(1e-6, e - s)).toFloat()
            break
        }
        return edge
    }
}

/** The flip-out after the word, at speed 1, seconds (renderers.py FLIP), and the shrink with no sung length (FLIP_SHRINK). */
internal const val FLIP_OUT = 0.18
internal const val FLIP_SHRINK_ALONE = 0.14

/**
 * Float away for one word sung from [at] to [end0], at [pos] -- the
 * desktop's `Renderer.float_of`, shared by Flow and Spicy: it shrinks in
 * place over its own length, then flips upside down (a negative scale),
 * growing, rising three [unit]s and fading. Null when off or not reached.
 */
internal fun flightOf(up: Float, at: Double?, pos: Double, end0: Double?, unit: Float): Flow.Flight? {
    if (up <= 0f || at == null || pos <= at) return null
    val k = max(0.25f, up).toDouble()
    val end = if (end0 == null || end0 <= at) at + FLIP_SHRINK_ALONE / k else end0
    if (pos < end) return Flow.Flight(0f, 1f, (1.0 - (pos - at) / (end - at)).toFloat())
    val u = min(1.0, (pos - end) / (FLIP_OUT / k))
    return Flow.Flight((unit * 3.0 * u.pow(1.3)).toFloat(), if (u <= 0.0) 1f else (0.6 * (1.0 - u)).toFloat(),
                       (-2.2 * u.pow(1.2)).toFloat())
}

/** Seconds a line's last flight still has to run after its [end], or null with none (renderers.py float_gone). */
internal fun floatGone(up: Float, end: Double?, pos: Double): Double? {
    if (end == null || up <= 0f) return null
    val k = max(0.25f, up).toDouble()
    return max(0.0, end + (FLIP_SHRINK_ALONE + FLIP_OUT) / k - pos)
}
