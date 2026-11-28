package lyrics.document

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The model against the desktop's own answers, document by document.
 *
 * Not only the shape: the things derived from it too -- where a word ends,
 * what a group's text reads as, when a line sounds -- because those are the
 * answers a port gets subtly wrong while looking right.
 */
class ModelTest {

    @Test
    fun fromBodyMatchesTheDesktop() {
        if (Goldens.skip("model.json")) return
        val rows = Goldens.load("model.json")

        var files = 0
        var lines = 0
        val faults = mutableListOf<String>()

        for (row in rows) {
            val o = row.jsonObject
            val file = o["file"]!!.jsonPrimitive.content
            val body = o["body"] as? JsonObject ?: continue
            val want = o["doc"]!!.jsonObject
            val got = fromBody(body)
            files++

            val wantLines = want["lines"]!!.jsonArray
            if (wantLines.size != got.lines.size) {
                faults.add("$file: ${wantLines.size} lines wanted, ${got.lines.size} got")
                continue
            }
            check(file, "timed_lines", want["timed_lines"]!!.jsonPrimitive.int,
                got.timedLines(), faults)
            check(file, "duration", want["duration"]!!.jsonPrimitive.double,
                got.duration(), faults)

            for ((i, w) in wantLines.withIndex()) {
                lines++
                val wl = w.jsonObject
                val gl = got.lines[i]
                val at = "$file line $i"
                check(at, "agent", wl["agent"]!!.jsonPrimitive.content, gl.agent, faults)
                check(at, "text", wl["text"]!!.jsonPrimitive.content, gl.text(), faults)
                check(at, "timed", wl["timed"]!!.jsonPrimitive.boolean, gl.timed, faults)
                checkSpan(at, "span", wl["span"]!!.jsonArray, gl.span(), faults)
                checkGroup("$at lead", wl["lead"]!!.jsonObject, gl.lead, faults)
                val wbg = wl["bg"]!!.jsonArray
                if (wbg.size != gl.bg.size) {
                    faults.add("$at: ${wbg.size} backing runs wanted, ${gl.bg.size} got")
                } else {
                    for ((k, wg) in wbg.withIndex()) {
                        checkGroup("$at bg $k", wg.jsonObject, gl.bg[k], faults)
                    }
                }
                if (faults.size > 30) break
            }
            if (faults.size > 30) break
        }

        println("  model: $files document(s), $lines line(s), ${faults.size} fault(s)")
        faults.take(20).forEach { println("    $it") }
        assertEquals(0, faults.size, "the model disagrees with the desktop")
    }

    private fun checkGroup(at: String, want: JsonObject, got: Group,
                           faults: MutableList<String>) {
        check(at, "text", want["text"]!!.jsonPrimitive.content, got.text(), faults)
        check(at, "lead_in", want["lead_in"]!!.jsonPrimitive.boolean, got.leadIn, faults)
        checkSpan(at, "span", want["span"]!!.jsonArray, got.span(), faults)

        val wantWords = want["words"]!!.jsonArray.map { w ->
            w.jsonArray.map { it.jsonPrimitive.int }
        }
        if (wantWords != got.words()) {
            faults.add("$at words: wanted $wantWords, got ${got.words()}")
        }

        val ws = want["syls"]!!.jsonArray
        if (ws.size != got.syls.size) {
            faults.add("$at: ${ws.size} syllables wanted, ${got.syls.size} got")
            return
        }
        for ((i, w) in ws.withIndex()) {
            val wo = w.jsonObject
            val g = got.syls[i]
            check("$at syl $i", "text", wo["text"]!!.jsonPrimitive.content, g.text, faults)
            check("$at syl $i", "part", wo["part"]!!.jsonPrimitive.boolean, g.part, faults)
            checkTime("$at syl $i", "start", wo["start"]!!, g.start, faults)
            checkTime("$at syl $i", "end", wo["end"]!!, g.end, faults)
        }
    }

    private fun checkSpan(at: String, what: String, want: JsonArray,
                          got: Pair<Double?, Double?>, faults: MutableList<String>) {
        checkTime(at, "$what lo", want[0], got.first, faults)
        checkTime(at, "$what hi", want[1], got.second, faults)
    }

    private fun checkTime(at: String, what: String, want: JsonElement, got: Double?,
                          faults: MutableList<String>) {
        val w = (want as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
        if (w == null && got == null) return
        // Times are seconds written as decimals on both sides; a difference
        // below a microsecond is the JSON, not the port.
        if (w == null || got == null || Math.abs(w - got) > 1e-6) {
            faults.add("$at $what: wanted $w, got $got")
        }
    }

    private fun <T> check(at: String, what: String, want: T, got: T,
                          faults: MutableList<String>) {
        if (want is Double && got is Double) {
            if (Math.abs(want - got) > 1e-6) faults.add("$at $what: wanted $want, got $got")
            return
        }
        if (want != got) faults.add("$at $what: wanted $want, got $got")
    }
}
