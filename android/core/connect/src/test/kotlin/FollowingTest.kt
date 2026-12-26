import lyrics.connect.Following
import lyrics.connect.Playing
import kotlin.test.*

class FollowingTest {
    private fun pc(key: String = "a", playing: Boolean = true) =
        Playing("pc", "PC", key, key, "", "", "", 100.0, 0.0, 0.0, playing, null, emptyList(), "")

    @Test fun aDeviceThatPlaysIsFollowedAndKeptWhilePaused() {
        val f = Following()
        assertTrue(f.follows(pc(), here = true, playing = false))
        assertTrue(f.follows(pc(playing = false), here = true, playing = false), "paused after being followed")
    }

    @Test fun aPausedDeviceDoesNotTakeTheScreen() {
        val f = Following()
        assertFalse(f.follows(pc(playing = false), here = true, playing = false))
        assertFalse(f.follows(pc(playing = false), here = true, playing = false), "nor its keep-alive")
        assertTrue(f.follows(pc(playing = false), here = false, playing = false), "nothing else to show")
        assertFalse(f.follows(pc(playing = false), here = true, playing = false))
        assertTrue(f.follows(pc(), here = true, playing = false), "until it plays")
    }

    @Test fun aSongPlayingHereIsNotThrownOff() {
        val f = Following()
        assertTrue(f.follows(pc(), here = true, playing = false))
        assertFalse(f.follows(pc(), here = true, playing = true))
        assertTrue(f.follows(pc(), here = true, playing = false), "back once nothing plays here")
        assertFalse(f.follows(pc(), here = true, playing = true))
        assertFalse(f.follows(pc(playing = false), here = true, playing = false), "both paused: the song here stays")
    }

    @Test fun aPlayerPickedByHandStaysUntilTheDeviceStartsASong() {
        val f = Following()
        assertTrue(f.follows(pc(), here = true, playing = false))
        assertFalse(f.follows(pc(), here = true, playing = false, picked = "com.spotify.music"))
        assertFalse(f.follows(pc(), here = true, playing = false, picked = "com.spotify.music"))
        assertTrue(f.follows(pc("b"), here = true, playing = false, picked = "com.spotify.music"), "a new song there")
        assertTrue(f.follows(pc("b", false), here = true, playing = false, picked = "com.spotify.music"))
    }

    @Test fun aSongSentThereIsFollowedAtOnce() {
        val f = Following()
        assertFalse(f.follows(pc(playing = false), here = true, playing = false))
        assertTrue(f.follows(pc(playing = false), here = true, playing = false, sent = true))
        assertFalse(f.follows(null, here = true, playing = false))
    }
}
