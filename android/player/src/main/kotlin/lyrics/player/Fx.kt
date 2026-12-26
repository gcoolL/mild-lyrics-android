package lyrics.player

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The Stereo Enhancer's settings and presets -- the desktop's `enhancer.py`,
 * less its plugin stages. The sound itself is in Chain.kt.
 */

val BANDS_10 = listOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
val BANDS_15 = listOf(25.0, 40.0, 63.0, 100.0, 160.0, 250.0, 400.0, 630.0, 1000.0, 1600.0, 2500.0, 4000.0, 6300.0, 10000.0, 16000.0)

/** The most a band, the preamp, bass or clarity may move, in dB. */
const val FX_MOST = 12.0
const val CENTRE_LO = -12.0
const val CENTRE_HI = 6.0
internal const val SPLIT_F = 120.0
internal const val TOP_F = 2500.0

/** What a room is called, and its decay in seconds. */
val ROOMS = linkedMapOf("off" to 0.0, "room" to 0.45, "plate" to 1.2, "hall" to 2.2)

/** Headphone sound's modes, `home_space`. */
val SPACES = listOf("off", "crossfeed", "spatial")

data class FxState(
    val on: Boolean = false,
    /** dB, ten or fifteen of them. */
    val bands: List<Double> = List(10) { 0.0 },
    val preamp: Double = 0.0,
    val bass: Double = 0.0,
    /** 0..1: harmonics of the low end, heard on small speakers. */
    val bassHarm: Double = 0.0,
    val clarity: Double = 0.0,
    val excite: Double = 0.0,
    /** 0..1: how much the loud and quiet are brought together. */
    val comp: Double = 0.0,
    /** 0 mono .. 1 as it is .. 2 wide; [widthTop] times that over 2.5 kHz. */
    val width: Double = 1.0,
    val widthTop: Double = 1.0,
    val bassMono: Boolean = true,
    val centre: Double = 0.0,
    val balance: Double = 0.0,
    val mono: Boolean = false,
    val swap: Boolean = false,
    /** 0..1: fake stereo, only while the song is mono. */
    val monoWiden: Double = 0.0,
    /** 0..1: the sound of speakers close together widened; not for headphones. */
    val speakers: Double = 0.0,
    val room: String = "off",
    val roomMix: Double = 0.25,
) {
    val freqs: List<Double> get() = if (bands.size == 15) BANDS_15 else BANDS_10

    /** By the desktop's own names, so its `fx_state` and presets are read here and back. */
    fun json(): JSONObject = JSONObject()
        .put("on", on).put("bands", JSONArray(bands)).put("preamp", preamp).put("bass", bass).put("bass_harm", bassHarm)
        .put("clarity", clarity).put("excite", excite).put("comp", comp).put("width", width).put("width_top", widthTop)
        .put("bass_mono", bassMono).put("centre", centre).put("balance", balance).put("mono", mono).put("swap", swap)
        .put("mono_widen", monoWiden).put("speakers", speakers).put("room", room).put("room_mix", roomMix)

    companion object {
        /** Every value in its range: a hand-edited or older file cannot make it blow up. */
        fun of(d: JSONObject?): FxState {
            val s = FxState()
            if (d == null) return s
            fun num(k: String, lo: Double, hi: Double, or: Double) = d.optDouble(k, or).let { if (it.isNaN()) or else it.coerceIn(lo, hi) }
            val b = d.optJSONArray("bands")?.takeIf { it.length() == 10 || it.length() == 15 }
            return FxState(
                on = d.optBoolean("on", false),
                bands = b?.let { a -> List(a.length()) { i -> a.optDouble(i, 0.0).let { if (it.isNaN()) 0.0 else it.coerceIn(-FX_MOST, FX_MOST) } } } ?: s.bands,
                preamp = num("preamp", -FX_MOST, FX_MOST, 0.0), bass = num("bass", 0.0, FX_MOST, 0.0),
                bassHarm = num("bass_harm", 0.0, 1.0, 0.0), clarity = num("clarity", -FX_MOST, FX_MOST, 0.0),
                excite = num("excite", 0.0, 1.0, 0.0), comp = num("comp", 0.0, 1.0, 0.0),
                width = num("width", 0.0, 2.0, 1.0), widthTop = num("width_top", 0.0, 2.0, 1.0),
                bassMono = d.optBoolean("bass_mono", true), centre = num("centre", CENTRE_LO, CENTRE_HI, 0.0),
                balance = num("balance", -1.0, 1.0, 0.0), mono = d.optBoolean("mono", false), swap = d.optBoolean("swap", false),
                monoWiden = num("mono_widen", 0.0, 1.0, 0.0), speakers = num("speakers", 0.0, 1.0, 0.0),
                room = d.optString("room", "off").takeIf { it in ROOMS } ?: "off", roomMix = num("room_mix", 0.0, 1.0, 0.25))
        }

        fun of(text: String): FxState = of(runCatching { JSONObject(text) }.getOrNull())
    }

    /** This with a preset's [values] over a flat start; what is the listener's own (balance, mono and the like) kept. */
    fun with(values: FxState): FxState = values.copy(
        on = on, bassMono = bassMono, balance = balance, mono = mono, swap = swap, monoWiden = monoWiden, speakers = speakers,
        bands = if (values.bands.size == bands.size) values.bands else resampled(values.bands, bands.size))
}

/** A band's frequency as its label: 63, 1k, 1.6k, 16k. */
fun hzLabel(f: Double): String {
    if (f < 1000) return "%.0f".format(java.util.Locale.ROOT, f)
    val k = f / 1000
    return if (k >= 10 || k == Math.floor(k)) "%.0fk".format(java.util.Locale.ROOT, k) else "%.1fk".format(java.util.Locale.ROOT, k)
}

/** A curve carried from ten bands to fifteen, or back, at the new bands' frequencies. */
fun resampled(bands: List<Double>, n: Int): List<Double> {
    val src = (if (bands.size == 15) BANDS_15 else BANDS_10).map { ln(it) }
    return (if (n == 15) BANDS_15 else BANDS_10).map { f ->
        val x = ln(f)
        val v = when {
            x <= src.first() -> bands.first()
            x >= src.last() -> bands.last()
            else -> { val i = src.indexOfLast { it <= x }; bands[i] + (bands[i + 1] - bands[i]) * (x - src[i]) / (src[i + 1] - src[i]) }
        }
        Math.rint(v * 10) / 10
    }
}

private fun eq(vararg db: Int) = db.map { it.toDouble() }

/** The built-in presets, by the desktop's names. */
val FX_PRESETS: Map<String, FxState> = linkedMapOf(
    "Flat" to FxState(),
    "Bass boost" to FxState(bands = eq(6, 5, 4, 2, 0, 0, 0, 0, 0, 0), preamp = -4.0),
    "Vocal" to FxState(bands = eq(-2, -2, -1, 0, 2, 3, 3, 2, 0, -1), preamp = -2.0),
    "Rock" to FxState(bands = eq(4, 3, 2, 0, -1, -1, 1, 2, 3, 3), preamp = -3.0),
    "Pop" to FxState(bands = eq(-1, 0, 2, 3, 3, 1, 0, -1, -1, -1), preamp = -2.0),
    "Classical" to FxState(bands = eq(3, 2, 1, 0, 0, 0, 0, 1, 2, 3), preamp = -2.0, room = "hall", roomMix = 0.15),
    "Electronic" to FxState(bands = eq(5, 4, 1, 0, -2, 0, 1, 2, 4, 4), preamp = -4.0),
    "Acoustic" to FxState(bands = eq(2, 2, 1, 0, 1, 1, 2, 2, 1, 0), preamp = -2.0, room = "room", roomMix = 0.12),
    "Late night" to FxState(comp = 0.7, bands = eq(-2, -1, 0, 0, 0, 1, 1, 0, -1, -2)),
    "Headphones" to FxState(bass = 2.0, clarity = 1.0, width = 0.9),
    "Small speakers" to FxState(bassHarm = 0.6, bands = eq(-6, -3, 1, 2, 1, 0, 1, 2, 1, 0), comp = 0.3, preamp = -1.0),
)

// ---------------------------------------------------------------- filters

/** A second-order section, a0 already divided out. */
internal class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    fun same(o: Biquad) = b0 == o.b0 && b1 == o.b1 && b2 == o.b2 && a1 == o.a1 && a2 == o.a2

    companion object {
        fun of(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) = Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

        fun peak(f: Double, q: Double, db: Double, rate: Int): Biquad {
            val a = 10.0.pow(db / 40)
            val w = 2 * PI * f / rate
            val al = sin(w) / (2 * q)
            return of(1 + al * a, -2 * cos(w), 1 - al * a, 1 + al / a, -2 * cos(w), 1 - al / a)
        }

        fun shelf(f: Double, db: Double, rate: Int, high: Boolean): Biquad {
            val a = 10.0.pow(db / 40)
            val w = 2 * PI * f / rate
            val c = cos(w)
            val k = 2 * sqrt(a) * (sin(w) / 2 * sqrt(2.0))
            return if (high) of(a * ((a + 1) + (a - 1) * c + k), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - k),
                                (a + 1) - (a - 1) * c + k, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - k)
            else of(a * ((a + 1) - (a - 1) * c + k), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - k),
                    (a + 1) + (a - 1) * c + k, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - k)
        }

        /** Second-order Butterworth, low or high pass. */
        fun pass(f: Double, rate: Int, high: Boolean): Biquad {
            val w = 2 * PI * f / rate
            val c = cos(w)
            val al = sin(w) / sqrt(2.0)
            return if (high) of((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
            else of((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
        }

        /** Butterworth band pass of order [n] (1 or 2) at each edge: as many sections. */
        fun band(n: Int, lo: Double, hi: Double, rate: Int): List<Biquad> {
            val w1 = 4 * kotlin.math.tan(PI * lo / rate)
            val w2 = 4 * kotlin.math.tan(PI * hi / rate)
            val bw = w2 - w1
            val w0 = sqrt(w1 * w2)
            // The low-pass poles moved to the band, each to two, and through the bilinear transform.
            val poles = ArrayList<Cx>()
            for (k in 0 until n) {
                val th = PI * (2 * k + 1 + n) / (2 * n)
                val p = Cx(cos(th), sin(th)) * (bw / 2)
                val r = (p * p - Cx(w0 * w0, 0.0)).root()
                poles.add(p + r); poles.add(p - r)
            }
            var gain = Cx(bw.pow(n), 0.0)
            val z = poles.map { p -> gain = gain / (Cx(4.0, 0.0) - p); (Cx(4.0, 0.0) + p) / (Cx(4.0, 0.0) - p) }
            var g = (gain * 4.0.pow(n)).re
            // Conjugates together; with n = 1 the two are each other's already (or both real).
            val left = z.toMutableList()
            return List(n) {
                val a = left.removeAt(0)
                val b = left.minByOrNull { o -> (o.re - a.re).pow(2) + (o.im + a.im).pow(2) }!!.also { left.remove(it) }
                Biquad(g, 0.0, -g, -(a.re + b.re), a.re * b.re - a.im * b.im).also { g = 1.0 }
            }
        }
    }
}

private class Cx(val re: Double, val im: Double) {
    operator fun plus(o: Cx) = Cx(re + o.re, im + o.im)
    operator fun minus(o: Cx) = Cx(re - o.re, im - o.im)
    operator fun times(k: Double) = Cx(re * k, im * k)
    operator fun times(o: Cx) = Cx(re * o.re - im * o.im, re * o.im + im * o.re)
    operator fun div(o: Cx): Cx { val d = o.re * o.re + o.im * o.im; return Cx((re * o.re + im * o.im) / d, (im * o.re - re * o.im) / d) }
    fun root(): Cx {
        val m = sqrt(sqrt(re * re + im * im))
        val a = kotlin.math.atan2(im, re) / 2
        return Cx(m * cos(a), m * sin(a))
    }
}

/** The EQ, bass and clarity as one cascade. Bands at 0 dB are left out, so flat is exact. */
internal fun toneOf(s: FxState, rate: Int): List<Biquad> {
    val q = if (s.bands.size == 15) 2.15 else 1.41
    val out = s.freqs.zip(s.bands).filter { (f, g) -> g != 0.0 && f < rate * 0.45 }.mapTo(ArrayList()) { (f, g) -> Biquad.peak(f, q, g, rate) }
    if (s.bass != 0.0) out.add(Biquad.shelf(100.0, s.bass, rate, high = false))
    if (s.clarity != 0.0) out.add(Biquad.shelf(6000.0, s.clarity, rate, high = true))
    return out
}

/** The tone part's dB at [n] frequencies from 20 Hz to 20 kHz, evenly apart by ear, preamp included: the curve the page draws. */
fun responseOf(s: FxState, n: Int = 128, rate: Int = 48000): FloatArray {
    val tone = toneOf(s, rate)
    return FloatArray(n) { i ->
        val w = 2 * PI * 20.0 * 1000.0.pow(i / (n - 1.0)) / rate
        var db = s.preamp
        for (q in tone) {
            fun mag(b0: Double, b1: Double, b2: Double): Double {
                val re = b0 + b1 * cos(w) + b2 * cos(2 * w); val im = b1 * sin(w) + b2 * sin(2 * w)
                return max(1e-18, re * re + im * im)
            }
            db += 10 * log10(mag(q.b0, q.b1, q.b2) / mag(1.0, q.a1, q.a2))
        }
        db.toFloat()
    }
}

/** (mid above [SPLIT_F], side between, side below, side over [TOP_F]) gains of the mid/side stage. */
internal fun midSide(s: FxState): DoubleArray {
    val w = s.width
    val low = if (s.bassMono && w > 1.0) max(0.0, 2.0 - w) else w
    return doubleArrayOf(10.0.pow(s.centre / 20), w, low, w * s.widthTop)
}

/** (L from L, L from R, R from L, R from R) at the very end: mono or swapped, then balance. */
internal fun outMatrix(s: FxState): DoubleArray {
    val m = when { s.mono -> doubleArrayOf(.5, .5, .5, .5); s.swap -> doubleArrayOf(0.0, 1.0, 1.0, 0.0); else -> doubleArrayOf(1.0, 0.0, 0.0, 1.0) }
    val l = minOf(1.0, 1.0 - s.balance); val r = minOf(1.0, 1.0 + s.balance)
    return doubleArrayOf(m[0] * l, m[1] * l, m[2] * r, m[3] * r)
}

/** (threshold dB, ratio, makeup dB) of the compressor at [amount] 0..1. */
internal fun compOf(amount: Double): DoubleArray {
    val th = -10 - 20 * amount
    val ratio = 1.5 + 4.5 * amount
    return doubleArrayOf(th, ratio, -th * (1 - 1 / ratio) * 0.5)
}
