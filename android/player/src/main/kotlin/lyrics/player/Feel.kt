package lyrics.player

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How a track FEELS, in the two numbers a phone can actually measure.
 *
 * The plan asks the radio for "audio-feature proximity (tempo and loudness
 * from the decoded stream, cached per track)". There is no catalogue to ask on
 * this phone -- no Spotify audio-features endpoint, no analysis service -- so
 * these come out of the file itself, which is the same place the desktop's
 * visualiser would have got them if it had had to.
 *
 * Two numbers and no more, deliberately. Tempo and loudness are the two that
 * survive a rough measurement: a tempo is a peak in an autocorrelation and is
 * either right or an octave out, and a loudness is an average. Anything
 * richer -- key, danceability, valence -- would be a number invented with
 * confidence, and the radio would then weigh it as if it meant something.
 *
 * The DSP is here rather than in the Android decoder because it is ordinary
 * arithmetic over a float array and can be checked on the JVM against signals
 * whose tempo is known by construction.
 */
data class Feel(
    /** Beats per minute, folded into a musical range. */
    val tempo: Double,
    /** RMS level in dBFS: negative, quiet is more negative. */
    val loudness: Double,
    /** How sure the tempo is, 0..1 -- the autocorrelation peak's prominence. */
    val sure: Double = 0.0,
)

/** The onset envelope's sample rate: one block per ~11.6 ms at 44.1 kHz. */
const val ENV_HZ = 86.13

/** The range a tempo is folded into. Outside this, doubling or halving. */
private const val BPM_LOW = 70.0
private const val BPM_HIGH = 180.0

/** How finely candidate periods are tried, in blocks. */
private const val GRID = 0.25

/** How near the best a shorter period must score to be taken instead. */
private const val FUNDAMENTAL = 0.9

/** Comb prominence at which there is plainly no beat, and at which there is. */
private const val NO_BEAT = 5.0
private const val SURE_AT = 20.0

/**
 * RMS level of mono samples in -1..1, as dBFS.
 *
 * Silence answers a floor rather than negative infinity, so the proximity
 * arithmetic downstream never has to special-case it.
 */
fun loudnessOf(samples: FloatArray): Double {
    if (samples.isEmpty()) return -90.0
    var sum = 0.0
    for (s in samples) sum += s.toDouble() * s
    val rms = sqrt(sum / samples.size)
    return max(-90.0, 20.0 * log10(max(rms, 1e-9)))
}

/**
 * An onset envelope: how much louder each block is than the one before it.
 *
 * Half-wave rectified, which is the whole trick -- a beat is energy ARRIVING,
 * and the decay after it carries no information about where the next one is.
 * Taking the positive difference leaves a spiky signal whose period is the
 * beat even when the music has no drum on it.
 */
fun onsetEnvelope(samples: FloatArray, rate: Int): FloatArray {
    if (samples.isEmpty() || rate <= 0) return FloatArray(0)
    val block = max(1, (rate / ENV_HZ).toInt())
    val n = samples.size / block
    if (n < 4) return FloatArray(0)
    val energy = FloatArray(n)
    for (i in 0 until n) {
        var sum = 0.0
        val from = i * block
        for (j in from until from + block) sum += samples[j].toDouble() * samples[j]
        // Log energy: a beat in a quiet passage should count like a beat in a
        // loud one, and on a linear scale the loud passage would drown it.
        energy[i] = log10(sum / block + 1e-10).toFloat()
    }
    val env = FloatArray(n - 1)
    for (i in 1 until n) env[i - 1] = max(0f, energy[i] - energy[i - 1])
    return env
}

/**
 * The tempo of an onset envelope, by autocorrelation with a comb.
 *
 * The envelope is mean-removed so a constant offset does not swamp the
 * correlation, then correlated at every whole-block lag in the tempo range.
 *
 * The raw correlation cannot be read off directly, and the reason is worth
 * writing down because it cost an afternoon. A block is about 11.6 ms, and a
 * beat period is almost never a whole number of them -- at 128 BPM it is
 * 40.375. The energy at the true lag is therefore split between bins 40 and
 * 41, while the THIRD harmonic at 121.125 lands nearly on a bin and keeps all
 * of its own. Reading the highest bin answers 42.7 BPM for a 128 BPM track,
 * which is what it did.
 *
 * So each candidate period is scored as a comb -- itself plus its first three
 * harmonics, each weighted 1/k -- sampled on a quarter-block grid with the
 * correlation interpolated between bins. A true period collects every
 * harmonic; a harmonic pretending to be the period collects only the ones that
 * happen to be multiples of it.
 *
 * Then the fundamental is preferred: among the candidates scoring within a
 * tenth of the best, the SHORTEST lag wins. Half-time and double-time
 * correlate almost equally well -- that is a real ambiguity in the signal, not
 * a defect in the measurement -- and taking the faster reading is the same
 * convention every beat tracker uses. Where it still guesses wrong it costs
 * little: [nearness] treats a 2:1 tempo as near, deliberately.
 */
fun tempoOf(env: FloatArray, hz: Double = ENV_HZ): Feel {
    if (env.size < 32) return Feel(0.0, -90.0, 0.0)
    var mean = 0.0
    for (v in env) mean += v
    mean /= env.size
    val x = DoubleArray(env.size) { env[it] - mean }

    val lo = max(2, (hz * 60.0 / (BPM_HIGH * 2)).toInt())
    val hi = min(x.size / 2 - 1, (hz * 60.0 / (BPM_LOW / 2)).toInt())
    if (hi <= lo) return Feel(0.0, -90.0, 0.0)

    val corr = DoubleArray(hi - lo + 1)
    for (lag in lo..hi) {
        var sum = 0.0
        for (i in 0 until x.size - lag) sum += x[i] * x[i + lag]
        // Normalised by overlap, or long lags lose for having less to add up.
        corr[lag - lo] = sum / (x.size - lag)
    }
    // The correlation at a fractional lag, and zero past the end -- a long
    // period simply has fewer harmonics to collect.
    fun at(lag: Double): Double {
        if (lag < lo || lag > hi) return 0.0
        val i = lag.toInt()
        val f = lag - i
        val a = corr[i - lo]
        val b = if (i + 1 <= hi) corr[i + 1 - lo] else 0.0
        return a * (1 - f) + b * f
    }

    var best = 0.0
    var sum = 0.0
    var n = 0
    var lag = lo.toDouble()
    while (lag <= hi) {
        val s = at(lag) + at(2 * lag) / 2 + at(3 * lag) / 3 + at(4 * lag) / 4
        if (s > best) best = s
        // The MAGNITUDE is summed, not the value. Comb scores are signed and
        // average out to roughly nothing, so a mean of them is a tiny number
        // of arbitrary sign and dividing by it says nothing at all.
        sum += abs(s); n++
        lag += GRID
    }
    if (best <= 0.0 || n == 0) return Feel(0.0, -90.0, 0.0)

    var chosen = hi.toDouble()
    lag = lo.toDouble()
    while (lag <= hi) {
        val s = at(lag) + at(2 * lag) / 2 + at(3 * lag) / 3 + at(4 * lag) / 4
        if (s >= FUNDAMENTAL * best) { chosen = lag; break }
        lag += GRID
    }

    var bpm = hz * 60.0 / chosen
    while (bpm < BPM_LOW) bpm *= 2.0
    while (bpm > BPM_HIGH) bpm /= 2.0

    // How far the winner stands above the typical candidate, which is what
    // "sure" means: a track with a beat has one tall comb, and a track with
    // none has a field of equally mediocre ones.
    //
    // The two numbers are measured rather than chosen. White noise scores
    // about four by this ratio, and so does a pure tone -- neither has an
    // onset in it -- while a click track scores between seventeen and twenty
    // nine. So four is nothing and twenty is certain.
    val avg = sum / n
    val sure = if (avg <= 0.0) 0.0 else (best / avg - NO_BEAT) / (SURE_AT - NO_BEAT)
    return Feel(bpm, -90.0, sure.coerceIn(0.0, 1.0))
}

/**
 * The envelope's actual rate for a given sample rate.
 *
 * Not [ENV_HZ] itself: the block length is a whole number of samples, so the
 * envelope runs at whatever that division came out as. Handing the nominal
 * rate to [tempoOf] instead would bias every tempo by the rounding.
 */
fun envHz(rate: Int): Double {
    val block = max(1, (rate / ENV_HZ).toInt())
    return rate.toDouble() / block
}

/** Both measurements over one run of mono samples. */
fun feelOf(samples: FloatArray, rate: Int): Feel =
    tempoOf(onsetEnvelope(samples, rate), envHz(rate))
        .copy(loudness = loudnessOf(samples))

/**
 * How alike two tracks feel, 0..1.
 *
 * Tempo is compared on a RATIO, because the ear does: 60 and 70 BPM are a
 * world apart and 160 and 170 are nearly the same speed. The ratio is folded
 * the same way the tempo itself was, so a track at 150 sits next to one at 75
 * rather than at the far end of the scale -- they are the same groove counted
 * differently, and one does follow the other.
 *
 * An unmeasured track answers 0.5: not similar, not different, which leaves
 * the term unable to promote or punish a track for lack of evidence.
 */
fun nearness(a: Feel?, b: Feel?): Double {
    if (a == null || b == null) return 0.5
    if (a.tempo <= 0 || b.tempo <= 0) return 0.5
    // A failed measurement is filed with a -90 dB sentinel; it says nothing about loudness.
    if (a.loudness <= -80 || b.loudness <= -80) return 0.5
    var ratio = max(a.tempo, b.tempo) / min(a.tempo, b.tempo)
    while (ratio > 1.5) ratio /= 2.0
    if (ratio < 1.0) ratio = 1.0 / ratio
    // A fifth apart in tempo is where it stops counting as close.
    val tempoNear = max(0.0, 1.0 - (ratio - 1.0) / 0.2)
    // Ten dB is the same distance: it is about how much louder a rock master
    // is than a jazz one, which is exactly the jump this is meant to notice.
    val loudNear = max(0.0, 1.0 - abs(a.loudness - b.loudness) / 10.0)
    val weight = 0.5 + 0.5 * min(a.sure, b.sure)
    return (tempoNear * weight + loudNear) / (weight + 1.0)
}
