package lyrics.app

import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import lyrics.clock.songKey
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The songs to come go on being looked up while the app is not on screen. */
@UnstableApi
class AheadAwayTest {
    @Test fun followsTheQueueWhileAway() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        // Only ever given by the reader; without it nothing is looked up, ahead or not.
        assumeTrue("lookups are agreed to here", !Sends.held)
        val host = ConnectHost.current!!
        val q = host.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(host) as Queue
        val follow = Follow.get(ctx)
        val songs = Host((1..4).associate { "$it" to wav() })
        fun key(i: Int) = songKey("Ahead $i", "Nobody")
        fun wait(what: String, secs: Int = 12, ok: () -> Boolean) {
            val end = System.nanoTime() + secs * 1_000_000_000L
            while (System.nanoTime() < end) { if (ok()) return; Thread.sleep(50) }
            throw AssertionError("timed out: $what (${follow.lyrics.ahead})")
        }
        try {
            inst.runOnMainSync {
                q.autoplay = false
                q.playList((1..4).map { q.trackForRow("Ahead $it", "Nobody", "", 30.0, "", "", songs.link("$it")) }, 0, false, here = true)
            }
            wait("the songs to come") { follow.lyrics.ahead == setOf(key(2), key(3), key(4)) }
            inst.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
            wait("away") { !follow.visible }
            fun playing(): Boolean { var on = false; inst.runOnMainSync { on = q.isPlaying }; return on }
            wait("it plays") { playing() }
            Thread.sleep(1500)
            inst.runOnMainSync { q.next() }
            wait("the songs to come, away") { follow.lyrics.ahead == setOf(key(3), key(4)) }
        } finally {
            inst.runOnMainSync { q.setPlaying(false) }
            songs.close()
        }
    }
}
