package lyrics.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** A laid-out line as the troll painters take it: rows, faces, and where the first baselines stand from its top. */
internal class Sheet(
    val rows: List<List<Stamped>>, val face: Face, val first: Float, val pitch: Float,
    val roman: List<List<Stamped>>, val romanFace: Face?, val romanFirst: Float, val romanPitch: Float,
)

/**
 * The desktop's Troll page, as far as it keeps anything between frames: which
 * line Off by one sits on, where Lost scrolling is looking, where every loose
 * word (No gravity) and every cloud (Clouds) has got to.
 *
 * Ported from `troll_aim`, `searching_now`, `troll_search`, `drift_of` and
 * `step_drift` in the desktop's `lyrics_gui.py`, and `hunt_shift`,
 * `_paint_cloud` and `_paint_loose` in its `renderers.py`. One per renderer:
 * the screen asks it where to scroll, and a renderer that moves its own lines
 * asks it itself.
 */
class Troll(private val rnd: Random = Random.Default) {
    private fun uniform(a: Double, b: Double) = a + rnd.nextDouble() * (b - a)

    private var seen = 0.0

    /** A clock that went back has been started again, for another document: nothing timed on it holds. */
    private fun tick(now: Double) {
        if (now < seen) {
            until = 0.0; next = 0.0; pos = null; goal = null; at = Double.NaN; away = 0f
            drift.clear(); cloudy.clear(); driftAt = Double.NaN
        }
        seen = now
    }

    // ---- Off by one ----------------------------------------------------------

    private var skew = 0
    private var skewAt: Pair<Int, Double?>? = null

    /** Which line the column sits on for the sung one, rolled again for each line, and inclined to stay wrong. */
    fun aim(v: View, idx: Int): Int {
        val n = v.lines.size
        if (idx !in 0 until n || v.offByOne <= 0f) { skew = 0; skewAt = null; return idx }
        val here = idx to v.lines[idx].start
        if (here != skewAt) {
            skewAt = here
            val keep = if (skew != 0) max(v.offByOne, 0.62f) else v.offByOne
            skew = if (rnd.nextFloat() >= min(0.95f, keep)) 0 else {
                val want = mutableListOf(-1, 1)
                if (rnd.nextBoolean()) want.reverse()
                if (skew != 0 && rnd.nextFloat() < 0.75f) want.add(0, skew)
                want.firstOrNull { idx + it in 0 until n } ?: 0
            }
        }
        return (idx + skew).takeIf { it in 0 until n } ?: idx
    }

    // ---- Lost scrolling ------------------------------------------------------

    private var until = 0.0
    private var next = 0.0

    /** Whether the column is looking for the lyrics just now: bouts at random, never while held by hand. */
    fun hunting(v: View, can: Boolean): Boolean {
        tick(v.now)
        val k = v.searching.toDouble()
        if (k <= 0.0 || v.lines.isEmpty() || !v.synced || !can) { until = 0.0; next = 0.0; return false }
        val now = v.now
        if (v.held >= 0) { until = 0.0; next = now + 4.0; return false }
        if (now < until) return true
        if (next == 0.0) { next = now + uniform(6.0, 20.0) / k; return false }
        if (now < next) return false
        next = 0.0
        until = now + uniform(3.0, 4.0 + 2.5 * k)
        pos = null; goal = null; at = Double.NaN
        return true
    }

    private var pos: Float? = null
    private var goal: Float? = null
    private var speed = 0f
    private var at = Double.NaN

    /** Somewhere else to look, across the song, and the pace: windows a second. */
    private fun leg(cur: Float, lo: Float, hi: Float, h: Float, k: Float): Float {
        val mid = (lo + hi) / 2
        val (a, b) = if (rnd.nextFloat() >= 0.75f) lo to hi else if (cur > mid) lo to mid else mid to hi
        speed = (max(1f, h) * uniform(3.0, 7.0) * (0.75 + 0.25 * k)).toFloat()
        return uniform(a.toDouble(), b.toDouble()).toFloat()
    }

    /** One frame's travel between places to look, never stopping at one. */
    private fun travel(from: Float, lo: Float, hi0: Float, h: Float, v: View): Float {
        val hi = max(hi0, lo)
        val dt = if (at.isNaN()) 0.016 else (v.now - at).coerceIn(0.0, 0.05)
        at = v.now
        var cur = pos ?: from
        var to = goal?.takeIf { it in lo..hi } ?: leg(cur, lo, hi, h, v.searching)
        var step = (speed * dt).toFloat()
        for (turn in 0 until 8) {
            val left = to - cur
            if (step < abs(left)) break
            cur = to
            step = max(0f, step - abs(left))
            to = leg(cur, lo, hi, h, v.searching)
        }
        val left = to - cur
        if (left != 0f) cur += min(step, abs(left)) * (if (left < 0) -1 else 1)
        pos = cur; goal = to
        return cur
    }

    /** For a column the screen scrolls: where it is looking, in the scroll's own terms. */
    fun search(v: View, scroll: Float, contentH: Float): Float {
        val h = max(1, v.height).toFloat()
        val lo = -h * 0.25f
        return travel(scroll, lo, max(lo + h * 0.5f, contentH - h * 0.30f), h, v)
    }

    private var away = 0f
    private var awayAt = Double.NaN

    /**
     * For a column a renderer moves itself: how far down to look away from
     * [here], and back to 0 once the bout is over.
     */
    internal fun shift(v: View, here: Float, lo: Float, hi: Float): Float {
        if (hunting(v, true)) {
            awayAt = v.now
            if (pos == null) pos = here + away
            away = travel(here + away, lo, hi, v.height.toFloat(), v) - here
            return away
        }
        pos = null; goal = null
        if (abs(away) < 0.5f) { away = 0f; return 0f }
        val dt = if (awayAt.isNaN()) 0.016 else (v.now - awayAt).coerceIn(0.0, 0.1)
        awayAt = v.now
        away *= 0.88.pow(dt * 60).toFloat()
        return away
    }

    /** Whether anything here moves by itself, so a paused song still wants every frame. */
    fun moving(v: View): Boolean = v.zeroG > 0f || v.clouds > 0f || v.now < until || away != 0f

    // ---- No gravity ----------------------------------------------------------

    /** One loose word: where it is, how fast, how turned, and its size this frame. */
    private class Loose(var x: Float, var y: Float, var dx: Float, var dy: Float, val turn: Float) {
        var angle = 0f; var w = -1f; var h = 0f; var seen = 0.0
    }

    private val drift = HashMap<Any, Loose>()
    private var driftAt = Double.NaN

    /** A key spread over 63 bits, so its parts give speeds and headings that have nothing to do with each other. */
    private fun mixed(key: Any): Long {
        var h = key.hashCode().toLong() * -0x61c8864680b583ebL
        h = (h xor (h ushr 29)) * -0x4b47d0c5a2d5a3d3L
        return (h xor (h ushr 32)) ushr 1
    }

    /** The loose words a frame further on: they only ever coast, and bounce off the edges. */
    fun step(v: View, w: Float, h: Float) {
        tick(v.now)
        val now = v.now
        val dt = if (driftAt.isNaN()) 0.016f else (now - driftAt).coerceIn(0.0, 0.05).toFloat()
        driftAt = now
        if (v.clouds <= 0f && cloudy.isNotEmpty()) cloudy.clear()
        if (v.zeroG <= 0f) { if (drift.isNotEmpty()) drift.clear(); return }
        val k = v.zeroG * dt
        for (st in drift.values) {
            if (st.w < 0f) continue
            st.x += st.dx * k; st.y += st.dy * k; st.angle += st.turn * k
            if (st.x < 0f || st.x > w - st.w) { st.x = min(w - st.w, max(0f, st.x)); st.dx = -st.dx }
            if (st.y < 0f || st.y > h - st.h) { st.y = min(h - st.h, max(0f, st.y)); st.dy = -st.dy }
            st.w = -1f
        }
        if (drift.size > 400) drift.values.removeAll { it.seen < now - 4.0 }
    }

    private fun looseOf(key: Any, x: Float, y: Float, w: Float, h: Float, scr: Pair<Float, Float>, now: Double, d: Float): Loose? {
        val st = drift[key] ?: run {
            if (y + h < 0 || y > scr.second || x + w < 0 || x > scr.first) return null
            val n = mixed(key)
            val ang = (n % 6283) / 1000.0
            val pace = (18.0 + (n shr 13) % 46) * d
            Loose(x, y, (cos(ang) * pace).toFloat(), (sin(ang) * pace).toFloat(), (((n shr 7) % 61 - 30) / 1.4).toFloat())
                .also { drift[key] = it }
        }
        st.w = w; st.h = h; st.seen = now
        return st
    }

    private fun faded(color: Int, a: Float): Int =
        (((color ushr 24) * a.coerceIn(0f, 1f)).toInt() shl 24) or (color and 0x00FFFFFF)

    /** One word where it has got to: the base colour, and the sung colour as far as the voice is through it. */
    private fun word(c: Canvas, v: View, f: Stamped, x: Float, y: Float, face: Face, rtl: Boolean, pos: Double,
                     act: Float, alpha: Float, base: Int, sung: Int, whole: Boolean) {
        val paint = face.paint
        paint.shader = null
        paint.color = faded(base, alpha)
        c.drawText(f.text, x, y, paint)
        val s = f.start ?: return
        val e = f.end ?: return
        if (pos <= s || act <= 0.01f) return
        val frac = if (pos >= e) 1f else ((pos - s) / max(1e-6, e - s)).toFloat()
        val ink = faded(sung, act)
        if (frac < 1f && !whole) {
            val edge = x + f.w * (if (rtl) 1f - frac else frac)
            val soft = max(0.75f, v.edge * face.height() * 0.22f)
            val none = ink and 0x00FFFFFF
            paint.shader = LinearGradient(edge - soft, 0f, edge + soft, 0f, if (rtl) none else ink, if (rtl) ink else none, Shader.TileMode.CLAMP)
            paint.color = 0xFF000000.toInt()
        } else paint.color = ink
        c.drawText(f.text, x, y, paint)
        paint.shader = null
    }

    /** One line with every word of it cut loose; no blur and no readings, the layout untouched. */
    internal fun loose(c: Canvas, v: View, i: Int, sh: Sheet, ox: Float, y: Float, pos: Double, act: Float, alpha: Float,
                       w: Float, h: Float, base: Int, sung: Int, whole: Boolean = false) {
        val screen = w to h
        for (rom in 0..1) {
            val rows = if (rom == 0) sh.rows else sh.roman
            val face = (if (rom == 0) sh.face else sh.romanFace) ?: continue
            val tall = face.height()
            val up = face.ascent()
            for ((ri, row) in rows.withIndex()) {
                val by = y + if (rom == 0) sh.first + ri * sh.pitch else sh.romanFirst + ri * sh.romanPitch
                val rtl = rowRtl(row)
                for (f in row) {
                    if (f.text.isBlank()) continue
                    val key = listOf(i, rom, ri, (f.x * 10).roundToInt(), f.text)
                    val st = looseOf(key, ox + f.x, by - up, f.w, tall, screen, v.now, v.density) ?: continue
                    val py = st.y + up
                    if (st.x + f.w < 0 || st.x > w || py < -tall || st.y > h) continue
                    c.save()
                    c.rotate(st.angle, st.x + f.w * 0.5f, py - up * 0.35f)
                    word(c, v, f, st.x, py, face, rtl, pos, act, alpha, base, sung, whole)
                    c.restore()
                }
            }
        }
    }

    // ---- Clouds --------------------------------------------------------------

    /** One line on its cloud: when it set off, from where, to where, and when it began to leave. */
    private class Cloud(val since: Double, val fromX: Float, val fromY: Float, val toX: Float, val toY: Float,
                        val phase: Double, val homeX: Float, val homeY: Float) {
        var seen = 0.0; var leaving = 0.0
    }

    private val cloudy = HashMap<Any, Cloud>()

    private fun cloudOf(key: Any, w: Float, h: Float, now: Double): Cloud = cloudy.getOrPut(key) {
        val n = mixed(key)
        val a1 = (n % 6283) / 1000.0
        val a2 = ((n shr 11) % 6283) / 1000.0
        val far = max(w, h) * 1.15f
        Cloud(now, (cos(a1) * far).toFloat(), (sin(a1) * far).toFloat(), (cos(a2) * far).toFloat(), (sin(a2) * far).toFloat(),
              (n shr 5) % 628 / 100.0, ((n shr 17) % 200) / 100f - 1f, ((n shr 23) % 200) / 100f - 1f)
    }.also { it.seen = now }

    private var puffed: Bitmap? = null

    /** One soft puff, drawn once and laid behind every word. */
    private fun puff(): Bitmap = puffed ?: Bitmap.createBitmap(PUFF, PUFF, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        val p = Paint().apply { isAntiAlias = true }
        val r = PUFF.toFloat()
        for ((cx, cy, rr) in LOBES) {
            p.shader = RadialGradient(r * cx, r * cy, r * rr, intArrayOf(0x60FFFFFF, 0x36FFFFFF, 0x00FFFFFF),
                                      floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, r, r, p)
        }
        puffed = bmp
    }

    private val puffPaint = Paint().apply { isAntiAlias = true; isFilterBitmap = true }

    private fun smooth(t: Double): Float { val x = t.coerceIn(0.0, 1.0); return (x * x * (3.0 - 2.0 * x)).toFloat() }

    /** One line adrift on its cloud: in from far off, swaying near its place, and off again once it is sung. */
    internal fun cloud(c: Canvas, v: View, i: Int, text: String, sh: Sheet, ox: Float, y: Float, pos: Double, act: Float,
                       alpha: Float, dist: Int, x0: Float, colw: Float, w: Float, h: Float, base: Int, sung: Int,
                       whole: Boolean = false) {
        val now = v.now
        val k = max(0.25f, v.clouds).toDouble()
        val st = cloudOf(i to text, w, h, now)
        val span = 3.2 / max(0.4, k)
        if (dist > 1 && st.leaving == 0.0) st.leaving = now else if (dist <= 1) st.leaving = 0.0
        val tin = smooth((now - st.since) / span)
        val out = if (st.leaving != 0.0) smooth((now - st.leaving) / span) else 0f
        if (out >= 1f) return

        val homeX = st.homeX * colw * 0.16f
        val homeY = (h * 0.42f - y) + st.homeY * h * 0.20f
        val t = now * 0.055 * k
        val ph = st.phase
        var dx = homeX + (sin(t + ph) * w * 0.17 + sin(t * 0.41 + ph * 2.1) * w * 0.06).toFloat()
        var dy = homeY + (cos(t * 0.77 + ph * 1.3) * h * 0.11 + cos(t * 0.29 + ph) * h * 0.04).toFloat()
        dx = (homeX + st.fromX) + (dx - homeX - st.fromX) * tin
        dy = (homeY + st.fromY) + (dy - homeY - st.fromY) * tin
        if (out > 0f) { dx += (homeX + st.toX - dx) * out; dy += (homeY + st.toY - dy) * out }
        if (out <= 0f && tin >= 1f) {
            val ink = sh.rows.filter { it.isNotEmpty() }
            if (ink.isNotEmpty()) {
                val lo = ox + ink.minOf { r -> r.minOf { it.x } }
                val hi = ox + ink.maxOf { r -> r.maxOf { it.x + it.w } }
                val left = x0 + 8f
                val right = x0 + colw - 8f
                dx = if (hi - lo < right - left) min(max(dx, left - lo), right - hi) else max(min(dx, left - lo), right - hi)
                dy = min(max(dy, 8f - y), h - 8f - (y + sh.face.height()))
            }
        }
        val a = alpha * tin * (1f - out)
        if (a <= 0.01f) return
        for (rom in 0..1) {
            val rows = if (rom == 0) sh.rows else sh.roman
            val face = (if (rom == 0) sh.face else sh.romanFace) ?: continue
            val tall = face.height()
            for ((ri, row) in rows.withIndex()) {
                if (row.isEmpty()) continue
                val by = y + dy + if (rom == 0) sh.first + ri * sh.pitch else sh.romanFirst + ri * sh.romanPitch
                val top = by - face.ascent()
                val rx0 = ox + row.minOf { it.x } + dx
                val rx1 = ox + row.maxOf { it.x + it.w } + dx
                if (rx1 <= 0 || rx0 >= w || top + tall <= 0 || top >= h) continue
                val size = tall * 2.6f
                val wide = (rx1 - rx0) + tall * 1.4f
                val n = max(2, (wide / (size * 0.42f)).toInt())
                puffPaint.alpha = (min(1f, a * 1.35f) * 255).toInt()
                for (j in 0 until n) {
                    val f = j / (n - 1f)
                    val bob = sin(f * 3.1 + ph * 2.0).toFloat() * tall * 0.22f
                    val sw = size * (0.78f + 0.34f * sin(f * 5.3 + ph).toFloat())
                    val px = rx0 - tall * 0.7f + f * (wide - sw)
                    val py = top + tall * 0.5f - sw * 0.5f + bob
                    c.drawBitmap(puff(), null, RectF(px, py, px + sw, py + sw), puffPaint)
                }
                val rtl = rowRtl(row)
                for (f in row) if (f.text.isNotBlank())
                    word(c, v, f, ox + f.x + dx, by, face, rtl, pos, act * tin * (1f - out), a, base, sung, whole)
            }
        }
        if (cloudy.size > 400) cloudy.values.removeAll { it.seen < now - 4.0 }
    }

    // ---- Peppers -------------------------------------------------------------

    private var pepper: Pair<Int, Bitmap>? = null

    private fun pepperOf(px: Int): Bitmap = pepper?.takeIf { it.first == px }?.second
        ?: Bitmap.createBitmap(px * 2, px * 2, Bitmap.Config.ARGB_8888).also { bmp ->
            val p = Paint().apply { isAntiAlias = true; textSize = px.toFloat(); textAlign = Paint.Align.CENTER }
            val m = p.fontMetrics
            Canvas(bmp).drawText("\uD83C\uDF36\uFE0F", px.toFloat(), px - (m.ascent + m.descent) / 2, p)
            pepper = px to bmp
        }

    /**
     * Hot peppers strewn over every line drawn. Each line keeps its own,
     * seeded by its number, so they sit still on the words and scroll with
     * them instead of shimmering.
     */
    fun peppers(c: Canvas, v: View, rects: List<LineRect>, height: Int) {
        if (v.peppers <= 0f) return
        val px = max(16, (v.lyricPx * 2).roundToInt())
        val pm = pepperOf(px)
        for (r in rects) {
            val y = r.top - v.scroll
            if (y + v.pinnedShift > height || y + r.h + v.pinnedShift < 0 || r.hi <= r.lo) continue
            val own = Random(r.i * 7919 + 17)
            for (j in 0 until max(1, v.peppers.roundToInt())) {
                val cx = r.lo + own.nextFloat() * (r.hi - r.lo)
                val cy = y + own.nextFloat() * r.h
                c.save()
                c.rotate(own.nextFloat() * 80f - 40f, cx, cy)
                c.drawBitmap(pm, cx - px, cy - px, null)
                c.restore()
            }
        }
    }

    private companion object {
        const val PUFF = 384
        val LOBES = listOf(Triple(0.50f, 0.50f, 0.44f), Triple(0.24f, 0.56f, 0.34f), Triple(0.76f, 0.56f, 0.34f),
                           Triple(0.37f, 0.42f, 0.30f), Triple(0.63f, 0.42f, 0.30f), Triple(0.12f, 0.58f, 0.22f),
                           Triple(0.88f, 0.58f, 0.22f))
    }
}
