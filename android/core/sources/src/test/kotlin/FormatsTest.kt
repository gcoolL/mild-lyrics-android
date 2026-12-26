package lyrics.sources

import kotlinx.serialization.json.*
import java.util.Base64
import kotlin.test.*

/** Lyric files in every format, read and written as the desktop reads and writes them. */
class FormatsTest {
    /** Where two documents differ, numbers to a microsecond; null where they do not. */
    private fun apart(a: JsonElement?, b: JsonElement?, at: String = ""): String? {
        if (a is JsonObject && b is JsonObject) return (a.keys + b.keys).firstNotNullOfOrNull { apart(a[it], b[it], "$at.$it") }
        if (a is JsonArray && b is JsonArray) return if (a.size != b.size) "$at: ${a.size} long, not ${b.size}"
            else a.indices.firstNotNullOfOrNull { apart(a[it], b[it], "$at[$it]") }
        if (a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString) {
            val x = a.doubleOrNull; val y = b.doubleOrNull
            if (x != null && y != null) return if (Math.abs(x - y) < 1e-6) null else "$at: $x, not $y"
        }
        return if ((a ?: JsonNull) == (b ?: JsonNull)) null else "$at: ${a.toString().take(80)}, not ${b.toString().take(80)}"
    }

    @Test fun everyFormatReadsAsOnTheDesktop() {
        if (Goldens.skip("formats.json")) return
        val all = Goldens.load("formats.json")[0].jsonObject
        val off = mutableListOf<String>()
        for (r in all["reads"]!!.jsonArray) {
            val raw = Base64.getDecoder().decode(r.str("raw"))
            if (r.str("kind").isNotEmpty()) assertEquals(r.str("kind"), Formats.kind(raw.decodeToString().removePrefix("\ufeff"), r.str("suffix")), r.str("name"))
            apart(Formats.read(raw, r.str("suffix")), r.jsonObject["doc"])?.let { off += "${r.str("name")} $it" }
        }
        var n = 0
        for ((i, w) in all["writes"]!!.jsonArray.withIndex()) for ((fmt, want) in w.jsonObject["out"]!!.jsonObject) {
            n++
            val (text, left) = Formats.write(w.jsonObject["doc"]!!.jsonObject, fmt, w.jsonObject["parens"]!!.jsonPrimitive.boolean)
            val said = want.jsonArray[0].jsonPrimitive.content
            if (text != said) {
                val a = text.lines(); val b = said.lines()
                val k = a.indices.firstOrNull { a[it] != b.getOrNull(it) } ?: a.size
                off += "document $i as $fmt, line $k: ${a.getOrNull(k)}\n   wanted ${b.getOrNull(k)}"
            }
            assertEquals(want.jsonArray[1].jsonObject["lines"]!!.jsonPrimitive.int to want.jsonArray[1].jsonObject["adlibs"]!!.jsonPrimitive.int,
                         left.lines to left.adlibs, "document $i as $fmt")
            val end = Formats.all.first { it.key == fmt }.suffix
            apart(Formats.read(said.toByteArray(), end), w.jsonObject["back"]!!.jsonObject[fmt])?.let { off += "document $i back from $fmt $it" }
        }
        assertTrue(off.isEmpty(), "${off.size} apart\n" + off.take(8).joinToString("\n"))
        println("  ${all["reads"]!!.jsonArray.size} files read, $n written")
    }

    @Test fun whatIsLeftOutIsSaid() {
        assertEquals("", Formats.Left(0, 0).said)
        assertEquals("1 untimed line and 2 untimed ad-libs", Formats.Left(1, 2).said)
    }
}
