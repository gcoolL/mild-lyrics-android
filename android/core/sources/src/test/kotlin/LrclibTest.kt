package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which record LRCLIB's answers get narrowed to, against the desktop.
 *
 * No request is made on either side: the fixture carries the answers a server
 * would have given, and both implementations choose from the same table. What
 * is compared is the CHOOSING, which is where the judgement is.
 */
class LrclibTest {

    /** Answers a server would have given, keyed the way the provider asks. */
    private class Canned(val answers: JsonObject) : Http {
        val asked = mutableListOf<String>()
        override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
            asked.add(url)
            val key = when {
                "/api/get" in url -> "get"
                "/api/search" in url -> "search"
                else -> return null
            }
            val got = answers[key] ?: return null
            return got.toString().toByteArray()
        }
    }

    @Test
    fun narrowsToTheSameRecordAsTheDesktop() {
        if (Goldens.skip("lrclib.json")) return
        val rows = Goldens.load("lrclib.json")
        val faults = mutableListOf<String>()
        var answered = 0

        for (row in rows) {
            val o = row.jsonObject
            val why = o["why"]!!.jsonPrimitive.content
            val m = o["meta"]!!.jsonObject
            val meta = Track(
                title = m["title"]!!.jsonPrimitive.content,
                artist = m["artist"]!!.jsonPrimitive.content,
                album = (m["album"] as? JsonPrimitive)?.content ?: "",
                length = m["length"]!!.jsonPrimitive.double,
            )
            val http = Canned(o["answers"]!!.jsonObject)
            val got = fromLrclib(meta, http)
            val want = o["doc"]

            if (want is JsonNull) {
                if (got != null) faults.add("$why: the desktop refused, this answered")
                continue
            }
            answered++
            if (got == null) { faults.add("$why: the desktop answered, this refused"); continue }
            if (got != want) {
                faults.add("$why:\n      wanted ${want.toString().take(150)}" +
                    "\n      got    ${got.toString().take(150)}")
            }
            // How many requests it took is part of the behaviour: the exact
            // door answering means the search is never asked.
            val wantAsked = o["asked"]!!.jsonArray.size
            if (http.asked.size != wantAsked) {
                faults.add("$why: made ${http.asked.size} request(s), the desktop made $wantAsked")
            }
        }

        println("  lrclib: ${rows.size} case(s), $answered answered, ${faults.size} fault(s)")
        faults.take(8).forEach { println("    $it") }
        assertEquals(0, faults.size, "LRCLIB selection disagrees with the desktop")
        assertTrue(answered > 0, "no case answered -- the provider is not being exercised")
    }

    @Test
    fun asksNothingWithoutABylineToAskAbout() {
        val http = Canned(buildJsonObject { })
        assertEquals(null, fromLrclib(Track("Clocks", ""), http))
        assertEquals(0, http.asked.size, "a request was made with no artist to match on")
    }
}
