package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Our words re-cut along a donor's syllable boundaries, against the desktop.
 *
 * Every character that comes out must be ours; only the cut points are
 * borrowed. The refusals matter too -- a donor spelling a different line is
 * meant to be turned away rather than cut along.
 */
class RelayTest {

    @Test
    fun cutsTheSameWayAsTheDesktop() {
        if (Goldens.skip("relay.json")) return
        val rows = Goldens.load("relay.json")
        assertTrue(rows.isNotEmpty(), "no relay cases")

        val faults = mutableListOf<String>()
        var cut = 0
        var refused = 0
        for (row in rows) {
            val o = row.jsonObject
            val why = o["why"]!!.jsonPrimitive.content
            val text = o["text"]!!.jsonPrimitive.content
            val syls = o["syls"]!!.jsonArray.map { it.jsonObject }
            val floor = (o["floor"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
            val got = if (floor == null) relay(text, syls) else relay(text, syls, floor)
            val want = o["out"]

            if (want is JsonNull) {
                refused++
                if (got != null) faults.add("$why: the desktop refused, this cut ${got.size}")
                continue
            }
            cut++
            if (got == null) { faults.add("$why: the desktop cut, this refused"); continue }
            val wantPieces = want!!.jsonArray.map { it.jsonObject }
            if (got.size != wantPieces.size) {
                faults.add("$why: ${got.size} piece(s), the desktop made ${wantPieces.size}")
                continue
            }
            for (i in wantPieces.indices) {
                val w = wantPieces[i]
                val g = got[i]
                if (w.textOf("Text") != g.text) {
                    faults.add("$why [$i] text: wanted \"${w.textOf("Text")}\", got \"${g.text}\"")
                } else if (Math.abs(w.numOf("StartTime") - g.start) > 1e-9 ||
                           Math.abs(w.numOf("EndTime") - g.end) > 1e-9) {
                    faults.add("$why [$i] times: wanted ${w.numOf("StartTime")}-${w.numOf("EndTime")}," +
                        " got ${g.start}-${g.end}")
                } else if (w.flagOf("IsPartOfWord") != g.part) {
                    faults.add("$why [$i] part: wanted ${w.flagOf("IsPartOfWord")}")
                } else if (w.flagOf("Guess") != g.guess) {
                    faults.add("$why [$i] guess: wanted ${w.flagOf("Guess")}")
                }
                if (faults.size > 12) break
            }
            if (faults.size > 12) break
        }
        println("  relay: ${rows.size} line(s), $cut re-cut, $refused refused, " +
            "${faults.size} fault(s)")
        faults.take(10).forEach { println("    $it") }
        assertEquals(0, faults.size, "the re-cut disagrees with the desktop")
        assertTrue(refused > 0, "nothing was refused -- the floor is untested")
    }

    /** Only the timing is borrowed; the words stay ours. */
    @Test
    fun theWordsThatComeOutAreOurs() {
        val syls = listOf(
            buildJsonObject { put("Text", "nothin "); put("StartTime", 1.0); put("EndTime", 1.5) },
            buildJsonObject { put("Text", "left"); put("StartTime", 1.5); put("EndTime", 2.0) })
        val got = relay("nothing left", syls)
        assertTrue(got != null, "a one-letter difference was refused")
        assertEquals("nothing left", got!!.joinToString("") {
            if (it.part) it.text else it.text + " "
        }.trim())
    }
}
