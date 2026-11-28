package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Genius against what Genius actually sent, for three real tracks. */
class GeniusTest {

    @Test
    fun readsTheRealAnswersTheSameWay() {
        if (Live.skip("genius")) return
        val rows = Live.rows("genius")
        assertTrue(rows.isNotEmpty(), "no genius rows in the tape")

        val faults = mutableListOf<String>()
        var answered = 0
        for (row in rows) {
            val title = Live.track(row).title
            val tape = Live.Tape(row)
            val token = tokenFrom(row)
            val got = fromGenius(token, Live.track(row), tape)
            val want = row["doc"]

            if (tape.missed.isNotEmpty()) {
                faults.add("$title: asked ${tape.missed.size} URL(s) the desktop did not, " +
                    "first ${tape.missed.first().take(120)}")
            }
            if (want is JsonNull) {
                if (got != null) faults.add("$title: the desktop found nothing, this found something")
                continue
            }
            answered++
            if (got == null) {
                faults.add("$title: the desktop found ${row["lines"]} lines, this found none")
                continue
            }
            val a = (want as JsonObject)["Content"]!!.jsonArray
            val b = got["Content"]!!.jsonArray
            if (a.size != b.size) {
                faults.add("$title: ${b.size} lines, the desktop got ${a.size}")
                continue
            }
            if (got != want) {
                val at = a.indices.firstOrNull { a[it] != b[it] }
                faults.add("$title: documents differ" + if (at != null)
                    " at line $at:\n      wanted ${a[at].toString().take(170)}" +
                    "\n      got    ${b[at].toString().take(170)}"
                else ", in the envelope: wanted ${want.keys} got ${got.keys}")
            }
        }
        println("  genius: ${rows.size} track(s), $answered answered, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "Genius disagrees with the desktop on real data")
    }

    /**
     * Genius needs the reader's own token and there is no anonymous door.
     *
     * The tape holds the URLs but not the Authorization header, so any
     * non-empty token replays the same requests -- what is being checked here
     * is the choosing and the parsing, not the credential.
     */
    private fun tokenFrom(row: JsonObject) = "replayed"

    @Test
    fun nothingIsAskedWithoutAToken() {
        val http = object : Http {
            var asked = 0
            override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
                asked++; return null
            }
        }
        assertEquals(null, fromGenius("", Track("Clocks", "Coldplay"), http))
        assertEquals(0, http.asked, "a request went out with no token to send")
    }

    /** The similarity thresholds were chosen against Python's own ratio. */
    @Test
    fun theSimilarityIsPythonsNotEditDistance() {
        assertEquals(1.0, ratio("abcd", "abcd"), 1e-9)
        assertEquals(0.0, ratio("abcd", "wxyz"), 1e-9)
        // SequenceMatcher("abcdefg","abcdxfg") -> 6 matches over 14 = 0.857…
        assertEquals(6.0 * 2 / 14, ratio("abcdefg", "abcdxfg"), 1e-9)
    }
}
