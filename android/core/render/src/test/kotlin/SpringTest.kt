package lyrics.render

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The springs, against the desktop, frame by frame.
 *
 * This is the one thing in the renderer that cannot be checked by looking at a
 * single moment: a spring's position at t depends on every step taken to get
 * there. So the fixture is a TRACE and this walks the same one, stepped at a
 * fixed 60 Hz rather than run off a clock -- which is also why `now` is
 * injectable on the view. A spring driven by the wall diverges between two
 * machines inside a second, and a test that painted as fast as it could would
 * be measuring the machine.
 */
class SpringTest {

    private fun golden(): JsonObject? {
        val f = File("src/test/resources/goldens/flow.json")
        if (!f.isFile) {
            println("  -- no flow.json; run `python3 android/tools/dump_goldens.py`")
            return null
        }
        return Json.parseToJsonElement(f.readText()).jsonObject
    }

    @Test
    fun travelsExactlyTheWayTheDesktopDoes() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        var frames = 0
        for (r in g["springs"]!!.jsonArray) {
            val o = r.jsonObject
            val stiff = o["stiff"]!!.jsonPrimitive.double
            val damp = o["damp"]!!.jsonPrimitive.double
            val mass = o["mass"]!!.jsonPrimitive.double
            val delay = o["delay"]!!.jsonPrimitive.double
            val want = o["trace"]!!.jsonArray.map { it.jsonPrimitive.double }
            val where = "stiff=$stiff damp=$damp delay=$delay"

            val sp = Spring(0.0)
            sp.setParams(stiff, damp, mass)
            var bad = false
            for (frame in 0 until want.size) {
                if (frame == 5) sp.setTarget(100.0, delay)
                if (frame == 45) sp.setTarget(-40.0)
                sp.update(1.0 / 60.0)
                frames++
                // A trace is cumulative: the first frame that drifts takes
                // every frame after it with it, so the first one is the only
                // one worth printing.
                if (Math.abs(sp.value - want[frame]) > 1e-6) {
                    faults.add("$where frame $frame: ${sp.value}, wanted ${want[frame]}")
                    bad = true
                    break
                }
            }
            if (bad) continue
            if (sp.arrived() != o["arrived"]!!.jsonPrimitive.boolean)
                faults.add("$where: arrived() says ${sp.arrived()}")
        }
        println("  springs: ${g["springs"]!!.jsonArray.size} trace(s), " +
            "$frames frame(s), ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the springs travel differently")
        assertTrue(frames > 0, "no spring was stepped")
    }

    @Test
    fun picksTheSameStiffnessTheDesktopDoes() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        for (r in g["policy"]!!.jsonArray) {
            val o = r.jsonObject
            val seeking = o["seeking"]!!.jsonPrimitive.boolean
            val gap = (o["gap"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
            val want = o["out"]!!.jsonArray.map { it.jsonPrimitive.double }
            val got = springPolicy(seeking, gap)
            if (Math.abs(want[0] - got.first) > 1e-9 ||
                Math.abs(want[1] - got.second) > 1e-9)
                faults.add("seeking=$seeking gap=$gap: got $got, wanted $want")
        }
        println("  spring policy: ${g["policy"]!!.jsonArray.size} case(s), " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the spring policy disagrees with the desktop")
    }
}
