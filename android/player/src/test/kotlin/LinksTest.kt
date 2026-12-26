package lyrics.player

import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Links YouTube refuses, and what a song does about a read that failed. The player itself: RefusedTest, on a device. */
class LinksTest {
    private val song = Track(-7, "https://www.youtube.com/watch?v=x", "Song", "", "", -1, 0.0, 0, 0)
    private class Tube(val give: (Int) -> String?) : Streamer {
        var made = 0
        override val name = "test"
        override fun search(query: String) = emptyList<Track>()
        override fun resolve(track: Track) = give(++made)
    }

    @Test fun aDeadLinkIsNotHandedOn() {
        val tube = Tube { "link$it" }
        val s = CachedStreamer(tube) { it != "link1" }
        assertEquals("link2", s.resolve(song))
        assertEquals("link2", s.resolve(song), "kept")
        assertEquals(2, tube.made)
    }

    @Test fun aLinkRefusedLaterIsMadeAnew() {
        val s = CachedStreamer(Tube { "link$it" }) { true }
        assertEquals("link1", s.resolve(song))
        s.refused("link1")
        assertEquals("link2", s.resolve(song))
        s.refused("link1")                                  // told late, by a read that was under way
        assertEquals("link2", s.resolve(song), "the one made since stays")
    }

    @Test fun neverAsksForLong() {
        val dead = Tube { "link$it" }
        val s = CachedStreamer(dead) { false }
        assertEquals("link3", s.resolve(song))
        assertEquals(3, dead.made)
        s.resolve(song)
        assertEquals(6, dead.made, "a refused one is not kept")
        val none = Tube { null }
        assertNull(CachedStreamer(none) { true }.resolve(song))
        assertEquals(1, none.made, "no link at all: once")
    }

    @Test fun onlyYouTubesLinksAreTried() = assertTrue(opens("https://cf-media.sndcdn.com/a.mp3"))

    @Test fun whatWentWrong() {
        assertEquals(Trouble.NONE, Trouble.of(RuntimeException(NoSource("", offline = false))))
        assertEquals(Trouble.OFFLINE, Trouble.of(NoSource("", offline = true)))
        assertEquals(Trouble.BROKEN, Trouble.of(IOException(OtherFile())))
        assertEquals(Trouble.NET, Trouble.of(RuntimeException(SocketTimeoutException())))
        assertEquals(Trouble.BROKEN, Trouble.of(IllegalStateException()))
        assertEquals(Trouble.BROKEN, Trouble.of(null))
    }

    @Test fun waits() {
        fun all(t: Trouble) = generateSequence(1) { it + 1 }.map { Trouble.wait(t, it) }.takeWhile { it != null }.map { it!! }.toList()
        assertEquals(listOf(0L, 500L, 2000L), all(Trouble.REFUSED))
        assertEquals(0L, all(Trouble.NET).first(), "a connection that went stale while paused: at once")
        assertTrue(all(Trouble.NET).sum() in 90_000L..150_000L)
        assertTrue(all(Trouble.OFFLINE).sum() in 15_000L..30_000L)
        assertEquals(emptyList(), all(Trouble.BROKEN))
    }

    @Test fun beginsAgainAsLongAsItGetsFurther() {
        val a = Again()
        assertTrue(a.ask(-1, 0, 0)); assertTrue(a.ask(-1, 0, 1000)); assertFalse(a.ask(-1, 0, 2000), "stuck at one place")
        assertTrue(a.ask(-1, 90_000, 60_000), "half way, much later")
        assertTrue(a.ask(-2, 0, 61_000), "another song")
        val b = Again()
        repeat(3) { b.ask(-1, 0, 0) }
        assertTrue(b.ask(-1, 0, 3600_000), "an hour later")
        repeat(3) { b.ask(-1, 0, 3600_000) }
        b.forget()
        assertTrue(b.ask(-1, 0, 3600_001), "play pressed")
    }
}
