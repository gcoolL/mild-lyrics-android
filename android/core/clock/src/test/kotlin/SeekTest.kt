package lyrics.clock

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tapping a line, again and again: the player buffers after each seek and comes
 * back to "Playing", and that return must not be measured as an unpause. It was,
 * and the buffer's wait became a hold of a different size every tap.
 */
class SeekTest {
    private fun r(status: String, pos: Double, at: Double, source: String = "") =
        Reading(tid = "t", status = status, pos = pos, at = at, source = source)

    @Test
    fun aSeekThatBuffersLandsWhereThePlayerIs() {
        for (wait in listOf(0.05, 0.2, 0.45, 0.8)) {
            var t = 10.0
            val clock = Clock(now = { t })
            clock.apply(r("Playing", 30.0, t))
            t += 1.0; clock.apply(r("Playing", 31.0, t))
            t += 5.0; clock.apply(r("Playing", 36.0, t))
            clock.seek(60.0)
            // The player stands still while it buffers...
            t += wait; clock.apply(r("Buffering", 60.0, t))
            // ...and comes back exactly where it was asked to go.
            t += 0.05; clock.apply(r("Playing", 60.0, t))
            t += 0.5
            assertEquals(60.5, clock.position(), 0.02, "after a ${wait}s buffer the words sit where the song is")
        }
    }

    @Test
    fun theBuiltInPlayerIsNeverHeldBack() {
        var t = 10.0
        val clock = Clock(now = { t })
        clock.apply(r("Playing", 30.0, t, "local"))
        t += 1.0; clock.apply(r("Paused", 31.0, t, "local"))
        t += 5.0; clock.apply(r("Playing", 31.3, t, "local"))
        t += 0.2; clock.apply(r("Playing", 31.5, t, "local"))
        assertEquals(31.5, clock.position(), 0.02)
    }

    @Test
    fun aReadingFromBeforeTheSeekDoesNotPullTheWordsBack() {
        var t = 10.0
        val clock = Clock(now = { t })
        clock.apply(r("Playing", 40.0, t))
        t += 0.25; clock.apply(r("Playing", 40.25, t))
        clock.seek(120.0)
        t += 0.1; clock.apply(r("Playing", 40.45, t))       // Spotify has not moved yet
        assertEquals(120.1, clock.position(), 0.02, "the old place is not taken")
        t += 0.1; clock.apply(r("Playing", 120.2, t))       // it has moved
        t += 0.25; clock.apply(r("Playing", 41.0, t))       // after that, a real jump is believed
        assertEquals(41.0, clock.position(), 0.02)
    }

    @Test
    fun aSeekThePlayerNeverMadeGivesWay() {
        var t = 10.0
        val clock = Clock(now = { t })
        clock.apply(r("Playing", 50.0, t))
        clock.seek(200.0)
        repeat(8) { t += 0.25; clock.apply(r("Playing", 50.0 + (t - 10.0), t)) }
        assertEquals(52.0, clock.position(), 0.05)
    }

    @Test
    fun aPauseDuringTheGraceIsHeard() {
        var t = 10.0
        val clock = Clock(now = { t })
        clock.apply(r("Playing", 50.0, t))
        clock.seek(30.0)
        t += 0.1; clock.apply(r("Paused", 70.0, t))
        assertEquals("Paused", clock.status)
        assertEquals(30.0, clock.position(), 0.02)
    }
}
