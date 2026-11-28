package lyrics.sources

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The helpers more than one provider leans on, against the desktop. */
class SharedTest {

    private fun goldens(): JsonObject? {
        if (Goldens.skip("shared.json")) return null
        return Json.parseToJsonElement(
            File("src/test/resources/goldens/shared.json").readText()).jsonObject
    }

    @Test
    fun creditsAgree() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        val rows = g["who"]!!.jsonArray
        for (row in rows) {
            val o = row.jsonObject
            val theirs = o["theirs"]!!.jsonPrimitive.content
            val ours = o["ours"]!!.jsonPrimitive.content
            val wantTheirs = o["names_theirs"]!!.jsonArray.map { it.jsonPrimitive.content }
            if (who(theirs) != wantTheirs) {
                faults.add("who(\"$theirs\"): wanted $wantTheirs, got ${who(theirs)}")
            }
            val (lead, any) = sameArtist(theirs, ours)
            if (lead != o["same_lead"]!!.jsonPrimitive.boolean) {
                faults.add("sameArtist lead (\"$theirs\" vs \"$ours\"): wanted ${!lead}")
            }
            if (any != o["same_any"]!!.jsonPrimitive.boolean) {
                faults.add("sameArtist any (\"$theirs\" vs \"$ours\"): wanted ${!any}")
            }
        }
        println("  credits: ${rows.size} pair(s), ${faults.size} fault(s)")
        faults.take(8).forEach { println("    $it") }
        assertEquals(0, faults.size, "credit matching disagrees with the desktop")
    }

    @Test
    fun backingVocalsComeOutTheSameWay() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        val rows = g["backing"]!!.jsonArray
        for (row in rows) {
            val o = row.jsonObject
            val why = o["why"]!!.jsonPrimitive.content
            val syls = o["syls"]!!.jsonArray.map { it.jsonObject.toSyl() }
            val (lead, groups) = splitBacking(syls)

            val wantLead = o["lead"]!!.jsonArray.map { it.jsonObject }
            if (lead.size != wantLead.size) {
                faults.add("$why: lead has ${lead.size} syllable(s), wanted ${wantLead.size}")
            } else {
                for ((i, w) in wantLead.withIndex()) compare("$why lead[$i]", w, lead[i], faults)
            }

            val wantGroups = o["groups"]!!.jsonArray.map { it.jsonObject }
            if (groups.size != wantGroups.size) {
                faults.add("$why: ${groups.size} backing group(s), wanted ${wantGroups.size}")
                continue
            }
            for ((i, w) in wantGroups.withIndex()) {
                val ws = w["Syllables"]!!.jsonArray.map { it.jsonObject }
                val gs = groups[i]["Syllables"]!!.jsonArray.map { it.jsonObject }
                if (ws.size != gs.size) {
                    faults.add("$why group $i: ${gs.size} syllable(s), wanted ${ws.size}")
                    continue
                }
                for ((k, w2) in ws.withIndex()) {
                    compare("$why group$i[$k]", w2, gs[k].toSyl(), faults)
                }
            }
        }
        println("  backing: ${rows.size} line(s), ${faults.size} fault(s)")
        faults.take(10).forEach { println("    $it") }
        assertEquals(0, faults.size, "backing vocals disagree with the desktop")
    }

    @Test
    fun instrumentalNotesAreRecognised() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        for (row in g["instrumental"]!!.jsonArray) {
            val o = row.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val items = if (text.isEmpty()) emptyList()
                        else listOf(buildJsonObject { put("Text", text) })
            val got = instrumental(items)
            val want = o["instrumental"]!!.jsonPrimitive.boolean
            if (got != want) faults.add("\"$text\": wanted $want, got $got")
        }
        println("  instrumental: ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size, "the instrumental note test disagrees")
    }

    private fun compare(at: String, want: JsonObject, got: Syl,
                        faults: MutableList<String>) {
        val wt = want["Text"]!!.jsonPrimitive.content
        if (wt != got.text) faults.add("$at text: wanted ${q(wt)}, got ${q(got.text)}")
        val ws = want["StartTime"]!!.jsonPrimitive.double
        if (Math.abs(ws - got.start) > 1e-6) faults.add("$at start: wanted $ws, got ${got.start}")
        val we = want["EndTime"]!!.jsonPrimitive.double
        if (Math.abs(we - got.end) > 1e-6) faults.add("$at end: wanted $we, got ${got.end}")
        val wp = want["IsPartOfWord"]!!.jsonPrimitive.boolean
        if (wp != got.part) faults.add("$at part: wanted $wp, got ${got.part}")
    }

    private fun q(s: String) = "\"$s\""

    private fun JsonObject.toSyl() = Syl(
        text = this["Text"]!!.jsonPrimitive.content,
        start = this["StartTime"]!!.jsonPrimitive.double,
        end = this["EndTime"]!!.jsonPrimitive.double,
        part = this["IsPartOfWord"]!!.jsonPrimitive.boolean,
    )
}
