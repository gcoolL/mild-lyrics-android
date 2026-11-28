package lyrics.player

import kotlin.test.Test
import kotlin.test.assertTrue

/** With no history the radio must not keep drawing from the first dozen tracks in library order. */
class RadioColdTest {
    @Test
    fun coldStartSpreadsAcrossTheLibrary() {
        val pool = (1L..200L).map { Track(it, "", "t$it", "a${it % 40}", "al$it", it, 200.0, 0, 1) }
        val radio = Radio(random = java.util.Random(7))
        val picks = (1..60).mapNotNull { radio.nextUp(pool, emptyList(), emptyList())?.id }.toSet()
        assertTrue(picks.any { it > 12 }, "every pick came from the first twelve: $picks")
        assertTrue(picks.size > 12, "only ${picks.size} distinct picks")
    }
}
