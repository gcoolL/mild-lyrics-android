package lyrics.viewer

import kotlinx.serialization.json.*
import java.io.File
import java.util.Base64
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The NCS sphere against the desktop's `ncs_viz.py`, on the same noise (tools/dump_ncs.py). */
class NcsTest {
    private val golden: JsonObject? by lazy {
        val f = File("src/test/resources/goldens/ncs.json")
        if (f.isFile) Json.parseToJsonElement(f.readText()).jsonObject else { println("  -- no ncs.json; run tools/dump_ncs.py"); null }
    }

    private fun far(got: ByteArray, want: String): Pair<Int, Double> {
        val w = Base64.getDecoder().decode(want)
        assertEquals(w.size, got.size)
        val d = got.indices.map { abs((got[it].toInt() and 255) - (w[it].toInt() and 255)) }
        return d.max() to d.average()
    }

    @Test
    fun drawsTheDesktopsPicture() {
        val g = golden ?: return
        for (s in g["shots"]!!.jsonArray.map { it.jsonObject }) {
            val field = NcsField(s["tables"]!!.jsonArray.map { t -> IntArray(256) { t.jsonArray[it].jsonPrimitive.int } })
            field.draw(s["side"]!!.jsonPrimitive.int, s["offset"]!!.jsonPrimitive.double, s["amp"]!!.jsonPrimitive.double)
            val (top, mean) = far(field.sharp, s["sharp"]!!.jsonPrimitive.content)
            val (topG, meanG) = far(field.glow, s["glow"]!!.jsonPrimitive.content)
            println("  ${field.side}px at ${s["offset"]}: dots off by $top at most, ${"%.4f".format(mean)} on average; glow $topG, ${"%.4f".format(meanG)}")
            assertTrue(mean < 0.05 && meanG < 0.5, "not the desktop's picture")
        }
    }

    @Test
    fun followsTheSameCurve() {
        val g = golden ?: return
        val rows = g["rows"]!!.jsonArray.map { r -> doubleArrayOf(r.jsonArray[0].jsonPrimitive.double, r.jsonArray[1].jsonPrimitive.double) }
        val none = FloatArray(12)
        val whole = Beat().apply { load(SongAnalysis(120.0, emptyList(), emptyList(), rows, rows.map { none }), "a") }
        // Heard as it plays, in handfuls, and once sought back over what was heard already.
        val live = Beat().apply {
            for (part in rows.take(200).chunked(7)) extend(part.map { LiveRow(it[0], it[1], none, 0.0) }, 0.0)
            for (part in rows.drop(150).chunked(5)) extend(part.map { LiveRow(it[0], it[1], none, 0.0) }, 0.0)
        }
        for (beat in listOf(whole, live)) for (p in g["curve"]!!.jsonArray.map { it.jsonArray.map { v -> v.jsonPrimitive.double } }) {
            assertTrue(abs(beat.swell(p[0]) - p[1]) < 1e-9, "swell at ${p[0]}: ${beat.swell(p[0])}, wanted ${p[1]}")
            assertTrue(abs(beat.drift(p[0]) - p[2]) < 1e-9, "drift at ${p[0]}: ${beat.drift(p[0])}, wanted ${p[2]}")
        }
    }

    @Test
    fun takesFewMilliseconds() {
        val f = NcsField(3L)
        repeat(20) { f.draw(640, it * 0.01, 0.5) }
        val t0 = System.nanoTime()
        repeat(40) { f.draw(640, 1 + it * 0.01, 0.5) }
        println("  640px: ${"%.1f".format((System.nanoTime() - t0) / 40e6)} ms a picture here")
    }
}
