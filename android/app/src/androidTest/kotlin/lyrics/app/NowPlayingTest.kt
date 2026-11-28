package lyrics.app

import lyrics.media.NowPlaying

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reader against a real media session, on a real Android runtime.
 *
 * Everything the reader touches -- MediaSessionManager, MediaController,
 * PlaybackState, MediaMetadata -- exists only on a device, so none of it can
 * be checked on the JVM. A session is published here and read back through the
 * same path a song from Spotify would take.
 *
 * Needs notification access granted to this package first:
 *
 *   adb shell settings put secure enabled_notification_listeners \
 *     com.mildlyrics/lyrics.media.MildNotificationListener
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var session: MediaSession

    @Before fun open() {
        session = MediaSession(context, "mild-test")
        session.isActive = true
    }

    @After fun close() {
        session.isActive = false
        session.release()
    }

    private fun publish(title: String, artist: String, positionMs: Long,
                        durationMs: Long, state: Int = PlaybackState.STATE_PLAYING) {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "An Album")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build())
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(state, positionMs, 1.0f, SystemClock.elapsedRealtime())
                .setActions(PlaybackState.ACTION_PLAY_PAUSE)
                .build())
    }

    @Test fun readsASessionItPublished() {
        val np = NowPlaying(context)
        assertTrue(
            "notification access not granted -- see the note on this class",
            np.allowed())

        publish("Nothing Playing", "Mild Lyrics", positionMs = 65_000, durationMs = 307_000)
        val got = waitForReading(np) { it.meta.title == "Nothing Playing" }

        assertNotNull("the published session was not read back", got)
        got!!
        assertEquals("Mild Lyrics", got.meta.artist)
        assertEquals("An Album", got.meta.album)
        assertEquals(307.0, got.meta.length, 0.001)
        assertEquals("Playing", got.status)
        // Not 65.000: the framework advances a playing session's position, so
        // what comes back is where the song is now, a little past where it was
        // published. It must not have gone BACKWARDS or leapt.
        assertTrue("position ${got.pos} is behind what was published", got.pos >= 65.0)
        assertTrue("position ${got.pos} ran away from 65s", got.pos < 67.0)
        assertEquals(context.packageName, got.who)
    }

    /** The case the whole feature exists for. */
    @Test fun cleansAVideoTitleTheWayTheDesktopDoes() {
        val np = NowPlaying(context)
        assertTrue(np.allowed())

        publish("Rick Astley - Never Gonna Give You Up (Official Music Video)",
                "RickAstleyVEVO", positionMs = 1_000, durationMs = 213_000)
        val got = waitForReading(np) { it.meta.title != "" && "Official" !in it.meta.title }

        assertNotNull(got)
        assertEquals("Never Gonna Give You Up", got!!.meta.title)
        assertEquals("Rick Astley", got.meta.artist)
    }

    /** A paused session is still a song; it just is not moving. */
    @Test fun readsAPausedSession() {
        val np = NowPlaying(context)
        assertTrue(np.allowed())

        publish("Creep", "Radiohead", positionMs = 30_000, durationMs = 238_000,
                state = PlaybackState.STATE_PAUSED)
        val got = waitForReading(np) { it.meta.title == "Creep" }

        assertNotNull(got)
        assertEquals("Paused", got!!.status)
    }

    /**
     * A playing session's position keeps up with the clock on its own.
     *
     * Measured rather than assumed: the framework advances the position and
     * moves the stamp with it, so a reading taken later is later. This is the
     * behaviour the reader leans on, and if a platform ever stops doing it the
     * stamping in `readOne` is what keeps the words from running ahead -- so
     * it is worth knowing which of the two is in play.
     */
    @Test fun aPlayingSessionKeepsUpWithTheClock() {
        val np = NowPlaying(context)
        assertTrue(np.allowed())

        publish("Held", "Somebody", positionMs = 10_000, durationMs = 200_000)
        val first = waitForReading(np) { it.meta.title == "Held" }
        assertNotNull(first)
        Thread.sleep(700)
        val later = waitForReading(np) { it.meta.title == "Held" }
        assertNotNull(later)

        val moved = later!!.pos - first!!.pos
        assertTrue("position did not advance over 700ms (moved ${"%.3f".format(moved)}s)",
                   moved > 0.4)
        assertTrue("position advanced too far (moved ${"%.3f".format(moved)}s)",
                   moved < 1.6)

        // And the reading is stamped as current, because the framework kept it
        // current. A stale session would come back stamped further back.
        var mono = 0.0
        val stamped = np.read { mono }
        assertNotNull(stamped)
        assertTrue("reading stamped at ${stamped!!.at}, expected it near now",
                   kotlin.math.abs(stamped.at) < 0.2)
    }

    private fun waitForReading(
        np: NowPlaying,
        now: () -> Double = { System.nanoTime() / 1e9 },
        want: (lyrics.clock.Reading) -> Boolean,
    ): lyrics.clock.Reading? {
        // The session manager does not publish synchronously.
        repeat(40) {
            val got = np.read(now)
            if (got != null && want(got)) return got
            Thread.sleep(50)
        }
        return np.read(now)
    }
}
