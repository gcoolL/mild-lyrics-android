package lyrics.app

import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import lyrics.player.Autoplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Autoplay's songs, from its real sources: those played lately stay out, and come back, last, once there are too few others. */
@UnstableApi
class AutoplayRestsTest {
    @Test fun restedSongsFirst() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        // Only ever given by the reader; without it nothing is looked up.
        assumeTrue("lookups are agreed to here", !Sends.held)
        val host = ConnectHost.current!!
        val q = host.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(host) as Queue
        val st = q.stationRef
        val songs = Host(mapOf("1" to wav()))
        val past = HashMap<String, Autoplay.Past>()
        val said = StringBuilder()
        fun <T> main(f: () -> T): T { var r: T? = null; inst.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
        fun fill(): List<String> {
            main {
                q.autoplay = true
                q.playList(listOf(q.trackForRow("Blinding Lights", "The Weeknd", "After Hours", 30.0, "", "", songs.link("1"))), 0, false, here = true)
            }
            val end = System.nanoTime() + 40_000_000_000L
            while (main { q.upNext.size } < 3) { assertTrue("filled", System.nanoTime() < end); Thread.sleep(100) }
            main { q.setPlaying(false) }
            return main { q.upNext.map { Autoplay.songKey(it.title, it.artist) } }
        }
        try {
            st.heardRecent = { emptyList() }; st.heardPast = { HashMap(past) }
            val ago = System.currentTimeMillis() / 1000.0 - 10 * 86400
            var back = emptyList<String>()
            for (round in 1..5) {
                val got = fill()
                assertEquals("nothing twice", got.size, got.toSet().size)
                back = got.filter { it in past }
                said.append("$round: ${got.size} songs, ${back.size} played before; ")
                assertEquals("those come last", back, got.takeLast(back.size))
                if (back.isNotEmpty()) break
                for (k in got) past[k] = Autoplay.Past(ago, 1)
            }
            assertTrue("$said", back.isNotEmpty())
        } finally {
            android.util.Log.i("AutoRests", "$said")
            main { q.setPlaying(false); q.autoplay = false }
            songs.close()
        }
    }
}
