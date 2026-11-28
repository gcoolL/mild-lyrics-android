package lyrics.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The two measurements, against signals whose answer is known by construction.
 *
 * A tempo measured off a real track can only be checked by ear, which is not a
 * test. A click track built at exactly 128 BPM has an answer that is right or
 * wrong, and the interesting failures -- an octave error, a bias from the
 * block rounding, a peak read at the wrong lag -- all show up there.
 */
class FeelTest {

    private val rate = 44100

    /** Seconds of clicks at [bpm], each click a short decaying tone. */
    private fun clicks(bpm: Double, seconds: Double, level: Float = 0.5f,
                       seed: Long = 7): FloatArray {
        val n = (seconds * rate).toInt()
        val out = FloatArray(n)
        val rnd = java.util.Random(seed)
        // A quiet bed under it, or the envelope is a row of spikes in silence
        // and the log energy swings by orders of magnitude between them.
        for (i in 0 until n) out[i] = (rnd.nextGaussian() * 0.01).toFloat()
        val period = 60.0 / bpm * rate
        var at = 0.0
        while (at < n - 2000) {
            val from = at.toInt()
            for (j in 0 until 2000) {
                val decay = Math.exp(-j / 300.0)
                out[from + j] += (level * decay * sin(2 * PI * 220 * j / rate)).toFloat()
            }
            at += period
        }
        return out
    }

    @Test
    fun aClickTrackIsMeasuredAtItsOwnTempo() {
        for (bpm in listOf(90.0, 120.0, 128.0, 140.0)) {
            val got = feelOf(clicks(bpm, 20.0), rate)
            assertEquals("$bpm bpm", bpm, got.tempo, 2.0)
            assertTrue("$bpm should be a confident read", got.sure > 0.2)
        }
    }

    @Test
    fun aTempoBelowTheRangeIsFoldedUpAndOneAboveIsFoldedDown() {
        // 60 BPM is outside [70, 180) and comes back doubled; the point is
        // that it comes back as a musical relative, not as 60 or as noise.
        assertEquals(120.0, feelOf(clicks(60.0, 20.0), rate).tempo, 3.0)
        // 190 is likewise halved.
        assertEquals(95.0, feelOf(clicks(190.0, 20.0), rate).tempo, 3.0)
    }

    @Test
    fun loudnessIsTheRmsInDecibels() {
        // A full-scale sine is -3.01 dBFS by arithmetic, not by convention.
        val sine = FloatArray(rate) { sin(2 * PI * 440 * it / rate).toFloat() }
        assertEquals(-3.01, loudnessOf(sine), 0.05)
        // Half the amplitude is six decibels down.
        val half = FloatArray(rate) { sine[it] * 0.5f }
        assertEquals(-9.03, loudnessOf(half), 0.05)
        // Silence answers the floor rather than negative infinity.
        assertEquals(-90.0, loudnessOf(FloatArray(rate)), 0.001)
        assertEquals(-90.0, loudnessOf(FloatArray(0)), 0.001)
    }

    @Test
    fun nothingMeasuredIsNeitherNearNorFar() {
        val one = Feel(120.0, -12.0, 0.9)
        assertEquals(0.5, nearness(one, null), 0.0)
        assertEquals(0.5, nearness(null, one), 0.0)
        assertEquals(0.5, nearness(one, Feel(0.0, -12.0, 0.0)), 0.0)
    }

    @Test
    fun halfTimeIsNearAndADifferentSpeedIsNot() {
        val fast = Feel(150.0, -10.0, 1.0)
        // The same groove counted in half -- these follow each other happily.
        assertTrue(nearness(fast, Feel(75.0, -10.0, 1.0)) > 0.9)
        // A third slower is not the same speed.
        assertTrue(nearness(fast, Feel(100.0, -10.0, 1.0)) < 0.6)
        // Same tempo, but mastered fifteen decibels apart.
        assertTrue(nearness(fast, Feel(150.0, -25.0, 1.0)) < 0.6)
    }

    @Test
    fun anUnsureTempoLeansOnTheLoudness() {
        // Where neither read is confident the tempo term is halved in weight,
        // so two tracks at the same level stay near each other even when the
        // beat could not be found in either.
        val a = Feel(120.0, -11.0, 0.0)
        val b = Feel(170.0, -11.0, 0.0)
        assertTrue(nearness(a, b) > nearness(
            a.copy(sure = 1.0), b.copy(sure = 1.0)))
    }

    @Test
    fun theEnvelopeRateIsTheOneTheBlocksActuallyRanAt() {
        // 44100 / 512 = 86.13 exactly; 48000 / 557 is not 86.13, and handing
        // the nominal rate to the tempo would bias every 48 kHz file.
        assertEquals(44100.0 / 512, envHz(44100), 1e-9)
        assertEquals(48000.0 / 557, envHz(48000), 1e-9)
    }

    @Test
    fun soundWithNoOnsetsInItIsNotMistakenForABeat() {
        // The two numbers in `sure` were measured against exactly these: noise
        // and a held tone both score about four on the comb prominence, and
        // neither has a beat in it. If either starts reading as confident the
        // radio will begin grouping tracks by a tempo nobody played.
        val rnd = java.util.Random(3)
        val noise = FloatArray(rate * 10) { (rnd.nextGaussian() * 0.1).toFloat() }
        assertTrue(feelOf(noise, rate).sure < 0.1)
        val tone = FloatArray(rate * 10) { (0.5 * sin(2 * PI * 440 * it / rate)).toFloat() }
        assertTrue(feelOf(tone, rate).sure < 0.1)
    }

    @Test
    fun silenceHasNoTempoAndSaysSo() {
        val got = feelOf(FloatArray(rate * 5), rate)
        assertEquals(0.0, got.sure, 0.0)
    }
}
