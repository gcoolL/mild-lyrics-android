package lyrics.app

import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import lyrics.connect.Hands
import lyrics.connect.Keep
import lyrics.connect.Row
import lyrics.connect.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** A paired device goes on hearing this phone's song, place and volume while the app is not on screen. */
@UnstableApi
class AwayTest {
    private class Pc : Hands {
        override fun toggle() {}
        override fun play(on: Boolean) {}
        override fun next() {}
        override fun previous() {}
        override fun seek(to: Double) {}
        override fun volume(v: Double) {}
        override fun jump(i: Int) {}
        override fun pause() {}
        override fun toast(text: String) {}
        override fun playRows(rows: List<Row>, pos: Double, playing: Boolean) {}
    }
    private class Mem : Keep {
        override val me = "bbbb0000000000aa"
        override var name = "PC"
        override var key: ByteArray? = null
        override var on = false
        override var cloud = false
        override var known: Map<String, Pair<String, String>> = emptyMap()
        override var old: List<ByteArray> = emptyList()
    }

    @Test fun toldWhileAway() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        val host = ConnectHost.current!!
        /** Unpaired, and that kept: the process ends with the test. */
        fun unpair() { inst.runOnMainSync { host.session.forget() }; Thread.sleep(1000) }
        if (host.paired && host.session.deviceList().filter { !it.here }.all { it.d == "bbbb0000000000aa" }) unpair()   // (a run cut short)
        assumeTrue("the app here is paired already", !host.paired)
        val q = host.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(host) as Queue
        val audio = ctx.getSystemService(android.media.AudioManager::class.java)
        val was = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val songs = Host(mapOf("1" to wav(), "2" to wav()))
        val pc = Session(Mem(), Pc(), okhttp3.OkHttpClient(), "pc", broadcasts = { emptyList() }, port = 45399,
            hints = listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), 45261)))
        fun wait(what: String, secs: Int = 12, ok: () -> Boolean) {
            val end = System.nanoTime() + secs * 1_000_000_000L
            while (System.nanoTime() < end) { if (ok()) return; Thread.sleep(50) }
            throw AssertionError("timed out: $what (${pc.playing()})")
        }
        try {
            var code = ""
            inst.runOnMainSync { code = host.session.newKey(); host.start() }
            assertTrue(pc.useCode(code)); pc.start()
            wait("linked") { pc.deviceList().any { it.online && !it.here } }
            inst.runOnMainSync {
                q.autoplay = false
                q.playList(listOf("1", "2").map { q.trackForRow("Away $it", "Nobody", "", 30.0, "", "", songs.link(it)) }, 0, false, here = true)
            }
            wait("the PC hears the song") { pc.playing()?.title == "Away 1" && pc.playing()?.playing == true }
            inst.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
            Thread.sleep(3000)
            // The place runs on, as it does here.
            var here = 0.0; var there = 0.0
            inst.runOnMainSync { here = q.position(); there = pc.playing()!!.position() }
            assertEquals("place", here, there, 0.6)
            // The volume it sets comes back as set, and stays.
            val most = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            pc.command("vol", 0.8); Thread.sleep(1500)
            assertEquals("volume", 0.8, pc.playing()!!.volume!!, 0.51 / most)
            // A skip is the next song there too, and a pause a pause.
            pc.command("next")
            wait("the next song", 5) { pc.playing()?.title == "Away 2" }
            pc.command("toggle")
            wait("the pause", 5) { pc.playing()?.playing == false }
        } finally {
            inst.runOnMainSync { q.setPlaying(false) }
            unpair()
            pc.close(); audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, was, 0); songs.close()
        }
    }
}
