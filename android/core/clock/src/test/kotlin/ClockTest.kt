package lyrics.clock

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The clock against the desktop's own answers, reading by reading.
 *
 * Each trace isolates one behaviour -- steady playback, a seek either way, a
 * disagreement small enough to ease rather than jump, a player that rounds its
 * position to the second, a reading that stops changing, a resume, a new
 * track, and a clock that has only just been built. The probes inside each
 * step ask where the clock says the song is at four points between this
 * reading and the next, which is what the window does sixty times a second.
 */
class ClockTest {

    @Test
    fun tracesMatchTheDesktop() {
        if (Goldens.skip("traces.json")) return
        val traces = Goldens.load("traces.json")

        var readings = 0
        var probes = 0
        val faults = mutableListOf<String>()

        for (t in traces) {
            val trace = t.jsonObject
            val name = trace["trace"]!!.jsonPrimitive.content
            val steps = trace["steps"]!!.jsonArray

            // The clock this test drives, not the wall's.
            var stamp = 0.0
            val clock = Clock(now = { stamp })

            for (s in steps) {
                val step = s.jsonObject
                val at = step["at"]!!.jsonPrimitive.double
                val gave = step["gave"]!!.jsonObject

                stamp = at
                clock.apply(reading(gave), wantVol = true, pinPause = false)
                readings++

                val wantTid = step["tid"].let {
                    if (it == null || it is JsonNull) null else it.jsonPrimitive.content
                }
                if (clock.tid != wantTid) faults.add("$name@$at tid: wanted $wantTid, got ${clock.tid}")
                val wantStatus = step["status"]!!.jsonPrimitive.content
                if (clock.status != wantStatus) {
                    faults.add("$name@$at status: wanted $wantStatus, got ${clock.status}")
                }

                for ((key, want) in step["position"]!!.jsonObject) {
                    val ahead = key.removePrefix("+").toDouble()
                    stamp = at + ahead
                    val got = clock.position()
                    val w = want.jsonPrimitive.double
                    probes++
                    // The goldens are written rounded to six places; anything
                    // inside that is the JSON, not the arithmetic.
                    if (kotlin.math.abs(got - w) > 2e-6) {
                        faults.add("$name@$at $key: wanted $w, got ${"%.6f".format(got)}")
                    }
                }
                stamp = at
            }
        }

        println("  clock: ${traces.size} trace(s), $readings reading(s), " +
            "$probes probe(s), ${faults.size} fault(s)")
        faults.take(20).forEach { println("    $it") }
        assertEquals(0, faults.size, "the clock disagrees with the desktop")
    }

    private fun reading(o: JsonObject): Reading {
        val m = o["meta"]!!.jsonObject
        fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
        return Reading(
            tid = (o["tid"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
            status = o.s("status"),
            pos = o.d("pos"),
            at = o.d("at"),
            volume = (o["volume"] as? JsonPrimitive)?.doubleOrNull,
            who = o.s("who"),
            grain = o.d("grain"),
            kind = o.s("kind"),
            source = o.s("source"),
            meta = Meta(
                title = m.s("title"), artist = m.s("artist"), album = m.s("album"),
                art = m.s("art"), length = m.d("length"), url = m.s("url"),
            ),
        )
    }
}
