package lyrics.app

import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import lyrics.connect.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** The screen coming on, the app opened and the network back each check the Mild Connect links, and the song is the PC's of now. */
@UnstableApi
class WakeAppTest {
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
    // The higher id: the phone does the calling, which is the slower way round.
    private class Mem : Keep {
        override val me = "ffffffffffffffaa"
        override var name = "PC"
        override var key: ByteArray? = null
        override var on = false
        override var cloud = false
        override var known: Map<String, Pair<String, String>> = emptyMap()
        override var old: List<ByteArray> = emptyList()
    }

    @Test fun checksWhenItWakes() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        fun sh(c: String) { inst.uiAutomation.executeShellCommand(c).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        inst.startActivitySync(open)
        Thread.sleep(3000)
        val host = ConnectHost.current!!
        assumeTrue("the app here is paired already", !host.paired)
        val said = java.util.concurrent.CopyOnWriteArrayList<String>()
        host.session.log = { said += it; android.util.Log.i("MildConnect", it) }
        val pc = Session(Mem(), Pc(), okhttp3.OkHttpClient(), "pc", broadcasts = { emptyList() }, port = 45399,
            hints = listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), 45261)))
        val box = java.util.concurrent.atomic.AtomicReference("One")
        val feed = Thread { while (!Thread.currentThread().isInterrupted) {
            pc.update(Now(Row(box.get(), "Nobody Qzx"), key = box.get(), playing = true, pos = 10.0, length = 60.0, at = System.currentTimeMillis() / 1000.0))
            runCatching { Thread.sleep(50) }.onFailure { return@Thread } } }
        fun wait(what: String, ms: Long, ok: () -> Boolean): Long {
            val from = System.nanoTime()
            while (!ok()) { if ((System.nanoTime() - from) / 1_000_000 > ms) throw AssertionError("timed out: $what: $said"); Thread.sleep(5) }
            return (System.nanoTime() - from) / 1_000_000
        }
        fun f(o: Any, n: String): Any? = o.javaClass.getDeclaredField(n).apply { isAccessible = true }.get(o)
        /** The PC lets go of the phone without its hearing of it, and plays another song. */
        fun lose(next: String) {
            (f(pc, "loop") as java.util.concurrent.ScheduledExecutorService).submit {
                (f(pc, "lan") as Lan).peers.values.filter { it.up }.forEach { p -> p.sock = null; p.out = null; p.up = false }
                pc.javaClass.getDeclaredMethod("peersChanged").apply { isAccessible = true }.invoke(pc)
            }.get()
            box.set(next); said.clear()
        }
        val out = StringBuilder()
        try {
            var code = ""
            inst.runOnMainSync { code = host.session.newKey(); host.start() }
            assertTrue(pc.useCode(code)); feed.start()
            wait("followed", 15_000) { host.session.playing()?.title == "One" }

            sh("input keyevent KEYCODE_SLEEP"); Thread.sleep(1500)
            lose("Two"); sh("input keyevent KEYCODE_WAKEUP")
            wait("the screen seen", 3000) { said.any { it.startsWith("awake: screen on") } }
            out.append("screen on ${wait("the song of now", 5000) { host.session.playing()?.title == "Two" }} ms")
            sh("wm dismiss-keyguard"); Thread.sleep(800)

            sh("input keyevent KEYCODE_HOME"); Thread.sleep(1500)
            lose("Three"); ctx.startActivity(open)
            wait("the app seen", 4000) { said.any { it.startsWith("awake: opened") } }
            out.append(", opened ${wait("the song of now", 5000) { host.session.playing()?.title == "Three" }} ms")

            sh("cmd connectivity airplane-mode enable"); Thread.sleep(2500)
            lose("Four"); sh("cmd connectivity airplane-mode disable")
            wait("the network seen", 30_000) { said.any { it.startsWith("awake: network") } }
            out.append(", network ${wait("the song of now", 5000) { host.session.playing()?.title == "Four" }} ms")
        } finally {
            android.util.Log.i("WakeApp", "$out")
            sh("cmd connectivity airplane-mode disable")
            feed.interrupt(); pc.close()
            inst.runOnMainSync { host.session.forget() }
        }
    }
}
