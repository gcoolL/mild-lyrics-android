package lyrics.render

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Braccato: Better Lyrics' word-by-word renderer (better-lyrics/braccato),
 * as the desktop's `braccato.py` draws it. Timed off the song clock alone:
 * a line sits at 95% until it plays and grows to full size; a word's
 * highlight sweeps in letter by letter over 1.6x its length, glowing; its
 * letters ride a small wave up 0.05em and settle at 0.02em; the first
 * syllable of a word wobbles; the column scrolls to the lines being sung
 * with each line gliding in on its own stagger; past lines fade back.
 */
class Braccato(private val v: View) : Renderer() {
    override val name = "Braccato"
    override val scrolls = false

    companion object {
        const val SCALE = 0.95f
        const val SCALE_DUR = 0.166
        const val INACTIVE = 0.3f
        const val BG_INACTIVE = 0.3f * 0.78f
        const val LINE_HEIGHT = 1.333f
        const val PAD = 2f / 3f
        const val SIDE_PAD = 0.25f
        const val BG_GAP = 0.1f
        const val SWIPE_LEAD = 0.1
        const val SOFT = 0.1
        const val FADE_IN = 0.33
        const val FADE_OUT = 0.5
        const val GLOW_R = 0.8f / 3f
        const val GLOW_ALPHA = 0.5f
        const val GLOW_RATIO = 1.2
        const val GLOW_MIN = 1.2
        const val WOBBLE_DUR = 1.0
        const val WOBBLE_X = 0.05
        const val WOBBLE_SX = 0.025
        const val WOBBLE_PEAK = 0.125
        const val WOBBLE_SETTLE = 0.75
        const val WAVE_UP = 0.05
        const val WAVE_SETTLE = 0.02
        const val WAVE_DUR = 0.9
        const val WAVE_CREST = 0.4
        const val EMPH_SCALE = 1.11
        const val LONG_WORD = 1.5
        const val LINE_GRACE = 0.05
        const val SCROLL_AHEAD = 0.5
        const val EARLY_SCROLL = 0.54
        const val ENDING = 0.5
        const val DEADBAND = 2f
        const val ROMAN_ALPHA = 0.6f
        const val FILL_FADE = 0.15
        const val WAVE_OSC = 1.25
        const val DRASTIC = 1.0

        private val EASE = bezier(0.25, 0.1, 0.25, 1.0)
        private val EASE_IN = bezier(0.42, 0.0, 1.0, 1.0)
        private val EASE_OUT = bezier(0.0, 0.0, 0.58, 1.0)
        private val EASE_IN_OUT = bezier(0.42, 0.0, 0.58, 1.0)
        private val SCROLL_EASE = bezier(0.86, 0.0, 0.2, 1.0)

        /** Scripts whose letters join: drawn whole, swept as one, no wave. */
        private val JOINING = Regex("[\\u0600-\\u06FF\\u0700-\\u074F\\u0750-\\u077F\\u07C0-\\u07FF\\u0840-\\u085F" +
            "\\u0870-\\u08FF\\u1800-\\u18AF\\uFB50-\\uFDFF\\uFE70-\\uFEFF]")

        /** The instrumental icon (instrumental.ts), in its 24-unit box. */
        private val NOTE: Path = svgPath("M10 21q-1.65 0-2.825-1.175T6 17t1.175-2.825T10 13q.575 0 1.063.138" +
            "t.937.412V4q0-.425.288-.712T13 3h4q.425 0 .713.288T18 4v2q0 .425" +
            "-.288.713T17 7h-3v10q0 1.65-1.175 2.825T10 21")
        private val WAVE_CP = doubleArrayOf(2.0, 4.0, 2.0, 4.0)

        /** letterPlans.planLetterWave: (delay after the piece's start, length) of each letter's wave. */
        internal fun wavePlan(n: Int, d: Double): List<Pair<Double, Double>> {
            if (n <= 0) return emptyList()
            if (d <= 0) return List(n) { 0.0 to WAVE_DUR }
            val rise = WAVE_DUR * WAVE_CREST
            return (0 until n).map { k ->
                val begin = d * (k.toDouble() / n + 0.1)
                val finish = d * ((k + 1).toDouble() / n + 0.2)
                val lighting = max(finish - begin, 0.001)
                val touched = begin - d * SWIPE_LEAD
                if (lighting > rise) touched to lighting / WAVE_CREST else (touched + lighting - rise) to WAVE_DUR
            }
        }

        /** An SVG path's d (M L H V Q T Z, either case). */
        private fun svgPath(d: String): Path {
            val toks = Regex("[MmLlHhVvQqTtZz]|-?(?:\\d+\\.?\\d*|\\.\\d+)").findAll(d).map { it.value }.toList()
            val p = Path()
            var x = 0f; var y = 0f; var sx = 0f; var sy = 0f
            var cx: Float? = null; var cy = 0f
            var cmd = "M"; var i = 0
            fun num() = toks[i++].toFloat()
            while (i < toks.size) {
                if (toks[i][0].isLetter()) {
                    cmd = toks[i++]
                    if (cmd == "Z" || cmd == "z") { p.close(); x = sx; y = sy; cx = null; continue }
                }
                val rel = cmd[0].isLowerCase()
                when (cmd.uppercase()) {
                    "M" -> { val nx = num(); val ny = num(); if (rel) { x += nx; y += ny } else { x = nx; y = ny }
                             p.moveTo(x, y); sx = x; sy = y; cx = null; cmd = if (rel) "l" else "L" }
                    "L" -> { val nx = num(); val ny = num(); if (rel) { x += nx; y += ny } else { x = nx; y = ny }; p.lineTo(x, y); cx = null }
                    "H" -> { val n = num(); x = if (rel) x + n else n; p.lineTo(x, y); cx = null }
                    "V" -> { val n = num(); y = if (rel) y + n else n; p.lineTo(x, y); cx = null }
                    "Q" -> { var ax = num(); var ay = num(); var nx = num(); var ny = num()
                             if (rel) { ax += x; ay += y; nx += x; ny += y }
                             p.quadTo(ax, ay, nx, ny); cx = ax; cy = ay; x = nx; y = ny }
                    "T" -> { var nx = num(); var ny = num(); if (rel) { nx += x; ny += y }
                             val ax = cx?.let { 2 * x - it } ?: x; val ay = if (cx != null) 2 * y - cy else y
                             p.quadTo(ax, ay, nx, ny); cx = ax; cy = ay; x = nx; y = ny }
                    else -> i++
                }
            }
            return p
        }
    }

    /** One timed piece of a line: where it sits, its letters (null for a joining word), its word group. */
    private class Part(val row: Int, val x: Float, val w: Float, val core: String, val s: Double?, val e: Double?,
                       val letters: List<Triple<String, Float, Float>>?, val group: Int, flat: Boolean) {
        val long: Boolean
        val waves: List<Pair<Double, Double>>
        init {
            val d = if (s != null && e != null && !flat) e - s else 0.0
            long = d > LONG_WORD
            waves = if (letters != null) wavePlan(letters.size, max(0.0, d)) else emptyList()
        }
    }
    private class Group(val x0: Float, val x1: Float, val s: Double?)

    /** One of Braccato's line divs: a main line and its background vocals. */
    private class Box(val members: MutableList<Int>, val kind: Char) {
        var t: Double? = null; var d = 0.0; var y = 0f; var h = 0f
        var tops = FloatArray(0); var end = Double.POSITIVE_INFINITY
    }

    private data class Lay(val rows: List<List<Stamped>>, val face: Face, val h: Float, val pitch: Float,
                           val roman: List<List<Stamped>>, val romanFace: Face?, val reads: Reads? = null
    ) {
        /** Where each row of words starts, its readings' room included, and after the last one the end of them all. */
        val tops = FloatArray(rows.size + 1).also { for (r in rows.indices) it[r + 1] = it[r] + pitch + (reads?.band(r) ?: 0f) }

        /** Where row [r]'s text starts: under its readings, unless they go under it. */
        fun text(r: Int): Float = tops[r.coerceIn(0, rows.size)] + (reads?.lead(r) ?: 0f)
    }

    private var key: Any? = null
    private val lays = HashMap<Int, Lay>()
    private val parts = HashMap<Int, Pair<List<Part>, List<Group>>>()
    private var top: Float? = null
    private val anims = HashMap<Int, MutableList<Triple<Float, Double, Double>>>()
    private var committed: List<Int> = emptyList()
    private var lastPos: Double? = null
    private var geom = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun rebase() {
        val k = listOf(System.identityHashCode(v.lines), v.lines.size, v.lyricWidth.toInt(),
            v.face(false).paint.textSize, v.align, v.lineSpacing, v.periodic, v.rubyFace(false) != null)
        if (k != key) { key = k; lays.clear(); parts.clear(); top = null; anims.clear(); committed = emptyList(); lastPos = null }
    }

    private fun alignOf(ln: Line) = if (!ln.opposite) v.align
        else when (v.align) { "left" -> "right"; "center" -> "right"; else -> "left" }

    private fun em() = v.face(false).paint.textSize

    private fun lay(i: Int, width: Float): Lay = lays.getOrPut(i) {
        val ln = v.lines[i]
        val face = v.face(ln.background)
        val pitch = face.paint.textSize * LINE_HEIGHT
        if (ln.dots || ln.credits.isNotEmpty()) return@getOrPut Lay(emptyList(), face,
            if (ln.credits.isNotEmpty()) v.creditFace().height() * 1.4f * (creditRows(ln.credits, v.creditFace(), width).size + 1) else pitch,
            pitch, emptyList(), null)
        val inner = max(1f, width - 2 * SIDE_PAD * em())
        val rows = stampRows(wrapShape(ln.syls, face, inner, alignOf(ln)), ln.syls)
        val rface = if (ln.roman.isNotEmpty()) v.romanFace(ln.background) else null
        val rrows = if (rface == null) emptyList() else stampRows(wrapShape(ln.roman, rface, inner, romanAlign(ln.syls, alignOf(ln))), ln.roman)
        val reads = readsFor(v, ln, rows, face, face.paint.textSize)
        var h = rows.size * pitch + rows.indices.sumOf { (reads?.band(it) ?: 0f).toDouble() }.toFloat()
        if (rface != null) h += pitch * 0.1f + rrows.size * rface.height() * 1.04f + em() * 0.2f
        Lay(rows, face, h, pitch, rrows, rface, reads)
    }

    /** Whether a line has only its own timing (Braccato's zero-length words). */
    private fun flat(ln: Line, lay: Lay): Boolean {
        val timed = lay.rows.flatten().filter { it.text.isNotBlank() }
        return timed.isEmpty() || timed.all { it.start == ln.start && it.end == ln.end } && timed.size > 1 ||
            timed.all { it.start == null }
    }

    private fun partsOf(i: Int, lay: Lay): Pair<List<Part>, List<Group>> = parts.getOrPut(i) {
        val ln = v.lines[i]
        val fl = flat(ln, lay)
        val fm = lay.face
        val ps = mutableListOf<Part>(); val gs = mutableListOf<Group>()
        for ((r, row) in lay.rows.withIndex()) {
            // A word is the pieces between spaces: glued syllables wobble together.
            val runs = mutableListOf<MutableList<Stamped>>()
            for (f in row) {
                if (f.text.isBlank()) { runs.add(mutableListOf()); continue }
                if (runs.isEmpty() || f.text.first().isWhitespace()) runs.add(mutableListOf())
                runs.last().add(f)
                if (f.text.last().isWhitespace()) runs.add(mutableListOf())
            }
            for (run in runs.filter { it.isNotEmpty() }) {
                val text = run.joinToString("") { it.text }
                val lettered = !JOINING.containsMatchIn(text)
                val g = gs.size
                var gx0 = Float.MAX_VALUE; var gx1 = -Float.MAX_VALUE
                for (f in run) {
                    val core = f.text.trim()
                    val x = f.x + fm.advance(f.text.substring(0, f.text.length - f.text.trimStart().length))
                    val w = fm.advance(core)
                    val letters = if (lettered) {
                        // Where the font puts each letter in the word drawn whole
                        // (kerning in): single letters' widths added up spread
                        // "You've" wider than itself, into the next word.
                        val chs = core.codePoints().toArray().map { cp -> String(Character.toChars(cp)) }
                        val xs = fm.offsets(core, chs)
                        val all = fm.advance(core)
                        chs.mapIndexed { k, ch -> Triple(ch, xs[k], max(0f, (if (k + 1 < chs.size) xs[k + 1] else all) - xs[k])) }
                    } else null
                    ps.add(Part(r, x, w, core, if (fl) ln.start else f.start, if (fl) ln.start else f.end, letters, g, fl))
                    gx0 = min(gx0, x); gx1 = max(gx1, x + w)
                }
                gs.add(Group(gx0, gx1, if (fl) ln.start else run.first().start))
            }
        }
        ps to gs
    }

    private fun waveAt(p: Part, k: Int, pos: Double): Pair<Float, Float> {
        val (delay, dur) = p.waves[k]
        val tau = pos - p.s!! - delay
        if (tau <= 0) return 0f to 1f
        val u = min(1.0, tau / dur)
        val emph = if (p.long) (EMPH_SCALE - 1.0) * v.pop.coerceAtLeast(0f) else 0.0
        val up: Double; val sc: Double
        if (u < WAVE_CREST) { val f = EASE_IN_OUT(u / WAVE_CREST); up = WAVE_UP * f; sc = 1.0 + emph * f }
        else { val f = EASE_OUT((u - WAVE_CREST) / (1.0 - WAVE_CREST)); up = WAVE_UP + (WAVE_SETTLE - WAVE_UP) * f; sc = 1.0 + emph * (1.0 - f) }
        return (up * v.rise).toFloat() to sc.toFloat()
    }

    private fun wobbleAt(g: Group, pos: Double): Pair<Float, Float> {
        val s = g.s ?: return 0f to 1f
        if (pos <= s) return 0f to 1f
        val p = EASE(min(1.0, (pos - s) / WOBBLE_DUR))
        val k = v.pop.toDouble()
        val f = when {
            p < WOBBLE_PEAK -> p / WOBBLE_PEAK
            p < WOBBLE_SETTLE -> 1.0 - EASE_IN_OUT((p - WOBBLE_PEAK) / (WOBBLE_SETTLE - WOBBLE_PEAK))
            else -> return 0f to 1f
        }
        return (WOBBLE_X * f * k).toFloat() to (1.0 + WOBBLE_SX * f * k).toFloat()
    }

    /** (start, end) of the highlight's gradient across the piece, in shares of its width. */
    private fun sweep(p: Part, pos: Double, flat: Boolean, gone: Boolean): Pair<Double, Double> {
        if (flat || gone) return 2.0 to 2.0
        val d = if (p.e != null && p.s != null) p.e - p.s else 0.0
        if (d <= 0) return 2.0 to 2.0
        val e = min(1.5, (pos - p.s!!) / d)
        return e - SOFT * v.edge to e
    }

    // ---- the boxes ----------------------------------------------------------
    private fun boxes(all: List<Lay>, height: Int, pos: Double): Pair<List<Box>, Float> {
        val lines = v.lines
        val em = em()
        val pad = PAD * em * v.lineSpacing
        val out = mutableListOf<Box>()
        for ((i, ln) in lines.withIndex()) {
            if (ln.background && out.isNotEmpty() && out.last().kind == 'l') { out.last().members.add(i); continue }
            out.add(Box(mutableListOf(i), if (ln.credits.isNotEmpty()) 'c' else if (ln.dots) 'd' else 'l'))
        }
        for (b in out) {
            val ss = b.members.mapNotNull { lines[it].start }
            val es = b.members.mapNotNull { lines[it].end }
            if (ss.isNotEmpty() && b.kind != 'c') { b.t = ss.min(); b.d = max(0.0, (es.maxOrNull() ?: ss.min()) - ss.min()) }
        }
        var y = 0f
        var firstH: Float? = null
        for (b in out) {
            val room = if (b.kind == 'd') gapOpen(lines[b.members[0]], pos) else 1f
            val tops = FloatArray(b.members.size)
            var yy = pad * room
            for ((n, i) in b.members.withIndex()) {
                if (n > 0) yy += BG_GAP * em
                tops[n] = yy
                yy += if (b.kind == 'd') em * LINE_HEIGHT * room else all[i].h
            }
            b.tops = tops; b.h = yy + pad * room
            if (firstH == null) firstH = b.h
            b.y = y; y += b.h
        }
        val lead = max(0f, height * v.focusHeight - (firstH ?: 0f) / 2)
        for (b in out) b.y += lead
        val timed = out.filter { it.t != null }
        for ((k, b) in timed.withIndex()) {
            val nxt = timed.getOrNull(k + 1)?.t ?: Double.POSITIVE_INFINITY
            b.end = max(nxt, b.t!! + b.d + LINE_GRACE)
        }
        return out to (y + lead)
    }

    /** How open a gap line is: none hidden away when Hide idle gaps is on. */
    private fun gapOpen(ln: Line, pos: Double): Float {
        if (!v.hideGaps) return 1f
        val s = ln.start ?: return 1f; val e = ln.end ?: return 1f
        val t = ((min(pos - s, e - pos)) / 0.1).coerceIn(0.0, 1.0).toFloat()
        return t * t * (3 - 2 * t)
    }

    private fun boxScale(b: Box, pos: Double): Float {
        if (v.calm) return 1f
        val t = b.t ?: return SCALE
        if (pos < t) return SCALE
        val span = 1f - SCALE
        return if (pos < b.end) SCALE + span * EASE(min(1.0, (pos - t) / SCALE_DUR)).toFloat()
               else 1f - span * EASE(min(1.0, (pos - b.end) / SCALE_DUR)).toFloat()
    }

    override val hunts = true

    /** The line the column was last aimed at (Off by one's own, when it is on). */
    private var aimedAt = -1

    // ---- the scroll ---------------------------------------------------------
    private fun focused(boxes: List<Box>, st: Double): List<Box> {
        val timed = boxes.filter { it.t != null && it.kind != 'c' }
        return timed.filterIndexed { k, b ->
            val nxt = timed.getOrNull(k + 1)?.t ?: Double.POSITIVE_INFINITY
            st >= b.t!! - EARLY_SCROLL && (st < nxt || (!v.scrollAtStart && st < b.t!! + b.d))
        }
    }

    /** scrollViewport.computeActiveLinesScrollTop. */
    private fun target(followed: List<Box>, st: Double, h: Int): Float {
        val lead = followed.last()
        val sung = followed.filter { it === lead || st < it.t!! + it.d - ENDING }
        val running = sung.filter { it.t != null && it.t!! <= st && st < it.t!! + it.d }
        val begun = sung.filter { it.t != null && it.t!! <= st }
        val anchor = (running.ifEmpty { begun }.ifEmpty { sung }).last()
        fun clampTo(t: Float, b: Box) = min(max(t, b.y + b.h - h), b.y)
        val avg = sung.map { it.y + it.h / 2 }.average().toFloat()
        val last = clampTo(avg - h * v.focusHeight, sung.last())
        val first = min(last, sung.first().y)
        return max(0f, clampTo(first, anchor))
    }

    /** lineScroll.planLineScroll: every line in sight jumps and glides back over its own time. */
    private fun startScroll(boxes: List<Box>, leadI: Int, frm: Float, to: Float, h: Int, now: Double, continues: Boolean) {
        val delta = to - frm
        val lead = boxes[leadI]
        val steps = listOf(leadI - 1, leadI + 1).filter { it in boxes.indices }.map { abs(lead.y - boxes[it].y) }
        val step = steps.minOrNull() ?: lead.h
        val stagger = if (v.calm) 0.0 else if (continues) 1.0 else min(1.0, step / max(1e-6f, abs(delta)).toDouble())
        val lo = min(frm, to); val hi = max(frm, to) + h
        val activeMs = 750 + ln(2.0) * 80 + 20
        for ((j, b) in boxes.withIndex()) {
            if (b.y + b.h < lo || b.y > hi) continue
            val rel = j - leadI
            val n = abs(rel)
            val ms = if (rel == 0) activeMs else if ((rel < 0) == (delta > 0)) 750.0 + min(n, 6) * 20
                     else 750 + ln(n + 2.0) * 80 + (n + 1) * 20
            val eased = activeMs + (ms - activeMs) * stagger
            anims.getOrPut(j) { mutableListOf() }.add(Triple(delta, now, eased / 1000.0))
        }
    }

    private fun glide(j: Int, now: Double): Float {
        val runs = anims[j] ?: return 0f
        var off = 0f
        val it = runs.iterator()
        while (it.hasNext()) {
            val (delta, t0, dur) = it.next()
            val k = if (dur > 0) (now - t0) / dur else 1.0
            if (k >= 1.0) { it.remove(); continue }
            off += delta * (1f - SCROLL_EASE(max(0.0, k)).toFloat())
        }
        if (runs.isEmpty()) anims.remove(j)
        return off
    }

    private fun scroll(boxes: List<Box>, pos: Double, h: Int, now: Double): Int? {
        val st = pos + v.scrollLead
        val last = lastPos; lastPos = pos
        val jumped = last != null && (abs(pos - last) > DRASTIC || (!v.playing && pos != last))
        val foc = focused(boxes, st)
        val followed = foc.ifEmpty { boxes.filter { it.kind != 'c' }.take(1) }
        if (followed.isEmpty()) return null
        val leadI = boxes.indexOf(followed.last())
        // Held by the reader: no new scroll starts, so the page stays put.
        // Nothing is committed meanwhile, so letting go is one glide to the
        // line being sung.
        if (v.held >= 0 && top != null) return leadI
        // Off by one aims at the neighbour's box; a roll (or back) is a move of its own.
        val lead = followed.last().members[0]
        val off = troll.aim(v, lead)
        val aimed = if (off == lead) followed else boxes.firstOrNull { off in it.members }?.let { listOf(it) } ?: followed
        val fresh = foc.any { it.t != null && st >= it.t!! && it.members[0] !in committed } ||
            v.offByOne > 0f && aimed[0].members[0] != aimedAt
        aimedAt = aimed[0].members[0]
        if (top == null) { top = target(aimed, st, h); committed = followed.map { it.members[0] }; return leadI }
        if (!(jumped || fresh)) return leadI
        committed = followed.map { it.members[0] }
        val to = target(aimed, st, h)
        if (abs(to - top!!) > DEADBAND) {
            if (jumped) anims.clear() else startScroll(boxes, leadI, top!!, to, h, now, true)
            top = to
        }
        return leadI
    }

    // ---- the paint ----------------------------------------------------------
    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        rebase()
        clearMarks()
        tookHeight(0f)
        val lines = v.lines
        if (lines.isEmpty()) return
        val g = width.toLong() shl 32 or height.toLong()
        if (g != geom) { geom = g; top = null; anims.clear() }
        val now = v.now
        val pos = at
        val all = lines.indices.map { lay(it, width) }
        val (boxes, tall) = boxes(all, height, pos)
        scroll(boxes, pos, height, now)
        val here = top ?: 0f
        val t0 = here + troll.shift(v, here + height * v.focusHeight, -height * 0.25f, max(height * 0.25f, tall - height * 0.30f))
        val ox = x0 + SIDE_PAD * em()
        val lastEnd = boxes.mapNotNull { b -> b.t?.let { it + b.d } }.maxOrNull()
        for ((j, b) in boxes.withIndex()) {
            val gy = b.y - t0 + glide(j, now)
            for ((n, i) in b.members.withIndex()) {
                val y0 = gy + b.tops[n]
                val y1 = gy + (b.tops.getOrNull(n + 1) ?: b.h)
                markAt(i, y0, max(1f, y1 - y0), x0, x0 + width)
            }
            val seen = gy + v.pinnedShift
            val held = b.kind == 'c' && v.creditsPin
            if (!held && (seen > height + 40 || seen + b.h < -40)) continue
            if (b.kind == 'c') {
                val lit = lastEnd != null && pos + SCROLL_AHEAD >= lastEnd
                val y = pinCredits(v, gy + b.tops[0], all[b.members[0]].h, height)
                credits(c, lines[b.members[0]], x0, y, width, if (lit) 0.85f else 0.2f)
                continue
            }
            val sc = boxScale(b, pos)
            val align = alignOf(lines[b.members[0]])
            val orx = when (align) { "left" -> x0; "right" -> x0 + width; else -> x0 + width / 2 }
            c.save()
            c.translate(orx, gy + b.h / 2); c.scale(sc, sc); c.translate(-orx, -(gy + b.h / 2))
            if (b.kind == 'd') note(c, b, lines[b.members[0]], x0, width, gy + b.tops[0], pos)
            else {
                val live = b.t != null && pos >= b.t!! && pos < b.end + FADE_OUT
                for ((n, i) in b.members.withIndex()) {
                    val ty = gy + b.tops[n]
                    if (live) liveLine(c, i, lines[i], all[i], ox, ty, pos, b) else stillLine(c, lines[i], all[i], ox, ty)
                }
            }
            c.restore()
        }
    }

    private fun baseline(lay: Lay, top: Float, row: Int): Float {
        val fm = lay.face
        return top + lay.text(row) + (lay.pitch - fm.height()) / 2 + fm.ascent()
    }

    private fun stillLine(c: Canvas, ln: Line, lay: Lay, ox: Float, top: Float) {
        paint.set(lay.face.paint); paint.shader = null
        paint.color = 0xFFFFFFFF.toInt()
        paint.alpha = (255 * (if (ln.background) BG_INACTIVE else INACTIVE)).toInt()
        for ((r, row) in lay.rows.withIndex()) {
            val y = baseline(lay, top, r)
            for (f in row) if (f.text.isNotBlank()) c.drawText(f.text, ox + f.x, y, paint)
        }
        reads(c, lay, ox, top, if (ln.background) BG_INACTIVE else INACTIVE, 0f, 0, 0.0)
        roman(c, lay, ox, top)
    }

    private fun liveLine(c: Canvas, i: Int, ln: Line, lay: Lay, ox: Float, top: Float, pos: Double, b: Box) {
        val (ps, gs) = partsOf(i, lay)
        val fm = lay.face
        val em = em()
        val alpha = if (ln.background) BG_INACTIVE else INACTIVE
        val sung = v.sungColor(ln)
        val fl = flat(ln, lay)
        val gone = if (pos >= b.end) pos - b.end else null
        val fade = if (gone == null) 1f else 1f - EASE(min(1.0, gone / FADE_OUT)).toFloat()
        val moving = gone == null
        paint.set(fm.paint)
        for (p in ps) {
            val g = gs[p.group]
            val base = baseline(lay, top, p.row)
            val bx = ox + p.x
            val cy = top + lay.text(p.row) + lay.pitch / 2
            val (shift, sx) = if (moving) wobbleAt(g, pos) else (0f to 1f)
            c.save()
            if (sx != 1f || shift != 0f) {
                val gc = ox + (g.x0 + g.x1) / 2
                c.translate(gc + shift * em, 0f); c.scale(sx, 1f); c.translate(-gc, 0f)
            }
            val started = p.s != null && pos >= p.s && (gone == null || p.s <= b.end)
            var lit = if (started) fade else 0f
            if (fl && started && gone == null) lit = EASE(min(1.0, (pos - p.s!!) / FADE_IN)).toFloat()
            val (a, bb) = sweep(p, pos, fl, gone != null)
            val looks = p.letters?.indices?.map { k -> if (moving && p.s != null) waveAt(p, k, pos) else (0f to 1f) }
            // The word at rest, in the inactive colour, riding its wave.
            paint.shader = null; paint.color = 0xFFFFFFFF.toInt(); paint.alpha = (255 * alpha).toInt()
            drawPart(c, p, looks, bx, base, cy, em, paint)
            if (lit > 0.004f && gone == null) wordGlow(c, p, fm, bx, base, pos, lit, fl, a, bb, looks, em, sung)
            if (lit > 0.004f) highlight(c, p, fm, bx, base, cy, a, bb, sung, lit, looks, em)
            c.restore()
        }
        paint.shader = null
        reads(c, lay, ox, top, alpha, if (gone != null && gone >= FADE_OUT) 0f else fade, sung, pos)
        roman(c, lay, ox, top)
    }

    /** The readings over (or under) each row: at rest at [alpha], and in the [sung] colour as far as each has been sung. */
    private fun reads(c: Canvas, lay: Lay, ox: Float, top: Float, alpha: Float, lit: Float, sung: Int, pos: Double) {
        val rd = lay.reads ?: return
        val pt = rd.face.paint
        for (r in lay.rows.indices) rd.each(r, ox, baseline(lay, top, r), lay.face) { m, x, y, w ->
            pt.shader = null
            pt.color = 0xFFFFFFFF.toInt(); pt.alpha = (255 * alpha).toInt()
            c.drawText(m.text, x, y, pt)
            val s = m.start
            val e = m.end
            if (lit > 0.004f && s != null && e != null && pos > s) {
                val frac = if (pos >= e) 1f else ((pos - s) / max(1e-6, e - s)).toFloat()
                val g = -0.2f + 1.2f * frac
                pt.color = 0xFF000000.toInt()
                if (frac < 1f) pt.shader = edge(x + w * g, x + w * (g + 0.1f) + 0.5f, sung, lit)
                else pt.color = (sung and 0x00FFFFFF) or ((255 * lit.coerceIn(0f, 1f)).toInt() shl 24)
                c.drawText(m.text, x, y, pt)
                pt.shader = null
            }
        }
    }

    private fun drawPart(c: Canvas, p: Part, looks: List<Pair<Float, Float>>?, bx: Float, base: Float, cy: Float, em: Float, pt: Paint) {
        if (p.letters == null || looks == null) { c.drawText(p.core, bx, base, pt); return }
        for ((k, lt) in p.letters.withIndex()) {
            val (up, sc) = looks[k]
            val lx = bx + lt.second
            if (sc != 1f) {
                val mid = lx + lt.third / 2
                c.save(); c.translate(mid, cy); c.scale(sc, sc); c.translate(-mid, -cy)
                c.drawText(lt.first, lx, base - up * em, pt); c.restore()
            } else c.drawText(lt.first, lx, base - up * em, pt)
        }
    }

    private fun edge(xa: Float, xb0: Float, sung: Int, lit: Float): Shader {
        var xb = xb0
        if (abs(xb - xa) < 0.5f) xb = xa + if (xb >= xa) 0.5f else -0.5f
        val a = (255 * lit.coerceIn(0f, 1f)).toInt()
        return LinearGradient(xa, 0f, xb, 0f, (sung and 0x00FFFFFF) or (a shl 24), sung and 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    /** The highlight over the word: the sung colour behind the sweep, letter by letter. */
    private fun highlight(c: Canvas, p: Part, fm: Face, bx: Float, base: Float, cy: Float, a: Double, b: Double,
                          sung: Int, lit: Float, looks: List<Pair<Float, Float>>?, em: Float) {
        paint.set(fm.paint)
        val solid = (sung and 0x00FFFFFF) or ((255 * lit.coerceIn(0f, 1f)).toInt() shl 24)
        if (p.letters != null && looks != null) {
            val n = p.letters.size
            for ((k, lt) in p.letters.withIndex()) {
                val lw = lt.third
                // Each letter's own mask (lyrics.css): lit up to the sweep's
                // start, faded out over 3% of a mask (letters + 2) letters wide.
                val xa = ((a * n - k) * lw).toFloat()
                val xb = xa + (0.03f * (n + 2) * lw * v.edge).coerceAtLeast(0.5f)
                if (xb <= 0f) continue
                val lx = bx + lt.second
                paint.shader = if (xa >= lw + 2f) null else edge(lx + xa, lx + xb, sung, lit)
                if (paint.shader == null) paint.color = solid
                val (up, sc) = looks[k]
                val mid = lx + lw / 2
                c.save(); c.translate(mid, cy); c.scale(sc, sc); c.translate(-mid, -cy)
                c.drawText(lt.first, lx, base - up * em, paint); c.restore()
            }
        } else {
            val w = p.w
            if (a >= 1.0) { paint.shader = null; paint.color = solid }
            else {
                val xb = bx + (b * w).toFloat() + 1f
                if (xb <= bx) return
                paint.shader = edge(bx + (a * w).toFloat(), xb, sung, lit)
            }
            c.drawText(p.core, bx, base, paint)
        }
        paint.shader = null
    }

    /** drop-shadow(0 0 r) on the lit part: r from 0.8rem to 0 over max(1.2x the piece, 1.2 s). */
    private fun wordGlow(c: Canvas, p: Part, fm: Face, bx: Float, base: Float, pos: Double, lit: Float, fl: Boolean,
                         a: Double, b: Double, looks: List<Pair<Float, Float>>?, em: Float, sung: Int) {
        val d = if (fl || p.e == null || p.s == null) 0.0 else p.e - p.s
        val span = if (fl) GLOW_MIN else max(d * GLOW_RATIO, GLOW_MIN)
        val u = (pos - p.s!!) / span
        if (u >= 1.0) return
        val r = GLOW_R * em * (1f - EASE(u).toFloat())
        if (r < 0.25f) return
        val alpha = (GLOW_ALPHA * lit * v.glowScale).coerceAtMost(1f)
        if (alpha <= 0.004f) return
        val lift = looks?.takeIf { it.isNotEmpty() }?.let { l -> l.sumOf { it.first.toDouble() }.toFloat() / l.size * em } ?: 0f
        // Only the part the sweep has lit.
        val cut = if (a >= 1.0) null else if (p.letters != null) {
            val n = p.letters.size
            fun xOf(idx: Double): Float { val k = floor(idx).toInt().coerceIn(0, n - 1); val lt = p.letters[k]; return bx + lt.second + ((idx - k) * lt.third).toFloat() }
            xOf(max(0.0, a * n)) to xOf(max(0.0, b * n)) + 1f
        } else bx + (a * p.w).toFloat() to bx + (b * p.w).toFloat() + 1f
        // drop-shadow(0 0 r) is a Gaussian of sigma r/2, as CSS draws it;
        // Android's mask radius gives sigma = 0.577 x radius + 0.5.
        val sigma = r / 2f
        val maskR = max(0.5f, (sigma - 0.5f) / 0.57735f)
        val pad = maskR * 2.5f
        val ink = glowInk(v, sung)
        glowPaint.set(fm.paint); glowPaint.shader = null
        glowPaint.color = (ink and 0x00FFFFFF) or ((255 * alpha).toInt() shl 24)
        glowPaint.maskFilter = BlurMaskFilter(maskR, BlurMaskFilter.Blur.NORMAL)
        val l = bx - pad; val t = base - lift - fm.height() - pad; val rr = bx + p.w + pad; val bb = base - lift + fm.height() * 0.5f + pad
        if (cut == null) c.drawText(p.core, bx, base - lift, glowPaint)
        else {
            // Only the lit part, faded out across the sweep's own soft edge
            // (`_lit_part`): lit before it, gone past it.
            val layer = c.saveLayer(l, t, rr, bb, null)
            c.drawText(p.core, bx, base - lift, glowPaint)
            cutPaint.shader = LinearGradient(cut.first, 0f, max(cut.first + 0.5f, cut.second), 0f,
                                             0xFF000000.toInt(), 0, Shader.TileMode.CLAMP)
            c.drawRect(l, t, rr, bb, cutPaint)
            c.restoreToCount(layer)
        }
        glowPaint.maskFilter = null
    }

    private val cutPaint = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }

    private fun roman(c: Canvas, lay: Lay, ox: Float, top: Float) {
        val rf = lay.romanFace ?: return
        if (lay.roman.isEmpty()) return
        val em = em()
        val y0 = top + lay.tops.last() + lay.pitch * 0.1f
        val h = lay.roman.size * rf.height() * 1.04f
        val xs = lay.roman.flatten()
        if (xs.isNotEmpty()) {
            val px = 0.75f * em / 3; val py = 0.25f * em / 3
            val box = RectF(ox + xs.minOf { it.x } - px, y0 - py, ox + xs.maxOf { it.x + it.w } + px, y0 + h + py)
            val rr = min(em / 3, box.height() / 2)
            notePaint.style = Paint.Style.FILL; notePaint.color = 0x0DFFFFFF
            c.drawRoundRect(box, rr, rr, notePaint)
            notePaint.style = Paint.Style.STROKE; notePaint.strokeWidth = v.density; notePaint.color = 0x1AFFFFFF
            c.drawRoundRect(box, rr, rr, notePaint)
            notePaint.style = Paint.Style.FILL
        }
        paint.set(rf.paint); paint.shader = null
        paint.color = 0xFFFFFFFF.toInt(); paint.alpha = (255 * ROMAN_ALPHA).toInt()
        var y = y0 + rf.ascent()
        for (row in lay.roman) { for (f in row) c.drawText(f.text, ox + f.x, y, paint); y += rf.height() * 1.04f }
    }

    /** The instrumental icon: a note filled from the bottom by a wave over the break. */
    private fun note(c: Canvas, b: Box, ln: Line, x0: Float, width: Float, top: Float, pos: Double) {
        val em = em()
        val room = gapOpen(ln, pos)
        if (room <= 0.01f) return
        val k = em / 24f
        val side = SIDE_PAD * em
        val vx = when (alignOf(ln)) {
            "right" -> x0 + width - side + em / 3 - em * 4 / 3 + em / 6
            "center" -> x0 + width / 2 - em / 2
            else -> x0 + side - em / 3 + em / 6
        }
        val vy = top + (em * LINE_HEIGHT - em) / 2 * room
        c.save()
        c.translate(vx, vy); c.scale(k, k * room)
        notePaint.style = Paint.Style.FILL; notePaint.shader = null; notePaint.maskFilter = null
        notePaint.color = 0xFFFFFFFF.toInt(); notePaint.alpha = (255 * INACTIVE * room).toInt()
        c.drawPath(NOTE, notePaint)
        val t = b.t
        var fill = 0.0
        if (t != null && pos >= t) fill = if (pos < b.end) EASE(min(1.0, (pos - t) / FILL_FADE)) else 1.0 - EASE(min(1.0, (pos - b.end) / FADE_OUT))
        if (fill > 0.004 && t != null) {
            val u = ((pos - t) / max(b.d, 0.001)).coerceIn(0.0, 1.0)
            val ty = ((0.78 + (-0.04 - 0.78) * u) * 24.0).toFloat()
            val sy = (1.2 + (0.0 - 1.2) * EASE_IN(u)).toFloat()
            val ph = ((pos - t) % WAVE_OSC) / WAVE_OSC
            val m = EASE_IN_OUT(ph)
            val mix = if (m < 0.5) m * 2 else 2 - m * 2
            val clip = Path()
            clip.moveTo(-4f, 4 - sy)
            val xs = floatArrayOf(1f, 10f, 18f, 26f); val ends = floatArrayOf(5f, 14f, 22f, 30f)
            for (n in 0 until 4) {
                val cyv = WAVE_CP[n] + (6.0 - 2 * WAVE_CP[n]) * mix
                clip.quadTo(xs[n], (4 + (cyv - 4) * sy).toFloat(), ends[n], 4 + (3 - 4) * sy)
            }
            clip.lineTo(30f, 30f); clip.lineTo(-4f, 30f); clip.close()
            clip.offset(0f, ty)
            c.save()
            c.clipPath(clip)
            val sung = v.sungColor(ln)
            val a = (255 * room * fill).toInt().coerceIn(0, 255)
            notePaint.color = sung; notePaint.alpha = (a * 0.6f).toInt()
            notePaint.maskFilter = BlurMaskFilter(5f * k * v.density.coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
            c.drawPath(NOTE, notePaint)
            notePaint.maskFilter = null
            notePaint.color = sung; notePaint.alpha = a
            c.drawPath(NOTE, notePaint)
            c.restore()
        }
        c.restore()
    }

    private fun credits(c: Canvas, ln: Line, x0: Float, top: Float, width: Float, alpha: Float) {
        val cf = v.creditFace()
        paint.set(cf.paint); paint.shader = null
        var y = top + cf.height() * 1.4f
        for ((row, k) in creditRows(ln.credits, cf, width)) {
            paint.color = 0xFFFFFFFF.toInt(); paint.alpha = (255 * alpha * (if (k == 0) 1f else 0.8f)).toInt()
            val w = cf.advance(row)
            val x = when (v.align) { "center" -> x0 + (width - w) / 2; "right" -> x0 + width - w; else -> x0 }
            c.drawText(row, x, y, paint)
            drawCreditLinks(c, row, k, x, y, cf, paint.alpha, v.creditLinks, v.creditHot)
            drawCreditFaces(c, row, x, y, cf, v.creditFaces, alpha)
            y += cf.height() * 1.4f
        }
    }
}
