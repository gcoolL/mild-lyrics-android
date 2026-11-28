package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Re-streaming a donor across the base's line breaks, against the desktop.
 *
 * The case it exists for is a donor that writes two of our lines as one. The
 * fixture builds that deliberately -- every pair of lines fused -- because
 * two documents that already agree about line breaks would never exercise it.
 */
class RestreamTest {

    private fun goldens(): JsonObject? {
        if (Goldens.skip("restream.json")) return null
        return Json.parseToJsonElement(
            File("src/test/resources/goldens/restream.json").readText()).jsonObject
    }

    @Test
    fun cutsTheStreamWhereTheDesktopDoes() {
        val g = goldens() ?: return
        val rows = g["docs"]!!.jsonArray
        val faults = mutableListOf<String>()
        var cut = 0
        var refused = 0

        for (row in rows) {
            val o = row.jsonObject
            val why = o["why"]!!.jsonPrimitive.content
            val bit = items(payload(o["base"]!!.jsonObject))
            val dit = items(payload(o["donor"]!!.jsonObject))

            val wantApart = o["apart"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
            val gotApart = filedApart(buildJsonObject { put("Content", JsonArray(dit)) })
            if (gotApart != wantApart) {
                faults.add("$why apart: ${gotApart.size} vs ${wantApart.size}")
            }

            val want = o["restream"]
            val got = restream(bit, dit)
            if (want is JsonNull) {
                refused++
                if (got != null) faults.add("$why: the desktop refused, this re-streamed")
                continue
            }
            cut++
            if (got == null) { faults.add("$why: the desktop re-streamed, this refused"); continue }
            val wantList = want!!.jsonArray
            if (got.size != wantList.size) {
                faults.add("$why: ${got.size} line(s), wanted ${wantList.size}")
                continue
            }
            for (i in wantList.indices) {
                val w = wantList[i]
                val a = got[i]
                if ((w is JsonNull) != (a == null)) {
                    faults.add("$why [$i]: one side placed it and the other did not")
                    break
                }
                if (w is JsonNull || a == null) continue
                if (w.jsonObject != a) {
                    faults.add("$why [$i]: differs -- wanted " +
                        "${w.jsonObject.textOf("Text").take(40)}, got ${a.textOf("Text").take(40)}")
                    break
                }
            }
            if (faults.size > 10) break
        }
        println("  restream: ${rows.size} pair(s), $cut re-streamed, $refused refused, " +
            "${faults.size} fault(s)")
        faults.take(8).forEach { println("    $it") }
        assertEquals(0, faults.size, "the re-stream disagrees with the desktop")
        assertTrue(cut > 0 && refused > 0, "one of the two outcomes never happened")
    }

    @Test
    fun adLibsFiledApartAreTakenOutAndOthersLeftIn() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        for (row in g["unaside"]!!.jsonArray) {
            val o = row.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val apart = o["apart"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
            val want = o["out"]!!.jsonPrimitive.content
            val got = unaside(text, apart)
            if (got != want) faults.add("\"$text\": wanted \"$want\", got \"$got\"")
        }
        for (row in g["kin"]!!.jsonArray) {
            val o = row.jsonObject
            val a = o["a"]!!.jsonPrimitive.content
            val b = o["b"]!!.jsonPrimitive.content
            val want = o["kin"]!!.jsonPrimitive.boolean
            if (kin(a, b) != want) faults.add("kin(\"$a\", \"$b\"): wanted $want")
        }
        println("  unaside/kin: ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size, "ad-lib handling disagrees with the desktop")
    }
}
