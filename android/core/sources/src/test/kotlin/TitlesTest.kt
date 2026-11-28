package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Title matching against the desktop -- 136 names and 361 pairs. */
class TitlesTest {

    private fun goldens(): JsonObject? {
        if (Goldens.skip("titles.json")) return null
        return Json.parseToJsonElement(
            java.io.File("src/test/resources/goldens/titles.json").readText()).jsonObject
    }

    @Test
    fun oneTitleAtATime() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        val rows = g["one"]!!.jsonArray
        for (row in rows) {
            val o = row.jsonObject
            val t = o["title"]!!.jsonPrimitive.content
            val wantNorm = o["norm"]!!.jsonPrimitive.content
            val wantCut = o["cut_words"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
            val wantKey = o["song_key"]!!.jsonPrimitive.content
            if (norm(t) != wantNorm) faults.add("norm(\"$t\"): wanted $wantNorm, got ${norm(t)}")
            if (cutWords(t) != wantCut) faults.add("cutWords(\"$t\"): wanted $wantCut, got ${cutWords(t)}")
            if (songKeyOf(t) != wantKey) faults.add("songKeyOf(\"$t\"): wanted $wantKey, got ${songKeyOf(t)}")
        }
        println("  titles: ${rows.size} name(s), ${faults.size} fault(s)")
        faults.take(12).forEach { println("    $it") }
        assertEquals(0, faults.size, "title normalisation disagrees with the desktop")
    }

    @Test
    fun titlesAgainstEachOther() {
        val g = goldens() ?: return
        val faults = mutableListOf<String>()
        val rows = g["pairs"]!!.jsonArray
        var refusals = 0
        for (row in rows) {
            val o = row.jsonObject
            val theirs = o["theirs"]!!.jsonPrimitive.content
            val ours = o["ours"]!!.jsonPrimitive.content
            val wantCut = o["same_cut"]!!.jsonPrimitive.boolean
            val wantSong = o["same_song"]!!.jsonPrimitive.boolean
            if (sameCut(theirs, ours) != wantCut) {
                faults.add("sameCut(\"$theirs\", \"$ours\"): wanted $wantCut")
            }
            if (sameSong(theirs, ours) != wantSong) {
                faults.add("sameSong(\"$theirs\", \"$ours\"): wanted $wantSong")
            }
            if (!wantCut) refusals++
        }
        println("  title pairs: ${rows.size}, $refusals refused as a different cut, " +
            "${faults.size} fault(s)")
        faults.take(12).forEach { println("    $it") }
        assertEquals(0, faults.size, "title matching disagrees with the desktop")
        assertTrue(refusals > 0, "no pair was refused -- the cut test is not being exercised")
    }

    /** The case the rule was written for, stated outright. */
    @Test
    fun aRemixIsNotTheSongThatWasAskedFor() {
        assertTrue(!sameCut("Galaxies (Rogue Remix)", "Galaxies"))
        assertTrue(!sameCut("Galaxies (RogueRemix)", "Galaxies"), "no space, so no word boundary")
        assertTrue(sameCut("Galaxies", "Galaxies (Rogue Remix)"), "the test runs one way only")
        assertTrue(sameSong("Stronger (Radio Edit)", "Stronger"))
    }
}
