import lyrics.player.Beats
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** The beat grid against the desktop editor's, of the same samples. Goldens: tools/dump_beats.py. */
class BeatsTest {
    private fun res(name: String) = javaClass.getResourceAsStream("/goldens/$name")?.use { it.readBytes() }

    private fun found(x: FloatArray, rate: Int): Beats.Grid {
        val ear = Beats.Ear()
        // In blocks of an odd size, as a decoder gives them.
        var i = 0
        while (i < x.size) { val n = minOf(1777, x.size - i); ear.add(x.copyOfRange(i, i + n), n, rate); i += n }
        return ear.found()
    }

    @Test
    fun findsTheDesktopsBeats() {
        val gold = JSONObject(res("beats.json")?.decodeToString() ?: return)
        for (name in gold.keys()) {
            val raw = ByteBuffer.wrap(res("beats-$name.s16")!!).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val got = found(FloatArray(raw.limit()) { raw.get(it) / 32768f }, Beats.SR)
            val want = gold.getJSONObject(name)
            val beats = want.getJSONArray("beats").let { a -> List(a.length()) { a.getDouble(it) } }
            assertEquals("$name: how many", beats.size, got.beats.size)
            assertEquals(name, want.getDouble("bpm"), got.bpm, 0.02)
            for ((a, b) in beats.zip(got.beats.toList())) assertEquals(name, a, b, 1e-5)
            val half = want.getJSONArray("half").let { a -> List(a.length()) { a.getDouble(it) } }
            assertEquals(half.size, Beats.grid(got.beats, 2).size)
            for ((a, b) in half.zip(Beats.grid(got.beats, 2).toList())) assertEquals(name, a, b, 1e-5)
        }
    }

    /** Files are rarely at the grid's own rate: brought down to it, the beats land where they are. */
    @Test
    fun takesAnyRate() {
        for (rate in listOf(44100, 48000, 32000, 16000, 96000)) {
            val x = FloatArray(rate * 12)
            var t = 0.5
            while (t < 11.5) {
                val i = (t * rate).toInt()
                for (k in 0 until rate / 50) x[i + k] += (0.6 * Math.exp(-k / (0.004 * rate)) * sin(2 * PI * 1800 * k / rate)).toFloat()
                t += 0.5
            }
            val got = found(x, rate)
            assertEquals("$rate Hz", 120.0, got.bpm, 0.6)
            val off = got.beats.map { b -> abs(b * 2 - Math.rint(b * 2)) / 2 }
            assertTrue("$rate Hz: ${off.max()}", off.max() < 0.013)
        }
    }
}
