package lyrics.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fingerprint against the desktop's, of the same made-up sound (tools/dump_ear.py). */
class EarPrintTest {
    private fun sound(): FloatArray {
        var seed = 12345L
        return FloatArray(16000 * 6) { i ->
            val t = i / 16000.0
            val chord = (t * 2).toInt()
            var v = (0 until 4).sumOf { k -> 0.02 * sin(2 * PI * (220 * 2.0.pow(((chord * 5 + k * 4) % 24) / 12.0)) * (k + 1) * t) }
            val talk = 0.4 * max(0.0, sin(2 * PI * 2.3 * t)).pow(2)
            v += talk * (1 until 12).sumOf { h -> sin(2 * PI * h * (140 * t + 6 * sin(2 * PI * 0.9 * t))) / h } / 3
            seed = (seed * 1103515245 + 12345) % (1L shl 31)
            (v + (seed / 2.0.pow(31) - 0.5) * 0.004).toFloat()
        }
    }

    private fun flat(x: FloatArray) = EarPrint.peaks(x).flatMap { (band, ps) -> ps.map { listOf(band, it[0], it[2] / 64) } }.toSet()

    @Test fun asTheDesktop() {
        val want = javaClass.getResource("/earprint.txt")!!.readText().trim().lines().map { it.split(" ") }
        val x = sound()
        val t0 = System.nanoTime()
        val y = EarPrint.even(x)
        println("even ${(System.nanoTime() - t0) / 1_000_000} ms")
        want.first { it[0] == "sound" }.drop(1).forEachIndexed { k, v -> assertEquals("sample ${k * 997}", v.toDouble(), y[k * 997].toDouble(), 2e-3) }
        for ((name, s) in listOf("plain" to x, "even" to y)) {
            val theirs = want.filter { it[0] == name }.map { listOf(it[1].toInt(), it[2].toInt(), it[4].toInt() / 64) }.toSet()
            val ours = flat(s)
            val both = (ours intersect theirs).size
            println("$name: ${theirs.size} there, ${ours.size} here, $both the same")
            assertTrue("$name: $both of ${theirs.size}", theirs.size > 100 && both >= theirs.size * 0.98 && ours.size <= theirs.size * 1.02)
        }
    }

    @Test fun nothingThere() {
        assertTrue(EarPrint.even(FloatArray(16000)).all { it == 0f })
        assertEquals(100, EarPrint.even(FloatArray(100)).size)
        assertEquals(null, EarPrint.signature(FloatArray(16000 * 4)))
    }

    @Test fun evenDoesNotClip() = assertTrue(EarPrint.even(sound()).all { abs(it) <= 0.951f })
}
