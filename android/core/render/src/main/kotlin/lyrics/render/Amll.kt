package lyrics.render

import android.graphics.Canvas
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The stack again, moved the way Apple Music-like Lyrics moves it.
 *
 * Ported from `Amll` in `aligner/renderers.py`. Everything about the WORDS is
 * the stack's: the same plan, the same blurred pictures for distant lines, the
 * same fill sweeping through the line being sung, the same rise and pop and
 * dots. What is different is how the column gets from one line to the next.
 *
 * The stack scrolls. There is one number the view eases toward the line being
 * sung, and every line is a fixed distance from every other, so the whole
 * thing arrives together like a page being slid.
 *
 * This does not scroll at all. Every line is given its own place and its own
 * spring to get there, and the springs are let go in order down the column,
 * each a little after the one above it. A line change therefore moves the top
 * of the column first and the bottom of it last, and for the fifth of a second
 * in between the column is not straight: it is a wave passing down it. That is
 * the whole effect, and it cannot be had by easing a scroll, because a scroll
 * has one number and a wave needs one per line.
 *
 * Because the lines carry themselves the scroll is left at 0 and the wheel
 * does nothing -- the same bargain the pinned renderers make. AMLL's own
 * touch-and-wheel engine is not ported.
 */
class Amll(v: View) : Flow(v) {

    override val name = "amll"
    override val scrolls = false

    /**
     * No per-word halo here.
     *
     * The stack's halo comes up under the syllable being sung; this renderer
     * lights a held word character by character instead, which is the thing
     * it is a port of. Drawing both puts two lights on one word.
     */
    override val halo = false

    /** Where down the window the line being sung sits. */
    private val align = 0.35f

    /** How much smaller a line that is not being sung is drawn. */
    private val scaleDown = 0.97

    /** How long each line waits after the one above it before setting off. */
    private val stagger = 0.05

    /** And how that wait shortens going down the column. */
    private val staggerDecay = 1.05

    /** The most one frame may advance the springs, however long it really was. */
    private val maxStep = 0.10

    /** How far a position may drift from the wall before it is a seek. */
    private val jitter = 0.15
    private val drift = 0.5

    /** Past this, a frame took so long that nothing about it is evidence. */
    private val untrusted = 0.8

    /** How near a seek has to land to a line's start to count as a tap on it. */
    private val clickSnap = 0.05

    /** Under this a scale is not worth a transform. See [scaled]. */
    private val scaleEps = 5e-4

    private var key: Any? = null
    private var ys = mutableListOf<Spring>()
    private var scales = mutableListOf<Spring>()
    private var lastPos: Double? = null
    private var lastT: Double? = null
    private var wall = 0.0
    private var lastTop: Float? = null
    private var sought: Int? = null
    private var focalWas: Int? = null
    private var early = 0
    private var jolt = false

    /**
     * A new SONG under the renderer means new springs.
     *
     * Everything remembered here is remembered by LINE NUMBER, and a line
     * number means nothing once the next song is on.
     *
     * Keyed on the TRACK, which is the only thing that answers the question. A
     * document is replaced far more often than the song changes: a better
     * source arriving mid-song hands over a new one, and the reader would be
     * told about it by the whole column flying in from below to announce
     * lyrics that were already on screen.
     *
     * Keying on the list it came in is wrong -- every replacement is a new
     * list. Keying on the WORDS is wrong too, and less obviously: a better
     * source is a different transcription, so the punctuation and the capitals
     * move, and the interlude markers go in where the gaps are, so a corrected
     * clock can add or drop a line and change the count.
     */
    private fun rebase(plan: Plan, height: Int): Boolean {
        val tid = v.trackId
        val k: Any = if (tid.isNotEmpty()) "tid" to tid
                     else "ink" to (v.lines.size to v.lines.map { it.text }.hashCode())
        val same = key == k
        key = k
        if (same && ys.size == plan.lines.size) return false
        if (same && ys.isNotEmpty()) {
            // The same song, a different number of lines: the springs are
            // resized, and the new ones start where the last one is rather
            // than below the window, because the column is already up.
            val hold = ys.last().value
            ys = MutableList(plan.lines.size) { ys.getOrNull(it) ?: Spring(hold) }
            scales = MutableList(plan.lines.size) { scales.getOrNull(it) ?: Spring(1.0) }
            return false
        }
        // A new song starts two windows below the bottom, so it arrives by
        // flying up into place with the stagger running down it.
        val below = (height * 2).toDouble()
        ys = MutableList(plan.lines.size) { Spring(below) }
        scales = MutableList(plan.lines.size) { Spring(1.0) }
        lastPos = null
        lastT = null
        lastTop = null
        sought = null
        focalWas = null
        early = 0
        jolt = false
        return true
    }

    /**
     * Seconds since the last frame, clamped.
     *
     * The unclamped figure is kept, because the clamp is for the springs and
     * the seek detector needs the truth: a frame that really did take a second
     * is a frame the song really did advance a second in, and comparing that
     * against a tenth would call it a seek.
     */
    private fun step(): Double {
        val now = v.now
        val last = lastT
        lastT = now
        if (last == null) { wall = 0.0; return 0.0 }
        wall = max(0.0, now - last)
        return min(maxStep, wall)
    }

    /** Did the song JUMP, or did it just play on? */
    internal fun seeking(pos: Double, took: Double, playing: Boolean): Boolean {
        val last = lastPos
        lastPos = pos
        if (last == null) return true
        if (took > untrusted) return false
        val want = if (playing) took else 0.0
        return abs((pos - last) - want) > jitter + want * drift
    }

    /**
     * The line a seek landed on the start of, if it landed on one.
     *
     * Which is what a tap is, and what nothing else produces.
     */
    internal fun clicked(pos: Double, n: Int): Int? {
        for (i in 0 until min(n, v.lines.size)) {
            val ln = v.lines[i]
            val start = ln.start ?: continue
            if (ln.background || ln.credits.isNotEmpty()) continue
            if (abs(start - pos) <= clickSnap) return i
            if (start > pos + clickSnap) break
        }
        return null
    }

    /**
     * The line the column is built around.
     *
     * The view's own answer, so this renderer and every other one agree about
     * where the song is -- with one exception, for the case that answer is not
     * written for. The focus never scrolls away from a line that is still
     * sounding, which is right while the song is playing and wrong the instant
     * someone TAPS a line: a line beginning under the tail of the one before
     * it then lands on the line before it, and the column travels there, waits
     * for that line to finish, and only then goes on to the line actually
     * asked for. Two moves, and the first to the wrong place.
     *
     * So a seek that lands exactly on a line's own start pins the column to
     * that line and holds it until the song's own answer catches up. Nothing
     * about playback changes: this can only move the focus FORWARD.
     */
    internal fun focal(pos: Double, n: Int, isSeek: Boolean): Int {
        var i = v.focusLine(pos)
        if (i < 0 || i >= n) i = v.sounding.minOrNull() ?: 0
        i = max(0, min(n - 1, i))

        if (isSeek) sought = clicked(pos, n)
        sought?.let { s ->
            if (i >= s) sought = null else i = s
            focalWas = i
            early = 0
            return i
        }
        // A focus that jumps backwards by more than one is given three frames
        // to prove it, so a stamp out of order does not yank the column back.
        val was = focalWas
        if (was != null && i < was - 1) {
            early++
            if (early < 3) return was
        } else early = 0
        focalWas = i
        return i
    }

    /** Seconds between the line being sung and the one before it. */
    internal fun gapAt(focal: Int): Double? {
        if (focal <= 0 || focal >= v.lines.size) return null
        val here = v.lines[focal].start ?: return null
        val prev = v.lines[focal - 1].start ?: return null
        return max(0.0, here - prev)
    }

    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        if (!v.synced) {
            lastTop = null
            super.paint(c, x0, width, height, at)
            return
        }
        val plan = plan(width)
        tookHeight(0f)
        if (plan.lines.isEmpty()) { clearMarks(); return }

        val live = v.sounding
        val fresh = rebase(plan, height)
        val playing = v.playing
        val dt = step()
        val isSeek = seeking(at, wall, playing)
        val focus = focal(at, plan.lines.size, isSeek)

        // Held by the reader: the page stays on the line they took it at, so
        // nothing animates while they look elsewhere. Letting go is then the
        // one glide back to the song.
        val place = v.held.takeIf { it in plan.lines.indices } ?: focus
        val (stiff, damp) = springPolicy(isSeek, gapAt(place))

        // The column is placed so the focused line sits on the align band.
        val top = height * align - plan.lines[place].h / 2 - plan.lines[place].off

        val stride = plan.lines[place].h * 2.0f
        val shift = if (lastTop == null) 0f else top - lastTop!!
        // The stagger is only for a gentle move DOWN the column -- one line to
        // the next. A jump, a new song or a hand on the bar gets no wave,
        // because a wave over a jump is the whole column arriving twice.
        val gentle = lastTop != null && shift >= -stride && shift <= 0.01f
        lastTop = top
        var spacing = if (gentle && !(isSeek || fresh || jolt)) stagger else 0.0
        jolt = false
        val small = 1.0 + (scaleDown - 1.0) * (1.0 - v.browse)
        var delay = 0.0
        for ((i, entry) in plan.lines.withIndex()) {
            val y = top + entry.off
            val sp = ys[i]
            sp.setParams(stiff, damp, 0.9)
            if (fresh && i == focus) sp.setTarget(y.toDouble())
            else sp.setTarget(y.toDouble(), delay)
            sp.update(dt)

            val sc = scales[i]
            sc.setParams(100.0, 25.0, 2.0)
            val lit = i == focus || i in live
            sc.setTarget(if (lit || !playing) 1.0 else small, delay)
            sc.update(dt)

            if (y + entry.h >= 0) {
                delay += spacing
                if (i >= place) spacing /= staggerDecay
            }
        }

        clearMarks()
        val margin = 40f
        for ((i, entry) in plan.lines.withIndex()) {
            val y = ys[i].value.toFloat()
            markAt(i, y + v.scroll, entry.h, x0 + entry.lo, x0 + entry.hi)
            if (y + v.pinnedShift >= height + margin || y + entry.h + v.pinnedShift <= -margin) continue
            scaled(c, i, entry, scales[i].value.toFloat(), x0, width, y, at, live)
        }
    }

    /**
     * One line, under its own scale if it has one.
     *
     * The transform is skipped entirely at full size rather than applied as an
     * identity, because a canvas under ANY transform resamples the pictures
     * the stack blurs its distant lines into. The line being sung is the one
     * at full size, so the line that has to be sharp is the one that never
     * sees a transform.
     */
    private fun scaled(c: Canvas, i: Int, entry: Placed, s: Float, x0: Float,
                       width: Float, y: Float, at: Double, live: List<Int>) {
        if (abs(s - 1.0f) < scaleEps) {
            paintLine(c, i, v.lines[i], entry, x0, y, at, live)
            return
        }
        c.save()
        scaleAbout(c, s, x0, width, y, entry.h)
        paintLine(c, i, v.lines[i], entry, x0, y, at, live)
        c.restore()
    }

    /**
     * Held WORDS, not held syllables.
     *
     * This is the thing that stopped it firing at all on the desktop. AMLL
     * asks about a WORD -- the merged chunk, with the whole note's length on
     * it. The rows here are cut into SYLLABLES, and a note held two seconds
     * over three of them has not one syllable lasting a second, so the gate
     * turned every one of them down and nothing ever lit up.
     *
     * So the syllables are grouped back into the words they spell, the gate is
     * asked about the word, and the characters are dealt back out to the
     * syllables that own them.
     *
     * `syllHold` puts the unit back to the syllable, with its own bar. The
     * bar is the density knob: over the desktop's 71,922 timed pieces, 1.0s
     * lights 3.5% of them, 0.75s leaves something lit in a third of all lines,
     * 0.5s in over half, and 0.4s in seven in ten.
     */
    /**
     * No whole-syllable pop here, as on the desktop (`Amll.pop_of`): AMLL has
     * none. A held syllable moves through its emphasis, every other word only
     * floats. Popping each syllable on its own lifted the parts of a word
     * apart, so its splits showed.
     */
    override fun popLiftOf(s: Double?, e: Double?, pos: Double, act: Float, fm: Face): Float = 0f

    /**
     * How far each WORD has floated, on AMLL's schedule: one float per word,
     * over its own length (at least the rise time), never ahead of the word
     * before it -- the desktop's `Amll.word_lifts`. Every syllable of a word
     * at the same height: lifted a syllable at a time, as the stack does,
     * the parts of one word stood at different heights and the word showed
     * its splits.
     */
    override fun wordLifts(rows: List<List<Stamped>>, fm: Face, pos: Double,
                           act: Float, blur: Float): Map<Pair<Int, Int>, Float> {
        if (v.rise <= 0f || act <= 0.01f || blur >= 1.0f) return emptyMap()
        val unit = v.face(false).height()
        val full = onGrid(unit * 0.055f * v.rise) * act * (1f - blur)
        val out = HashMap<Pair<Int, Int>, Float>()
        var lastS: Double? = null
        var cap = 1.0
        for ((ri, row) in rows.withIndex()) {
            // A word ends at a trailing space or hyphen (`words_of`).
            val runs = mutableListOf<MutableList<Int>>(mutableListOf())
            for ((fi, f) in row.withIndex()) {
                runs.last().add(fi)
                val t = f.text
                if (t.endsWith(" ") || t.trimEnd().endsWith("-") || t.trimEnd().endsWith("\u2010") || t.trimEnd().endsWith("\u2011"))
                    runs.add(mutableListOf())
            }
            for (run0 in runs) {
                val run = run0.filter { row[it].text.isNotBlank() }
                if (run.isEmpty()) continue
                val s0 = run.mapNotNull { row[it].start }.minOrNull() ?: continue
                val e = run.mapNotNull { row[it].end }.maxOrNull()
                val s = lastS?.let { max(s0, it) } ?: s0
                lastS = s
                val span = if (e != null && e > s) e - s else 0.0
                val du = max(0.30, span)
                cap = min(cap, EASE_OUT(((pos - s) / du).coerceIn(0.0, 1.0)))
                if (cap <= 0.001) continue
                val lift = (cap * full).toFloat()
                for (fi in run) out[ri to fi] = lift
            }
        }
        return out
    }

    override fun emphPlan(rows: List<List<Stamped>>, pos: Double,
                          fm: Face, fade: Float): Map<Pair<Int, Int>, Emph> {
        if (v.glowScale <= 0f && v.pop <= 0f && v.popGlow <= 0f) return emptyMap()
        val bar = v.syllHold.toDouble()
        val out = HashMap<Pair<Int, Int>, Emph>()
        // The last word of the line is given half again, which is AMLL
        // putting a button on the end of the phrase.
        var tail: Pair<Int, Int>? = null
        val byRow = rows.map { row ->
            var runs = wordsOf(row).map { r -> r.filter { it.second.text.isNotBlank() } }
                .filter { it.isNotEmpty() }
            if (bar > 0.0) runs = runs.flatMap { run -> run.map { listOf(it) } }
            runs
        }
        for ((ri, runs) in byRow.withIndex()) if (runs.isNotEmpty()) tail = ri to runs.size - 1
        val edge = v.lyricWidth.takeIf { it > 0f } ?: Float.MAX_VALUE
        val push = fm.height() * 0.83f * 0.1f

        for ((ri, runs) in byRow.withIndex()) {
            for ((wi, run) in runs.withIndex()) {
                val core = run.joinToString("") { it.second.text }.trim()
                val (s, e) = spanOf(run)
                // Each letter's place at rest inside its fragment.
                val units = run.map { unitsOf(it.second.text, fm) }
                val flat = units.flatMap { us -> us.map { it.first } }
                // A letter sets off when the fill reaches it, so the bend is
                // one slope moving with the colour -- the desktop's `arrive`.
                val arrive = mutableListOf<Double>()
                for ((k, frag) in run.withIndex()) {
                    val fs = frag.second.start ?: s ?: continue
                    val fe = frag.second.end?.takeIf { it > fs } ?: fs
                    val wide = max(1e-6f, fm.advance(frag.second.text.trim()))
                    for ((_, ux) in units[k]) arrive.add(fs + (fe - fs) * (ux / wide))
                }
                val got = emphOf(core, s, e, pos, fm, (ri to wi) == tail,
                                 v.glowScale, v.pop, flat, arrive.takeIf { it.size == flat.size },
                                 voicedOf(run), bar, v.rise, v.popLinger, v.popGlow, fade) ?: continue

                // Each letter's slot along the row: (x, width, fragment x, index).
                data class Slot(val x: Float, val w: Float, val fx: Float, val i: Int)
                val slots = ArrayList<Slot>()
                var at = 0
                for ((k, frag) in run.withIndex()) {
                    val us = units[k]
                    val total = fm.advance(frag.second.text.trimEnd())
                    for ((gi, u) in us.withIndex()) {
                        val end = if (gi + 1 < us.size) us[gi + 1].second else total
                        slots.add(Slot(frag.second.x + u.second, max(0f, end - u.second), frag.second.x, at + gi))
                    }
                    at += us.size
                }
                if (slots.isEmpty() || slots.size != got.parts.size) continue
                val left = slots[0].x
                val plain = slots.last().x + slots.last().w - left
                fun scaleOf(i: Int) = max(got.parts[i].scale, got.room)
                fun wideOf(sl: Slot): Float { val sc = scaleOf(sl.i); return sl.w * sc + (sc - 1f) * push }

                // Outward from the word's middle: each letter moves by what the
                // letters between it and the middle have grown, plus half its own.
                val centre = left + plain * 0.5f
                val extra = slots.map { wideOf(it) - it.w }
                val mid = slots.indexOfFirst { it.x < centre && centre < it.x + it.w }.takeIf { it >= 0 }
                val shift = FloatArray(slots.size)
                var innerR: Float; var innerL: Float; val lo0: Int; val hi0: Int
                if (mid == null) {
                    val right = slots.indexOfFirst { it.x >= centre }.let { if (it < 0) slots.size else it }
                    innerR = 0f; innerL = 0f; lo0 = right - 1; hi0 = right
                } else {
                    innerR = extra[mid] * 0.5f; innerL = innerR; lo0 = mid - 1; hi0 = mid + 1
                }
                for (i in hi0 until slots.size) { shift[i] = innerR + extra[i] * 0.5f; innerR += extra[i] }
                for (i in lo0 downTo 0) { shift[i] = -(innerL + extra[i] * 0.5f); innerL += extra[i] }

                // Kept off its neighbours: a word spreads into half the space
                // either side, never past its row's start or the column's edge.
                val lo = if (wi > 0) {
                    val pf = runs[wi - 1].last().second
                    val pr = pf.x + fm.advance(pf.text.trimEnd())
                    left - max(0f, left - pr) * 0.5f
                } else left
                val hi = if (wi + 1 < runs.size) {
                    val nf = runs[wi + 1].first().second
                    val nl = nf.x + fm.advance(nf.text.takeWhile { it.isWhitespace() })
                    left + plain + max(0f, nl - left - plain) * 0.5f
                } else max(left + plain, edge)
                val sc0 = if (wi == 0) got.parts[slots[0].i].scale else scaleOf(slots[0].i)
                val scn = scaleOf(slots.last().i)
                fun reach(sh: FloatArray) = Pair(
                    slots[0].x + sh[0] - slots[0].w * (sc0 - 1f) * 0.5f,
                    slots.last().x + sh[sh.size - 1] + slots.last().w * (1f + (scn - 1f) * 0.5f))
                val soft = push
                var (le, re) = reach(shift)
                val over = (re - le) - plain
                val room = max(0f, (hi - lo) - plain)
                if (over > 0f) {
                    val keep = (over - knee(over - room, min(soft, room))) / over
                    if (keep < 1f) { for (i in shift.indices) shift[i] *= keep; val r = reach(shift); le = r.first; re = r.second }
                }
                val d = knee(lo - le, min(soft, left - lo)) - knee(re - hi, min(soft, hi - left - plain))
                if (d != 0f) for (i in shift.indices) shift[i] += d

                at = 0
                for ((k, frag) in run.withIndex()) {
                    val n = units[k].size
                    if (n > 0) out[ri to frag.first] = Emph(
                        (0 until n).map { gi ->
                            val sl = slots[at + gi]
                            got.parts[at + gi].copy(dx = sl.x + shift[at + gi] - sl.fx)
                        }, got.radius, got.held, got.room, got.until)
                    at += n
                }
            }
        }
        return out
    }

    /** A fragment's characters and where each starts, from the fragment's left edge. */
    private fun unitsOf(text: String, fm: Face): List<Pair<String, Float>> {
        val g = graphemes(text.trim())
        val xs = fm.offsets(text.trimEnd(), g)
        return g.mapIndexed { i, ch -> ch to xs[i] }
    }

    /** max(0, z), eased over `soft` either side of 0 so nothing stops dead at a limit. */
    private fun knee(z: Float, soft: Float): Float {
        if (soft <= 0f || z >= soft) return max(0f, z)
        if (z <= -soft) return 0f
        return (z + soft) * (z + soft) / (4f * soft)
    }

    /**
     * Every light along the row: each finished word's end stays one, so an
     * unreached word keeps the glow of the one before it -- `Amll.sweep_of`.
     */
    override fun sweepOf(row: List<Stamped>, ox: Float, pos: Double): FloatArray? {
        val edges = ArrayList<Float>()
        var any = false
        for (f in row) {
            val s = f.start ?: continue
            val e = f.end ?: continue
            if (f.text.isBlank()) continue
            if (pos >= e) { edges.add(ox + f.x + f.w); any = true }
            else if (pos > s) { edges.add(ox + f.x + f.w * ((pos - s) / max(1e-6, e - s)).toFloat()); any = true }
        }
        return if (any) edges.toFloatArray() else null
    }

    /** The AMLL column's softer edge (the desktop's Amll.FADE). */
    override fun fadeOf(fm: Face): Float = max(0.75f, v.edge * fm.height() * 0.25f)

    /** What line [i] was last drawn scaled by, about its own centre. */
    override fun lineScale(i: Int): Float =
        scales.getOrNull(i)?.value?.toFloat() ?: 1.0f
}
