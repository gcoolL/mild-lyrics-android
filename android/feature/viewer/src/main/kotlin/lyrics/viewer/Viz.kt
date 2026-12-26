package lyrics.viewer

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The visualiser's readings -- the desktop's `Beat` (lyrics_gui.py), filled
 * from audio as its `audio_analysis.py` fills it: a whole song for a file the
 * built-in player plays ([analyseSong]), or rows heard live ([LiveAnalyser])
 * for anything else. Spotify's analysis, which the desktop prefers, is not
 * reachable from a phone, so these are the only two ways in.
 *
 * Every method is synchronized: rows land on the capture or decode thread
 * while the frame reads them.
 */
class Beat {
    var tempo = 0.0; private set
    private var beats = ArrayList<DoubleArray>()      // [start, strength]
    private var starts = ArrayList<Double>()
    private var sections = ArrayList<Double>()
    private var segs = ArrayList<DoubleArray>()       // [start, loudness dB]
    private var segStarts = ArrayList<Double>()
    private var pitch = ArrayList<FloatArray>()
    /** Each row's amplitude, and the area under them up to it: the NCS sphere's curve (`ncs_viz.Curve`). */
    private var amps = ArrayList<Double>()
    private var heard = ArrayList<Double>()
    private var lo = 0.0; private var hi = 0.0
    private var plo = 0.0; private var phi = 0.0
    /** Heard as it plays, not a whole song. */
    var live = false; private set
    /** Whose rows these are (a song key), so a track change can drop them. */
    var key = ""; private set

    @Synchronized fun clear(newKey: String = "") {
        tempo = 0.0; beats = ArrayList(); starts = ArrayList(); sections = ArrayList()
        segs = ArrayList(); segStarts = ArrayList(); pitch = ArrayList(); amps = ArrayList(); heard = ArrayList()
        lo = 0.0; hi = 0.0; plo = 0.0; phi = 0.0; live = false; key = newKey
    }

    @Synchronized fun hasPitch() = pitch.isNotEmpty()
    @Synchronized fun hasBeats() = beats.isNotEmpty()
    @Synchronized fun hasSegs() = segs.isNotEmpty()

    /** Rows heard live, (t, loudness dB, chroma, beat 0..1); a row before the last is a seek back. */
    @Synchronized fun extend(rows: List<LiveRow>, newTempo: Double) {
        if (rows.isEmpty()) return
        if (!live) { val k = key; clear(k); live = true }
        val t0 = rows[0].t
        if (segStarts.isNotEmpty() && t0 < segStarts.last() - 0.3) {
            val cut = bisectLeft(segStarts, t0)
            segs.subList(cut, segs.size).clear(); segStarts.subList(cut, segStarts.size).clear()
            pitch.subList(cut, pitch.size).clear()
            amps.subList(cut, amps.size).clear(); heard.subList(cut, heard.size).clear()
            val bc = bisectLeft(starts, t0)
            beats.subList(bc, beats.size).clear(); starts.subList(bc, starts.size).clear()
        }
        for (r in rows) {
            if (segStarts.isNotEmpty() && r.t <= segStarts.last()) continue
            segs.add(doubleArrayOf(r.t, r.loud)); segStarts.add(r.t); pitch.add(r.chroma); curve(r.t, r.loud)
            if (r.beat > 0) { beats.add(doubleArrayOf(r.t, r.beat)); starts.add(r.t) }
        }
        // Kept to the last few minutes: a live tap runs as long as the song.
        if (segs.size > 6000) {
            val drop = segs.size - 4000
            segs.subList(0, drop).clear(); segStarts.subList(0, drop).clear(); pitch.subList(0, drop).clear()
            amps.subList(0, drop).clear(); heard.subList(0, drop).clear()       // the areas stay as they were
        }
        if (newTempo > 0) tempo = newTempo
        val louds = segs.takeLast(1300).map { it[1] }.filter { it > -90.0 }.sorted()
        if (louds.size < 40) { lo = -60.0; hi = -6.0; plo = -40.0; phi = -10.0 }
        else {
            lo = louds.first(); hi = louds.last()
            plo = louds[(louds.size * 0.10).toInt()]
            phi = louds[min(louds.size - 1, (louds.size * 0.90).toInt())]
        }
    }

    /** A whole song's analysis, as `Beat.load` takes Spotify's. */
    @Synchronized fun load(a: SongAnalysis, forKey: String) {
        clear(forKey)
        tempo = a.tempo
        for (s in a.segs) { segs.add(s); segStarts.add(s[0]); curve(s[0], s[1]) }
        pitch = ArrayList(a.pitch)
        sections = ArrayList(a.sections)
        val louds = segs.map { it[1] }
        if (louds.isNotEmpty()) {
            lo = louds.min(); hi = louds.max()
            val ranked = louds.sorted()
            plo = ranked[(ranked.size * 0.10).toInt()]
            phi = ranked[min(ranked.size - 1, (ranked.size * 0.90).toInt())]
        }
        beats = ArrayList(a.beats.map { (s, c) -> doubleArrayOf(s, (0.45 + 0.55 * c) * (0.35 + 0.65 * loudnessAt(s))) })
        starts = ArrayList(beats.map { it[0] })
    }

    private fun segAt(pos: Double): Int =
        if (segStarts.isEmpty()) -1 else max(0, bisectRight(segStarts, pos) - 1)

    private fun loudnessAt(pos: Double): Double {
        if (segs.isEmpty() || hi <= lo) return 0.6
        return ((segs[segAt(pos)][1] - lo) / (hi - lo)).coerceIn(0.0, 1.0)
    }

    @Synchronized fun loudness(pos: Double) = loudnessAt(pos)

    /** The twelve pitch-class strengths at [pos], peak-normalised, or null. */
    @Synchronized fun chroma(pos: Double): FloatArray? {
        if (pitch.isEmpty()) return null
        val i = segAt(pos)
        return if (i in pitch.indices) pitch[i] else null
    }

    /** How much pitch there is to answer to at [pos], from how peaky the chroma is. */
    @Synchronized fun voiced(pos: Double): Double {
        val row = chroma(pos) ?: return 0.0
        val flat = row.sum() / row.size
        return ((0.72 - flat) / 0.34).coerceIn(0.0, 1.0)
    }

    /** (index, start, strength) for every beat in the [span] seconds up to [pos], oldest first. */
    @Synchronized fun recent(pos: Double, span: Double): List<Triple<Int, Double, Double>> {
        if (starts.isEmpty()) return emptyList()
        val a = bisectLeft(starts, pos - span)
        val b = bisectRight(starts, pos)
        return (a until b).map { Triple(it, beats[it][0], beats[it][1]) }
    }

    /** Loudness over the 10th to 90th percentile, so it actually varies. */
    @Synchronized fun level(pos: Double): Double {
        if (segs.isEmpty() || phi <= plo) return 0.6
        return ((segs[segAt(pos)][1] - plo) / (phi - plo)).coerceIn(0.0, 1.0)
    }

    /** 0..1, spiking on each beat and decaying, scaled by how loud it is. */
    @Synchronized fun energy(pos: Double): Double {
        if (beats.isEmpty()) return 0.0
        val i = bisectRight(starts, pos) - 1
        if (i < 0) return 0.0
        val (start, strength) = beats[i].let { it[0] to it[1] }
        val span = if (i + 1 < beats.size) beats[i + 1][0] - start else 0.5
        val t = (pos - start) / max(0.08, span)
        if (t >= 1.0) return 0.0
        return (Math.pow(1.0 - t, 2.2) * strength).coerceIn(0.0, 1.0)
    }

    /** The next row of the amplitude curve; called with its start already in [segStarts]. */
    private fun curve(t: Double, db: Double) {
        val y = Math.pow(10.0, (if (db.isNaN()) -60.0 else db) / 20.0).coerceIn(0.0, 1.0)
        val n = amps.size
        heard.add(if (n == 0) 0.0 else heard[n - 1] + 0.5 * (t - segStarts[n - 1]) * (y + amps[n - 1]))
        amps.add(y)
    }

    /** The area under the amplitude curve from its start to [pos]. */
    private fun area(pos: Double): Double {
        if (amps.isEmpty()) return 0.0
        val i = bisectRight(segStarts, pos) - 1
        if (i < 0) return heard[0] + amps[0] * (pos - segStarts[0])
        val along = pos - segStarts[i]
        if (i >= amps.size - 1) return heard[i] + amps[i] * along
        val mid = amps[i] + (amps[i + 1] - amps[i]) * along / max(1e-9, segStarts[i + 1] - segStarts[i])
        return heard[i] + 0.5 * along * (amps[i] + mid)
    }

    /** How loud it is about [pos], 0..1: the curve's mean over 0.15 s. */
    @Synchronized fun swell(pos: Double): Double = (area(pos + 0.075) - area(pos - 0.075)) / 0.15

    /** How far the NCS noise has drifted by [pos]: half the time, and the loudness heard so far. */
    @Synchronized fun drift(pos: Double): Double = (0.5 * pos + area(pos)) * NCS_DRIFT

    @Synchronized fun section(pos: Double): Int =
        if (sections.isEmpty()) 0 else max(0, bisectRight(sections, pos) - 1)

    @Synchronized fun said(): String = when {
        segs.isEmpty() -> "nothing heard"
        live -> "live, ${segs.size} rows, ${beats.size} beats, ${tempo.roundToInt()} bpm"
        else -> "whole song, ${beats.size} beats, ${tempo.roundToInt()} bpm, ${sections.size} sections"
    }
}

private fun bisectLeft(a: List<Double>, x: Double): Int {
    var lo = 0; var hi = a.size
    while (lo < hi) { val m = (lo + hi) ushr 1; if (a[m] < x) lo = m + 1 else hi = m }
    return lo
}

private fun bisectRight(a: List<Double>, x: Double): Int {
    var lo = 0; var hi = a.size
    while (lo < hi) { val m = (lo + hi) ushr 1; if (x < a[m]) hi = m else lo = m + 1 }
    return lo
}

/** One live row: the middle of its frame, loudness in dB, chroma, beat strength or 0. */
class LiveRow(val t: Double, val loud: Double, val chroma: FloatArray, val beat: Double)

/** What [analyseSong] makes of a whole song: the dict `Beat.load` reads. */
class SongAnalysis(
    val tempo: Double,
    val beats: List<Pair<Double, Double>>,
    val sections: List<Double>,
    val segs: List<DoubleArray>,
    val pitch: List<FloatArray>,
)

const val VIZ_SR = 22050
private const val HOP = 1024
private const val N = 2048
private const val NC = 4096
private const val BEAT_GAP = 0.28
private const val HISTORY = 3.0
private const val SECTION_WIN = 8
private const val SECTION_GAP = 12.0

/** A radix-2 FFT of a real frame: the magnitudes of bins 0..n/2. */
internal class Fft(val n: Int) {
    private val cosT = DoubleArray(n / 2) { cos(-2 * Math.PI * it / n) }
    private val sinT = DoubleArray(n / 2) { sin(-2 * Math.PI * it / n) }
    private val rev = IntArray(n).also { r ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits)
    }
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)

    fun magnitudes(x: FloatArray, off: Int, window: FloatArray, out: FloatArray) {
        for (i in 0 until n) { re[rev[i]] = (x[off + i] * window[i]).toDouble(); im[rev[i]] = 0.0 }
        var size = 2
        while (size <= n) {
            val half = size / 2; val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val c = cosT[k]; val s = sinT[k]
                    val tr = re[j + half] * c - im[j + half] * s
                    val ti = re[j + half] * s + im[j + half] * c
                    re[j + half] = re[j] - tr; im[j + half] = im[j] - ti
                    re[j] += tr; im[j] += ti
                    k += step
                }
                i += size
            }
            size *= 2
        }
        for (i in 0..n / 2) out[i] = sqrt(re[i] * re[i] + im[i] * im[i]).toFloat()
    }
}

/** numpy's `hanning`. */
internal fun hann(n: Int) = FloatArray(n) { (0.5 - 0.5 * cos(2 * Math.PI * it / (n - 1))).toFloat() }

/** Each bin's pitch class (0 = C), or -1 outside 80 Hz..5 kHz. */
internal fun pitchClasses(n: Int, sr: Int) = IntArray(n / 2 + 1) { i ->
    val f = i * sr.toDouble() / n
    if (f < 80.0 || f > 5000.0) -1 else Math.floorMod((69.0 + 12.0 * log2(f / 440.0)).roundToInt(), 12)
}

/**
 * A whole song's samples (mono, [VIZ_SR]) -> the readings: `audio_analysis.analyse`.
 * Knowing the whole song, a beat is judged against the flux either side of it,
 * the tempo is the onset envelope's autocorrelation, and sections are where
 * the 8 s before and after differ most. Null for a song too short to read.
 */
fun analyseSong(x: FloatArray, sr: Int = VIZ_SR, alive: () -> Boolean = { true }): SongAnalysis? {
    if (x.size < NC + HOP * 64) return null
    val n = (x.size - NC) / HOP + 1
    val t = DoubleArray(n) { (it * HOP + NC - N / 2.0) / sr }
    val win = hann(N); val wic = hann(NC)
    val pcL = pitchClasses(NC, sr)
    val fs = Fft(N); val fl = Fft(NC)
    val mag = FloatArray(N / 2 + 1); val cm = FloatArray(NC / 2 + 1)
    val loud = DoubleArray(n); val flux = DoubleArray(n)
    val chroma = Array(n) { FloatArray(12) }
    var prev: FloatArray? = null
    val lm = FloatArray(N / 2 + 1)
    for (i in 0 until n) {
        if (i % 256 == 0 && !alive()) return null
        val a = i * HOP
        var sq = 0.0
        for (j in a + NC - N until a + NC) sq += x[j] * x[j]
        loud[i] = 20.0 * log10(sqrt(sq / N) + 1e-9)
        fl.magnitudes(x, a, wic, cm)
        val c = chroma[i]
        for (b in cm.indices) { val p = pcL[b]; if (p >= 0) c[p] += cm[b] }
        val top = max(c.max(), 1e-6f)
        for (k in 0 until 12) c[k] /= top
        fs.magnitudes(x, a + NC - N, win, mag)
        for (b in mag.indices) lm[b] = ln(1.0 + 10.0 * mag[b]).toFloat()
        val p = prev
        var f = 0.0
        if (p != null) for (b in lm.indices) { val d = lm[b] - p[b]; if (d > 0) f += d }
        flux[i] = f
        prev = lm.copyOf()
    }
    // A centred box of HISTORY seconds: numpy's convolve "same".
    val k = max(3, (HISTORY * sr / HOP).toInt())
    val m = DoubleArray(n); val sd = DoubleArray(n)
    run {
        val pre = DoubleArray(n + 1); val pre2 = DoubleArray(n + 1)
        for (i in 0 until n) { pre[i + 1] = pre[i] + flux[i]; pre2[i + 1] = pre2[i] + flux[i] * flux[i] }
        val left = (k - 1) / 2; val right = k - 1 - left
        for (i in 0 until n) {
            val a = max(0, i - right); val b = min(n, i + left + 1)
            val mean = (pre[b] - pre[a]) / k; val mean2 = (pre2[b] - pre2[a]) / k
            m[i] = mean; sd[i] = sqrt(max(mean2 - mean * mean, 0.0))
        }
    }
    val beats = ArrayList<Pair<Double, Double>>()
    var last = -1e9
    for (i in 1 until n - 1) {
        if (flux[i] > flux[i - 1] && flux[i] >= flux[i + 1] && flux[i] > m[i] + sd[i] && t[i] - last >= BEAT_GAP) {
            val conf = ((flux[i] - m[i]) / (3.0 * sd[i] + 1e-9)).coerceIn(0.05, 1.0)
            beats.add(t[i] to conf); last = t[i]
        }
    }
    // Tempo: the onset envelope's autocorrelation, with a prior near 120 bpm.
    val fps = sr.toDouble() / HOP
    val env = DoubleArray(n) { max(flux[it] - m[it], 0.0) }
    val mean = env.average()
    for (i in env.indices) env[i] -= mean
    val lags = ((fps * 60 / 180).toInt()..(fps * 60 / 70).toInt() + 1).toList()
    val ac = DoubleArray(lags.size) { j ->
        val L = lags[j]; var s = 0.0
        for (i in 0 until n - L) s += env[i] * env[i + L]
        s * exp(-0.5 * Math.pow(log2(60.0 * fps / L / 120.0) / 0.5, 2.0))
    }
    var j = ac.indices.maxByOrNull { ac[it] } ?: 0
    var lag = lags[j].toDouble()
    if (j > 0 && j < ac.size - 1) {
        val den = ac[j - 1] - 2 * ac[j] + ac[j + 1]
        if (den != 0.0) lag += 0.5 * (ac[j - 1] - ac[j + 1]) / den
    }
    val tempo = if (lag > 0) (600.0 * fps / lag).roundToInt() / 10.0 else 0.0
    // Sections: peaks in how much the 8 s either side differ.
    val per = max(1, fps.roundToInt())
    val nb = n / per
    val sections = arrayListOf(0.0)
    if (nb > 2 * SECTION_WIN + 2) {
        val sorted = loud.sorted()
        fun pct(q: Double): Double { val p = q * (n - 1); val a = p.toInt(); val b = min(n - 1, a + 1); return sorted[a] + (sorted[b] - sorted[a]) * (p - a) }
        val plo = pct(0.10); val phi = pct(0.90)
        val feat = Array(nb) { b ->
            val f = DoubleArray(13)
            for (i in b * per until (b + 1) * per) {
                for (c in 0 until 12) f[c] += chroma[i][c].toDouble()
                f[12] += ((loud[i] - plo) / max(phi - plo, 1e-6)).coerceIn(0.0, 1.0) * 2.0
            }
            for (c in 0 until 13) f[c] /= per
            f
        }
        val W = SECTION_WIN
        val nov = DoubleArray(nb)
        for (i in W until nb - W) {
            var s = 0.0
            for (c in 0 until 13) {
                var a = 0.0; var b = 0.0
                for (q in i - W until i) a += feat[q][c]
                for (q in i until i + W) b += feat[q][c]
                val d = a / W - b / W; s += d * d
            }
            nov[i] = sqrt(s)
        }
        val live = (W until nb - W).map { nov[it] }
        val lm0 = live.average()
        val lsd = sqrt(live.sumOf { (it - lm0) * (it - lm0) } / live.size)
        val bar = lm0 + 0.5 * lsd
        val cand = (W until nb - W).filter { nov[it] > bar && nov[it] >= nov[it - 1] && nov[it] >= nov[it + 1] }
        val took = ArrayList<Double>()
        for (i in cand.sortedByDescending { nov[it] }) {
            val at = i * per * HOP.toDouble() / sr
            if ((took + 0.0).all { abs(at - it) >= SECTION_GAP }) took.add(at)
        }
        sections += took.sorted().map { (it * 100).roundToInt() / 100.0 }
    }
    return SongAnalysis(tempo, beats, sections,
        (0 until n).map { doubleArrayOf(t[it], loud[it]) }, chroma.toList())
}

/**
 * Rows from audio heard as it plays -- `audio_analysis.Analyser`, fed one
 * captured frame at a time (Android's Visualizer hands frames, not a stream).
 * A beat is a spectral-flux peak over the recent level, decided a frame late
 * once the frame after it is lower.
 */
class LiveAnalyser(private val n: Int, private val sr: Int, rate: Double) {
    private val fft = Fft(n)
    private val win = hann(n)
    private val pc = pitchClasses(n, sr)
    private val mag = FloatArray(n / 2 + 1)
    private var prev: FloatArray? = null
    private val flux = ArrayDeque<Double>()
    private val keep = max(8, (HISTORY * rate).toInt())
    private var held: LiveRow? = null
    private var heldFlux = 0.0
    private var lastBeat = -1e9
    private val beatTimes = ArrayDeque<Double>()
    var tempo = 0.0; private set

    fun frame(x: FloatArray, t: Double): List<LiveRow> {
        var sq = 0.0
        for (v in x) sq += v * v
        val loud = 20.0 * log10(sqrt(sq / x.size) + 1e-9)
        fft.magnitudes(x, 0, win, mag)
        val c = FloatArray(12)
        for (b in mag.indices) { val p = pc[b]; if (p >= 0) c[p] += mag[b] }
        val top = c.max()
        if (top > 1e-6f) for (k in 0 until 12) c[k] = ((c[k] / top) * 1000).roundToInt() / 1000f
        val lm = FloatArray(mag.size) { ln(1.0 + 10.0 * mag[it]).toFloat() }
        val p = prev
        var fl = 0.0
        if (p != null) for (b in lm.indices) { val d = lm[b] - p[b]; if (d > 0) fl += d }
        prev = lm
        val rows = ArrayList<LiveRow>(1)
        held?.let { h ->
            var beat = 0.0
            if (flux.size >= 8) {
                val m = flux.average()
                val sd = sqrt(flux.sumOf { (it - m) * (it - m) } / flux.size)
                if (heldFlux > m + sd && heldFlux >= fl && h.t - lastBeat >= BEAT_GAP) {
                    beat = ((heldFlux - m) / (3.0 * sd + 1e-9)).coerceIn(0.05, 1.0)
                    lastBeat = h.t
                    beatTimes.addLast(h.t); if (beatTimes.size > 64) beatTimes.removeFirst()
                    tempoNow()
                }
            }
            rows.add(LiveRow(h.t, h.loud, h.chroma, beat))
            flux.addLast(heldFlux); if (flux.size > keep) flux.removeFirst()
        }
        held = LiveRow(t, loud, c, 0.0); heldFlux = fl
        return rows
    }

    /** A seek or a new song: what was heard before says nothing about what comes. */
    fun reset() { prev = null; flux.clear(); held = null; lastBeat = -1e9; beatTimes.clear(); tempo = 0.0 }

    private fun tempoNow() {
        val b = beatTimes.toList().takeLast(17)
        if (b.size < 5) return
        val gaps = b.zipWithNext { x, y -> y - x }.sorted()
        val g = gaps[gaps.size / 2]
        if (g <= 0) return
        var bpm = 60.0 / g
        while (bpm < 70) bpm *= 2
        while (bpm > 180) bpm /= 2
        tempo = (bpm * 10).roundToInt() / 10.0
    }
}

/** Mono samples at [from] Hz, linearly resampled to [VIZ_SR] (the desktop's soundfile fallback). */
fun resampleTo(x: FloatArray, count: Int, from: Int, to: Int = VIZ_SR): FloatArray {
    if (from == to) return x.copyOf(count)
    val out = FloatArray((count.toLong() * to / from).toInt())
    val step = from.toDouble() / to
    for (i in out.indices) {
        val p = i * step; val a = p.toInt(); val b = min(count - 1, a + 1)
        out[i] = (x[a] + (x[b] - x[a]) * (p - a)).toFloat()
    }
    return out
}
