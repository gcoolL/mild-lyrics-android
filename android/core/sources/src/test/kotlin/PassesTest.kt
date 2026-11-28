package lyrics.sources

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The player's own shaping order, against the desktop.
 *
 * `passes.json` records each pass ALONE, which is not how any document meets
 * them: `close_holes` is gated on the document looking LRC-shaped,
 * `no_overlap` runs last over whatever everything else left behind, and the
 * fold only runs when there are ad-libs to fold. This checks the sequence.
 *
 * The fixture also records the pipeline WITHOUT `split_asides`, so the runs
 * that step changes are counted apart -- nine of 282 -- and then checked like
 * all the others.
 */
class PassesTest {

    private fun rows(): JsonArray? {
        if (Goldens.skip("shaped.json")) return null
        return Json.parseToJsonElement(
            File("src/test/resources/goldens/shaped.json").readText()).jsonArray
    }

    private fun differs(want: JsonElement?, got: JsonElement?, at: String): String? {
        if (want == null || want is JsonNull)
            return if (got == null || got is JsonNull) null else "$at: desktop had nothing"
        if (got == null || got is JsonNull) return "$at: this had nothing"
        if (want is JsonPrimitive && got is JsonPrimitive) {
            if (!want.isString && !got.isString) {
                val a = want.doubleOrNull
                val b = got.doubleOrNull
                if (a != null && b != null)
                    return if (Math.abs(a - b) <= 1e-9) null else "$at: $a vs $b"
            }
            return if (want.content == got.content) null
                   else "$at: \"${want.content}\" vs \"${got.content}\""
        }
        if (want is JsonArray && got is JsonArray) {
            if (want.size != got.size) return "$at: ${want.size} vs ${got.size} entries"
            for (i in want.indices) differs(want[i], got[i], "$at[$i]")?.let { return it }
            return null
        }
        if (want is JsonObject && got is JsonObject) {
            for (k in want.keys + got.keys) differs(want[k], got[k], "$at.$k")?.let { return it }
            return null
        }
        return "$at: different shapes"
    }

    @Test
    fun shapesADocumentTheWayThePlayerDoes() {
        val rows = rows() ?: return
        val faults = mutableListOf<String>()
        var checked = 0
        var skipped = 0
        var changed = 0
        var folded = 0
        for (r in rows) {
            val o = r.jsonObject
            val where = "${o.textOf("file")}/${o.textOf("source")}" +
                (if (o["fold_wanted"]!!.jsonPrimitive.boolean) " +fold" else "")
            val before = o["before"] as? JsonObject ?: continue
            val after = o["after"]!!
            val without = o["without_split"]!!
            // Where the two differ, split_asides did something -- counted,
            // and now checked like everything else rather than skipped.
            if (differs(without, after, "") != null) skipped++
            checked++
            if (o["folded"]!!.jsonPrimitive.boolean) folded++
            if (differs(o["before"], after, "") != null) changed++

            val got = runCatching {
                shaped(before, fold = o["fold_wanted"]!!.jsonPrimitive.boolean)
            }.getOrElse {
                faults.add("$where: threw ${it::class.simpleName}: ${it.message}")
                null
            } ?: continue
            differs(after, got, "")?.let { faults.add("$where $it") }
            if (faults.size > 8) break
        }
        println("  shaped: $checked run(s) checked, $changed that the passes " +
            "changed, $folded folded, $skipped split by split_asides, " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the shaping disagrees with the desktop")
        assertTrue(checked > 0 && changed > 0, "the passes never did anything")
        assertTrue(folded > 0, "the fold never ran")
    }

    @Test
    fun anOpeningGuillemetRidesOnTheWordAfterIt() {
        fun syl(t: String, s: Double, e: Double) = buildJsonObject {
            put("Text", t); put("IsPartOfWord", false); put("StartTime", s); put("EndTime", e)
        }
        val doc = buildJsonObject {
            put("Type", "Syllable")
            putJsonArray("Content") { addJsonObject {
                put("Type", "Vocal")
                putJsonObject("Lead") { putJsonArray("Syllables") {
                    add(syl("moi", 1.0, 2.0)); add(syl("« ", 2.0, 2.2)); add(syl("Merci »", 2.2, 3.0))
                } }
            } }
        }
        val syls = shaped(doc)!!["Content"]!!.jsonArray[0].jsonObject["Lead"]!!
            .jsonObject["Syllables"]!!.jsonArray.map { it.jsonObject["Text"]!!.jsonPrimitive.content }
        assertEquals(listOf("moi", "« Merci »"), syls)
    }
}
