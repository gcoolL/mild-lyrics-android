package lyrics.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/*
 * The sound chain -- the desktop's `enhancer.Chain`, with Headphone sound in
 * front of it (there ffmpeg's part): crossfeed or spatial, then the EQ, bass
 * and clarity, the compressor, stereo width, a room, balance, speakers and a
 * limiter. It works in BLOCK frames, so what comes out is LATENCY frames
 * behind what went in; filter state runs on from block to block, and a change
 * of settings is faded in over RAMP.
 */

internal const val BLOCK = 512
internal const val LOOK = 128
internal const val LATENCY = BLOCK + LOOK
private const val CEILING = 0.98
private const val RAMP = 0.03
private const val FAKE_HP = 250.0
private val FAKE_TAPS = listOf(0.013 to 0.6, 0.023 to -0.4)
private const val MONO_DB = -40.0
private const val XTC_DELAY = 0.15e-3
private const val XTC_MOST = 0.6

/** A number that moves to a new value over the ramp, frame by frame. */
private class Glide(var v: Double) {
    var to = v; private set
    private var step = 0.0
    val still get() = v == to

    fun set(value: Double, ramp: Int) {
        to = value
        if (ramp <= 0) v = to
        step = (to - v) / max(1, ramp)
    }

    fun next(): Double {
        if (v != to) { v += step; if (step > 0 && v > to || step <= 0 && v < to) v = to }
        return v
    }
}

/** One filter's memory of one channel: transposed direct form II, as scipy's. */
private class Cell(val f: Biquad) {
    var z0 = 0.0; var z1 = 0.0
    fun run(x: Double): Double {
        val y = f.b0 * x + z0
        z0 = f.b1 * x - f.a1 * y + z1
        z1 = f.b2 * x - f.a2 * y
        return y
    }
    fun clear() { z0 = 0.0; z1 = 0.0 }
}

/** The same sections on [ways] channels. */
private class Cascade(val sections: List<Biquad>, ways: Int = 2) {
    val cells = List(ways) { sections.map(::Cell) }
    fun run(ch: Int, x: Double): Double { var y = x; for (c in cells[ch]) y = c.run(y); return y }
    fun clear() = cells.forEach { w -> w.forEach { it.clear() } }
    fun from(o: Cascade) { for (w in cells.indices) for (i in cells[w].indices) { cells[w][i].z0 = o.cells[w][i].z0; cells[w][i].z1 = o.cells[w][i].z1 } }
}

/** A tone cascade that can change: the old one runs on for the ramp and fades out under the new. */
private class Tone {
    private var now = Cascade(emptyList())
    private var old: Cascade? = null
    private var done = 0
    private var total = 0

    fun set(f: List<Biquad>, ramp: Int) {
        if (f.size == now.sections.size && f.indices.all { f[it].same(now.sections[it]) }) return
        val next = Cascade(f)
        if (f.size == now.sections.size) next.from(now)
        old = now.takeIf { ramp > 0 }
        done = 0; total = ramp; now = next
    }

    fun run(l: DoubleArray, r: DoubleArray) {
        val was = old
        if (was == null && now.sections.isEmpty()) return
        for (i in l.indices) {
            val yl = now.run(0, l[i]); val yr = now.run(1, r[i])
            if (was != null) {
                val w = min(1.0, (done + i + 1.0) / total)
                l[i] = was.run(0, l[i]) * (1 - w) + yl * w
                r[i] = was.run(1, r[i]) * (1 - w) + yr * w
            } else { l[i] = yl; r[i] = yr }
        }
        if (was != null) { done += l.size; if (done >= total) old = null }
    }

    fun clear() { now.clear(); old = null }
}

/** Any recursive filter, transposed direct form II. */
private class Iir(private val b: DoubleArray, private val a: DoubleArray) {
    private val z = DoubleArray(max(a.size, b.size))
    fun run(x: Double): Double {
        val y = b[0] * x + z[0]
        for (i in 1 until z.size) z[i - 1] = (if (i < b.size) b[i] * x else 0.0) - (if (i < a.size) a[i] * y else 0.0) + (if (i + 1 < z.size) z[i] else 0.0)
        return y
    }
    fun clear() = z.fill(0.0)
}

/** Speakers close together, widened: each reaches the far ear later and shadowed, and that is cancelled, on mid and on side. */
private class Speakers(amount: Double, rate: Int) {
    private val mid: Iir
    private val side: Iir
    init {
        val a = XTC_MOST * amount
        val d = max(1, Math.rint(XTC_DELAY * rate).toInt())
        val h = Biquad.band(1, 250.0, 5000.0, rate)[0]
        val top = doubleArrayOf(1.0, h.a1, h.a2)
        fun under(sign: Double) = DoubleArray(d + 3).also { den ->
            for (i in 0..2) den[i] += top[i]
            den[d] += sign * a * h.b0; den[d + 1] += sign * a * h.b1; den[d + 2] += sign * a * h.b2
        }
        mid = Iir(top, under(1.0)); side = Iir(top, under(-1.0))
    }
    fun run(m: Double, s: Double): Pair<Double, Double> = mid.run(m) to side.run(s)
    fun clear() { mid.clear(); side.clear() }
}

/** In-place complex FFT of a power of two. */
internal class ChainFft(val n: Int) {
    private val c = DoubleArray(n / 2) { cos(-2 * PI * it / n) }
    private val s = DoubleArray(n / 2) { sin(-2 * PI * it / n) }
    private val rev = IntArray(n) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(n)) }

    fun run(re: DoubleArray, im: DoubleArray, back: Boolean = false) {
        for (i in 0 until n) { val j = rev[i]; if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t } }
        val sign = if (back) -1.0 else 1.0
        var size = 2
        while (size <= n) {
            val half = size / 2; val step = n / size
            var at = 0
            while (at < n) {
                var k = 0
                for (j in at until at + half) {
                    val wr = c[k]; val wi = sign * s[k]
                    val tr = re[j + half] * wr - im[j + half] * wi
                    val ti = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - tr; im[j + half] = im[j] - ti
                    re[j] += tr; im[j] += ti
                    k += step
                }
                at += size
            }
            size *= 2
        }
        if (back) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }
}

/**
 * Two channels convolved with `ir` by partitions of [size] frames, with no
 * delay of its own. The two run as one complex signal, which takes them apart
 * again on the way out; so both channels' responses may differ.
 */
internal class Convolver(irL: DoubleArray, irR: DoubleArray, private val size: Int) {
    private val n = 2 * size
    private val fft = ChainFft(n)
    private val parts = max(1, (irL.size + size - 1) / size)
    private class Spec(val re: DoubleArray, val im: DoubleArray)
    private fun spec(x: DoubleArray, from: Int): Spec {
        val s = Spec(DoubleArray(n), DoubleArray(n))
        for (i in 0 until size) if (from + i < x.size) s.re[i] = x[from + i]
        fft.run(s.re, s.im)
        return s
    }
    private val hl = List(parts) { spec(irL, it * size) }
    private val hr = List(parts) { spec(irR, it * size) }
    /** The spectra of the last blocks of both channels together (L + iR), a ring. */
    private val past = List(parts) { Spec(DoubleArray(n), DoubleArray(n)) }
    private var at = 0
    private val lastL = DoubleArray(size)
    private val lastR = DoubleArray(size)
    private val yr = DoubleArray(n)
    private val yi = DoubleArray(n)

    /** [size] frames of ([l], [r]) from [from]; the result into ([outL], [outR]) from [to]. */
    fun run(l: DoubleArray, r: DoubleArray, from: Int, outL: DoubleArray, outR: DoubleArray, to: Int) {
        val x = past[at]
        System.arraycopy(lastL, 0, x.re, 0, size); System.arraycopy(l, from, x.re, size, size)
        System.arraycopy(lastR, 0, x.im, 0, size); System.arraycopy(r, from, x.im, size, size)
        System.arraycopy(l, from, lastL, 0, size); System.arraycopy(r, from, lastR, 0, size)
        fft.run(x.re, x.im)
        yr.fill(0.0); yi.fill(0.0)
        for (p in 0 until parts) {
            val s = past[Math.floorMod(at - p, parts)]
            val a = hl[p]; val b = hr[p]
            for (k in 0 until n) {
                // X = L + iR, so L = (X(k) + conj X(-k)) / 2 and iR = (X(k) - conj X(-k)) / 2.
                val m = (n - k) and (n - 1)
                val lr = (s.re[k] + s.re[m]) / 2; val li = (s.im[k] - s.im[m]) / 2
                val rr = (s.re[k] - s.re[m]) / 2; val ri = (s.im[k] + s.im[m]) / 2
                yr[k] += lr * a.re[k] - li * a.im[k] + rr * b.re[k] - ri * b.im[k]
                yi[k] += lr * a.im[k] + li * a.re[k] + rr * b.im[k] + ri * b.re[k]
            }
        }
        fft.run(yr, yi, back = true)
        System.arraycopy(yr, size, outL, to, size); System.arraycopy(yi, size, outR, to, size)
        at = (at + 1) % parts
    }
}

/** A room's response, its first [TAIL] frames in small partitions and the rest in large ones: no delay, far less work. */
private class Room(ir: Pair<DoubleArray, DoubleArray>) {
    private val head = Convolver(cut(ir.first, 0, TAIL), cut(ir.second, 0, TAIL), BLOCK)
    private val tail = if (ir.first.size > TAIL) Convolver(cut(ir.first, TAIL, ir.first.size), cut(ir.second, TAIL, ir.first.size), TAIL) else null
    private val inL = DoubleArray(TAIL); private val inR = DoubleArray(TAIL)
    private val dueL = DoubleArray(TAIL); private val dueR = DoubleArray(TAIL)
    private var at = 0

    private fun cut(x: DoubleArray, a: Int, b: Int) = x.copyOfRange(a, min(b, x.size))

    fun run(l: DoubleArray, r: DoubleArray, outL: DoubleArray, outR: DoubleArray) {
        head.run(l, r, 0, outL, outR, 0)
        val t = tail ?: return
        for (i in 0 until BLOCK) { outL[i] += dueL[at + i]; outR[i] += dueR[at + i]; inL[at + i] = l[i]; inR[at + i] = r[i] }
        at += BLOCK
        if (at >= TAIL) { t.run(inL, inR, 0, dueL, dueR, 0); at = 0 }
    }

    private companion object { const val TAIL = 8 * BLOCK }
}

/** A made-up room: early reflections, then noise that decays and darkens, the two sides different. Unit energy. */
internal fun roomIr(kind: String, rate: Int, seed: Long = 7): Pair<DoubleArray, DoubleArray>? {
    val rt = ROOMS[kind] ?: 0.0
    if (rt <= 0) return null
    val rnd = java.util.Random(seed)
    val n = (rate * min(2.5, rt * 1.1)).toInt()
    val bright = if (kind == "plate") 0.6 else 0.35
    val sides = List(2) { ch ->
        val low = Cell(Biquad.pass(3000.0, rate, high = false))
        val pre = (rate * if (kind == "plate") 0.004 else 0.012).toInt()
        val x = DoubleArray(n)
        for (i in 0 until n - pre) {
            val t = i / rate.toDouble()
            val raw = rnd.nextGaussian() * 10.0.pow(-3 * t / rt)
            val lo = low.run(raw)
            x[i + pre] = lo + (raw - lo) * bright * 10.0.pow(-3 * t / (rt * 0.4))
        }
        if (kind != "plate") for ((d, g) in listOf(0.011 to 0.5, 0.019 to 0.35, 0.027 to 0.25)) {
            val k = (rate * (d + 0.002 * ch)).toInt()
            if (k < n) x[k] += g
        }
        x
    }
    val e = sqrt(sides.sumOf { x -> x.sumOf { it * it } } / 2)
    for (x in sides) for (i in x.indices) x[i] /= e
    return sides[0] to sides[1]
}

/** The spatial mode's four responses at 48 kHz: left to left, left to right, right to left, right to right. */
internal class Hrir(val taps: List<DoubleArray>) {
    /** At [rate]: the responses resampled, not the song. */
    fun at(rate: Int): Hrir {
        if (rate == 48000) return this
        val k = 48000.0 / rate
        val cut = min(1.0, 1 / k)
        return Hrir(taps.map { h ->
            DoubleArray((h.size / k).toInt() + 1) { i ->
                val x = i * k
                var y = 0.0
                for (j in max(0, (x - 32 / cut).toInt())..min(h.size - 1, (x + 32 / cut).toInt())) {
                    val d = (x - j) * cut
                    if (abs(d) >= 32) continue
                    val sinc = if (abs(d) < 1e-9) 1.0 else sin(PI * d) / (PI * d)
                    y += h[j] * sinc * (0.5 + 0.5 * cos(PI * d / 32)) * cut
                }
                y * k
            }
        })
    }

    companion object {
        /** From the desktop's wav: four channels of 32-bit float. */
        fun of(wav: ByteArray): Hrir {
            val b = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var at = 12
            while (at + 8 <= wav.size) {
                val size = b.getInt(at + 4)
                if (String(wav, at, 4, Charsets.US_ASCII) == "data") {
                    val n = min(size, wav.size - at - 8) / 16
                    return Hrir(List(4) { c -> DoubleArray(n) { i -> b.getFloat(at + 8 + 16 * i + 4 * c).toDouble() } })
                }
                at += 8 + size + (size and 1)
            }
            throw IllegalArgumentException("no data in the wav")
        }
    }
}

/** Headphone sound: crossfeed as ffmpeg's filter of that name does it, or each side placed around the head. */
private class Headphones(private val mode: String, rate: Int, hrir: Hrir?) {
    private val left: Convolver?
    private val right: Convolver?
    private val feed: Cell?
    private val a = DoubleArray(BLOCK); private val b = DoubleArray(BLOCK)
    private val c = DoubleArray(BLOCK); private val d = DoubleArray(BLOCK)

    init {
        val h = if (mode == "spatial") hrir?.at(rate) else null
        if (h != null) {
            // 5.7 dB of gain, less the 6 dB the desktop's filter takes off for two sources.
            val g = 10.0.pow((5.7 - 6.0) / 20)
            fun t(i: Int) = DoubleArray(h.taps[i].size) { k -> h.taps[i][k] * g }
            left = Convolver(t(0), t(3), BLOCK)          // straight to its own ear: L to L, R to R
            right = Convolver(t(2), t(1), BLOCK)         // and across: with the sides swapped going in
            feed = null
        } else {
            left = null; right = null
            val s = 0.25 * -30 / 40
            val am = 10.0.pow(s)
            val w0 = 2 * PI * 0.5 * 2100 / rate
            val al = sin(w0) / 2 * sqrt((am + 1 / am) * (1 / 0.5 - 1) + 2)
            val k = 2 * sqrt(am) * al
            val co = cos(w0)
            feed = Cell(Biquad.of(am * ((am + 1) - (am - 1) * co + k), 2 * am * ((am - 1) - (am + 1) * co), am * ((am + 1) - (am - 1) * co - k),
                                  (am + 1) + (am - 1) * co + k, -2 * ((am - 1) + (am + 1) * co), (am + 1) + (am - 1) * co - k))
        }
    }

    fun run(l: DoubleArray, r: DoubleArray) {
        if (left != null && right != null) {
            left.run(l, r, 0, a, b, 0)
            right.run(r, l, 0, c, d, 0)
            for (i in 0 until BLOCK) { l[i] = a[i] + c[i]; r[i] = b[i] + d[i] }
        } else if (feed != null) for (i in 0 until BLOCK) {
            val mid = (l[i] + r[i]) * 0.45
            val side = feed.run((l[i] - r[i]) * 0.45)
            l[i] = mid + side; r[i] = mid - side
        }
    }
}

/** What the page's meter shows. [scope]: the output of lately, left and right in turn; [corr]: 1 alike .. -1 opposite. */
class FxMeter(val scope: FloatArray, val corr: Float, val monoSong: Boolean, val reduced: Float)

/** The chain on one output, at [rate]. */
internal class Chain(private val rate: Int, private val hrir: Hrir? = null,
                     private val irOf: (String, Int) -> Pair<DoubleArray, DoubleArray>? = { k, r -> roomIr(k, r) }) {
    private val ramp = max(1, (RAMP * rate).toInt())
    var state = FxState(); private set
    var space = "off"; private set

    /** Whether it has the responses the spatial mode needs. */
    val placed get() = hrir != null

    private var phones: Headphones? = null
    private var phonesOld: Headphones? = null
    private var phonesDone = 0
    private val tone = Tone()
    private val pre = Glide(1.0)
    private val harm = Glide(0.0)
    private val ex = Glide(0.0)
    private var harmLow: Cascade? = null
    private var harmBand: Cascade? = null
    private var exHigh: Cascade? = null
    private val width = Glide(1.0); private val centre = Glide(1.0)
    private val wLow = Glide(1.0); private val wTop = Glide(1.0)
    private val split = Glide(0.0)
    private var lows: Cascade? = null; private var highs: Cascade? = null
    private var mids: Cascade? = null; private var tops: Cascade? = null
    private val matrix = List(4) { Glide(if (it == 0 || it == 3) 1.0 else 0.0) }
    private val fake = Glide(0.0)
    private var fakeHigh: Cell? = null
    private val fakeMid = DoubleArray(((FAKE_TAPS.maxOf { it.first }) * rate).toInt() + 1 + BLOCK)
    private var eMid = 0.0; private var eSide = 0.0
    private var monoSong = false
    private var speakers: Speakers? = null
    private var speakersOld: Speakers? = null
    private var speakersDone = 0
    private var compEnv = 0.0; private var compGain = 0.0
    private var room: Room? = null
    private var roomKind = "off"
    private val mix = Glide(0.0)
    private val wetL = DoubleArray(BLOCK); private val wetR = DoubleArray(BLOCK)

    // The limiter: what is held for the look ahead, and the gains around it.
    private val heldL = DoubleArray(LOOK); private val heldR = DoubleArray(LOOK)
    private val need = DoubleArray(2 * LOOK + BLOCK) { 1.0 }
    private val least = DoubleArray(LOOK + BLOCK) { 1.0 }
    private var resting = true
    private var reduced = 0.0
    private val scope = FloatArray(1024); private var scopeAt = 0
    private var corr = 1.0

    private fun pair(f: Biquad) = listOf(f, f)

    fun set(s: FxState, mode: String = space, now: Boolean = false) {
        val r = if (now) 0 else ramp
        if (mode != space) {
            phonesOld = if (now) null else phones ?: NONE
            phones = if (mode == "off") null else Headphones(mode, rate, hrir)
            phonesDone = 0; space = mode
        }
        tone.set(toneOf(s, rate), r)
        pre.set(10.0.pow(s.preamp / 20), r)
        if (s.bassHarm > 0 && harmLow == null) {
            harmLow = Cascade(listOf(Biquad.pass(120.0, rate, high = false)))
            harmBand = Cascade(Biquad.band(2, 150.0, 600.0, rate))
        }
        harm.set(s.bassHarm * 0.5, r)
        if (s.excite > 0 && exHigh == null) exHigh = Cascade(listOf(Biquad.pass(5000.0, rate, high = true)))
        ex.set(s.excite * 0.3, r)
        val (c, w, wl, wt) = midSide(s)
        width.set(w, r); centre.set(c, r); wLow.set(wl, r); wTop.set(wt, r)
        if (wt != w && mids == null) {
            mids = Cascade(pair(Biquad.pass(TOP_F, rate, high = false))); tops = Cascade(pair(Biquad.pass(TOP_F, rate, high = true)))
        }
        val splits = c != 1.0 || wl != w || wt != w
        if (splits && lows == null) {
            lows = Cascade(pair(Biquad.pass(SPLIT_F, rate, high = false))); highs = Cascade(pair(Biquad.pass(SPLIT_F, rate, high = true)))
        }
        split.set(if (splits) 1.0 else 0.0, r)
        if (s.monoWiden > 0 && fakeHigh == null) fakeHigh = Cell(Biquad.pass(FAKE_HP, rate, high = true))
        if (s.speakers != state.speakers) {
            speakersOld = if (now) null else speakers ?: THROUGH
            speakers = if (s.speakers > 0) Speakers(s.speakers, rate) else null
            speakersDone = 0
        }
        for ((g, v) in matrix.zip(outMatrix(s).toList())) g.set(v, r)
        if (s.comp > 0 && state.comp <= 0) { compEnv = 0.0; compGain = 0.0 }
        if (s.room != roomKind) {
            room = irOf(s.room, rate)?.let(::Room)
            roomKind = s.room
            mix.v = 0.0                                  // a new room comes in from nothing
        }
        mix.set(if (room != null) s.roomMix else 0.0, r * 4)
        state = s
    }

    /** One block of [BLOCK] frames, in place: what comes out is the block of [LOOK] frames before. */
    fun block(l: DoubleArray, r: DoubleArray) {
        headphones(l, r)
        for (i in 0 until BLOCK) { val g = pre.next(); l[i] *= g; r[i] *= g }
        tone.run(l, r)
        harmLow?.let { low -> if (harm.v > 0 || !harm.still) for (i in 0 until BLOCK) {
            val g = harm.next()
            l[i] += harmBand!!.run(0, abs(low.run(0, l[i])) * 2) * g
            r[i] += harmBand!!.run(1, abs(low.run(1, r[i])) * 2) * g
        } }
        exHigh?.let { high -> if (ex.v > 0 || !ex.still) for (i in 0 until BLOCK) {
            val g = ex.next()
            l[i] += tanh(high.run(0, l[i]) * 3) / 3 * g
            r[i] += tanh(high.run(1, r[i]) * 3) / 3 * g
        } }
        if (state.comp > 0) compress(l, r)
        sides(l, r)
        room?.let { rm ->
            rm.run(l, r, wetL, wetR)
            for (i in 0 until BLOCK) { val m = mix.next(); l[i] = l[i] * (1 - m * 0.5) + wetL[i] * m; r[i] = r[i] * (1 - m * 0.5) + wetR[i] * m }
        }
        if (matrix.any { !it.still } || matrix[0].v != 1.0 || matrix[1].v != 0.0 || matrix[2].v != 0.0 || matrix[3].v != 1.0)
            for (i in 0 until BLOCK) {
                val a = l[i]; val b = r[i]
                l[i] = a * matrix[0].next() + b * matrix[1].next()
                r[i] = a * matrix[2].next() + b * matrix[3].next()
            }
        widen(l, r)
        limit(l, r)
        meter(l, r)
    }

    private fun headphones(l: DoubleArray, r: DoubleArray) {
        val old = phonesOld
        if (old == null) { phones?.run(l, r); return }
        val a = l.copyOf(); val b = r.copyOf()
        if (old !== NONE) old.run(a, b)
        phones?.run(l, r)
        for (i in 0 until BLOCK) {
            val w = min(1.0, (phonesDone + i + 1.0) / ramp)
            l[i] = a[i] * (1 - w) + l[i] * w; r[i] = b[i] * (1 - w) + r[i] * w
        }
        phonesDone += BLOCK
        if (phonesDone >= ramp) phonesOld = null
    }

    /** RMS over ~50 ms, both sides together; the gain eased over ~120 ms. */
    private fun compress(l: DoubleArray, r: DoubleArray) {
        val (th, ratio, makeup) = compOf(state.comp)
        val a = exp(-1 / (0.05 * rate)); val b = exp(-1 / (0.12 * rate))
        for (i in 0 until BLOCK) {
            compEnv = (1 - a) * ((l[i] * l[i] + r[i] * r[i]) / 2) + a * compEnv
            val over = max(10 * log10(max(compEnv, 1e-12)) - th, 0.0)
            compGain = (1 - b) * (-over * (1 - 1 / ratio)) + b * compGain
            val g = 10.0.pow((compGain + makeup) / 20)
            l[i] *= g; r[i] *= g
        }
    }

    /** Width (by frequency), mono bass, the centre and fake stereo. */
    private fun sides(l: DoubleArray, r: DoubleArray) {
        if (lows == null && state.monoWiden <= 0 && fake.v == 0.0 && width.still && width.v == 1.0) { monoSong = false; return }
        val made = fakeSide(l, r)
        for (i in 0 until BLOCK) {
            val mid = (l[i] + r[i]) * 0.5
            val side = (l[i] - r[i]) * 0.5
            val w = width.next(); val c = centre.next(); val wl = wLow.next(); val wt = wTop.next(); val k = split.next()
            var m2 = mid
            var s2 = side * w
            val lo = lows; val hi = highs
            if (lo != null && hi != null) {                 // kept running, so it is ready to fade in
                val ml = lo.run(0, mid); val sl = lo.run(1, side)
                val mh = hi.run(0, mid); val sh = hi.run(1, side)
                val mm: Double; val ss: Double
                val md = mids; val tp = tops
                if (md != null && tp != null) {
                    mm = ml + (md.run(0, mh) + tp.run(0, mh)) * c
                    ss = sl * wl + md.run(1, sh) * w + tp.run(1, sh) * wt
                } else { mm = ml + mh * c; ss = sl * wl + sh * w }
                m2 = mid * (1 - k) + mm * k
                s2 = s2 * (1 - k) + ss * k
            }
            if (made != null) s2 += made[i]
            l[i] = m2 + s2; r[i] = m2 - s2
        }
    }

    /** While the song is mono, a side made of its mid's delayed copies, faded in; null when nothing is added. */
    private fun fakeSide(l: DoubleArray, r: DoubleArray): DoubleArray? {
        val high = fakeHigh
        if (high == null || state.monoWiden <= 0 && fake.v == 0.0) { monoSong = false; return null }
        var em = 0.0; var es = 0.0
        System.arraycopy(fakeMid, BLOCK, fakeMid, 0, fakeMid.size - BLOCK)
        for (i in 0 until BLOCK) {
            val m = (l[i] + r[i]) * 0.5; val s = (l[i] - r[i]) * 0.5
            em += m * m; es += s * s
            fakeMid[fakeMid.size - BLOCK + i] = m
        }
        em /= BLOCK; es /= BLOCK
        if (em > 1e-7) {                                    // not silence: the level says something
            val a = 1 - exp(-BLOCK / (1.5 * rate))
            eMid += (em - eMid) * a; eSide += (es - eSide) * a
            if (es > em * 10.0.pow((MONO_DB + 10) / 10)) eSide = max(eSide, es)     // stereo now: at once
            monoSong = eSide < eMid * 10.0.pow(MONO_DB / 10)
        }
        val want = if (monoSong) 0.5 * state.monoWiden else 0.0
        if (want != fake.to) fake.set(want, (0.5 * rate).toInt())
        val was = fake.v
        val out = DoubleArray(BLOCK) { i ->
            var y = 0.0
            for ((t, g) in FAKE_TAPS) y += g * fakeMid[fakeMid.size - BLOCK + i - (t * rate).toInt()]
            high.run(y) * fake.next()
        }
        return out.takeIf { was != 0.0 || fake.v != 0.0 }
    }

    private fun widen(l: DoubleArray, r: DoubleArray) {
        val new = speakers; val old = speakersOld
        if (new == null && old == null) return
        val span = ramp * 4
        for (i in 0 until BLOCK) {
            val m = (l[i] + r[i]) * 0.5; val s = (l[i] - r[i]) * 0.5
            var (a, b) = new?.run(m, s) ?: (m to s)
            if (old != null) {
                val (c, d) = if (old === THROUGH) m to s else old.run(m, s)
                val w = min(1.0, (speakersDone + i + 1.0) / span)
                a = c * (1 - w) + a * w; b = d * (1 - w) + b * w
            }
            l[i] = a + b; r[i] = a - b
        }
        if (old != null) { speakersDone += BLOCK; if (speakersDone >= span) speakersOld = null }
    }

    /** The least gain any of the next LOOK frames needs, averaged over LOOK, so it is down by the time the peak arrives. */
    private fun limit(l: DoubleArray, r: DoubleArray) {
        System.arraycopy(need, BLOCK, need, 0, 2 * LOOK)
        var low = 1.0
        for (i in 0 until BLOCK) {
            val g = min(1.0, CEILING / max(max(abs(l[i]), abs(r[i])), 1e-12))
            need[2 * LOOK + i] = g
            if (g < low) low = g
        }
        if (low < 1.0) resting = false
        val gains = if (resting) null else {
            // least[LOOK + i]: the least need of the LOOK + 1 frames from i on (frame i is LOOK before this block).
            System.arraycopy(least, BLOCK, least, 0, LOOK)
            for (i in 0 until BLOCK) {
                var g = 1.0
                for (j in LOOK + i..2 * LOOK + i) if (need[j] < g) g = need[j]
                least[LOOK + i] = g
            }
            var sum = 0.0
            for (i in 1..LOOK) sum += least[i]
            DoubleArray(BLOCK) { i -> (sum / LOOK).also { if (i + 1 < BLOCK) sum += least[LOOK + 1 + i] - least[1 + i] } }
        }
        // Delayed by LOOK, in place.
        val tailL = l.copyOfRange(BLOCK - LOOK, BLOCK); val tailR = r.copyOfRange(BLOCK - LOOK, BLOCK)
        System.arraycopy(l, 0, l, LOOK, BLOCK - LOOK); System.arraycopy(r, 0, r, LOOK, BLOCK - LOOK)
        System.arraycopy(heldL, 0, l, 0, LOOK); System.arraycopy(heldR, 0, r, 0, LOOK)
        System.arraycopy(tailL, 0, heldL, 0, LOOK); System.arraycopy(tailR, 0, heldR, 0, LOOK)
        reduced *= 0.99
        if (gains == null) return
        var most = 1.0
        for (i in 0 until BLOCK) {
            if (gains[i] < most) most = gains[i]
            l[i] = (l[i] * gains[i]).coerceIn(-1.0, 1.0); r[i] = (r[i] * gains[i]).coerceIn(-1.0, 1.0)
        }
        reduced = max(reduced, -20 * log10(max(most, 1e-6)))
        resting = (BLOCK until BLOCK + 2 * LOOK).all { need[it] >= 1.0 } && (BLOCK until BLOCK + LOOK).all { least[it] >= 1.0 }
    }

    private fun meter(l: DoubleArray, r: DoubleArray) {
        var ll = 0.0; var rr = 0.0; var lr = 0.0
        for (i in 0 until BLOCK) { ll += l[i] * l[i]; rr += r[i] * r[i]; lr += l[i] * r[i] }
        val e = sqrt(ll * rr)
        if (e > 1e-9) corr += (lr / e - corr) * (1 - exp(-BLOCK / (0.3 * rate)))
        for (i in 0 until BLOCK step 8) { scope[scopeAt] = l[i].toFloat(); scope[scopeAt + 1] = r[i].toFloat(); scopeAt = (scopeAt + 2) % scope.size }
    }

    fun read() = FxMeter(scope.copyOf(), corr.toFloat(), monoSong, reduced.toFloat())

    private companion object {
        /** Stand-ins for "nothing" on the old side of a fade. */
        val NONE = Headphones("crossfeed", 48000, null)
        val THROUGH = Speakers(0.0, 48000)
    }
}
