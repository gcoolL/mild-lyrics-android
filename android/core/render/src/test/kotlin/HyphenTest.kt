package lyrics.render

import android.graphics.Paint
import lyrics.syllables.Piece
import kotlin.test.Test
import kotlin.test.assertEquals

/** A word too wide for the column is cut after a hyphen where it has one, not mid-syllable. */
class HyphenTest {
    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
    }

    @Test
    fun cutsAfterTheHyphen() {
        val face = Face(Ruler())
        val got = splitToFit(Piece(0.0, 2.6, "Na-na-na-na-na-na-na", false), face, 190f).map { it.text }
        assertEquals(listOf("Na-na-na-na-na-na-", "na"), got)
        // Timing still spread over the letters, and the whole piece covered.
        val timed = splitToFit(Piece(0.0, 2.0, "Na-na-na-na-na-na-na", false), face, 190f)
        assertEquals(2.0, timed.last().end)
        // No hyphen of its own: cut where one still fits after the letters.
        assertEquals(listOf("abcdefghi-", "jklm"),
            splitToFit(Piece(0.0, 1.0, "abcdefghijklm", false), face, 100f).map { it.text })
    }
}
