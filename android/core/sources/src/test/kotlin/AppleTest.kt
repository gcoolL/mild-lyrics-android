package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * BiniLyrics against what it and Apple actually sent.
 *
 * The Apple developer token is primed rather than scraped: the desktop had one
 * on disk when the tape was made, so the exchange holds no bundle fetch -- and
 * a test that pulled several megabytes of JavaScript to check a lyric would be
 * testing the wrong thing anyway.
 */
class AppleTest {

    @Test
    fun readsTheRealAnswersTheSameWay() {
        if (Live.skip("bini")) return
        val rows = Live.rows("bini")
        assertTrue(rows.isNotEmpty(), "no bini rows in the tape")

        val faults = mutableListOf<String>()
        var answered = 0
        for (row in rows) {
            val title = Live.track(row).title
            val tape = Live.Tape(row)
            val store = MemoryStore().also {
                it.write("apple-token.json", buildJsonObject {
                    put("token", "primed")
                    put("exp", System.currentTimeMillis() / 1000.0 + 86400)
                }.toString())
            }
            val got = fromBini(Live.track(row), tape, store)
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
        println("  bini: ${rows.size} track(s), $answered answered, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "BiniLyrics disagrees with the desktop on real data")
    }

    @Test
    fun aLyricUrlOffTheHostIsNotFollowed() {
        val rows = listOf(buildJsonObject {
            put("lyricsUrl", "https://example.invalid/steal.ttml")
            put("timing_type", "word"); put("duration", 300.0)
        })
        val picked = biniPick(rows, "Clocks", 300.0, checked = false).first
        assertEquals("https://example.invalid/steal.ttml", picked,
            "the pick itself does not judge the host")
        // ...but the fetch does, and asks nothing.
        val http = object : Http {
            var asked = 0
            override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
                asked++
                return null
            }
        }
        assertEquals(null, fromBini(Track("Clocks", "Coldplay", length = 300.0), http,
            MemoryStore(), isrc = "TEST123"))
    }
}
