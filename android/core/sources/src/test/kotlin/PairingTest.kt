package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The pairing layer against the desktop.
 *
 * Both halves matter. A pairing that differs attaches somebody's timings to
 * the wrong words, which draws a document that looks entirely fine. A REFUSAL
 * that differs is worse: that is the check deciding whether the donor is about
 * this recording at all.
 */
class PairingTest {

    @Test
    fun pairsAndRefusesTheSameWayAsTheDesktop() {
        if (Goldens.skip("pairing.json")) return
        val rows = Goldens.load("pairing.json")
        assertTrue(rows.isNotEmpty(), "no pairing cases")

        val faults = mutableListOf<String>()
        var refused = 0
        var paired = 0
        for (row in rows) {
            val o = row.jsonObject
            val why = o["case"]!!.jsonPrimitive.content
            val bit = items(payload(o["base"]!!.jsonObject))
            val dit = items(payload(o["donor"]!!.jsonObject))
            val got = pair(bit, dit)
            val want = o["pairs"]

            if (want is JsonNull) {
                refused++
                if (got != null) {
                    faults.add("$why: the desktop called this another recording, " +
                        "this paired ${got.size} line(s)")
                }
                continue
            }
            paired++
            if (got == null) {
                faults.add("$why: the desktop paired, this refused")
                continue
            }
            val wantMap = want!!.jsonObject.entries
                .associate { (k, v) -> k.toInt() to v.jsonPrimitive.int }
            if (got != wantMap) {
                val missing = wantMap.keys - got.keys
                val extra = got.keys - wantMap.keys
                val moved = wantMap.keys.intersect(got.keys).filter { wantMap[it] != got[it] }
                faults.add("$why: ${missing.size} missing, ${extra.size} extra, " +
                    "${moved.size} pointing elsewhere")
            }

            // ...and the two passes over the top of it.
            val wantTimely = o["timely"]!!.jsonObject.entries
                .associate { (k, v) -> k.toInt() to v.jsonPrimitive.int }
            val gotTimely = timely(wantMap, bit, dit)
            if (gotTimely != wantTimely) {
                faults.add("$why timely: dropped ${wantMap.size - gotTimely.size} " +
                    "where the desktop dropped ${wantMap.size - wantTimely.size}")
            }
            val wantCoherent = o["coherent"]!!.jsonPrimitive.boolean
            if (coherent(wantMap, bit, dit) != wantCoherent) {
                faults.add("$why coherent: wanted $wantCoherent")
            }
        }
        println("  pairing: ${rows.size} case(s), $paired paired, $refused refused, " +
            "${faults.size} fault(s)")
        faults.take(10).forEach { println("    $it") }
        assertEquals(0, faults.size, "the pairing disagrees with the desktop")
        assertTrue(refused > 0, "no case was refused -- the same-song test is untested")
    }

    /** SequenceMatcher's blocks are what the pairing is built out of. */
    @Test
    fun matchingBlocksAgreeWithPython() {
        // difflib on "abxcd" / "abycd" gives (0,0,2), (3,3,2), then the
        // sentinel -- two blocks, not one fuzzy run.
        val got = SeqMatch("abxcd".toList(), "abycd".toList()).matchingBlocks()
        assertEquals(listOf(Triple(0, 0, 2), Triple(3, 3, 2), Triple(5, 5, 0)), got)
        assertEquals(4.0 * 2 / 10, seqRatio("abxcd", "abycd"), 1e-9)
        // Adjacent blocks are joined before they are handed back.
        assertEquals(listOf(Triple(0, 0, 4), Triple(4, 4, 0)),
            SeqMatch("abcd".toList(), "abcd".toList()).matchingBlocks())
    }
}
