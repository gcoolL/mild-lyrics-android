package lyrics.app

import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Collections

/** A song heard with the screen off is scrobbled and in the history, under the spelling most plays are on. */
@UnstableApi
class ScrobbleAwayTest {
    /** 44 s of a quiet tone: Last.fm takes no song of 30 s or less. */
    private fun long(): ByteArray {
        val b = wav(); val more = b.copyOfRange(44, 44 + 16000 * 2 * 14)
        val all = java.nio.ByteBuffer.wrap(b + more).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        all.putInt(4, all.capacity() - 8); all.putInt(40, all.capacity() - 44)
        return all.array()
    }

    @Test fun withTheScreenOff() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        assumeTrue("lookups are agreed to here", !Sends.held)
        fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(c)).use { it.readBytes() }
        val host = ConnectHost.current!!
        val q = host.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(host) as Queue
        val follow = Follow.get(ctx); val heard = Heard.get(ctx)
        val prefs = ctx.getSharedPreferences("mild-lastfm", Context.MODE_PRIVATE); val was = prefs.all
        val said = Collections.synchronizedList(mutableListOf<Map<String, String>>()); val pages = Collections.synchronizedList(mutableListOf<lyrics.sources.Spelling>())
        val songs = Host(mapOf("1" to long()))
        val title = "Away ${System.currentTimeMillis() % 100000}"
        val t0 = System.nanoTime()
        fun wait(what: String, secs: Int, ok: () -> Boolean) {
            val end = System.nanoTime() + secs * 1_000_000_000L
            while (System.nanoTime() < end) { if (ok()) { android.util.Log.i("ScrobbleAway", "$what after ${(System.nanoTime() - t0) / 1_000_000} ms"); return }; Thread.sleep(100) }
            throw AssertionError("timed out: $what; said $said, pages $pages")
        }
        fun of(method: String) = said.firstOrNull { it["method"] == method }
        fun counting() = (Counting.javaClass.getDeclaredField("job").apply { isAccessible = true }.get(Counting) as? kotlinx.coroutines.Job)?.isActive == true
        try {
            LastFm.stand = { said.add(it); "{}" }
            LastFm.pages = { pages.add(it); lyrics.sources.Plays(if (it.artist == "A") 9000 else 12) }
            prefs.edit().clear().putString("user", "nobody").putString("key", "test").commit()
            inst.runOnMainSync {
                q.autoplay = false
                q.playList(listOf(q.trackForRow(title, "A & B", "", 44.0, "", "", songs.link("1"))), 0, false, here = true)
            }
            shell("input keyevent KEYCODE_HOME")
            wait("away", 5) { !follow.visible }
            shell("input keyevent KEYCODE_SLEEP")
            wait("now playing", 25) { of("track.updateNowPlaying") != null }
            wait("scrobbled", 40) { of("track.scrobble") != null }
            wait("in the history", 12) { heard.log().any { it.title == title } }
            val np = of("track.updateNowPlaying")!!; val sc = of("track.scrobble")!!
            check(np["artist"] == "A" && np["track"] == title) { np }
            check(sc["artist[0]"] == "A" && sc["track[0]"] == title) { sc }
            check(pages.size == 3) { pages }
            inst.runOnMainSync { q.setPlaying(false) }
            wait("counting stops", 12) { !counting() }
            check(said.count { it["method"] == "track.scrobble" } == 1) { said }
        } finally {
            inst.runOnMainSync { q.setPlaying(false) }
            shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
            LastFm.get(ctx).signOut(); Thread.sleep(500)
            LastFm.stand = null; LastFm.pages = { lyrics.sources.LastFmNames.plays(it) }
            prefs.edit().clear().apply { for ((k, v) in was) if (v is String) putString(k, v) else if (v is Boolean) putBoolean(k, v) }.commit()
            songs.close()
        }
    }
}
