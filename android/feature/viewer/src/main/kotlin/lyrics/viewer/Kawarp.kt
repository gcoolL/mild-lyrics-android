package lyrics.viewer

import android.graphics.Bitmap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Kawarp: the cover tinted, Kawase-blurred and domain-warped into a moving
 * wall. A port of the desktop's `kawarp.py` (itself Better Lyrics' Kawarp,
 * MIT, from its WebGL shaders), number for number: 128 px texture, dark
 * parts tinted toward (0.157, 0.157, 0.235), N four-tap Kawase passes, two
 * octaves of Ashima simplex noise, zoom, vignette, saturation.
 *
 * Built small -- the window's shape at [GRID] px on its long side, the noise
 * worked out [COARSE] points across and grown -- and stretched to the screen,
 * as the desktop does; the caller rebuilds it about 30 times a second.
 */
object Kawarp {
    const val BLUR_SIZE = 128
    const val GRID = 128
    const val COARSE = 32
    private val TINT = floatArrayOf(0.157f, 0.157f, 0.235f)
    private const val TINT_INTENSITY = 0.15f

    /** The four settings' ranges, as the desktop's `RANGES`. */
    val PASSES = 0..40
    val WARP = 0f..1f
    val SATURATION = 0f..3f
    val SCALE = 0.5f..4f

    /** The cover as Kawarp warps it: 128 px, RGB in 0..1, dark parts tinted, blurred [passes] times. */
    class Texture(val px: FloatArray, val n: Int)

    fun prepare(cover: Bitmap, passes: Int): Texture {
        val n = BLUR_SIZE
        val small = Bitmap.createScaledBitmap(
            if (cover.config == Bitmap.Config.HARDWARE) cover.copy(Bitmap.Config.ARGB_8888, false) else cover, n, n, true)
        val argb = IntArray(n * n)
        small.getPixels(argb, 0, n, 0, 0, n, n)
        var c = FloatArray(n * n * 3)
        for (i in 0 until n * n) {
            val p = argb[i]
            val r = ((p shr 16) and 255) / 255f
            val g = ((p shr 8) and 255) / 255f
            val b = (p and 255) / 255f
            val luma = r * 0.299f + g * 0.587f + b * 0.114f
            val k = (luma / 0.5f).coerceIn(0f, 1f)
            val dark = (1f - k * k * (3f - 2f * k)) * TINT_INTENSITY
            c[i * 3] = r + (TINT[0] - r) * dark
            c[i * 3 + 1] = g + (TINT[1] - g) * dark
            c[i * 3 + 2] = b + (TINT[2] - b) * dark
        }
        // Each pass: four bilinear taps at +-(i+0.5) texels, edges clamped --
        // each tap the mean of a 2x2 block.
        val out = FloatArray(n * n * 3)
        for (i in 0 until passes.coerceIn(PASSES.first, PASSES.last)) {
            fun at(x: Int, y: Int, ch: Int) = c[(y.coerceIn(0, n - 1) * n + x.coerceIn(0, n - 1)) * 3 + ch]
            fun tap(x: Int, y: Int, ch: Int) = (at(x, y, ch) + at(x + 1, y, ch) + at(x, y + 1, ch) + at(x + 1, y + 1, ch)) * 0.25f
            val lo = -(i + 1); val hi = i
            for (y in 0 until n) for (x in 0 until n) for (ch in 0..2) {
                out[(y * n + x) * 3 + ch] =
                    (tap(x + lo, y + lo, ch) + tap(x + hi, y + lo, ch) + tap(x + lo, y + hi, ch) + tap(x + hi, y + hi, ch)) * 0.25f
            }
            c = out.copyOf()
        }
        return Texture(c, n)
    }

    /** The warp's size for a w x h window: its shape, longest side [side]. */
    fun grid(w: Int, h: Int, side: Int = GRID): Pair<Int, Int> {
        val s = side.toDouble() / max(1, max(w, h))
        // Python's round(): halves to even, as the desktop sizes it.
        return max(2, Math.rint(w * s).toInt()) to max(2, Math.rint(h * s).toInt())
    }

    private fun m289(x: Double) = x - floor(x * (1.0 / 289.0)) * 289.0
    private fun perm(x: Double) = m289((x * 34.0 + 1.0) * x)

    /** Ashima's 2D simplex noise, as in Kawarp's warp shader. */
    fun snoise(vx: Double, vy: Double): Double {
        val c0 = 0.211324865405187; val c1 = 0.366025403784439
        val c2 = -0.577350269189626; val c3 = 0.024390243902439
        val s = (vx + vy) * c1
        var ix = floor(vx + s); var iy = floor(vy + s)
        val t = (ix + iy) * c0
        val x0 = vx - ix + t; val y0 = vy - iy + t
        val i1x = if (x0 > y0) 1.0 else 0.0
        val i1y = 1.0 - i1x
        val x1 = x0 + c0 - i1x; val y1 = y0 + c0 - i1y
        val x2 = x0 + c2; val y2 = y0 + c2
        ix = m289(ix); iy = m289(iy)
        var out = 0.0
        for (k in 0..2) {
            val cx = when (k) { 0 -> x0; 1 -> x1; else -> x2 }
            val cy = when (k) { 0 -> y0; 1 -> y1; else -> y2 }
            val ox = when (k) { 0 -> 0.0; 1 -> i1x; else -> 1.0 }
            val oy = when (k) { 0 -> 0.0; 1 -> i1y; else -> 1.0 }
            val p = perm(perm(iy + oy) + ix + ox)
            var m = max(0.5 - (cx * cx + cy * cy), 0.0)
            m *= m; m *= m
            val x = 2.0 * (p * c3 - floor(p * c3)) - 1.0
            val h = kotlin.math.abs(x) - 0.5
            val a0 = x - floor(x + 0.5)
            m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h)
            out += m * (a0 * cx + h * cy)
        }
        return 130.0 * out
    }

    /** `at` points from the first of n pixel centres to the last, in 0..1. */
    private fun span(n: Int, at: Int) = DoubleArray(at) { i ->
        val a = 0.5 / n; val b = 1.0 - 0.5 / n
        if (at == 1) a else a + (b - a) * i / (at - 1)
    }

    /** np.interp of [x] over the increasing [xs] -> [ys]. */
    private fun interp(x: Double, xs: DoubleArray, ys: DoubleArray): Double {
        if (x <= xs[0]) return ys[0]
        if (x >= xs.last()) return ys.last()
        var lo = 0; var hi = xs.size - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (xs[m] <= x) lo = m else hi = m }
        val f = (x - xs[lo]) / (xs[hi] - xs[lo])
        return ys[lo] + (ys[hi] - ys[lo]) * f
    }

    /**
     * One frame, [w] x [h] (the grid's size), at [time] (seconds at speed 1),
     * into [out] as ARGB.
     */
    fun render(tex: Texture, w: Int, h: Int, time: Double, warp: Float, saturation: Float, scale: Float, out: IntArray) {
        val t = time * 0.05
        val sc = scale.coerceIn(SCALE.start, SCALE.endInclusive).toDouble()
        val wp = warp.coerceIn(WARP.start, WARP.endInclusive).toDouble()
        val sat = saturation.coerceIn(SATURATION.start, SATURATION.endInclusive).toDouble()
        val u = span(w, w); val v = span(h, h)
        val zu = DoubleArray(w) { ((u[it] - 0.5) / sc + 0.5).coerceIn(0.0, 1.0) }
        val zv = DoubleArray(h) { ((v[it] - 0.5) / sc + 0.5).coerceIn(0.0, 1.0) }
        // The noise at a coarse grid, grown bilinearly (endpoints on pixel centres).
        val (cw, ch) = if (COARSE < w) grid(w, h, COARSE) else w to h
        val su0 = span(w, cw); val sv0 = span(h, ch)
        val cu = DoubleArray(cw) { interp(su0[it], u, zu) }
        val cv = DoubleArray(ch) { interp(sv0[it], v, zv) }
        val fu = DoubleArray(cw * ch); val fv = DoubleArray(cw * ch)
        for (j in 0 until ch) for (i in 0 until cw) {
            val uu = cu[i]; val vv = cv[j]
            val n1 = snoise(uu * 0.35 + t, vv * 0.35 + 0.7 * t)
            val n2 = snoise(uu * 0.35 - 0.8 * t + 50.0, vv * 0.35 + 0.5 * t + 50.0)
            val n3 = snoise(uu * 0.9 + 1.2 * t + 100.0, vv * 0.9 - t)
            val n4 = snoise(uu * 0.9 - t, vv * 0.9 + 1.1 * t + 100.0)
            fu[j * cw + i] = n1 * 0.65 + n3 * 0.35
            fv[j * cw + i] = n2 * 0.65 + n4 * 0.35
        }
        val n = tex.n; val px = tex.px
        for (y in 0 until h) {
            val gy = if (h == 1) 0.0 else y * (ch - 1.0) / (h - 1)
            val y0 = min(gy.toInt(), ch - 2).coerceAtLeast(0); val fy0 = gy - y0
            val y1 = min(y0 + 1, ch - 1)
            for (x in 0 until w) {
                val gx = if (w == 1) 0.0 else x * (cw - 1.0) / (w - 1)
                val x0 = min(gx.toInt(), cw - 2).coerceAtLeast(0); val fx0 = gx - x0
                val x1 = min(x0 + 1, cw - 1)
                fun grow(f: DoubleArray): Double {
                    val a = f[y0 * cw + x0] * (1 - fx0) + f[y0 * cw + x1] * fx0
                    val b = f[y1 * cw + x0] * (1 - fx0) + f[y1 * cw + x1] * fx0
                    return a * (1 - fy0) + b * fy0
                }
                val du = grow(fu); val dv = grow(fv)
                val uu = zu[x]; val vv = zv[y]
                val ccu = uu - 0.5; val ccv = vv - 0.5
                val r = (sqrt(ccu * ccu + ccv * ccv) / 0.7).coerceIn(0.0, 1.0)
                val weight = (1.0 - r * r * (3.0 - 2.0 * r)) * wp
                val su = (uu + du * weight).coerceIn(0.0, 1.0)
                val sv = (vv + dv * weight).coerceIn(0.0, 1.0)
                val pxf = (su * n - 0.5).coerceIn(0.0, n - 1.0)
                val pyf = (sv * n - 0.5).coerceIn(0.0, n - 1.0)
                val ix0 = pxf.toInt(); val iy0 = pyf.toInt()
                val ix1 = min(ix0 + 1, n - 1); val iy1 = min(iy0 + 1, n - 1)
                val fx = (pxf - ix0).toFloat(); val fy = (pyf - iy0).toFloat()
                val ou = u[x] - 0.5; val ov = v[y] - 0.5
                val vig = (1.0 - (ou * ou + ov * ov) * 0.3).toFloat()
                var rgb0 = 0f; var rgb1 = 0f; var rgb2 = 0f
                for (k in 0..2) {
                    val top = px[(iy0 * n + ix0) * 3 + k] * (1 - fx) + px[(iy0 * n + ix1) * 3 + k] * fx
                    val bot = px[(iy1 * n + ix0) * 3 + k] * (1 - fx) + px[(iy1 * n + ix1) * 3 + k] * fx
                    val c = (top * (1 - fy) + bot * fy) * vig
                    when (k) { 0 -> rgb0 = c; 1 -> rgb1 = c; else -> rgb2 = c }
                }
                val grey = rgb0 * 0.299f + rgb1 * 0.587f + rgb2 * 0.114f
                val s = sat.toFloat()
                fun b(c: Float) = ((grey + (c - grey) * s).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                out[y * w + x] = (0xFF shl 24) or (b(rgb0) shl 16) or (b(rgb1) shl 8) or b(rgb2)
            }
        }
    }
}

/** What [Background] needs to draw Kawarp: the four settings. */
data class KawarpLook(val passes: Int = 8, val warp: Float = 1f, val saturation: Float = 1.5f, val scale: Float = 1f)
