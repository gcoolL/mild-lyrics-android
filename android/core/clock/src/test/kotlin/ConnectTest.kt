package lyrics.clock

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Following another device over Mild Connect: the reading is the playing
 * device's own clock, carried forward to now, so it already has that device's
 * resume hold in it. Measuring one again here only measured when this phone's
 * poll happened to fall -- and a negative "hold" put the words ahead for the
 * rest of the song, from its start or from a seek made on the PC.
 */
class ConnectTest {
    @Test
    fun aSongStartingOnThePcIsNotPushedAhead() {
        for (phase in listOf(0.01, 0.05, 0.1, 0.15, 0.2, 0.24)) {
            var t = 100.0
            val clock = Clock(now = { t })
            fun pc(started: Double?, pos0: Double = 0.0) = Reading(
                tid = "song", status = if (started == null) "Paused" else "Playing",
                pos = if (started == null) pos0 else pos0 + (t - started), at = t, source = "connect")
            // The PC loads the song: paused at its start, polled four times a second.
            clock.apply(pc(null)); t += 0.25; clock.apply(pc(null))
            // It starts playing between two polls.
            val started = t + 0.25 - phase
            t += 0.25; clock.apply(pc(started))
            repeat(12) { t += 0.25; clock.apply(pc(started)) }
            t += 0.1
            assertEquals(t - started, clock.position(), 0.01, "started ${phase}s before a poll")
        }
    }

    @Test
    fun aSeekOnThePcLandsWhereThePcIs() {
        var t = 100.0
        val clock = Clock(now = { t })
        fun at(pos: Double, playing: Boolean = true) =
            Reading(tid = "song", status = if (playing) "Playing" else "Paused", pos = pos, at = t, source = "connect")
        clock.apply(at(30.0)); repeat(8) { t += 0.25; clock.apply(at(30.0 + (t - 100.0))) }
        // The PC pauses for its seek and comes back a second further on.
        t += 0.25; clock.apply(at(33.0, playing = false))
        val back = t + 0.1
        t += 0.25; clock.apply(at(34.0 + (t - back)))
        repeat(8) { t += 0.25; clock.apply(at(34.0 + (t - back))) }
        assertEquals(34.0 + (t - back), clock.position(), 0.01)
    }
}
