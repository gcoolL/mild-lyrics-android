package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val LINK_KEYS = setOf("_maker_url", "_maker_id", "_maker_avatar", "_unison_song")

/** Unison against what Unison actually sent. */
class UnisonTest {

    @Test
    fun readsTheRealAnswersTheSameWay() {
        if (Live.skip("unison")) return
        val rows = Live.rows("unison")
        assertTrue(rows.isNotEmpty(), "no unison rows in the tape")

        val faults = mutableListOf<String>()
        var answered = 0
        var refused = 0
        for (row in rows) {
            val title = Live.track(row).title
            val tape = Live.Tape(row)
            val want = row["doc"]
            // The submitter's page, id and picture and the song's page are
            // links for the credits; a tape recorded before the desktop kept
            // them has none, and that is not a disagreement about the lyrics.
            val got = fromUnison(Live.track(row), tape)?.let { d ->
                val had = (want as? JsonObject)?.keys.orEmpty()
                JsonObject(d.filterKeys { it !in LINK_KEYS || it in had })
            }

            if (tape.missed.isNotEmpty()) {
                faults.add("$title: asked ${tape.missed.size} URL(s) the desktop did not, " +
                    "first ${tape.missed.first().take(110)}")
            }
            if (want is JsonNull) {
                refused++
                if (got != null) faults.add("$title: the desktop found nothing, this found something")
                continue
            }
            answered++
            if (got == null) {
                faults.add("$title: the desktop found ${row["lines"]} lines, this found none")
                continue
            }
            if (got != want) {
                val a = ((want as JsonObject)["Content"] ?: want["Lines"])!!.jsonArray
                val b = (got["Content"] ?: got["Lines"])!!.jsonArray
                if (a.size != b.size) faults.add("$title: ${b.size} lines, the desktop got ${a.size}")
                else {
                    val at = a.indices.firstOrNull { a[it] != b[it] }
                    faults.add("$title: documents differ" + if (at != null)
                        " at line $at:\n      wanted ${a[at].toString().take(150)}" +
                        "\n      got    ${b[at].toString().take(150)}"
                    else ", in the envelope: wanted ${want.keys} got ${got.keys}")
                }
            }
        }
        println("  unison: ${rows.size} track(s), $answered answered, $refused refused, " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "Unison disagrees with the desktop on real data")
    }

    @Test
    fun packagingComesOffATitleButAVersionMarkerDoesNot() {
        assertEquals("Song", plainTitle("Song (feat. Someone)"))
        assertEquals("Song", plainTitle("Song - From Something"))
        assertEquals("Song", plainTitle("Song"))
        // Taking the brackets off here would ask about a different recording.
        assertEquals("Song (Live)", plainTitle("Song (Live)"))
    }
}
