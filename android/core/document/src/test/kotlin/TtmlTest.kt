package lyrics.document

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The TTML reader against 59 hand-timed documents the desktop has answered for.
 *
 * Compared structurally rather than as text: both sides write the same
 * document, but a `1.0` and a `1` are the same second, and key order is not
 * part of the shape.
 */
class TtmlTest {

    @Test
    fun parseTtmlMatchesTheDesktop() {
        if (Goldens.skip("parse_ttml.json")) return
        val rows = Goldens.load("parse_ttml.json")
        val repo = File("../../..").canonicalFile

        var read = 0
        var skipped = 0
        val faults = mutableListOf<String>()

        for (row in rows) {
            val o = row.jsonObject
            val name = o["file"]!!.jsonPrimitive.content
            val file = File(repo, name)
            if (!file.isFile) { skipped++; continue }
            val want = o["doc"]
            val got = parseTtml(file.readText())
            read++

            if (want is JsonNull || want == null) {
                if (got != null) faults.add("$name: the desktop refused it, this did not")
                continue
            }
            if (got == null) { faults.add("$name: did not parse"); continue }
            diff(name, want, got, faults)
            if (faults.size > 40) break
        }

        println("  parse_ttml: $read document(s) read" +
            (if (skipped > 0) ", $skipped not on disk" else "") +
            ", ${faults.size} fault(s)")
        faults.take(25).forEach { println("    $it") }
        assertEquals(0, faults.size, "the TTML reader disagrees with the desktop")
    }

    private fun diff(at: String, want: JsonElement, got: JsonElement,
                     faults: MutableList<String>) {
        if (faults.size > 40) return
        when {
            want is JsonObject && got is JsonObject -> {
                for (k in want.keys + got.keys) {
                    val a = want[k]
                    val b = got[k]
                    if (a == null) { faults.add("$at: extra key '$k' = ${short(b)}"); continue }
                    if (b == null) { faults.add("$at: missing key '$k' = ${short(a)}"); continue }
                    diff("$at.$k", a, b, faults)
                }
            }
            want is JsonArray && got is JsonArray -> {
                if (want.size != got.size) {
                    faults.add("$at: ${want.size} entries wanted, ${got.size} got")
                    return
                }
                for (i in want.indices) diff("$at[$i]", want[i], got[i], faults)
            }
            want is JsonPrimitive && got is JsonPrimitive -> {
                val a = want.doubleOrNull
                val b = got.doubleOrNull
                if (a != null && b != null) {
                    // Seconds on both sides; a difference below a microsecond
                    // is how the number was written, not what it means.
                    if (Math.abs(a - b) > 1e-6) faults.add("$at: wanted $a, got $b")
                } else if (want.content != got.content) {
                    faults.add("$at: wanted ${short(want)}, got ${short(got)}")
                }
            }
            else -> faults.add("$at: wanted ${short(want)}, got ${short(got)}")
        }
    }

    private fun short(e: JsonElement?): String {
        val s = e?.toString() ?: "absent"
        return if (s.length > 90) s.take(90) + "..." else s
    }

    @Test
    fun amllMakerLinksToTheirGithub() {
        val xml = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:amll="http://www.example.com/ns/amll"><head><metadata>""" +
            """<amll:meta key="ttmlAuthorGithub" value="123"/><amll:meta key="ttmlAuthorGithubLogin" value="some-one"/>""" +
            """</metadata></head><body><div><p begin="0.0" end="1.0">Hello</p></div></body></tt>"""
        val doc = parseTtml(xml)!!
        kotlin.test.assertEquals("some-one", (doc["_maker"] as kotlinx.serialization.json.JsonPrimitive).content)
        kotlin.test.assertEquals("https://github.com/some-one", (doc["_maker_url"] as kotlinx.serialization.json.JsonPrimitive).content)
    }
}
