package lyrics.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The song's beat grid, for drawing behind the editor's words and snapping drags to: an onset
 * envelope, a tempo from its autocorrelation, and beats placed by dynamic programming (Ellis 2007).
 * The desktop's `editor/beats.py`, fed a block at a time so that the song is never held whole.
 */
object Beats {
    const val SR = 22050
    private const val HOP = 256
    private const val N_FFT = 512
    private const val BANDS = 64
    private const val TIGHT = 100.0
    private const val LOW_BANDS = 6
    /** Longer than this is a mix, not a song to time: its rows would fill the memory. */
    private const val MOST = 20 * 60

    class Grid(val beats: DoubleArray, val bpm: Double)

    /** The song in, at any rate; [found] once all of it is. */
    class Ear {
        private val rows = ArrayList<FloatArray>(16_000)
        private val win = FloatArray(N_FFT) { (0.5 - 0.5 * cos(2 * PI * it / (N_FFT - 1))).toFloat() }
        // Half a window of silence first: a frame is centred on its time.
        private val held = FloatArray(N_FFT)
        private var fill = N_FFT / 2
        private var taken = 0L
        private val re = FloatArray(N_FFT)
        private val im = FloatArray(N_FFT)
        private var down: Down? = null
        private var peak = Float.NEGATIVE_INFINITY

        fun add(x: FloatArray, n: Int, rate: Int) {
            if (rows.size > MOST * SR / HOP) return
            if (rate == SR) { for (i in 0 until n) one(x[i]) }
            else (down?.takeIf { it.rate == rate } ?: Down(rate).also { down = it }).push(x, n, ::one)
        }

        private fun one(v: Float) {
            taken++
            held[fill++] = v
            if (fill == N_FFT) frame()
        }

        private fun frame() {
            for (i in 0 until N_FFT) { re[i] = held[i] * win[i]; im[i] = 0f }
            fft(re, im)
            val out = FloatArray(BANDS)
            for (b in 0 until BANDS) {
                var s = 0f
                val w = BANK[b]
                for (k in w.indices) if (w[k] != 0f) s += (re[k] * re[k] + im[k] * im[k]) * w[k]
                out[b] = (10.0 * log10(max(s.toDouble(), 1e-10))).toFloat()
                if (out[b] > peak) peak = out[b]
            }
            rows.add(out)
            System.arraycopy(held, HOP, held, 0, N_FFT - HOP)
            fill = N_FFT - HOP
        }

        fun found(): Grid {
            val none = Grid(DoubleArray(0), 0.0)
            if (rows.size > MOST * SR / HOP) return none
            val want = (taken / HOP + 1).toInt()
            while (rows.size < want) one(0f).also { taken-- }
            while (rows.size > want) rows.removeAt(rows.size - 1)
            val n = rows.size
            val floor = peak - 80f
            val all = DoubleArray(n)
            val low = DoubleArray(n)
            for (t in 1 until n) {
                val a = rows[t - 1]; val b = rows[t]
                var sum = 0.0
                for (k in 0 until BANDS) {
                    val up = max(0f, max(b[k], floor) - max(a[k], floor))
                    sum += up
                    if (k < LOW_BANDS) low[t] += up / LOW_BANDS.toDouble()
                }
                all[t] = sum / BANDS
            }
            rows.clear()
            return track(lessMean(all), lessMean(low)) ?: none
        }
    }

    private fun lessMean(flux: DoubleArray): DoubleArray {
        val k = Math.rint(0.5 * SR / HOP).toInt()
        val add = DoubleArray(flux.size + 1)
        for (i in flux.indices) add[i + 1] = add[i] + flux[i]
        val env = DoubleArray(flux.size) { i -> max(0.0, flux[i] - (add[min(flux.size, i + k + 1)] - add[max(0, i - k)]) / (2 * k + 1)) }
        val mean = env.average()
        val std = sqrt(env.sumOf { (it - mean) * (it - mean) } / env.size)
        for (i in env.indices) env[i] /= std + 1e-9
        return env
    }

    /** [x] smoothed by a Gaussian of [half] either side, [k] in its exponent's scale. */
    private fun soft(x: DoubleArray, half: Int, k: Double): DoubleArray {
        val w = DoubleArray(2 * half + 1) { exp(-0.5 * ((it - half) * k).pow(2)) }
        return DoubleArray(x.size) { i ->
            var s = 0.0
            for (j in max(-half, -i)..min(half, x.size - 1 - i)) s += x[i + j] * w[half + j]
            s
        }
    }

    /** The beat's length in frames: the envelope's autocorrelation, leaning towards 120 bpm. */
    private fun period(env0: DoubleArray): Double {
        val env = soft(env0, 6, 0.5)
        val mean = env.average()
        val n = env.size
        val fps = SR.toDouble() / HOP
        val lo = (fps * 60 / 240).toInt()
        val hi = min(n - 2, (fps * 60 / 40).toInt())
        val ac = DoubleArray(hi + 2)
        for (lag in lo - 1..hi) { var s = 0.0; for (i in 0 until n - lag) s += (env[i] - mean) * (env[i + lag] - mean); ac[lag] = s }
        val k = (lo until hi).maxByOrNull { ac[it] * exp(-0.5 * (ln(60.0 * fps / it / 120.0) / ln(2.0)).pow(2)) }!!
        val bend = ac[k - 1] - 2 * ac[k] + ac[k + 1]
        return k + if (bend < 0) 0.5 * (ac[k - 1] - ac[k + 1]) / bend else 0.0
    }

    private fun median(x: List<Double>): Double = x.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

    private fun track(env: DoubleArray, low: DoubleArray): Grid? {
        val n = env.size
        if (n < 4.0 * SR / HOP || env.max() <= 0) return null
        val p = period(env)
        val local = soft(env, p.toInt(), 32.0 / p)
        val near = Math.rint(p / 2).toInt()
        val far = Math.rint(2 * p).toInt()
        val cost = DoubleArray(far - near + 1) { -TIGHT * ln((far - it) / p).pow(2) }
        val score = local.copyOf()
        val link = IntArray(n) { -1 }
        for (t in far until n) {
            var best = Double.NEGATIVE_INFINITY; var at = 0
            for (j in cost.indices) { val c = score[t - far + j] + cost[j]; if (c > best) { best = c; at = j } }
            if (best > 0) { score[t] += best; link[t] = t - far + at }
        }
        val peaks = (1 until n - 1).filter { score[it] >= score[it - 1] && score[it] >= score[it + 1] }
        if (peaks.isEmpty()) return null
        val top = median(peaks.map { score[it] })
        var t = peaks.last { score[it] >= 0.5 * top }
        val back = ArrayList<Int>()
        while (t >= 0) { back.add(t); t = link[t] }
        var out = back.reversed()
        // Before the music and after it the grid only extrapolates: beats nothing lands near are dropped.
        val half = 0.5 * median(out.map { local[it] })
        val a = out.indexOfFirst { local[it] > half }
        if (a >= 0) out = out.subList(a, out.indexOfLast { local[it] > half } + 1)
        if (out.size < 4) return null
        // The grid can lock onto off-beat hats; a kick landing between the beats moves it half a beat.
        fun kick(at: List<Double>) = at.map { f -> val c = Math.rint(f).toInt(); (-2..2).maxOf { low[(c + it).coerceIn(0, n - 1)] } }.average()
        var beats = out.map { it.toDouble() }
        val mids = beats.zipWithNext { x, y -> (x + y) / 2 }
        if (kick(mids) > 1.5 * kick(beats)) beats = mids + (beats.last() + (beats.last() - beats[beats.size - 2]) / 2)
        return Grid(DoubleArray(beats.size) { beats[it] * HOP / SR }, 60.0 * SR / HOP / p)
    }

    /** The beats with a point half way between each pair where [split] is 2. */
    fun grid(beats: DoubleArray, split: Int): DoubleArray {
        if (split <= 1 || beats.size < 2) return beats
        return DoubleArray((beats.size - 1) * split + 1) { i ->
            val b = i / split
            if (b == beats.size - 1) beats[b] else beats[b] + (beats[b + 1] - beats[b]) * (i % split) / split
        }
    }

    // ------------------------------------------------------------ arithmetic

    private fun mel(f: Double) = 2595.0 * log10(1.0 + f / 700.0)
    private val BANK: Array<FloatArray> = run {
        val a = mel(30.0); val b = mel(8000.0)
        val pts = DoubleArray(BANDS + 2) { 700.0 * (10.0.pow((a + (b - a) * it / (BANDS + 1)) / 2595.0) - 1.0) }
        Array(BANDS) { m ->
            FloatArray(N_FFT / 2 + 1) { k ->
                val f = k * SR.toDouble() / N_FFT
                max(0.0, min((f - pts[m]) / (pts[m + 1] - pts[m]), (pts[m + 2] - f) / (pts[m + 2] - pts[m + 1]))).toFloat()
            }
        }
    }

    private val COS = FloatArray(N_FFT / 2) { cos(2 * PI * it / N_FFT).toFloat() }
    private val SIN = FloatArray(N_FFT / 2) { -sin(2 * PI * it / N_FFT).toFloat() }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val r = re[i]; re[i] = re[j]; re[j] = r; val m = im[i]; im[i] = im[j]; im[j] = m }
        }
        var len = 2
        while (len <= n) {
            val step = n / len
            for (s in 0 until n step len) for (k in 0 until len / 2) {
                val c = COS[k * step]; val d = SIN[k * step]
                val x = s + k; val y = x + len / 2
                val r = re[y] * c - im[y] * d
                val m = re[y] * d + im[y] * c
                re[y] = re[x] - r; im[y] = im[x] - m
                re[x] += r; im[x] += m
            }
            len = len shl 1
        }
    }

    /** Any rate down to [SR]: a windowed sinc, its place between samples taken from a table. */
    private class Down(val rate: Int) {
        private val step = rate.toDouble() / SR
        private val half = 16 * max(1.0, step)
        private val n = 2 * half.toInt()
        private val table = Array(PHASES + 1) { ph ->
            FloatArray(n) { i ->
                val d = i - n / 2 + 1 - ph.toDouble() / PHASES
                val c = 0.92 * min(1.0, 1 / step)
                val s = if (d == 0.0) 1.0 else sin(PI * c * d) / (PI * c * d)
                (c * s * (0.5 + 0.5 * cos(PI * (d / (half + 1)).coerceIn(-1.0, 1.0)))).toFloat()
            }
        }
        // Every sample kept twice, [n] apart, so the last [n] always lie in one piece.
        private val ring = FloatArray(2 * n)
        private var put = 0
        private var seen = 0L
        private var next = 0.0

        inline fun push(x: FloatArray, count: Int, out: (Float) -> Unit) {
            for (i in 0 until count) {
                ring[put] = x[i]; ring[put + n] = x[i]
                if (++put == n) put = 0
                seen++
                // The sample asked for sits half the filter behind the newest.
                while (next + n / 2 < seen) {
                    val h = table[Math.round((next - next.toLong()) * PHASES).toInt()]
                    var s = 0f
                    for (k in 0 until n) s += h[k] * ring[put + k]
                    out(s)
                    next += step
                }
            }
        }

        private companion object { const val PHASES = 256 }
    }
}
