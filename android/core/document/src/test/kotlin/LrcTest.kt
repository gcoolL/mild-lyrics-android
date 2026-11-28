package lyrics.document

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** The LRC reader against the desktop, over every document in the corpus. */
class LrcTest {

    @Test
    fun parseLrcMatchesTheDesktop() {
        if (Goldens.skip("parse_lrc.json")) return
        val rows = Goldens.load("parse_lrc.json")
        val faults = mutableListOf<String>()
        var read = 0

        for (row in rows) {
            val o = row.jsonObject
            val name = "${o["file"]!!.jsonPrimitive.content} (${o["from"]!!.jsonPrimitive.content})"
            val text = o["text"]!!.jsonPrimitive.content
            val want = o["doc"]
            val got = parseLrc(text)
            read++
            if (want is JsonNull) {
                if (got != null) faults.add("$name: the desktop refused it, this did not")
                continue
            }
            if (got == null) { faults.add("$name: did not parse"); continue }
            diff(name, want!!, got, faults)
            if (faults.size > 30) break
        }
        println("  parse_lrc: $read reading(s), ${faults.size} fault(s)")
        faults.take(15).forEach { println("    $it") }
        assertEquals(0, faults.size, "the LRC reader disagrees with the desktop")
    }

    private fun diff(at: String, want: JsonElement, got: JsonElement,
                     faults: MutableList<String>) {
        if (faults.size > 30) return
        when {
            want is JsonObject && got is JsonObject ->
                for (k in want.keys + got.keys) {
                    val a = want[k]; val b = got[k]
                    if (a == null) { faults.add("$at: extra '$k'"); continue }
                    if (b == null) { faults.add("$at: missing '$k'"); continue }
                    diff("$at.$k", a, b, faults)
                }
            want is JsonArray && got is JsonArray -> {
                if (want.size != got.size) {
                    faults.add("$at: ${want.size} entries wanted, ${got.size} got"); return
                }
                for (i in want.indices) diff("$at[$i]", want[i], got[i], faults)
            }
            want is JsonPrimitive && got is JsonPrimitive -> {
                val a = want.doubleOrNull; val b = got.doubleOrNull
                if (a != null && b != null) {
                    if (Math.abs(a - b) > 1e-6) faults.add("$at: wanted $a, got $b")
                } else if (want.content != got.content) {
                    faults.add("$at: wanted ${want.content.take(60)}, got ${got.content.take(60)}")
                }
            }
            else -> faults.add("$at: shape differs")
        }
    }
}
