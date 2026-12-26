package lyrics.render

import android.graphics.Canvas
import lyrics.syllables.wordStarts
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

    /**
     * How many more lines the focus band fades out over instead of cutting off
     * (the desktop's FOCUS_FADE): this column does not scroll, so a hard edge
     * is seen.
     */
    private val focusFade = 3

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

    /** A silence longer than this inside a word splits it for the emphasis (HOLE_MIN). */
    private val holeMin = 0.02

    /** Under this a scale is not worth a transform. See [scaled]. */
    private val scaleEps = 5e-4

    /** An ad-lib opens this much ahead of its own first word (ADLIB_EARLY). */
    private val adlibEarly = 0.12
    /** How much of the room an ad-lib opening ahead of its lead takes from above (ADLIB_LIFT). */
    private val adlibLiftShare = 0.65f
    private val adlibIn = 0.15
    private val adlibOut = 0.6
    /** The fade waits for this much of the room (in ad-lib heights), then comes in over this much more. */
    private val roomFrom = 0.3f
    private val roomOver = 0.6f

    /**
     * Only a document far longer than a song (text art, an hour-long file):
     * lines a screen away at both ends of their move are put there, not swung
     * (the desktop's LONG_DOC, renderers.md 2026-11-08).
     */
    private val longDoc = 400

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
    /** {ad-lib line: how far it has faded in} (Ad-libs only with their line). */
    private var shown = HashMap<Int, Float>()
    /** How far the column was last lifted for ad-libs opening ahead of their lead. */
    private var lift = 0f
    private val shutMemo = ArrayList<Pair<List<Any>, Pair<FloatArray, Float>>>()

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
        shown = HashMap()
        lift = 0f
        return true
    }

    /**
     * The focus band faded out over [focusFade] more lines instead of cut
     * (`Amll.focus_trim`), since this column does not scroll.
     */
    override fun focusTrim(dist: Int): Pair<Float, Boolean>? {
        if (adrift) return super.focusTrim(dist)        // nothing here to fade out into
        val edge = v.focus + 1
        if (dist <= edge) return if (dist == edge) 0.35f to true else 1.0f to false
        val over = dist - edge
        if (over > focusFade) return null
        val k = 1f - over.toFloat() / (focusFade + 1)
        return 0.35f * k * k to true
    }

    // ---- Ad-libs only with their line (renderers.md, 2026-10-19). The amll column only.

    /**
     * The ad-libs folded away this frame: every one whose lead (unless an
     * interlude parts them) and own line are neither sounding nor focal, nor
     * itself about to start ([adlibEarly] ahead).
     */
    internal fun shutAdlibs(live: List<Int>, focal: Int, pos: Double): kotlin.collections.Set<Int> {
        if (!v.adlibsWithLine) return emptySet()
        val lines = v.lines
        val on = HashSet(live).apply { add(focal) }
        val leads = adlibLeads()
        for (i in leads.keys) {
            val s = lines[i].start ?: continue
            if (s - pos > 0.0 && s - pos <= adlibEarly) on.add(i)
        }
        // An interlude between them: it opens on its own clock, not with the lead.
        fun stray(i: Int, lead: Int) = (min(i, lead) + 1 until max(i, lead)).any { lines[it].dots }
        return leads.filter { (i, lead) -> i !in on && (lead !in on || stray(i, lead)) }.keys
    }

    /**
     * The plan's offsets with shut ad-libs taking no room: each sits under the
     * line after it, and its lead gets the ordinary gap back. Two kept: paint
     * also asks for the column without the ad-libs opening ahead.
     */
    internal fun shutOffs(plan: Plan, shut: kotlin.collections.Set<Int>): Pair<FloatArray, Float> {
        val key = listOf(System.identityHashCode(plan), shut, v.lineSpacing)
        shutMemo.firstOrNull { it.first == key }?.let { return it.second }
        val n = plan.lines.size
        val offs = FloatArray(n)
        var cur = 0f
        for ((i, entry) in plan.lines.withIndex()) {
            offs[i] = cur
            if (i in shut) continue
            var j = i + 1
            while (j in shut) j++
            cur += if (j == i + 1 || v.lines[i].credits.isNotEmpty()) {
                // As the plan has it, so the column without folds is the plan's own.
                (if (i + 1 < n) plan.lines[i + 1].off else plan.total) - entry.off
            } else {
                val nextBg = j < n && v.lines[j].background
                entry.h + entry.face.height() * (if (v.lines[i].background || nextBg) 0.16f else 0.42f) * v.lineSpacing
            }
        }
        val got = offs to cur
        shutMemo.add(0, key to got)
        while (shutMemo.size > 2) shutMemo.removeAt(shutMemo.size - 1)
        return got
    }

    /** How far the column goes up for the ad-libs below the focal line that are out before their lead is. */
    internal fun adlibLift(plan: Plan, shut: kotlin.collections.Set<Int>, focal: Int, total: Float): Float {
        val ahead = adlibLeads().filter { (i, lead) -> i > focal && lead != focal && i !in shut }.keys
        if (ahead.isEmpty()) return 0f
        val folded = shutOffs(plan, shut + ahead).second
        return adlibLiftShare * max(0f, total - folded)
    }

    /** {ad-lib: how far it has faded in}, eased towards out or in. Out is slow: [adlibFade] is the real fade. */
    private fun showAdlibs(shut: kotlin.collections.Set<Int>, step: Double) {
        val out = HashMap<Int, Float>()
        if (v.adlibsWithLine) for (i in adlibLeads().keys) {
            val want = if (i in shut) 0f else 1f
            val o = shown[i]
            out[i] = when {
                o == null -> want
                o < want -> min(want, o + (step / adlibIn).toFloat())
                o > want -> max(want, o - (step / adlibOut).toFloat())
                else -> o
            }
        }
        shown = out
    }

    /**
     * How strongly an ad-lib is drawn: its fade, held down until the line
     * below has moved off far enough not to be printed through.
     */
    private fun adlibFade(i: Int, y: Float, h: Float): Float {
        val o = shown[i] ?: 1f
        if (o <= 0f) return 0f
        val room = if (i + 1 < ys.size) ys[i + 1].value.toFloat() - y else h
        return smooth01(o.toDouble()) * smooth01(((room - roomFrom * h) / (roomOver * h)).toDouble())
    }

    private fun smooth01(t: Double): Float {
        val x = t.coerceIn(0.0, 1.0)
        return (x * x * (3.0 - 2.0 * x)).toFloat()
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
        // With Hide idle gaps, as the desktop's own `plan` hands it.
        val whole = plan(width)
        readWords(whole)
        val plan = gapped(whole, at)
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
        val reading = v.held in plan.lines.indices
        val place = if (reading) v.held else focus
        val (stiff, damp) = springPolicy(isSeek, gapAt(place))

        // Scrolled away, every ad-lib is out; back in sync they fold again.
        val shut: kotlin.collections.Set<Int> = if (reading) emptySet() else shutAdlibs(live, focus, at)
        if (fresh) shown = HashMap()
        showAdlibs(shut, dt)
        var total = plan.total
        val offs = if (shut.isNotEmpty()) shutOffs(plan, shut).also { total = it.second }.first
                   else FloatArray(plan.lines.size) { plan.lines[it].off }
        val up = if (!reading && v.adlibsWithLine) adlibLift(plan, shut, focus, total) else 0f
        if (up > lift + 0.5f) jolt = true       // one move with the ad-lib, not staggered
        lift = up

        // The column is placed so the focused line sits on the Line height band.
        // Off by one moves only where the column sits: the sung line keeps its scale and its sharpness.
        val aim = if (reading) place else troll.aim(v, place).coerceIn(plan.lines.indices)
        val sits = height * v.focusHeight - plan.lines[aim].h / 2 - offs[aim] - up
        val hunt = troll.shift(v, offs[aim], -height * 0.25f, max(height * 0.25f, total - height * 0.30f))
        if (hunt != 0f) jolt = true             // one sweep, not a staggered wave
        val top = sits - hunt

        val stride = plan.lines[place].h * 2.0f
        val shift = if (lastTop == null) 0f else top - lastTop!!
        // The stagger is only for a gentle move DOWN the column -- one line to
        // the next. A jump, a new song or a hand on the bar gets no wave,
        // because a wave over a jump is the whole column arriving twice.
        val gentle = lastTop != null && shift >= -stride && shift <= 0.01f
        lastTop = top
        var spacing = if (gentle && !v.calm && !(isSeek || fresh || jolt)) stagger else 0.0
        jolt = false
        val small = if (v.calm) 1.0 else 1.0 + (scaleDown - 1.0) * (1.0 - v.browse)
        var delay = 0.0
        val long = plan.lines.size > longDoc
        for ((i, entry) in plan.lines.withIndex()) {
            val y = top + offs[i]
            val sp = ys[i]
            val sc = scales[i]
            val lit = i == focus || i in live
            if (long) {
                val h = entry.h
                val cur = sp.value.toFloat()
                if ((y + h < -height && cur + h < -height) || (y > 2 * height && cur > 2 * height)) {
                    // Out of sight a screen away at both ends of its move: put there, not swung.
                    if (abs(cur - y) > 0.5f || !sp.arrived()) sp.setPosition(y.toDouble())
                    val goal = if (lit || !playing) 1.0 else small
                    if (sc.value != goal || !sc.arrived()) sc.setPosition(goal)
                    continue
                }
            }
            sp.setParams(stiff, damp, 0.9)
            if (fresh && i == focus) sp.setTarget(y.toDouble())
            else sp.setTarget(y.toDouble(), delay)
            sp.update(dt)

            sc.setParams(100.0, 25.0, 2.0)
            sc.setTarget(if (lit || !playing) 1.0 else small, delay)
            sc.update(dt)

            if (y + entry.h >= 0) {
                delay += spacing
                if (i >= place) spacing /= staggerDecay
            }
        }

        clearMarks()
        val margin = if (adrift) height.toFloat() else 40f
        troll.step(v, x0 * 2 + width, height.toFloat())
        val last = ArrayList<() -> Unit>()
        for ((i, entry) in plan.lines.withIndex()) {
            val y = ys[i].value.toFloat()
            if (v.creditsPin && v.lines[i].credits.isNotEmpty()) {
                markAt(i, y + v.scroll, entry.h, x0 + entry.lo, x0 + entry.hi)
                scaled(c, i, entry, scales[i].value.toFloat(), x0, width, pinCredits(v, y, entry.h, height), at, live)
                continue
            }
            val fade = if (i in shown) adlibFade(i, y, entry.h) else 1f
            if (fade <= 0.01f) {
                markAt(i, y + v.scroll, 0f, x0 + entry.lo, x0 + entry.hi)
                continue
            }
            markAt(i, y + v.scroll, entry.h, x0 + entry.lo, x0 + entry.hi)
            if (y + v.pinnedShift >= height + margin || y + entry.h + v.pinnedShift <= -margin) continue
            val s = scales[i].value.toFloat()
            if (farCloud(i, live)) continue
            if (v.clouds > 0f && (i in live || v.activation(i) > 0.02f)) {
                last.add { scaled(c, i, entry, s, x0, width, y, at, live) }     // over the clouds of the rest
                continue
            }
            if (fade < 0.99f) {
                // Every opacity the line sets, scaled by the fade (the desktop's `faded`).
                val keep = c.saveLayerAlpha(x0 - 40f, y - 40f, x0 + width + 40f, y + entry.h + 80f,
                                            (fade * 255).toInt())
                scaled(c, i, entry, s, x0, width, y, at, live)
                c.restoreToCount(keep)
            } else scaled(c, i, entry, s, x0, width, y, at, live)
        }
        for (draw in last) draw()
    }

    override val hunts = true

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
        // About the side the line is set against, as Apple Music's own: about the column's middle,
        // a left-set line shrinking to `scaleDown` slid its start ~13 px right and back at every switch.
        val cx = when (alignOf(v.lines[i])) {
            "left" -> x0 + entry.lo
            "right" -> x0 + entry.hi
            else -> x0 + width * 0.5f
        }
        scaleAbout(c, s, x0, width, y, entry.h, cx)
        paintLine(c, i, v.lines[i], entry, x0, y, at, live)
        c.restore()
    }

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

    /**
     * Held WORDS, not held syllables.
     *
     * AMLL asks about a WORD -- the merged chunk, with the whole note's length
     * on it. The rows here are cut into SYLLABLES, so they are grouped back
     * into the words they spell, the gate is asked about the word, and the
     * characters are dealt back out to the syllables that own them.
     *
     * There was a setting that asked it of each syllable instead (Emphasis
     * hold, `syll_hold`), on at 0.3s: over the desktop's own files it lit
     * 18,985 words where this lights 4,535 at a Shortest pop of 0.7s, one
     * syllable at a time. The desktop dropped it, and so does this.
     */
    override fun emphPlan(rows: List<List<Stamped>>, pos: Double,
                          fm: Face, fade: Float): Map<Pair<Int, Int>, Emph> {
        if (v.glowScale <= 0f && v.pop <= 0f && v.popGlow <= 0f && v.jelly <= 0f) return emptyMap()
        val out = HashMap<Pair<Int, Int>, Emph>()
        val prep = prepOf(rows, fm)
        val edge = v.lyricWidth.takeIf { it > 0f } ?: Float.MAX_VALUE
        val push = fm.height() * 0.83f * 0.1f

        for (h in prep.held) {
            val ri = h.ri; val wi = h.wi; val run = h.run; val units = h.units
            val runs = prep.byRow[ri]
            val got = emphOf(h.core, h.s, h.e, pos, fm, (ri to wi) == prep.tail,
                             v.glowScale, v.pop, h.flat, h.arrive.takeIf { it.size == h.flat.size },
                             h.voiced, v.rise, v.popLinger, v.popGlow, fade, prep.least, v.jelly, noteBar()) ?: continue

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
                    }, got.radius, got.held, got.room, got.until, got.lit)
                at += n
            }
        }
        return out
    }

    /** One word that can be held, with everything about it that does not move with the song. */
    private class HeldWord(val ri: Int, val wi: Int, val run: List<Pair<Int, Stamped>>, val core: String,
                           val s: Double, val e: Double, val voiced: Double?,
                           /** Each letter's place at rest inside its fragment. */
                           val units: List<List<Pair<String, Float>>>,
                           val flat: List<String>, val arrive: List<Double>)

    private class Prep(val fm: Face, val size: Float, val least: Double, val starts: Any,
                       val byRow: List<List<List<Pair<Int, Stamped>>>>, val tail: Pair<Int, Int>?,
                       val held: List<HeldWord>)

    private val preps = java.util.IdentityHashMap<List<List<Stamped>>, Prep>()

    /**
     * The words of a laid-out line, worked out once rather than every frame: how they group, and
     * for those that can be held the letters' places and when the fill reaches each. A word the
     * gate would turn away at any position is left out (the desktop's `_emph_prep`). Kept by the
     * rows themselves, which the column's plan hands back until the layout changes.
     */
    private fun prepOf(rows: List<List<Stamped>>, fm: Face): Prep {
        val least = heldBar()
        val words = starts
        preps[rows]?.let { if (it.fm === fm && it.size == fm.paint.textSize && it.least == least && it.starts === words) return it }
        val byRow = rows.map { row ->
            wordsOf(row).map { r -> r.filter { it.second.text.isNotBlank() } }
                .filter { it.isNotEmpty() }
                .flatMap { cjkWords(it) }
                .flatMap { heldParts(it, least) }
        }
        // The last word of the line is given half again, which is AMLL
        // putting a button on the end of the phrase.
        val tail = byRow.indexOfLast { it.isNotEmpty() }.takeIf { it >= 0 }?.let { it to byRow[it].size - 1 }
        val held = ArrayList<HeldWord>()
        for ((ri, runs) in byRow.withIndex()) for ((wi, run) in runs.withIndex()) {
            val core = textOf(run).trim()
            val (s, e) = spanOf(run)
            val voiced = voicedOf(run)
            if (s == null || e == null || core.isEmpty() || !emphasized(core, voiced ?: (e - s), least)) continue
            val units = run.map { unitsOf(it.second.text, fm) }
            // A letter sets off when the fill reaches it, so the bend is
            // one slope moving with the colour -- the desktop's `arrive`.
            val arrive = ArrayList<Double>()
            for ((k, frag) in run.withIndex()) {
                val fs = frag.second.start ?: s
                val fe = frag.second.end?.takeIf { it > fs } ?: fs
                val wide = max(1e-6f, fm.advance(frag.second.text.trim()))
                for ((_, ux) in units[k]) arrive.add(fs + (fe - fs) * (ux / wide))
            }
            held.add(HeldWord(ri, wi, run, core, s, e, voiced, units, units.flatMap { us -> us.map { it.first } }, arrive))
        }
        if (preps.size >= 256) preps.clear()
        return Prep(fm, fm.paint.textSize, least, words, byRow, tail, held).also { preps[rows] = it }
    }

    /**
     * How long a WORD must be held to bend: Pop words held over, or AMLL's own
     * second where that is 0 (`Amll.held_bar`). Under Jelly lines nearly every word.
     */
    private fun heldBar(): Double = if (v.jelly > 0f) JELLY_BAR else noteBar()

    /** What makes a word a held note, whatever Jelly lines lets in besides. */
    private fun noteBar(): Double = if (v.popMin > 0f) v.popMin.toDouble() else EMP_MIN

    /**
     * A word with a silence inside it, as the runs the emphasis judges: the
     * whole word where every part is held, else each part on its own, so only
     * a held one moves (`Amll.held_parts`).
     */
    private fun heldParts(run: List<Pair<Int, Stamped>>, least: Double): List<List<Pair<Int, Stamped>>> {
        val parts = ArrayList<MutableList<Pair<Int, Stamped>>>()
        var lastEnd: Double? = null
        for (kf in run) {
            val f = kf.second
            val s = f.start
            if (parts.isNotEmpty() && lastEnd != null && s != null && s - lastEnd > holeMin) parts.add(ArrayList())
            if (parts.isEmpty()) parts.add(ArrayList())
            parts.last().add(kf)
            f.end?.let { lastEnd = it }
        }
        if (parts.size < 2) return listOf(run)
        val held = parts.all { part ->
            emphasized(part.joinToString("") { it.second.text }.trim(), voicedOf(part) ?: 0.0, least)
        }
        return if (held) listOf(run) else parts
    }

    /**
     * Where the words of a run of Japanese start, by the run's text: read off
     * the main thread when the column is laid out ([readWords]), since the
     * first one loads a dictionary. A run not here yet, or with no kana in it,
     * goes a syllable at a time.
     */
    @Volatile private var starts: Map<String, kotlin.collections.Set<Int>> = emptyMap()
    @Volatile private var readFor: Plan? = null

    /** Read where the words start in every Japanese run of [plan], once per layout. */
    internal fun readWords(plan: Plan, off: (() -> Unit) -> Unit = ::aside) {
        if (readFor === plan) return
        readFor = plan
        preps.clear()
        val runs = LinkedHashSet<String>()
        for (ln in plan.lines) for (row in ln.rows) {
            if (row.none { f -> f.text.any { it in '\u3040'..'\u30FF' } }) continue
            for (r in wordsOf(row)) runs.add(textOf(r.filter { it.second.text.isNotBlank() }))
        }
        if (runs.all { it in starts }) return
        off {
            val got = HashMap<String, kotlin.collections.Set<Int>>()
            for (t in runs) (starts[t] ?: wordStarts(t))?.let { got[t] = it }
            if (readFor === plan) starts = got
        }
    }

    private fun aside(work: () -> Unit) {
        Thread(work, "amll-words").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    private fun textOf(run: List<Pair<Int, Stamped>>): String = run.joinToString("") { it.second.text }

    /**
     * [run] cut where unspaced CJK meets: a line written without spaces is one
     * word to [wordsOf]. Japanese is cut where a word starts, other CJK a
     * syllable at a time (`Amll.cjk_words`): a kana is rarely held long enough
     * alone, so Japanese hardly moved. Punctuation stays with the one before.
     */
    internal fun cjkWords(run: List<Pair<Int, Stamped>>): List<List<Pair<Int, Stamped>>> {
        if (run.none { kf -> kf.second.text.any { isCjk(it.toString()) } }) return listOf(run)
        val words = if (starts.isEmpty()) null else starts[textOf(run)]
        val out = ArrayList<List<Pair<Int, Stamped>>>()
        var cur = ArrayList<Pair<Int, Stamped>>()
        var at = 0
        for (kf in run) {
            val text = kf.second.text
            val core = text.trim()
            val ink = at + (text.length - text.trimStart().length)
            at += text.length
            if (cur.isNotEmpty() && core.any { it.isLetterOrDigit() }) {
                val a = cur.last().second.text.trim().takeLast(1).let { it.isNotEmpty() && isCjk(it) }
                val b = core.take(1).let { isCjk(it) }
                if ((a || b) && (words == null || !(a && b) || ink in words)) { out.add(cur); cur = ArrayList() }
            }
            cur.add(kf)
        }
        if (cur.isNotEmpty()) out.add(cur)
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
    override val sweeps = true

    override fun sweepOf(row: List<Stamped>, ox: Float, pos: Double): FloatArray? {
        val edges = ArrayList<Float>()
        var any = false
        val rtl = rowRtl(row)
        for (f in row) {
            val s = f.start ?: continue
            val e = f.end ?: continue
            if (f.text.isBlank()) continue
            if (pos >= e) { edges.add(ox + f.x + if (rtl) 0f else f.w); any = true }
            else if (pos > s) {
                val part = ((pos - s) / max(1e-6, e - s)).toFloat()
                edges.add(ox + f.x + f.w * (if (rtl) 1f - part else part)); any = true
            }
        }
        return if (any) edges.toFloatArray() else null
    }

    /** The AMLL column's softer edge (the desktop's Amll.FADE). */
    override fun fadeOf(fm: Face): Float = max(0.75f, v.edge * fm.height() * 0.25f)

    /** What line [i] was last drawn scaled by, about its own centre. */
    override fun lineScale(i: Int): Float =
        scales.getOrNull(i)?.value?.toFloat() ?: 1.0f
}
