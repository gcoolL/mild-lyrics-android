package lyrics.viewer

import lyrics.syllables.Row
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A line-synced line must reach the renderers with pieces, or it draws nothing. */
class PreparedTest {
    private fun row(text: String, s: Double?, e: Double?) =
        Row(s, e, text, emptyList(), emptyList(), "", false, false, 0, s)

    @Test
    fun lineSyncedLinesGetWordPieces() {
        val got = prepared(listOf(row("hello there world", 10.0, 13.0), row("next", 14.0, null)))
        val p = got[0].syls
        assertEquals(listOf("hello", "there", "world"), p.map { it.text })
        assertEquals(10.0, p.first().start)
        assertEquals(13.0, p.last().end)
        assertTrue(p.zipWithNext().all { (a, b) -> a.end == b.start })
    }

    @Test
    fun anOpenEndBorrowsTheNextStartOrFourSeconds() {
        val got = prepared(listOf(row("a", 1.0, null), row("b", 3.0, null)))
        assertEquals(3.0, got[0].end)
        assertEquals(7.0, got[1].end)
    }

    @Test
    fun unsyncedTextStillDraws() {
        val got = prepared(listOf(row("no times here", null, null)))
        assertEquals(3, got[0].syls.size)
    }
}
