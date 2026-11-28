package lyrics.document

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A document written back out, against the desktop's own bytes.
 *
 * Byte for byte, not "parses to the same thing": these files are what the
 * editor saves and what a phone hands back to a desktop, and an exporter that
 * reordered the attributes would quietly stop being interchangeable with the
 * one that wrote the other 84 files on this machine.
 */
class RenderTest {

    private fun rows(name: String): JsonArray? {
        val f = File("src/test/resources/goldens/$name")
        if (!f.isFile) {
            println("  -- no $name; run `python3 android/tools/dump_goldens.py`")
            return null
        }
        return Json.parseToJsonElement(f.readText()).jsonArray
    }

    /** The parsed document each golden was rendered from. */
    private fun docOf(file: String): JsonObject? {
        val parsed = rows("parse_ttml.json") ?: return null
        for (r in parsed) {
            val o = r.jsonObject
            if (o["file"]?.jsonPrimitive?.content == file)
                return o["doc"] as? JsonObject
        }
        return null
    }

    /** Where two strings first differ, with a little either side. */
    private fun firstDiff(want: String, got: String): String? {
        if (want == got) return null
        val n = minOf(want.length, got.length)
        var i = 0
        while (i < n && want[i] == got[i]) i++
        val from = maxOf(0, i - 40)
        return "at $i of ${want.length}/${got.length}\n" +
            "      want …${want.substring(from, minOf(want.length, i + 40))}\n" +
            "      got  …${got.substring(from, minOf(got.length, i + 40))}"
    }

    @Test
    fun writesTheSameTtmlBytes() {
        val rows = rows("render_ttml.json") ?: return
        val faults = mutableListOf<String>()
        var done = 0
        for (r in rows) {
            val o = r.jsonObject
            val file = o["file"]!!.jsonPrimitive.content
            val want = o["ttml"]!!.jsonPrimitive.content
            val doc = docOf(file) ?: continue
            done++
            val got = runCatching { renderTtml(doc) }.getOrElse {
                faults.add("$file: threw ${it::class.simpleName}: ${it.message}"); continue
            }
            firstDiff(want, got)?.let { faults.add("$file $it") }
            if (faults.size > 5) break
        }
        println("  render_ttml: $done document(s), ${faults.size} fault(s)")
        faults.take(4).forEach { println("    $it") }
        assertEquals(0, faults.size, "the TTML this writes is not the desktop's")
        assertTrue(done > 0, "no document was rendered at all")
    }

    @Test
    fun writesTheSamePlainFormats() {
        val rows = rows("render_formats.json") ?: return
        val faults = mutableListOf<String>()
        var done = 0
        for (r in rows) {
            val o = r.jsonObject
            val file = o["file"]!!.jsonPrimitive.content
            val out = o["out"]!!.jsonObject
            val doc = docOf(file) ?: continue
            done++
            for ((fmt, want) in out) {
                val got = runCatching { render(doc, fmt) }.getOrElse {
                    faults.add("$file/$fmt: threw ${it::class.simpleName}: ${it.message}")
                    continue
                }
                if (fmt == "json") {
                    // Compared as a structure, not as bytes, and only this one
                    // format. The fixture's own copy of the document was
                    // written with sorted keys, so the object handed in here
                    // is not in the order Python handed to json.dumps -- the
                    // difference is the fixture's, not the port's. Every other
                    // format is somebody else's input and is checked byte for
                    // byte above.
                    val a = Json.parseToJsonElement(want.jsonPrimitive.content)
                    val b = Json.parseToJsonElement(got)
                    if (a != b) faults.add("$file/json: differs in content, not just order")
                    continue
                }
                firstDiff(want.jsonPrimitive.content, got)?.let {
                    faults.add("$file/$fmt $it")
                }
            }
            if (faults.size > 5) break
        }
        println("  render_formats: $done document(s) × 4 format(s), ${faults.size} fault(s)")
        faults.take(4).forEach { println("    $it") }
        assertEquals(0, faults.size, "an export differs from the desktop's")
        assertTrue(done > 0, "no document was rendered at all")
    }
}
