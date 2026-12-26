package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * QQ against what QQ actually sent.
 *
 * The interesting part is the QRC envelope: hex, three DES passes with three
 * keys, then zlib. The desktop hand-rolls the cipher because Python has none;
 * this uses the platform's, and whether that is the same cipher is exactly
 * what a real payload answers.
 */
class QqTest {

    @Test
    fun readsTheRealAnswersTheSameWay() {
        if (Live.skip("qq")) return
        val rows = Live.rows("qq")
        assertTrue(rows.isNotEmpty(), "no qq rows in the tape")

        val faults = mutableListOf<String>()
        var answered = 0
        for (row in rows) {
            val title = Live.track(row).title
            val tape = Live.Tape(row)
            qqRested()  // a search that failed on one tape must not rest on the next
            val got = fromQq(Live.track(row), tape)
            val want = row["doc"]

            if (tape.missed.isNotEmpty()) {
                faults.add("$title: asked ${tape.missed.size} URL(s) the desktop did not")
            }
            if (want is JsonNull) {
                if (got != null) faults.add("$title: the desktop found nothing, this found something")
                continue
            }
            answered++
            if (got == null) {
                faults.add("$title: the desktop found ${row["lines"]} lines, this found none " +
                    "-- if every track says this, the QRC did not decrypt")
                continue
            }
            val wantLines = row["lines"]!!.jsonPrimitive.int
            val gotLines = (got["Content"] as? JsonArray)?.size ?: 0
            if (gotLines != wantLines) {
                faults.add("$title: $gotLines lines, the desktop got $wantLines")
                continue
            }
            if (got != want) {
                val a = (want as JsonObject)["Content"]!!.jsonArray
                val b = got["Content"]!!.jsonArray
                val at = a.indices.firstOrNull { a[it] != b[it] }
                faults.add("$title: documents differ" + if (at != null)
                    ", first at line $at:\n      wanted ${a[at].toString().take(160)}" +
                    "\n      got    ${b[at].toString().take(160)}" else "")
            }
        }
        println("  qq: ${rows.size} track(s), $answered answered, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "QQ disagrees with the desktop on real data")
    }
}
