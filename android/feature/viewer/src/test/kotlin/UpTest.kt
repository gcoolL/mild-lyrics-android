package lyrics.viewer

import lyrics.syllables.Piece
import lyrics.syllables.Row
import kotlin.test.Test
import kotlin.test.assertEquals

/** The column carries on when the same song's lyrics arrive again, and starts over only for another song. */
class UpTest {
    private fun rows(vararg t: String, off: Double = 0.0) = t.mapIndexed { i, w ->
        Row(i * 4.0 + off, i * 4.0 + 3 + off, w, listOf(Piece(i * 4.0 + off, i * 4.0 + 3 + off, w, false)), emptyList(), "", false, false, 0, null) }
    private val flow = Any()

    @Test fun aCopyWithOtherTimesIsTheSame() {
        val up = Up()
        assertEquals(Up.Now.NEW, up.take("a", rows("one", "two"), 0, flow))
        assertEquals(Up.Now.SAME, up.take("a", rows("one", "two", off = 0.001), 0, flow))
    }

    @Test fun otherWordsOfTheSongChangeInPlace() {
        val up = Up(); up.take("a", rows("one", "two"), 0, flow)
        assertEquals(Up.Now.SONG, up.take("a", rows("one", "two", "three"), 0, flow))
        assertEquals(Up.Now.SONG, up.take("a", rows("one", "two", "three"), 1, flow))   // credits above moved every line
    }

    @Test fun anotherReadingIsNotTheSame() {
        val up = Up(); up.take("a", rows("one"), 0, flow)
        assertEquals(Up.Now.SONG, up.take("a", rows("one").map { it.copy(textRoman = "wan") }, 0, flow))
    }

    @Test fun anotherSongOrRendererStartsOver() {
        val up = Up(); up.take("a", rows("one"), 0, flow)
        assertEquals("b", up.song("b", rows("two")))
        assertEquals(Up.Now.NEW, up.take("b", rows("two"), 0, flow))
        assertEquals(Up.Now.NEW, up.take("b", rows("two"), 0, Any()))
        assertEquals(Up.Now.NEW, Up().take("", rows("two"), 0, flow))
    }

    @Test fun theSameWordsUnderANewIdAreTheSameSong() {
        val up = Up(); up.take("key", rows("one", "two"), 0, flow)
        assertEquals("key", up.song("spotify", rows("one", "two", off = 0.001)))
        assertEquals(Up.Now.SAME, up.take("key", rows("one", "two", off = 0.001), 0, flow))
        assertEquals("spotify", up.song("spotify", emptyList()))
    }
}
