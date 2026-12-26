package lyrics.document

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** `toBody` and `asText` against the desktop, plus the text tab's round trip. */
class EditingTest {

    @Test
    fun toBodyAndAsTextMatchTheDesktop() {
        if (Goldens.skip("model.json")) return
        val faults = mutableListOf<String>()
        var n = 0
        for (row in Goldens.load("model.json")) {
            val o = row.jsonObject
            val file = o["file"]!!.jsonPrimitive.content
            val body = o["body"] as? JsonObject ?: continue
            val doc = fromBody(body)
            n++
            o["back"]?.let { want ->
                val diff = jsonDiff(want, toBody(doc), "")
                if (diff != null) faults.add("$file back: $diff")
            }
            o["as_text"]?.let { want ->
                val got = asText(doc)
                if (want.jsonPrimitive.content != got) faults.add("$file as_text differs")
            }
        }
        println("  editing: $n document(s), ${faults.size} fault(s)")
        faults.take(20).forEach { println("    $it") }
        assertEquals(0, faults.size)
    }

    @Test
    fun textRoundTripKeepsVoicesAndBacking() {
        val text = ">(Promise I like it like) Promise I like it like that (yeah)\nplain line"
        val doc = fromText(text)
        assertEquals(2, doc.lines.size)
        assertEquals("v2", doc.lines[0].agent)
        assertEquals(listOf(true, false), doc.lines[0].bg.map { it.leadIn })
        assertEquals(text, asText(doc))
    }

    @Test
    fun bracketRunIsSungLines() {
        val doc = fromText("lead line\n(ooh)\n\n(we sing this)\n(and this too)\n>(and the answer)")
        assertEquals(listOf("lead line", "we sing this", "and this too", "and the answer"),
            doc.lines.map { it.text() })
        assertEquals(1, doc.lines[0].bg.size)              // a lone one is still the line above's ad-lib
        assertEquals("v2", doc.lines[3].agent)
    }

    /** A file read, written and read again, twice, as the editor saves it: its line's reading, and its syllables'. */
    private fun readTwice(said: String, parts: Boolean): Pair<String, List<String>> {
        val lead = Group(listOf(Syl("\u541b", 0.0, 1.0, parts, "kimi"), Syl("\u6b4c", 1.0, 2.0, false, "uta")), false, said)
        var doc = Doc(listOf(Line(lead)), linkedMapOf())
        repeat(2) { doc = fromBody(parseTtml(renderTtml(toBody(doc)))) }
        return doc.lines[0].lead.let { g -> g.roman.ifEmpty { g.romanOfSyls() } to g.syls.map { it.roman } }
    }

    @Test
    fun aLinesOwnReadingKeepsItsSpacesAndCapitals() {
        // One word in the file's cuts, two in its reading: "kimiuta" came back (desktop PR #19).
        assertEquals("kimi uta" to listOf("kimi", "uta"), readTwice("kimi uta", parts = true))
        assertEquals("Kimi uta" to listOf("kimi", "uta"), readTwice("Kimi uta", parts = false))
    }

    @Test
    fun aReadingTheSyllablesSpellIsNotKeptTwice() {
        val lead = Group(listOf(Syl("\u541b", 0.0, 1.0, false, "kimi"), Syl("\u6b4c", 1.0, 2.0, false, "uta")), false, "kimi uta")
        val doc = fromBody(parseTtml(renderTtml(toBody(Doc(listOf(Line(lead)), linkedMapOf())))))
        assertEquals("", doc.lines[0].lead.roman)
    }

    @Test
    fun peelLeavesMiddleBracketsAlone() {
        assertEquals(Triple("a (b) c", emptyList<String>(), emptyList<String>()),
            peelBacking("a (b) c"))
    }

    @Test
    fun timedOnlyDropsUntimed() {
        val doc = Doc(listOf(
            Line(Group(listOf(Syl("a", 1.0, 2.0)))),
            Line(Group(listOf(Syl("b")))),
        ))
        assertEquals(1, timedOnly(doc).lines.size)
    }
}

/** Structural JSON equality where 12 and 12.0 are the same number. */
internal fun jsonDiff(a: JsonElement, b: JsonElement, at: String): String? {
    if (a is JsonObject && b is JsonObject) {
        if (a.keys != b.keys) return "$at keys ${a.keys} vs ${b.keys}"
        for (k in a.keys) jsonDiff(a[k]!!, b[k]!!, "$at.$k")?.let { return it }
        return null
    }
    if (a is JsonArray && b is JsonArray) {
        if (a.size != b.size) return "$at size ${a.size} vs ${b.size}"
        for (i in a.indices) jsonDiff(a[i], b[i], "$at[$i]")?.let { return it }
        return null
    }
    if (a is JsonPrimitive && b is JsonPrimitive) {
        val x = a.doubleOrNull; val y = b.doubleOrNull
        if (!a.isString && !b.isString && x != null && y != null)
            return if (Math.abs(x - y) < 1e-9) null else "$at $x vs $y"
        return if (a.content == b.content && a.isString == b.isString) null else "$at $a vs $b"
    }
    return if (a == b) null else "$at $a vs $b"
}
