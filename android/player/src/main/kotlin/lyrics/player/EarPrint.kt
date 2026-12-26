package lyrics.player

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What Shazam's lookup is asked with, made of a few seconds of sound -- the desktop's
 * `recognise.py`, value for value. The signature is SongRec's format: 2048-sample Hann frames
 * every 128 samples at 16 kHz, peaks in four bands from 250 Hz to 5.5 kHz. Before that the
 * sound is [even]ed out, so a song under somebody talking keeps its peaks.
 */
object EarPrint {
    const val SR = 16000
    private const val FRAME = 2048
    private const val STEP = 128
    private const val BINS = 1025
    private const val RING = 256
    private val BANDS = doubleArrayOf(250.0, 520.0, 1450.0, 3500.0, 5500.0)
    private val NEAR = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
    private val OTHER = intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)
    private const val EVEN_FRAME = 1024
    private const val EVEN_FRAMES = 7
    private const val EVEN_BINS = 9
    private const val EVEN_FLOOR = 0.5

    /** An in-place radix-2 FFT of (re, im), [n] a power of two. */
    private class Fft(private val n: Int) {
        private val wr = DoubleArray(n / 2) { cos(-2 * PI * it / n) }
        private val wi = DoubleArray(n / 2) { sin(-2 * PI * it / n) }
        private val swap = IntArray(n).also { s -> for (i in 1 until n) s[i] = (s[i shr 1] shr 1) or (if (i and 1 == 1) n shr 1 else 0) }

        fun run(re: DoubleArray, im: DoubleArray) {
            for (i in 0 until n) { val j = swap[i]; if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t } }
            var len = 2
            while (len <= n) {
                val half = len / 2; val step = n / len
                var i = 0
                while (i < n) {
                    var w = 0
                    for (a in i until i + half) {
                        val b = a + half
                        val xr = re[b] * wr[w] - im[b] * wi[w]; val xi = re[b] * wi[w] + im[b] * wr[w]
                        re[b] = re[a] - xr; im[b] = im[a] - xi
                        re[a] += xr; im[a] += xi
                        w += step
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }

    /**
     * [x] with every narrow band brought to the same loudness from moment to moment: a talker's peaks
     * come down, and between words, and in the bands the voice is not in, the song's come up. What is
     * far under the rest is left there ([EVEN_FLOOR]).
     */
    fun even(x: FloatArray): FloatArray {
        val n = EVEN_FRAME; val hop = n / 4; val bins = n / 2 + 1
        if (x.size < n) return x
        val win = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / n) }
        val frames = (x.size + n) / hop + 1                          // of the sound with a frame of nothing on either side
        val fft = Fft(n)
        fun at(i: Int) = if (i - n in x.indices) x[i - n].toDouble() else 0.0
        // Two frames at a time, one in each half of a complex transform.
        val sr = Array(frames) { FloatArray(bins) }; val si = Array(frames) { FloatArray(bins) }
        val power = Array(frames) { FloatArray(bins) }
        val re = DoubleArray(n); val im = DoubleArray(n)
        for (k in 0 until frames step 2) {
            val two = k + 1 < frames
            for (i in 0 until n) { re[i] = at(k * hop + i) * win[i]; im[i] = if (two) at((k + 1) * hop + i) * win[i] else 0.0 }
            fft.run(re, im)
            for (b in 0 until bins) {
                val c = (n - b) and (n - 1)
                val ar = (re[b] + re[c]) / 2; val ai = (im[b] - im[c]) / 2
                sr[k][b] = ar.toFloat(); si[k][b] = ai.toFloat(); power[k][b] = (ar * ar + ai * ai).toFloat()
                if (!two) continue
                val br = (im[b] + im[c]) / 2; val bi = (re[c] - re[b]) / 2
                sr[k + 1][b] = br.toFloat(); si[k + 1][b] = bi.toFloat(); power[k + 1][b] = (br * br + bi * bi).toFloat()
            }
        }
        val all = FloatArray(frames * bins / 3) { val i = it * 3; power[i / bins][i % bins] }.also { it.sort() }
        val floor = all[all.size / 2] * EVEN_FLOOR + 1e-12
        // The mean over the frames and the bins around each, the edges held.
        val rows = Array(frames) { DoubleArray(bins) }
        val sum = DoubleArray(bins)
        fun frame(k: Int) = power[k.coerceIn(0, frames - 1)]
        for (k in -(EVEN_FRAMES / 2)..EVEN_FRAMES / 2) { val p = frame(k); for (b in 0 until bins) sum[b] += p[b] }
        for (k in 0 until frames) {
            for (b in 0 until bins) rows[k][b] = max(0.0, sum[b])
            val on = frame(k + EVEN_FRAMES / 2 + 1); val off = frame(k - EVEN_FRAMES / 2)
            for (b in 0 until bins) sum[b] += on[b].toDouble() - off[b]
        }
        val out = DoubleArray(frames * hop + n)
        val gain = Array(2) { DoubleArray(bins) }
        fun gains(k: Int, g: DoubleArray) {
            val r = rows[k]
            var s = 0.0
            for (b in -(EVEN_BINS / 2)..EVEN_BINS / 2) s += r[b.coerceIn(0, bins - 1)]
            for (b in 0 until bins) {
                g[b] = 1 / sqrt(max(0.0, s) / (EVEN_FRAMES * EVEN_BINS) + floor)
                s += r[min(bins - 1, b + EVEN_BINS / 2 + 1)] - r[max(0, b - EVEN_BINS / 2)]
            }
        }
        // Back to sound, two frames in one transform again (forwards, of the conjugate).
        for (k in 0 until frames step 2) {
            val two = k + 1 < frames
            gains(k, gain[0]); if (two) gains(k + 1, gain[1])
            for (b in 0 until bins) {
                val ar = sr[k][b] * gain[0][b]; val ai = si[k][b] * gain[0][b]
                val br = if (two) sr[k + 1][b] * gain[1][b] else 0.0; val bi = if (two) si[k + 1][b] * gain[1][b] else 0.0
                re[b] = ar - bi; im[b] = -(ai + br)
                if (b in 1 until n / 2) { re[n - b] = ar + bi; im[n - b] = -(br - ai) }
            }
            fft.run(re, im)
            for (i in 0 until n) {
                out[k * hop + i] += re[i] / n * win[i]
                if (two) out[(k + 1) * hop + i] += -im[i] / n * win[i]
            }
        }
        var top = 0.0
        for (i in x.indices) top = max(top, abs(out[n + i]))
        if (top <= 0) return FloatArray(x.size)
        return FloatArray(x.size) { (out[n + it] * 0.95 / top).toFloat() }
    }

    /** {band: [(frame, magnitude, bin*64)]} for mono samples at [SR] in -1..1. */
    fun peaks(x: FloatArray): Map<Int, List<IntArray>> {
        val pcm = DoubleArray(x.size) { (x[it] * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort().toDouble() }
        val n = pcm.size / STEP
        if (n < 50) return emptyMap()
        val pad = DoubleArray(FRAME - STEP + n * STEP)
        System.arraycopy(pcm, 0, pad, FRAME - STEP, n * STEP)
        // numpy.hanning(FRAME + 2)[1:-1]
        val win = DoubleArray(FRAME) { 0.5 - 0.5 * cos(2 * PI * (it + 1) / (FRAME + 1)) }
        val ring = Array(RING) { DoubleArray(BINS) }
        val spread = Array(RING) { DoubleArray(BINS) }
        val out = HashMap<Int, MutableList<IntArray>>()
        val fft = Fft(FRAME)
        val re = DoubleArray(FRAME); val im = DoubleArray(FRAME)
        val next = DoubleArray(BINS)
        val s = DoubleArray(BINS)
        for (k in 0 until n) {
            val mag = ring[k % RING]
            if (k % 2 == 0) {                                        // this frame and the next in one transform
                val two = k + 1 < n
                for (i in 0 until FRAME) { re[i] = pad[k * STEP + i] * win[i]; im[i] = if (two) pad[(k + 1) * STEP + i] * win[i] else 0.0 }
                fft.run(re, im)
                for (b in 0 until BINS) {
                    val c = (FRAME - b) and (FRAME - 1)
                    val ar = (re[b] + re[c]) / 2; val ai = (im[b] - im[c]) / 2
                    val br = (im[b] + im[c]) / 2; val bi = (re[c] - re[b]) / 2
                    mag[b] = max((ar * ar + ai * ai) / (1 shl 17), 1e-10)
                    next[b] = max((br * br + bi * bi) / (1 shl 17), 1e-10)
                }
            } else System.arraycopy(next, 0, mag, 0, BINS)
            System.arraycopy(mag, 0, s, 0, BINS)
            for (i in 0 until 1023) s[i] = max(max(mag[i], mag[i + 1]), mag[i + 2])
            var top = s
            for (back in intArrayOf(1, 3, 6)) {
                val row = spread[Math.floorMod(k - back, RING)]
                for (i in 0 until BINS) if (top[i] > row[i]) row[i] = top[i]
                top = row
            }
            System.arraycopy(s, 0, spread[k % RING], 0, BINS)
            val done = k + 1
            if (done < 46) continue
            val f46 = ring[Math.floorMod(done - 46, RING)]
            val s49 = spread[Math.floorMod(done - 49, RING)]
            for (b in 10 until 1015) {
                val v = f46[b]
                if (v < 1.0 / 64 || v < s49[b - 1]) continue
                var around = 0.0
                for (o in NEAR) around = max(around, s49[b + o])
                if (v <= around) continue
                var rest = 0.0
                for (o in OTHER) rest = max(rest, spread[Math.floorMod(done + o, RING)][b - 1])
                if (v <= max(rest, around)) continue
                val m = ln(max(1.0 / 64, f46[b])) * 1477.3 + 6144
                val lo = ln(max(1.0 / 64, f46[b - 1])) * 1477.3 + 6144
                val hi = ln(max(1.0 / 64, f46[b + 1])) * 1477.3 + 6144
                val bend = m * 2 - lo - hi
                if (bend <= 0) continue
                val at = b * 64 + (hi - lo) * 32 / bend
                val hz = at * (SR / 2.0 / 1024 / 64)
                if (hz < BANDS[0] || hz > BANDS[4]) continue
                val band = if (hz < BANDS[1]) 0 else if (hz < BANDS[2]) 1 else if (hz < BANDS[3]) 2 else 3
                out.getOrPut(band) { mutableListOf() }.add(intArrayOf(done - 46, m.toInt(), at.toInt()))
            }
        }
        return out
    }

    /** The peaks as the signature file Shazam's lookup reads. */
    fun pack(found: Map<Int, List<IntArray>>, samples: Int): ByteArray {
        fun le(cap: Int) = ByteBuffer.allocate(cap).order(ByteOrder.LITTLE_ENDIAN)
        val body = ByteArrayOutputStream()
        for (band in found.keys.sorted()) {
            val buf = ByteArrayOutputStream()
            var last = 0
            for ((frame, mag, at) in found.getValue(band).map { Triple(it[0], it[1], it[2]) }) {
                if (frame - last >= 255) {
                    buf.write(0xff); buf.write(le(4).putInt(frame).array())
                    last = frame
                }
                buf.write(le(5).put((frame - last).toByte()).putShort((mag and 0xFFFF).toShort()).putShort((at and 0xFFFF).toShort()).array())
                last = frame
            }
            val bytes = buf.toByteArray()
            body.write(le(8).putInt(0x60030040 + band).putInt(bytes.size).array())
            body.write(bytes)
            body.write(ByteArray(Math.floorMod(-bytes.size, 4)))
        }
        val b = body.toByteArray()
        val size = b.size + 8
        val rest = ByteArrayOutputStream()
        rest.write(le(40).putInt(size).putInt(0x94119C00.toInt()).putInt(0).putInt(0).putInt(0).putInt(3 shl 27)
                   .putInt(0).putInt(0).putInt((samples + SR * 0.24).toInt()).putInt((15 shl 19) + 0x40000).array())
        rest.write(le(8).putInt(0x40000000).putInt(size).array())
        rest.write(b)
        val r = rest.toByteArray()
        val crc = CRC32().apply { update(r) }.value
        return le(8).putInt(0xCAFE2580.toInt()).putInt(crc.toInt()).array() + r
    }

    /** (signature, samples it covers), or null with too little in it. */
    fun signature(x: FloatArray): Pair<ByteArray, Int>? {
        val found = peaks(x)
        if (found.values.sumOf { it.size } < 20) return null
        val n = x.size / STEP * STEP
        return pack(found, n) to n
    }
}
