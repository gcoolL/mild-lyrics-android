package lyrics.viewer

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** The desktop's `VIZ_MODES`. */
val VIZ_MODES = listOf("bloom", "pulse", "bars", "tide", "lines", "confetti", "prism", "halo", "ncs")
/** The desktop's `ART_VIZ_MODES`: what Visualiser on cover draws. */
val ART_VIZ_MODES = listOf("halo", "ncs")
private val VIZ_HUSH = setOf("lines", "prism", "confetti", "halo")
private val VIZ_NEEDS = mapOf("bloom" to "pitch", "bars" to "pitch", "pulse" to "beats", "tide" to "segs",
                              "lines" to "pitch", "confetti" to "beats", "prism" to "beats", "halo" to "pitch", "ncs" to "segs")
private const val VIZ_ALPHA = 124
private const val VIZ_SAT = 0.52f
private const val VIZ_RING = 1.35
private const val VIZ_TEETH = 180

/**
 * The visualiser, drawn over the finished wall -- the desktop's `viz_layer`
 * and its `_viz_*` modes, added (Plus) onto what is behind the words.
 *
 * The desktop paints them into a reduced pixmap because QPainter is software;
 * here they go straight onto the GPU canvas at full size, so the shapes are the
 * desktop's in the layer's own proportions and nothing is scaled up.
 */
class VizPainter {
    // Two poles in a row for each: one alone answers a step in the loudness with a corner.
    private var lvl1 = 0.0
    private var lvl = 0.0
    private var kick1 = 0.0
    private var kick = 0.0
    private val ch1 = DoubleArray(12)
    private var tone = 0.0
    private val ch = DoubleArray(12)
    private var at = 0L
    /** The drift, summed frame by frame (see [advance]). */
    private var phase = 0.0
    /** How far the visualiser is faded in, by `bg_fade` (the desktop's `_viz_mix`). */
    var mix = 0f; private set
    private val hue = HashMap<Int, Int>()
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = add }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; xfermode = add; strokeJoin = Paint.Join.ROUND }
    private val hush = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val layer = Paint()
    private var strength = 1f
    /** The song's section, eased: a new one cross-fades the colours round. */
    private var section = 0.0
    private var ncs: NcsPainter? = null
    private lateinit var tint: IntArray

    /** Whether there is anything to draw: a beat with what this mode reads, and a palette. */
    fun live(beat: Beat, mode: String, palette: List<Color>, on: Boolean): Boolean {
        if (!on || palette.isEmpty()) return false
        return when (VIZ_NEEDS[mode] ?: "pitch") { "beats" -> beat.hasBeats(); "segs" -> beat.hasSegs(); else -> beat.hasPitch() }
    }

    /** Step the fade by the frame just gone; true while it moves. */
    fun stepMix(goal: Float, dt: Float, fade: Float): Boolean {
        if (fade <= 0f) { mix = goal; return false }
        if (mix == goal) return false
        val step = dt / fade
        mix = if (Math.abs(goal - mix) <= step) goal else mix + if (goal > mix) step else -step
        return true
    }

    private fun ease(cur: Double, goal: Double, dt: Double, up: Double, down: Double): Double {
        val tau = if (goal > cur) up else down
        return cur + (goal - cur) * (1.0 - exp(-dt / tau))
    }

    /** Everything the modes read, eased (fast attack, ~1/3 s release); unvoiced chroma replaced by loudness. */
    private fun bands(beat: Beat, pos: Double, dt: Double): DoubleArray {
        val want = beat.chroma(pos)
        lvl1 = ease(lvl1, beat.level(pos), dt, 0.06, 0.22)
        lvl = ease(lvl, lvl1, dt, 0.06, 0.22)
        kick1 = ease(kick1, beat.energy(pos), dt, 0.03, 0.10)
        kick = ease(kick, kick1, dt, 0.03, 0.10)
        tone = ease(tone, if (want != null) beat.voiced(pos) else tone, dt, 0.60, 0.60)
        for (i in 0 until 12) {
            val goal = if (want != null && i < want.size) tone * want[i] + (1.0 - tone) * lvl1 else 0.0
            ch1[i] = ease(ch1[i], goal, dt, 0.05, 0.20)
            ch[i] = ease(ch[i], ch1[i], dt, 0.05, 0.20)
        }
        return ch
    }

    /** The palette saturated up to a floor for the wall; true greys stay grey. */
    private fun tints(palette: List<Color>): IntArray = IntArray(palette.size) { i ->
        val c = palette[i].toArgb()
        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c, hsv)
        if (hsv[1] >= VIZ_SAT && hsv[2] >= 0.45f) c
        else if (hsv[1] < 0.02f) android.graphics.Color.HSVToColor(floatArrayOf(0f, 0f, max(hsv[2], 0.58f)))
        else android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], max(hsv[1], VIZ_SAT), max(hsv[2], 0.58f)))
    }

    private fun a(f: Double): Int = (VIZ_ALPHA * f * strength).toInt().coerceIn(0, 255)
    private fun col(c: Int, alpha: Int) = (c and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    private fun tintAt(i: Int): Int {
        val at = kotlin.math.floor(section).toInt()
        val f = section - at
        val a = tint[Math.floorMod(i + at, tint.size)]
        if (f < 0.002 || tint.size < 2) return a
        val b = tint[Math.floorMod(i + at + 1, tint.size)]
        if (f > 0.998) return b
        fun mix(shift: Int) = (((a ushr shift) and 255) * (1 - f) + ((b ushr shift) and 255) * f).toInt() shl shift
        return mix(24) or mix(16) or mix(8) or mix(0)
    }

    /** A jump of several sections (a new song, a seek) is taken at once. */
    private fun stepSection(goal: Double, dt: Double) {
        section = if (Math.abs(goal - section) > 2.5) goal else ease(section, goal, dt, 0.5, 0.5)
    }

    /**
     * Moves the drift on by one frame at today's speed. Summed, not taken as
     * `now * speed`: the monotonic clock is the time since boot, so any change
     * of speed (a new tempo guess, Motion, power saving) times that would throw
     * every shape to a new place at once.
     */
    private fun advance(beat: Beat, dt: Double, motion: Float) {
        val tempo = if (beat.tempo > 0) beat.tempo else 120.0
        phase += dt * 0.06 * motion * (0.55 + 0.45 * tempo / 120.0)
    }

    /**
     * One frame onto [c] at [w]x[h]: [vis] is the fade times (1 - viz_dim).
     * [now] is seconds on a monotonic clock, [pos] the song's position.
     */
    fun paint(c: Canvas, w: Float, h: Float, beat: Beat, pos: Double, now: Long, mode: String, palette: List<Color>,
              viz: Float, vis: Float, motion: Float, sectionOn: Boolean, song: String = "") {
        val dt = if (at == 0L) 1 / 60.0 else min(0.25, (now - at) / 1e9)
        at = now
        val b = bands(beat, pos, dt)
        advance(beat, dt, motion)
        stepSection(if (sectionOn) beat.section(pos).toDouble() else 0.0, dt)
        if (vis <= 0.004f || palette.isEmpty()) return
        strength = viz
        tint = tints(palette)
        // The sphere is one lit picture, added to the wall whole; the others add as they draw.
        layer.xfermode = if (mode == "ncs") add else null
        layer.alpha = (vis * (if (mode == "ncs") viz else 1f) * 255).toInt().coerceIn(0, 255)
        val save = c.saveLayer(0f, 0f, w, h, layer)
        when (mode) {
            "pulse" -> pulse(c, w, h, beat, pos)
            "bars" -> bars(c, w, h, b)
            "tide" -> tide(c, w, h, phase)
            "lines" -> lines(c, w, h, b, phase)
            "confetti" -> confetti(c, w, h, b, beat, pos)
            "prism" -> prism(c, w, h, b, phase)
            "halo" -> halo(c, w, h, b, beat, pos, phase)
            "ncs" -> min(w, h).let { side -> sphere(c, (w - side) / 2, (h - side) / 2, side, beat, song, pos, now) }
            else -> bloom(c, w, h, b, phase)
        }
        if (mode in VIZ_HUSH) {
            hush.shader = LinearGradient(0f, 0f, 0f, h,
                intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0x5A000000, 0x5A000000, 0xFF000000.toInt(), 0xFF000000.toInt()),
                floatArrayOf(0f, 0.26f, 0.40f, 0.60f, 0.74f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, hush)
        }
        c.restoreToCount(save)
    }

    /**
     * The cover visualiser, on a square [side] wide where the cover would be:
     * [mode] "halo" or "ncs", whether or not anything has been heard yet.
     */
    fun paintCover(c: Canvas, side: Float, beat: Beat, pos: Double, now: Long, mode: String, palette: List<Color>,
                   motion: Float, sectionOn: Boolean, song: String) {
        val dt = if (at == 0L) 1 / 60.0 else min(0.25, (now - at) / 1e9)
        at = now
        val b = bands(beat, pos, dt)
        advance(beat, dt, motion)
        stepSection(if (sectionOn) beat.section(pos).toDouble() else 0.0, dt)
        if (palette.isEmpty()) return
        tint = tints(palette)
        val save = c.save()
        c.clipRect(0f, 0f, side, side)
        if (mode == "ncs") sphere(c, 0f, 0f, side, beat, song, pos, now)
        else {
            strength = 1.6f
            val m = side * 0.08f
            c.translate(m, m)
            halo(c, side - 2 * m, side - 2 * m, b, beat, pos, phase)
        }
        c.restoreToCount(save)
    }

    private fun sphere(c: Canvas, x: Float, y: Float, side: Float, beat: Beat, song: String, pos: Double, now: Long) =
        (ncs ?: NcsPainter().also { ncs = it }).paint(c, x, y, side, beat, song, pos, now, tintAt(0))

    fun stop() { ncs?.stop(); ncs = null }

    private fun radial(cx: Float, cy: Float, r: Float, colors: IntArray, stops: FloatArray) =
        RadialGradient(cx, cy, max(1f, r), colors, stops, Shader.TileMode.CLAMP)

    private fun bloom(c: Canvas, w: Float, h: Float, bands: DoubleArray, t: Double) {
        val span = max(w, h)
        val n = tint.size
        val share = 2.5 / max(2.5, n.toDouble())
        var lifts = DoubleArray(n) { i ->
            val lo = i * 12 / n; val hi = (i + 1) * 12 / n
            (lo until hi).sumOf { bands[it] } / max(1, hi - lo)
        }
        val reach = lifts.max() - lifts.min()
        if (reach > 0.02 && tone > 0.35) {
            val base = lifts.min()
            lifts = DoubleArray(n) { 0.5 * lifts[it] + 0.5 * (0.10 + 0.90 * (lifts[it] - base) / reach) }
        }
        for (i in 0 until n) {
            val col = tintAt(i)
            val ph = i * 2.399
            val lift = lifts[i]
            val k = kick * (1.0 - 0.18 * i)
            val cx = w * (0.5 + 0.40 * sin(t * 1.9 + ph))
            val cy = h * (0.5 + 0.40 * cos(t * 1.4 + ph * 1.7))
            val rad = span * (0.46 + 0.15 * sin(t * 1.1 + ph)) * (0.80 + 0.26 * lift + 0.10 * k)
            val al = a(share * (0.55 + 0.30 * lvl) * (0.70 + 0.30 * lift))
            fill.shader = radial(cx.toFloat(), cy.toFloat(), rad.toFloat(),
                intArrayOf(col(col, al), col(col, al / 3), col(col, 0)), floatArrayOf(0f, 0.55f, 1f))
            c.drawRect(0f, 0f, w, h, fill)
        }
        fill.shader = null
    }

    private fun pulse(c: Canvas, w: Float, h: Float, beat: Beat, pos: Double) {
        val span = max(w, h) * 0.62f
        val cx = w * 0.5f; val cy = h * 0.5f
        for ((i, start, strengthOf) in beat.recent(pos, VIZ_RING)) {
            val age = ((pos - start) / VIZ_RING).coerceIn(0.0, 1.0)
            val al = a(1.9 * (1.0 - age).pow(1.7) * strengthOf * (0.45 + 0.55 * lvl))
            if (al <= 0) continue
            val col = tintAt(i)
            val r = span * (0.05 + 1.15 * age).toFloat()
            val thick = span * (0.04 + 0.13 * age).toFloat()
            val out = r + thick
            val inner = (r - thick) / out
            val colors = if (inner > 0.02f) intArrayOf(col(col, 0), col(col, 0), col(col, al), col(col, 0))
                         else intArrayOf(col(col, 0), col(col, al), col(col, 0))
            val stops = if (inner > 0.02f) floatArrayOf(0f, inner, r / out, 1f) else floatArrayOf(0f, r / out, 1f)
            fill.shader = radial(cx, cy, out, colors, stops)
            c.drawRect(0f, 0f, w, h, fill)
        }
        val core = tintAt(0)
        val al = a(0.35 + 0.60 * kick)
        fill.shader = radial(cx, cy, span * 0.42f, intArrayOf(col(core, al), col(core, 0)), floatArrayOf(0f, 1f))
        c.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    private fun bars(c: Canvas, w: Float, h: Float, bands: DoubleArray) {
        val n = tint.size
        val gap = w / 12f
        val bw = gap * 0.58f
        val floor = h * 0.97f
        for (j in 0 until 12) {
            val cls = (j * 7) % 12
            val v = bands[cls] * bands[cls]
            val tall = (floor * (0.05 + 0.80 * v * (0.40 + 0.60 * lvl) + 0.09 * kick)).toFloat()
            val col = tintAt(j * n / 12)
            val al = a(0.45 + 0.55 * v)
            fill.shader = LinearGradient(0f, floor, 0f, floor - tall,
                intArrayOf(col(col, al), col(col, al / 2), col(col, 0)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            val x = gap * j + (gap - bw) / 2
            c.drawRect(x, floor - tall, x + bw, floor, fill)
        }
        fill.shader = null
    }

    private fun tide(c: Canvas, w: Float, h: Float, t0: Double) {
        val t = t0 * 2.6
        for (i in 0 until min(3, tint.size)) {
            val col = tintAt(i)
            val base = h * (0.68 + 0.10 * i)
            val amp = h * (0.035 + 0.085 * lvl + 0.035 * kick) * (1.0 - 0.22 * i)
            val path = Path().apply { moveTo(0f, h) }
            val steps = 40
            for (k in 0..steps) {
                val u = k.toDouble() / steps
                val y = base - amp * (sin(t * 0.9 + u * 6.1 + i * 1.7) + 0.5 * sin(t * 1.5 - u * 9.7 + i))
                path.lineTo((w * u).toFloat(), y.toFloat())
            }
            path.lineTo(w, h); path.close()
            val al = a(0.20 + 0.30 * lvl)
            fill.shader = LinearGradient(0f, (base - amp * 2.0).toFloat(), 0f, h,
                intArrayOf(col(col, al), col(col, max(0, al / 4))), null, Shader.TileMode.CLAMP)
            c.drawPath(path, fill)
        }
        fill.shader = null
    }

    private fun fifths(bands: DoubleArray) = DoubleArray(12) { bands[(it * 7) % 12] }

    private fun round(vals: DoubleArray, u: Double): Double {
        val x = ((u % 1.0 + 1.0) % 1.0) * 12.0
        val j = x.toInt() % 12
        var f = x - x.toInt()
        f = f * f * (3 - 2 * f)
        return vals[j] * (1 - f) + vals[(j + 1) % 12] * f
    }

    private fun tri(x: Double, y: Double, r: Double, rot: Double) = Path().apply {
        for (k in 0 until 3) {
            val ang = rot + k * 2.0 * PI / 3.0 - PI / 2.0
            val px = (x + r * cos(ang)).toFloat(); val py = (y + r * sin(ang)).toFloat()
            if (k == 0) moveTo(px, py) else lineTo(px, py)
        }
        close()
    }

    private fun lines(c: Canvas, w: Float, h: Float, bands: DoubleArray, t0: Double) {
        val t = t0 * 6.0 + 0.6 * kick
        val vals = fifths(bands)
        val count = 5; val steps = 96
        val mid = h * 0.5
        stroke.strokeWidth = max(1.2f, h * 0.003f)
        for (k in 0 until count) {
            val al = a(1.8 * (1.0 - 0.7 * k / count) * (0.5 + 0.5 * lvl))
            if (al <= 0) continue
            stroke.color = col(tintAt(k), al)
            val path = Path()
            for (s in 0..steps) {
                val u = s.toDouble() / steps
                val x = u * 11.0
                val j = min(10, x.toInt())
                var f = x - j
                f = f * f * (3 - 2 * f)
                val v = vals[j] * (1 - f) + vals[j + 1] * f
                val y = mid - h * sin(PI * u) * (0.08 + 0.30 * v * (0.4 + 0.6 * lvl) + 0.10 * kick) *
                    sin(t + u * (9.0 + 2.0 * k) + k * 0.8)
                if (s == 0) path.moveTo(0f, y.toFloat()) else path.lineTo((w * u).toFloat(), y.toFloat())
            }
            c.drawPath(path, stroke)
        }
    }

    private fun confetti(c: Canvas, w: Float, h: Float, bands: DoubleArray, beat: Beat, pos: Double) {
        val n = tint.size
        val span = min(w, h)
        val life = 2.2
        val peak = (0 until 12).maxByOrNull { bands[it] } ?: 0
        val home = peak * n / 12
        for ((i, start, strengthOf) in beat.recent(pos, life)) {
            val secs = max(0.0, pos - start)
            val age = min(1.0, secs / life)
            val grow = 1.0 - (1.0 - min(1.0, secs / 0.12)).pow(3)
            val rng = java.util.Random(i * 7919L)
            val hu = hue.getOrPut(i) { home }
            for (k in 0 until 6) {
                val col = tintAt(hu + (k % 2))
                val x = w * rng.nextDouble() + span * 0.10 * (rng.nextDouble() - 0.5) * age
                val y = h * rng.nextDouble() + h * 0.12 * age * age
                val r = span * (0.012 + 0.035 * rng.nextDouble()) * (0.6 + 0.8 * strengthOf) * (0.7 + 0.5 * age) * grow
                val al = a(1.6 * (1.0 - age).pow(1.4) * (0.5 + 0.5 * lvl))
                if (al <= 0 || r < 0.5) continue
                fill.shader = radial(x.toFloat(), y.toFloat(), r.toFloat(),
                    intArrayOf(col(col, al), col(col, al * 2 / 3), col(col, 0)), floatArrayOf(0f, 0.7f, 1f))
                c.drawCircle(x.toFloat(), y.toFloat(), r.toFloat(), fill)
            }
        }
        fill.shader = null
        if (hue.size > 64) hue.keys.sorted().dropLast(16).forEach { hue.remove(it) }
    }

    private fun slots(c: Canvas, cx: Double, cy: Double, reach: Double, vals: DoubleArray, t: Double,
                      filled: Boolean, weight: Double) {
        val n = tint.size
        val span = reach / 0.40
        for (j in 0 until 12) {
            val v = vals[j]
            val col = tintAt(j * n / 12)
            val ang = j * PI / 6.0 + t * 0.15
            val rr = reach * (1.0 + 0.06 * kick) * (1.0 + 0.10 * sin(t + j))
            val x = cx + rr * cos(ang); val y = cy + rr * sin(ang)
            val r = span * (0.035 + 0.07 * v)
            val al = a(weight * (0.20 + 0.70 * v * v))
            val path = tri(x, y, r, t * (if (j % 2 == 1) 0.5 else -0.5) + j)
            if (filled) { fill.color = col(col, al); c.drawPath(path, fill) }
            else { stroke.color = col(col, al); stroke.strokeWidth = max(1f, (span * 0.004).toFloat()); c.drawPath(path, stroke) }
        }
    }

    private fun prism(c: Canvas, w: Float, h: Float, bands: DoubleArray, t0: Double) {
        val t = t0 * 3.0
        val cx = w * 0.5; val cy = h * 0.5
        val span = min(w, h).toDouble()
        slots(c, cx, cy, span * 0.40, fifths(bands), t, filled = false, weight = 1.0)
        val col = tintAt(0)
        val r = span * (0.26 + 0.06 * lvl + 0.04 * kick)
        for ((wd, al) in listOf(0.10 to 0.35, 0.045 to 0.7, 0.015 to 1.6)) {
            stroke.color = col(col, a(al * (0.45 + 0.55 * kick + 0.2 * lvl)))
            stroke.strokeWidth = max(1f, (span * wd).toFloat())
            c.drawPath(tri(cx, cy, r, t), stroke)
        }
        stroke.color = col(tintAt(1), a(0.8 * (0.4 + 0.6 * lvl)))
        stroke.strokeWidth = max(1f, (span * 0.008).toFloat())
        c.drawPath(tri(cx, cy, r * 0.62, -t * 1.3 + PI), stroke)
    }

    private fun halo(c: Canvas, w: Float, h: Float, bands: DoubleArray, beat: Beat, pos: Double, t0: Double) {
        val t = t0 * 2.0
        val cx = w * 0.5; val cy = h * 0.5
        val span = min(w, h).toDouble()
        val vals = fifths(bands)
        slots(c, cx, cy, span * 0.46, vals, t * 0.5, filled = true, weight = 0.35)
        val last = beat.recent(pos, 4.0)
        val rng = java.util.Random((last.lastOrNull()?.first ?: 0) * 104729L)
        val jag = DoubleArray(VIZ_TEETH) { 0.35 + 0.65 * rng.nextDouble() }
        val base = span * (0.25 + 0.02 * lvl)
        val reach = span * (0.03 + 0.12 * (0.4 + 0.6 * lvl)) * (1.0 + 0.35 * kick)
        val outer = Path(); val inner = Path(); val spokes = ArrayList<Float>()
        val turn = t * 0.25
        for (s in 0..VIZ_TEETH) {
            val k = s % VIZ_TEETH
            val u = k.toDouble() / VIZ_TEETH
            val v = round(vals, u)
            val ang = turn + u * 2.0 * PI
            val ca = cos(ang); val sa = sin(ang)
            val ro = base + reach * v * jag[k]
            val ri = base - 0.55 * reach * v * jag[(k * 7 + 3) % VIZ_TEETH]
            val ox = (cx + ro * ca).toFloat(); val oy = (cy + ro * sa).toFloat()
            val ix = (cx + ri * ca).toFloat(); val iy = (cy + ri * sa).toFloat()
            if (s == 0) { outer.moveTo(ox, oy); inner.moveTo(ix, iy) } else { outer.lineTo(ox, oy); inner.lineTo(ix, iy) }
            if (s < VIZ_TEETH && s % 2 == 0) { spokes.add(ix); spokes.add(iy); spokes.add(ox); spokes.add(oy) }
        }
        outer.close(); inner.close()
        val col = tintAt(0)
        val f = 0.55 + 0.30 * lvl + 0.25 * kick
        val aWide = a(0.30 * f)
        val aMid = min(255, aWide + a(0.75 * f))
        val r = android.graphics.Color.red(col); val g = android.graphics.Color.green(col); val bl = android.graphics.Color.blue(col)
        val core = android.graphics.Color.argb(a(1.6 * f), min(255, r + 150), min(255, g + 150), min(255, bl + 150))
        for (ring in listOf(outer, inner)) {
            stroke.color = col(col, aWide); stroke.strokeWidth = max(1f, (span * 0.028).toFloat()); c.drawPath(ring, stroke)
            stroke.color = col(col, aMid); stroke.strokeWidth = max(1f, (span * 0.010).toFloat()); c.drawPath(ring, stroke)
            stroke.color = core; stroke.strokeWidth = max(1f, (span * 0.0035).toFloat()); c.drawPath(ring, stroke)
        }
        stroke.color = col(col, a(0.9 * (0.5 + 0.5 * lvl)))
        stroke.strokeWidth = max(1f, (span * 0.0025).toFloat())
        c.drawLines(spokes.toFloatArray(), stroke)
    }
}

/**
 * The visualiser as a layer of its own, on the display's frames while there is
 * something to draw. [position] is the song's position now; [playing] whether
 * it moves (a still song keeps its last frame, as the desktop's does).
 */
@Composable
fun VizLayer(beat: Beat, position: () -> Double, playing: Boolean, set: Settings, palette: List<Color>,
             motion: Float, modifier: Modifier = Modifier, song: String = "", onSwell: (Float) -> Unit = {}) {
    val painter = remember { VizPainter() }
    DisposableEffect(painter) { onDispose { painter.stop() } }
    var frame by remember { mutableLongStateOf(0L) }
    val on = set.viz > 0f && Power.kept(set.batteryViz)
    LaunchedEffect(on, playing, set.vizMode) {
        var last = 0L
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val live = painter.live(beat, set.vizMode, palette, on)
            val moving = painter.stepMix(if (live) 1f else 0f, if (last == 0L) 1 / 60f else ((now - last) / 1e9f).coerceAtMost(0.25f), set.bgFade)
            // The wall swells on the beat (`beat_energy`, Beat response).
            onSwell(if (playing && set.beat > 0f) (beat.energy(position()) * set.beat).toFloat() else 0f)
            // Paused and settled: one frame stands, and the loop sleeps.
            if (!playing && !moving) { frame = now; kotlinx.coroutines.delay(250); last = 0L; continue }
            // At most the frame cap in force, as the words.
            val gap = (1e9 / Power.fps(set).coerceIn(15f, 120f)).toLong() - 2_000_000L
            if (last != 0L && now - last < gap) continue
            last = now
            frame = now
        }
    }
    Canvas(modifier.fillMaxSize()) {
        val f = frame
        if (f == 0L || painter.mix <= 0.004f && !painter.live(beat, set.vizMode, palette, on)) return@Canvas
        val vis = painter.mix * (1f - set.vizDim.coerceIn(0f, 1f))
        drawIntoCanvas {
            painter.paint(it.nativeCanvas, size.width, size.height, beat, position(), f, set.vizMode, palette,
                          set.viz, vis, motion, set.beat > 0f, song)
        }
    }
}

/**
 * Visualiser on cover: the halo or the NCS sphere on the square where the
 * cover would be -- the desktop's `_paint_art_halo`.
 */
@Composable
fun CoverViz(beat: Beat, position: () -> Double, playing: Boolean, set: Settings, palette: List<Color>,
             motion: Float, song: String, modifier: Modifier = Modifier) {
    val painter = remember { VizPainter() }
    DisposableEffect(painter) { onDispose { painter.stop() } }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing, set.artViz) {
        var last = 0L
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            if (last != 0L && now - last < (1e9 / Power.fps(set).coerceIn(15f, 120f)).toLong() - 2_000_000L) continue
            last = now
            frame = now
            // Paused: it settles, then a look now and again finds a seek or a new song.
            if (!playing) kotlinx.coroutines.delay(100)
        }
    }
    Canvas(modifier) {
        val f = frame
        if (f != 0L) drawIntoCanvas {
            painter.paintCover(it.nativeCanvas, min(size.width, size.height), beat, position(), f, set.artViz, palette, motion, set.beat > 0f, song)
        }
    }
}
