package lyrics.syllables

import kotlinx.serialization.json.*
import lyrics.sources.hangulPieces
import lyrics.sources.hangulReading
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Korean romanisation against the desktop.
 *
 * Includes the thirteen worked examples the Revised Romanization standard
 * publishes, which is what the rule was written against.
 */
class HangulTest {

    @Test
    fun romanisesTheSameWayAsTheDesktop() {
        if (Goldens.skip("hangul.json")) return
        val rows = Goldens.load("hangul.json")
        val faults = mutableListOf<String>()
        var romanised = 0

        for (row in rows) {
            val o = row.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val wantReading = o["reading"]!!.jsonPrimitive.content
            val wantPieces = o["pieces"]!!.jsonArray.map { it.jsonPrimitive.content }

            val got = hangulReading(text)
            if (got != wantReading) faults.add("\"$text\": wanted \"$wantReading\", got \"$got\"")
            val pieces = hangulPieces(text)
            if (pieces != wantPieces) {
                faults.add("\"$text\" pieces: wanted $wantPieces, got $pieces")
            }
            if (wantReading != text) romanised++
        }
        println("  hangul: ${rows.size} string(s), $romanised romanised, ${faults.size} fault(s)")
        faults.take(10).forEach { println("    $it") }
        assertEquals(0, faults.size, "Korean romanisation disagrees with the desktop")
        assertTrue(romanised > 0, "nothing in the corpus was Korean")
    }

    /** The sound changes, stated outright rather than only in the corpus. */
    @Test
    fun theSoundChangesAreTheOnesAReaderHears() {
        // A final sliding onto a following ieung.
        assertEquals("hangugeo", hangulReading("한국어"))
        // Assimilation across a boundary.
        assertEquals("silla", hangulReading("신라"))
        assertEquals("baengma", hangulReading("백마"))
        // Hieut aspirating what it touches.
        assertEquals("joko", hangulReading("좋고"))
        assertEquals("nota", hangulReading("놓다"))
        // A reading is drawable per block, which is what pieces() is for.
        assertEquals(3, hangulPieces("한국어").size)
        // Anything that is not Hangul comes back as itself.
        assertEquals("Hello", hangulReading("Hello"))
        assertEquals("", hangulReading(""))
    }
}
