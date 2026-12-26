package lyrics.viewer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The up-next card's timing, by the desktop's rules (`docs/notes/mild-lyrics/upnext_pop.md`). */
class UpNextTest {
    private var now = 0.0
    private fun UpNext.look(pos: Double, tid: String = "a", length: Double = 200.0, playing: Boolean = true, known: Boolean = true) =
        step(now, tid, length, pos, playing, 15.0, 8.0) { known }

    @Test
    fun showsOnceForItsSeconds() {
        val u = UpNext()
        val up = ArrayList<Double>()
        var pos = 150.0
        while (pos < 200) { u.look(pos); if (u.since != null) up.add(pos); pos += 0.25; now += 0.25 }
        assertEquals(185.0, up.first())
        assertEquals(192.75, up.last())
        assertEquals(32, up.size, "up once, for eight seconds")
    }

    @Test
    fun showsAgainOnlyAfterASeekWellBack() {
        val u = UpNext()
        u.look(186.0); assertNotNull(u.since)
        now += 9; u.look(195.0); assertNull(u.since)
        now += 1; u.look(181.0); now += 1; u.look(186.0); assertNull(u.since, "four seconds before the mark is not enough")
        now += 1; u.look(179.0); now += 1; u.look(186.0); assertNotNull(u.since)
    }

    @Test
    fun goesOnAPauseASeekBackAndANewSong() {
        for (then in listOf<UpNext.() -> Unit>({ look(187.0, playing = false) }, { look(100.0) }, { look(2.0, tid = "b") })) {
            val u = UpNext()
            u.look(186.0); assertNotNull(u.since)
            u.then(); assertNull(u.since)
        }
    }

    @Test
    fun staysDownWhereItHasNothingToSay() {
        val u = UpNext()
        u.look(186.0, known = false); assertNull(u.since)
        u.look(187.0); assertNotNull(u.since, "known a moment later: up then")
        assertNull(UpNext().also { it.look(6.0, length = 19.0) }.since, "a song too short for it")
        assertNull(UpNext().also { it.look(199.5) }.since, "in the last second")
    }
}
