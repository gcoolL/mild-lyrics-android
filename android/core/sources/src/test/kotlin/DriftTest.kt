package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The measurement layer against the desktop, number for number. */
class DriftTest {

    private fun goldens(): JsonObject? {
        if (Goldens.skip("drift.json")) return null
        return Json.parseToJsonElement(
            File("src/test/resources/goldens/drift.json").readText()).jsonObject
    }

    @Test
    fun measuresTheSameDistancesAsTheDesktop() {
        val g = goldens() ?: return
        val rows = g["docs"]!!.jsonArray
        assertTrue(rows.isNotEmpty(), "no document pairs")

        val faults = mutableListOf<String>()
        var wandered = 0
        for (row in rows) {
            val o = row.jsonObject
            val why = o["case"]!!.jsonPrimitive.content
            val bit = items(payload(o["base"]!!.jsonObject))
            val dit = items(payload(o["donor"]!!.jsonObject))
            val pairs = o["pairs"]!!.jsonObject.entries
                .associate { (k, v) -> k.toInt() to v.jsonPrimitive.int }

            val wantOff = o["offsets"]!!.jsonArray.map { it.jsonPrimitive.double }
            val gotOff = offsets(bit, dit, pairs)
            if (gotOff.size != wantOff.size ||
                gotOff.indices.any { Math.abs(gotOff[it] - wantOff[it]) > 1e-9 }) {
                faults.add("$why offsets: ${gotOff.size} vs ${wantOff.size}")
            }

            val wantWander = (o["wander"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
            val gotWander = wander(bit, dit, pairs)
            if (wantWander == null) {
                if (gotWander != null) faults.add("$why wander: wanted none, got $gotWander")
            } else {
                wandered++
                if (gotWander == null || Math.abs(gotWander - wantWander) > 1e-9) {
                    faults.add("$why wander: wanted $wantWander, got $gotWander")
                }
            }

            val wantDrift = o["drift"]!!.jsonObject.entries
                .associate { (k, v) -> k.toInt() to v.jsonPrimitive.double }
            val gotDrift = drift(bit, dit, pairs)
            if (gotDrift.keys != wantDrift.keys) {
                faults.add("$why drift: ${gotDrift.size} line(s), wanted ${wantDrift.size}")
            } else {
                val off = wantDrift.keys.firstOrNull {
                    Math.abs(gotDrift[it]!! - wantDrift[it]!!) > 1e-9
                }
                if (off != null) {
                    faults.add("$why drift[$off]: wanted ${wantDrift[off]}, got ${gotDrift[off]}")
                }
            }
        }
        println("  drift: ${rows.size} pair(s), $wandered measurable, ${faults.size} fault(s)")
        faults.take(8).forEach { println("    $it") }
        assertEquals(0, faults.size, "the measurements disagree with the desktop")
    }

    @Test
    fun decidesTheSameWayWhichDonorIsSteadier() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        var swaps = 0
        for (row in g["steadier"]!!.jsonArray) {
            val o = row.jsonObject
            fun opt(a: JsonArray, i: Int) =
                (a[i] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
            val mine = o["mine"]!!.jsonArray
            val theirs = o["theirs"]!!.jsonArray
            val got = steadier(opt(mine, 0) to (opt(mine, 1) ?: 0.0),
                               opt(theirs, 0) to opt(theirs, 1))
            val want = o["steadier"]!!.jsonPrimitive.boolean
            if (want) swaps++
            if (got != want) faults.add("mine=$mine theirs=$theirs: wanted $want")
        }
        println("  steadier: ${faults.size} fault(s), $swaps case(s) that swap")
        faults.take(8).forEach { println("    $it") }
        assertEquals(0, faults.size, "the swap rule disagrees with the desktop")
        assertTrue(swaps > 0, "no case swaps -- the rule is untested")
    }

    @Test
    fun readsATimeOntoTheOtherClockTheSameWay() {
        val g = goldens() ?: return
        val o = g["between"]!!.jsonObject
        val anchors = o["anchors"]!!.jsonArray.map {
            val p = it.jsonArray
            p[0].jsonPrimitive.double to p[1].jsonPrimitive.double
        }
        val faults = mutableListOf<String>()
        for (row in o["asked"]!!.jsonArray) {
            val q = row.jsonObject
            val t = q["t"]!!.jsonPrimitive.double
            val want = q["at"]!!.jsonPrimitive.double
            val got = between(anchors, t)
            if (Math.abs(got - want) > 1e-9) faults.add("t=$t: wanted $want, got $got")
        }
        println("  between: ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size, "reading a time onto the donor's clock differs")
    }
}
