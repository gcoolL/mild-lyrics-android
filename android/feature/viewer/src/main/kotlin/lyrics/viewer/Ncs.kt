package lyrics.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * The NCS visualiser -- the desktop's `ncs_viz.py`, after Konsl's
 * spicetify-visualizer (MIT): a sheet of dots pushed about by drifting noise
 * and held inside a sphere whose size follows the loudness, with a glow.
 */

private const val NOISE_GRID = 40
private const val NOISE_FREQ = 4.0f
private const val NOISE_AMP = 0.32f * 0.9f
private const val OCTAVES = 3
private const val GAIN = 0.5f
private const val LACUNARITY = 1.5f
private const val SPACING = 0.9f
internal const val NCS_DRIFT = 0.75
/** The square is drawn at most this many pixels a side. */
internal const val NCS_SIDE = 640
private const val DOTS = 322
private const val DOTS_MAX = 260

/** Improved Perlin noise on the coarse grid at one frequency: [table] is a shuffle of 0..255. */
private class Octave(table: IntArray, private val freq: Float) {
    private val p = IntArray(512) { table[it and 255] }
    private var step = Int.MIN_VALUE
    private var low = plane(0); private var high = low

    private class Plane(val flat: FloatArray, val deep: FloatArray)

    /** Adds this octave at [z], [amp] strong. The hashing is redone only when [z] passes a whole number. */
    fun into(out: FloatArray, z: Double, amp: Float) {
        val zi = floor(z).toInt()
        if (zi != step) {
            low = if (zi == step + 1) high else plane(zi)
            high = plane(zi + 1)
            step = zi
        }
        val zf = (z - zi).toFloat()
        val w = fade(zf)
        for (i in out.indices) {
            val a = low.flat[i] + low.deep[i] * zf
            val b = high.flat[i] + high.deep[i] * (zf - 1f)
            out[i] += amp * (a + w * (b - a))
        }
    }

    private fun fade(t: Float) = t * t * t * (t * (t * 6f - 15f) + 10f)

    private fun plane(at: Int): Plane {
        val g = NOISE_GRID
        val zi = at and 255
        val flat = FloatArray(g * g); val deep = FloatArray(g * g)
        for (j in 0 until g) for (i in 0 until g) {
            val x = i / (g - 1f) * freq; val y = j / (g - 1f) * freq
            val xi = floor(x).toInt(); val yi = floor(y).toInt()
            val xf = x - xi; val yf = y - yi
            val u = fade(xf); val v = fade(yf)
            var fl = 0f; var de = 0f
            for (dy in 0..1) for (dx in 0..1) {
                val k = 3 * (p[p[p[(xi and 255) + dx] + (yi and 255) + dy] + zi] and 15)
                val share = (if (dx == 1) u else 1f - u) * (if (dy == 1) v else 1f - v)
                fl += share * (GRAD[k] * (xf - dx) + GRAD[k + 1] * (yf - dy))
                de += share * GRAD[k + 2]
            }
            flat[j * g + i] = fl; deep[j * g + i] = de
        }
        return Plane(flat, deep)
    }

    private companion object {
        val GRAD = floatArrayOf(1f, 1f, 0f, -1f, 1f, 0f, 1f, -1f, 0f, -1f, -1f, 0f,
                                1f, 0f, 1f, -1f, 0f, 1f, 1f, 0f, -1f, -1f, 0f, -1f,
                                0f, 1f, 1f, 0f, -1f, 1f, 0f, 1f, -1f, 0f, -1f, -1f,
                                1f, 1f, 0f, 0f, -1f, 1f, -1f, 1f, 0f, 0f, -1f, -1f)
    }
}

/** One song's NCS picture: [draw] leaves its light in [sharp] ([side] square) and [glow] (a quarter of that). */
internal class NcsField(tables: List<IntArray>) {
    /** A song's own noise, from its [seed]. */
    constructor(seed: Long) : this(List(OCTAVES) { k -> (0 until 256).shuffled(java.util.Random(seed + k)).toIntArray() })

    private val octaves = tables.mapIndexed { k, t -> Octave(t, NOISE_FREQ * Math.pow(LACUNARITY.toDouble(), k.toDouble()).toFloat()) }
    private val coarse = FloatArray(NOISE_GRID * NOISE_GRID)
    private var light = FloatArray(0)
    private var count = FloatArray(0)
    private var soft = FloatArray(0)
    var side = 0; private set
    var sharp = ByteArray(0); private set
    var glow = ByteArray(0); private set

    fun draw(size: Int, offset: Double, loud: Double) {
        side = min(size, NCS_SIDE).coerceAtLeast(32).let { it - it % 4 }
        val q = side / 4
        if (sharp.size != side * side) {
            sharp = ByteArray(side * side); glow = ByteArray(q * q)
            light = FloatArray(side * side); count = FloatArray(q * q); soft = FloatArray(q * q)
        }
        light.fill(0f); count.fill(0f); coarse.fill(0f)
        var amp = 1f; var bound = 0f; var rate = 1.0
        for (o in octaves) { o.into(coarse, offset * rate, amp); bound += amp; amp *= GAIN; rate *= LACUNARITY }
        for (i in coarse.indices) coarse[i] = coarse[i] / bound * NOISE_AMP

        // The original's spacing: fewer dots on a small square, as far apart.
        val n = (DOTS * side / 640.0).toInt().coerceIn(64, DOTS_MAX)
        val a = loud.coerceIn(0.0, 1.0).toFloat()
        val radius = 0.75f * 0.9f + (0.9f - 0.75f * 0.9f) * a
        val feather = (a + 3f) * (a + 3f) * (45f / 1568f)
        val from = radius - feather
        val half = side * 0.5f
        val top = side - 1.001f
        val dot = max(0.5f, 0.9f / n * half)
        // A dot's light is its disc; clipped at full below, so a crowd is no brighter than one.
        val disc = (PI * dot * dot + 0.35).toFloat()
        val step = (NOISE_GRID - 1f) / (n - 1)
        val small = q / side.toFloat()
        for (j in 0 until n) {
            val ty = j * step; val y0 = min(ty.toInt(), NOISE_GRID - 2); val fy = ty - y0
            val row = y0 * NOISE_GRID
            val by = j / (n - 1f) * SPACING - SPACING / 2
            for (i in 0 until n) {
                val tx = i * step; val x0 = min(tx.toInt(), NOISE_GRID - 2); val fx = tx - x0
                val k = row + x0
                val up = coarse[k] + (coarse[k + 1] - coarse[k]) * fx
                val down = coarse[k + NOISE_GRID] + (coarse[k + NOISE_GRID + 1] - coarse[k + NOISE_GRID]) * fx
                val noise = up + (down - up) * fy
                val x = i / (n - 1f) * SPACING - SPACING / 2 + noise
                val y = by + noise
                val z = (noise + 0.5f * NOISE_AMP) * a * 0.4f
                val d = sqrt(x * x + y * y + z * z) + 1e-6f
                val dc = min(radius, d)
                val fs = 1f - ((dc - from) / feather).coerceIn(0f, 1f)
                val pull = dc / d * (fs * (radius / dc - 1f) + 1f)
                // Spread over its four nearest pixels: it glides, not hops.
                val px = (x * pull * half + half - 0.5f).coerceIn(0f, top)
                val py = (-y * pull * half + half - 0.5f).coerceIn(0f, top)
                val ix = px.toInt(); val iy = py.toInt()
                val gx = px - ix; val gy = py - iy
                val at = iy * side + ix
                light[at] += (1f - gx) * (1f - gy)
                light[at + 1] += gx * (1f - gy)
                light[at + side] += (1f - gx) * gy
                light[at + side + 1] += gx * gy
                count[min((py * small).toInt(), q - 1) * q + min((px * small).toInt(), q - 1)] += 1f
            }
        }
        val full = 255f * disc
        for (i in light.indices) sharp[i] = min(255f, light[i] * full).toInt().toByte()
        for (i in count.indices) count[i] = min(1f, count[i] * disc / 16f)
        val r = max(1, (0.01 * q * 1.2).roundToInt())
        repeat(2) { box(count, soft, q, r, 1); box(soft, count, q, r, q) }
        for (i in count.indices) glow[i] = min(255f, count[i] * 255f * 1.5f).toInt().toByte()
    }

    /** A running mean of width 2[r]+1 along rows ([along] 1) or columns ([along] [q]), the edges held. */
    private fun box(from: FloatArray, to: FloatArray, q: Int, r: Int, along: Int) {
        val across = if (along == 1) q else 1
        val wide = 2f * r + 1f
        for (l in 0 until q) {
            val base = l * across
            fun v(i: Int) = from[base + i.coerceIn(0, q - 1) * along]
            var sum = 0f
            for (i in -r..r) sum += v(i)
            for (i in 0 until q) { to[base + i * along] = sum / wide; sum += v(i + r + 1) - v(i - r) }
        }
    }
}

/**
 * Draws the sphere off the main thread, the newest place asked for only: what
 * [paint] shows was asked for a frame ago for now.
 */
internal class NcsPainter {
    private class Shot(val sharp: Bitmap, val glow: Bitmap)
    private data class Job(val seed: Long, val size: Int, val offset: Double, val loud: Double)

    private val pool = ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "ncs-viz").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }
    private val next = AtomicReference<Job?>(null)
    private var asked: Job? = null
    private var askedAt = 0L
    // Only the drawing thread's.
    private var field: NcsField? = null
    private var seed = 0L
    /** Three, in turn: the one on screen may still be on its way to the GPU while the next is filled. */
    private val shots = arrayOfNulls<Shot>(3)
    private var turn = 0
    @Volatile private var latest: Pair<Long, Shot>? = null
    private val ink = Paint(Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()

    /** The sphere for song [song] at [pos], [side] square with its corner at ([x], [y]), in [colour]. */
    fun paint(c: Canvas, x: Float, y: Float, side: Float, beat: Beat, song: String, pos: Double, now: Long, colour: Int) {
        val own = song.hashCode().toLong()
        val job = Job(own, side.toInt(), beat.drift(pos), beat.swell(pos))
        // Sixty pictures a second at most, whatever the screen runs at.
        if (job != asked && now - askedAt >= 15_000_000L) {
            asked = job; askedAt = now
            if (next.getAndSet(job) == null) pool.execute(::work)
        }
        val (of, shot) = latest ?: return
        if (of != own) return
        ink.color = colour or 0xFF000000.toInt()
        box.set(x, y, x + side, y + side)
        c.drawBitmap(shot.glow, null, box, ink)
        c.drawBitmap(shot.sharp, null, box, ink)
    }

    private fun work() {
        val job = next.getAndSet(null) ?: return
        val f = field?.takeIf { seed == job.seed } ?: NcsField(job.seed).also { field = it; seed = job.seed }
        f.draw(job.size, job.offset, job.loud)
        turn = (turn + 1) % shots.size
        val shot = shots[turn]?.takeIf { it.sharp.width == f.side }
            ?: Shot(Bitmap.createBitmap(f.side, f.side, Bitmap.Config.ALPHA_8),
                    Bitmap.createBitmap(f.side / 4, f.side / 4, Bitmap.Config.ALPHA_8)).also { shots[turn] = it }
        fill(shot.sharp, f.sharp); fill(shot.glow, f.glow)
        latest = job.seed to shot
    }

    private fun fill(b: Bitmap, bytes: ByteArray) {
        val wide = b.rowBytes
        if (wide == b.width) { b.copyPixelsFromBuffer(ByteBuffer.wrap(bytes)); return }
        val out = ByteBuffer.allocate(wide * b.height)
        for (row in 0 until b.height) { out.position(row * wide); out.put(bytes, row * b.width, b.width) }
        out.rewind(); b.copyPixelsFromBuffer(out)
    }

    fun stop() { next.set(null); pool.shutdown() }
}
