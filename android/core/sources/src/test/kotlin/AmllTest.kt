package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** amll-ttml-db against the desktop, with the network replaced by a table. */
class AmllTest {

    /** Answers keyed by URL fragment, exactly as the fixture records them. */
    private class Canned(private val answers: JsonObject) : Http {
        val asked = mutableListOf<String>()
        override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
            asked.add(url)
            for ((frag, body) in answers) {
                if (frag in url) {
                    val p = body as? JsonPrimitive ?: return body.toString().toByteArray()
                    return p.content.toByteArray()
                }
            }
            return null
        }
    }

    @Test
    fun findsTheSameDocumentAsTheDesktop() {
        if (Goldens.skip("amll.json")) return
        val rows = Goldens.load("amll.json")
        val faults = mutableListOf<String>()
        var answered = 0

        for (row in rows) {
            val o = row.jsonObject
            val why = o["why"]!!.jsonPrimitive.content
            val tid = o["tid"]!!.jsonPrimitive.content
            val m = o["meta"]!!.jsonObject
            val meta = Track(
                title = m["title"]!!.jsonPrimitive.content,
                artist = m["artist"]!!.jsonPrimitive.content,
            )
            amllRested()
            val http = Canned(o["answers"]!!.jsonObject)
            // A fresh store per case: the index is cached once fetched, and
            // sharing one would make the request counts depend on case order.
            val got = fromAmll(tid, meta, http, MemoryStore())
            val want = o["doc"]

            if (want is JsonNull) {
                if (got != null) faults.add("$why: the desktop refused, this answered")
            } else {
                answered++
                when {
                    got == null -> faults.add("$why: the desktop answered, this refused")
                    got != want -> faults.add("$why: document differs")
                }
            }
            val wantAsked = o["asked"]!!.jsonArray.size
            if (http.asked.size != wantAsked) {
                faults.add("$why: made ${http.asked.size} request(s), the desktop made $wantAsked")
            }
        }

        println("  amll: ${rows.size} case(s), $answered answered, ${faults.size} fault(s)")
        faults.take(10).forEach { println("    $it") }
        assertEquals(0, faults.size, "amll disagrees with the desktop")
        assertTrue(answered > 0, "no case answered")
    }

    @Test
    fun aKeptIndexIsNotFetchedAgain() {
        val answers = buildJsonObject {
            put("raw-lyrics-index", "{\"rawLyricFile\":\"a.ttml\"," +
                "\"metadata\":[[\"musicName\",[\"Clocks\"]],[\"artists\",[\"Coldplay\"]]]}")
        }
        val store = MemoryStore()
        val first = Canned(answers)
        amllIndex(first, store)
        assertEquals(1, first.asked.size)

        val second = Canned(answers)
        val again = amllIndex(second, store)
        assertEquals(0, second.asked.size, "the kept index was fetched again")
        assertTrue(again.isNotEmpty(), "the kept index came back empty")
    }
}
