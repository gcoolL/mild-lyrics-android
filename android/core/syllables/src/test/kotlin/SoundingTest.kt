package lyrics.syllables

import kotlin.test.Test
import kotlin.test.assertEquals

/** The desktop's `sounding`: the line just finished stays current through a gap, until the next line or an interlude begins. */
class SoundingTest {
    private fun row(s: Double, e: Double) = Row(s, e, "la", emptyList(), emptyList(), "", false, false, 0, null)

    @Test fun heldThroughAGap() {
        val lines = listOf(row(1.0, 2.0), row(4.0, 5.0))
        assertEquals(listOf(0), sounding(lines, 0.5))   // before the first line: the first, as on the desktop
        assertEquals(listOf(0), sounding(lines, 1.5))
        assertEquals(listOf(0), sounding(lines, 3.0))   // the gap: still the line just sung
        assertEquals(listOf(1), sounding(lines, 4.5))
        assertEquals(listOf(1), sounding(lines, 9.0))   // after the last line
    }

    @Test fun anInterludeTakesOver() {
        // An interlude is a timed line of its own (the dots), so the line before it lets go there.
        val lines = listOf(row(1.0, 2.0), row(2.5, 10.0), row(10.0, 11.0))
        assertEquals(listOf(0), sounding(lines, 2.2))
        assertEquals(listOf(1), sounding(lines, 3.0))
    }
}
