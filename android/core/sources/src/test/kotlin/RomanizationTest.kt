package lyrics.sources

import kotlinx.serialization.json.*
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Finding a romanisation on Genius, against what Genius actually sent.
 *
 * The interesting case is the same song asked for twice, once under its
 * Japanese name and once under its romanised one. Under the romanised name the
 * genuine page is not in the results at all and a parody filed as a
 * romanisation is first, so the answer has to come from the song's own
 * translation link.
 */
class RomanizationTest {

    private val file = File("../syllables/src/test/resources/goldens/romanization.json")

    private class Tape(row: JsonObject) : Http {
        private val answers: Map<String, ByteArray?> =
            row["exchange"]!!.jsonObject.mapValues { (_, v) ->
                (v as? JsonPrimitive)?.takeIf { it !is JsonNull }
                    ?.let { Base64.getDecoder().decode(it.content) }
            }
        val missed = mutableListOf<String>()
        override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
            if (url in answers) return answers[url]
            missed.add(url)
            return null
        }
    }

    @Test
    fun findsTheSamePageAsTheDesktop() {
        if (!file.isFile) {
            println("  -- no romanization.json; run the live dumper"); return
        }
        val rows = Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject }
        assertTrue(rows.isNotEmpty(), "no rows in the tape")

        val faults = mutableListOf<String>()
        var found = 0
        for (row in rows) {
            val title = row["title"]!!.jsonPrimitive.content
            val artist = row["artist"]!!.jsonPrimitive.content
            val wantLines = row["lines"]!!.jsonArray.map { it.jsonPrimitive.content }
            val wantPage = row["page"]!!.jsonPrimitive.content
            val tape = Tape(row)

            val got = findRomanization("replayed", title, artist, tape)
            if (tape.missed.isNotEmpty()) {
                faults.add("$title: asked ${tape.missed.size} URL(s) the desktop did not, " +
                    "first ${tape.missed.first().take(110)}")
            }
            if (wantLines.isEmpty()) {
                if (got != null) faults.add("$title: the desktop found nothing, this found " +
                    "\"${got.second.textOf("title")}\"")
                continue
            }
            found++
            if (got == null) {
                faults.add("$title: the desktop found \"$wantPage\", this found nothing")
                continue
            }
            val (lines, page) = got
            if (page.textOf("title") != wantPage) {
                faults.add("$title: found \"${page.textOf("title")}\", wanted \"$wantPage\"")
            }
            if (lines != wantLines) {
                val at = lines.indices.firstOrNull { lines.getOrNull(it) != wantLines.getOrNull(it) }
                faults.add("$title: lines differ at ${at ?: "length"} " +
                    "(${lines.size} vs ${wantLines.size})")
            }
        }
        println("  romanization: ${rows.size} ask(s), $found found, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "romanisation lookup disagrees with the desktop")
    }

    /** The parody must not be accepted, whatever the search order says. */
    @Test
    fun aPageByAnotherArtistIsNotThisSongsRomanization() {
        val parody = buildJsonObject {
            put("title", "しゃりんジョースター " +
                "(Sharin Joestar) - DIO sings ODO/Ado (Romanized)")
        }
        assertTrue(isRomanization(parody), "it does claim to be a romanisation")
        assertTrue(!byUs(parody, "Ado"), "it was accepted as Ado's")
        // The genuine one is.
        val real = buildJsonObject { put("title", "Ado - 踊 (Odo) (Romanized)") }
        assertTrue(byUs(real, "Ado"))
        // And an artist written in the song's own script survives the check.
        val jp = buildJsonObject {
            put("title", "星野源 (Gen Hoshino) - 恋 (Koi) (Romanized)")
        }
        assertTrue(byUs(jp, "星野源"),
            "a Japanese artist name was thrown away by the comparison")
    }
}
