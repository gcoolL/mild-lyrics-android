package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.lineText
import lyrics.document.payload
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regrouping, re-timing and the whole graft, against the desktop.
 *
 * A line-timed base carries its own wording and its own line splits but
 * cannot say when inside a line each word lands. This is the path that
 * borrows that from somebody who can.
 */
class GraftTest {

    private fun goldens(): JsonObject? {
        if (Goldens.skip("graft.json")) return null
        return Json.parseToJsonElement(
            File("src/test/resources/goldens/graft.json").readText()).jsonObject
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

    /** The mate map the dumper recorded, as this side builds it. */
    private fun mateOf(o: JsonObject) = o["mate"]!!.jsonObject.entries
        .associate { (k, v) -> k.toInt() to v.jsonPrimitive.int }

    @Test
    fun regroupsAndGraftsTheWayTheDesktopDoes() {
        val g = goldens() ?: return
        val rows = g["pairs"]!!.jsonArray
        val faults = mutableListOf<String>()
        var grafted = 0
        var refused = 0
        var placed = 0

        for (row in rows) {
            val o = row.jsonObject
            val why = o.textOf("why")
            val base = o["base"]!!.jsonObject
            val donor = o["donor"]!!.jsonObject
            val bit = items(payload(base))
            val dit = items(payload(donor))
            val a = bit.map { lineKey(lineText(it)) }
            val b = dit.map { lineKey(lineText(it)) }

            val mate = mateOf(o)
            val wantRegroup = o["regroup"]!!.jsonObject
            val got = regroup(a, b, bit, dit, mate + retime(a, b, bit, dit, mate))
            placed += got.size
            if (got.size != wantRegroup.size) {
                faults.add("$why regroup: ${got.size} line(s), wanted ${wantRegroup.size}")
            } else {
                for ((k, v) in wantRegroup) {
                    val mine = got[k.toInt()]
                    if (mine == null) { faults.add("$why regroup[$k]: not placed"); break }
                    val w = v.jsonObject
                    val d = differs(w["start"], mine.start?.let { JsonPrimitive(it) }, "$why regroup[$k].start")
                        ?: differs(w["end"], JsonPrimitive(mine.end), "$why regroup[$k].end")
                        ?: differs(w["syls"], JsonArray(mine.syls), "$why regroup[$k].syls")
                    if (d != null) { faults.add(d); break }
                }
            }

            val want = o["grafted"]
            val mineDoc = graftSyllables(base, donor)
            if (want == null || want is JsonNull) {
                refused++
                if (mineDoc != null) faults.add("$why: the desktop refused, this grafted")
            } else {
                grafted++
                if (mineDoc == null) faults.add("$why: the desktop grafted, this refused")
                else differs(want, mineDoc, "$why graft")?.let { faults.add(it) }
            }
            if (faults.size > 10) break
        }

        println("  graft: ${rows.size} pair(s), $grafted grafted, $refused refused, " +
            "$placed line(s) re-grouped, ${faults.size} fault(s)")
        faults.take(8).forEach { println("    $it") }
        assertEquals(0, faults.size, "the graft disagrees with the desktop")
        assertTrue(grafted > 0 && refused > 0, "one of the two outcomes never happened")
    }

    @Test
    fun retimesALineOntoTheRepeatItBelongsTo() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        var moved = 0
        for (row in g["retime"]!!.jsonArray) {
            val o = row.jsonObject
            val why = o.textOf("why")
            val bit = items(payload(o["base"]!!.jsonObject))
            val dit = items(payload(o["donor"]!!.jsonObject))
            val a = bit.map { lineKey(lineText(it)) }
            val b = dit.map { lineKey(lineText(it)) }
            val want = o["retime"]!!.jsonObject.entries
                .associate { (k, v) -> k.toInt() to v.jsonPrimitive.int }
            val got = retime(a, b, bit, dit, mateOf(o))
            moved += got.size
            if (got != want) faults.add("$why: got $got, wanted $want")
        }
        println("  retime: ${g["retime"]!!.jsonArray.size} hand-built case(s), " +
            "$moved line(s) re-timed, ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size, "the re-timing disagrees with the desktop")
        assertTrue(moved > 0, "not one line was re-timed")
    }
}
