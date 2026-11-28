package lyrics.sources

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The whole blend engine, against the desktop's own answers.
 *
 * `blend.json` is 112 cases: the genuine two-document songs on this machine,
 * and real documents put deliberately out of step with themselves, because
 * the engine's whole job is disagreement and the corpus does not contain
 * enough of it by accident.
 */
class BlendTest {

    private fun rows(): JsonArray? {
        if (Goldens.skip("blend.json")) return null
        return Json.parseToJsonElement(
            File("src/test/resources/goldens/blend.json").readText()).jsonArray
    }

    /**
     * Where two documents first differ, or null.
     *
     * Numbers are compared as numbers: Python writes an integral stamp as `0`
     * and this writes `0.0`, and that is a difference in how a float is
     * spelled rather than in what the engine decided.
     */
    private fun differs(want: JsonElement?, got: JsonElement?, at: String): String? {
        if (want == null || want is JsonNull) {
            return if (got == null || got is JsonNull) null else "$at: desktop had nothing"
        }
        if (got == null || got is JsonNull) return "$at: this had nothing"
        if (want is JsonPrimitive && got is JsonPrimitive) {
            if (!want.isString && !got.isString) {
                val a = want.doubleOrNull
                val b = got.doubleOrNull
                if (a != null && b != null)
                    return if (Math.abs(a - b) <= 1e-9) null
                           else "$at: $a vs $b"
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
    fun reconcilesTwoDocumentsTheWayTheDesktopDoes() {
        val rows = rows() ?: return
        val faults = mutableListOf<String>()
        var made = 0
        var refused = 0
        var errored = 0
        var stood = 0

        for (row in rows) {
            val o = row.jsonObject
            val case = o.textOf("case") + " (" + o.textOf("kind") + ")"
            if (o["error"] != null) { errored++; continue }
            val words = o.textOf("words")
            val base = o["base"] as? JsonObject
            val timing = o["timing"] as? JsonObject
            val want = o["blended"]

            val got = try {
                blend(base, words, timing, null, origin = "apple", whose = "timing")
            } catch (e: Throwable) {
                faults.add("$case: threw ${e::class.simpleName}: ${e.message}")
                continue
            }
            if (want == null || want is JsonNull) {
                refused++
                if (got != null) faults.add("$case: the desktop refused, this blended")
                continue
            }
            made++
            if (got == null) { faults.add("$case: the desktop blended, this refused"); continue }
            differs(want, got, "")?.let { faults.add("$case $it") }

            // What a fetch would really have handed over: the blend, or the
            // donor's own document where the blend came out worse than it.
            val handed = standDown(got, timing, base, "timing")
            // The tape predates the desktop's `other_song` guard in
            // `stand_down`: where the donor sings another song's words, the
            // desktop now keeps the blend (checked against lyric_sources.py
            // on these very inputs, 2026-11-25).
            val wanted = if (otherSong(timing, base)) want else o["handed_over"]
            differs(wanted, handed, " handed")?.let {
                faults.add("$case$it")
            }
            if ((o["handed_over"] as? JsonObject)?.get("_alone") != null) stood++
            if (faults.size > 10) break
        }

        println("  blend: ${rows.size} case(s), $made blended, $refused refused, " +
            "$errored the desktop itself could not run, $stood stood down, " +
            "${faults.size} fault(s)")
        faults.take(8).forEach { println("    $it") }
        assertEquals(0, faults.size, "the blend disagrees with the desktop")
        assertTrue(made > 0, "not one case blended")
    }
}
