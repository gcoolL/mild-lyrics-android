package lyrics.render

import android.graphics.Paint
import lyrics.syllables.Piece
import lyrics.syllables.Ruby
import kotlin.test.Test
import kotlin.test.assertEquals

/** Readings stand over the characters they read, whatever way the line was cut into rows. */
class ReadsTest {
    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
    }

    private fun over(syls: List<Piece>, ruby: List<List<Ruby>>, width: Float): List<List<Pair<String, Float>>> {
        val face = Face(Ruler())
        val rows = stampRows(wrapShape(syls, face, width), syls)
        val ln = Line(0, "", false, false, 0.0, 9.0, syls, emptyList(), ruby)
        return setsOver(rows, ln, face, Face(Ruler())).map { r -> r.map { it.text to it.cx } }
    }

    @Test
    fun aWordCutOverTwoRowsKeepsEachReadingOnItsOwn() {
        // One long word: the second row starts at its sixth character.
        val word = listOf(Piece(0.0, 2.0, "君の名前を呼んだ夏の", false))
        val ruby = listOf(listOf(Ruby(0, 1, "a"), Ruby(2, 4, "b"), Ruby(5, 6, "c"), Ruby(8, 9, "d")))
        assertEquals(listOf(listOf("a" to 5f, "b" to 30f), listOf("c" to 5f, "d" to 35f)), over(word, ruby, 50f))
    }

    @Test
    fun wordsWithSpacesBetweenKeepTheirOwn() {
        val words = listOf(Piece(0.0, 1.0, "see", false), Piece(1.0, 2.0, "the", false), Piece(2.0, 3.0, "夏", false), Piece(3.0, 4.0, "夜", false))
        val ruby = listOf(emptyList(), emptyList(), listOf(Ruby(0, 1, "n")), listOf(Ruby(0, 1, "y")))
        assertEquals(listOf(listOf("n" to 85f, "y" to 105f)), over(words, ruby, 500f))
    }
}
