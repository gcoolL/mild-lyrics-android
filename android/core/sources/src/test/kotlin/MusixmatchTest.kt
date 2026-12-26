package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Musixmatch against what Musixmatch actually sent.
 *
 * The token is the awkward part: the desktop had one on disk when the tape was
 * made, so the exchange holds no `token.get`. A store primed with that same
 * token keeps the port asking the same question.
 */
class MusixmatchTest {

    @Test
    fun readsTheRealAnswersTheSameWay() {
        if (Live.skip("mxm")) return
        val rows = Live.rows("mxm")
        // The desktop dropped Musixmatch on 2026-11-14, and a tape made since holds none.
        if (rows.isEmpty()) return

        val faults = mutableListOf<String>()
        var answered = 0
        for (row in rows) {
            val title = Live.track(row).title
            val tape = Live.Tape(row)
            val store = primed(row)
            val tid = row["tid"]!!.jsonPrimitive.content
            val got = fromMusixmatch(tid, Live.track(row), tape, store)
            val want = row["doc"]

            if (tape.missed.isNotEmpty()) {
                faults.add("$title: asked ${tape.missed.size} URL(s) the desktop did not, " +
                    "first ${tape.missed.first().take(130)}")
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
            if (got != want) {
                val a = ((want as JsonObject)["Content"] ?: want["Lines"])!!.jsonArray
                val b = (got["Content"] ?: got["Lines"])!!.jsonArray
                if (a.size != b.size) faults.add("$title: ${b.size} lines, the desktop got ${a.size}")
                else {
                    val at = a.indices.firstOrNull { a[it] != b[it] }
                    faults.add("$title: documents differ" + if (at != null)
                        " at line $at:\n      wanted ${a[at].toString().take(160)}" +
                        "\n      got    ${b[at].toString().take(160)}"
                    else ", in the envelope: wanted ${want.keys} got ${got.keys}")
                }
            }
        }
        println("  mxm: ${rows.size} track(s), $answered answered, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "Musixmatch disagrees with the desktop on real data")
    }

    /** The token the taped URLs were asked with, read back out of them. */
    private fun primed(row: JsonObject): Store {
        val store = MemoryStore()
        val url = row["exchange"]!!.jsonObject.keys.firstOrNull { "usertoken=" in it }
        val token = url?.substringAfter("usertoken=")?.substringBefore("&") ?: ""
        if (token.isNotEmpty()) {
            store.write("musixmatch-token.json",
                buildJsonObject { put("token", token); put("at", 0.0) }.toString())
        }
        return store
    }
}
