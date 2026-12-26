package lyrics.app

import android.content.Intent
import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import lyrics.connect.Hands
import lyrics.connect.Keep
import lyrics.connect.Now
import lyrics.connect.Row
import lyrics.connect.Session
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** A followed device sending its song's lyrics again (other times, its Spotify id found) leaves the page as it is. */
@UnstableApi
class LyricsAgainTest {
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

    private fun ttml(off: Double, more: String = ""): String {
        fun t(s: Double) = String.format(java.util.Locale.ROOT, "%.3f", s)
        return "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" itunes:timing=\"Word\"><body><div>" +
            (0 until 14).joinToString("") { i ->
                val s = i * 4.0; val e = s + 3.8
                "<p begin=\"${t(s)}\" end=\"${t(e + off)}\"><span begin=\"${t(s)}\" end=\"${t(s + 0.8)}\">Line</span> " +
                    "<span begin=\"${t(s + 0.8)}\" end=\"${t(e + off)}\">${"abcdefghijklmn"[i].toString().repeat(6)}$more</span></p>" } +
            "</div></body></tt>"
    }

    @Test fun amll() = again("amll")
    @Test fun flow() = again("flow")

    private fun again(renderer: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val set = lyrics.viewer.Settings(ctx)
        val was = set.renderer
        set.renderer = renderer
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        val host = ConnectHost.current!!
        fun unpair() { inst.runOnMainSync { host.session.forget() }; Thread.sleep(1000) }
        if (host.paired && host.session.deviceList().filter { !it.here }.all { it.d == "bbbb0000000000aa" }) unpair()
        assumeTrue("the app here is paired already", !host.paired)
        val pc = Session(Mem(), Pc(), okhttp3.OkHttpClient(), "pc", broadcasts = { emptyList() }, port = 45399,
            hints = listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), 45261)))
        val box = java.util.concurrent.atomic.AtomicReference(Now(Row("No Such Song Qzx", "Nobody At All Qzx"), key = "aaaaaaaaaaaaaaaaaaaaaa", playing = true, pos = 17.0, length = 60.0,
            lyricsKey = "1", ttml = { ttml(0.0) }, lyricsSource = "PC"))
        val feed = Thread { while (!Thread.currentThread().isInterrupted) { pc.update(box.get().copy(at = System.currentTimeMillis() / 1000.0)); runCatching { Thread.sleep(50) }.onFailure { return@Thread } } }
        fun shot(name: String, b: Bitmap) = java.io.File(ctx.filesDir, "again-$renderer-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        fun screen() = inst.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        /** The share of the lyrics' part of the screen that is not as it was. */
        fun off(a: Bitmap, b: Bitmap): Double {
            var n = 0; var d = 0
            for (y in a.height * 22 / 100 until a.height * 84 / 100 step 5) for (x in 0 until a.width step 5) {
                n++; if (Math.abs(android.graphics.Color.green(a.getPixel(x, y)) - android.graphics.Color.green(b.getPixel(x, y))) > 45) d++
            }
            return 100.0 * d / n
        }
        try {
            var code = ""
            inst.runOnMainSync { code = host.session.newKey(); host.start() }
            assertTrue(pc.useCode(code)); pc.start(); feed.start()
            val end = System.nanoTime() + 15_000_000_000L
            while (host.playing()?.title != "No Such Song Qzx") { assertTrue("followed", System.nanoTime() < end); Thread.sleep(50) }
            val m = ctx.resources.displayMetrics
            val b = screen()
            inst.uiAutomation.executeShellCommand("input tap ${b.width * 3 / 10} ${(b.height - 118 * m.density).toInt()}").close()
            Thread.sleep(1500)
            inst.uiAutomation.executeShellCommand("input tap ${b.width * 156 / 1000} ${b.height * 957 / 1000}").close()
            Thread.sleep(1500)
            box.set(box.get().copy(playing = false, pos = 22.5))          // stands still, so whatever moves is the page's doing
            Thread.sleep(3500)
            val before = screen(); shot("before", before)
            val still = off(before, screen())
            val said = StringBuilder("still $still")
            var worst = 0.0
            fun burst(what: String) {
                var most = 0.0; val t = System.nanoTime()
                while (System.nanoTime() - t < 1_800_000_000L) { val s = screen(); val d = off(before, s); if (d > most) { most = d; shot(what, s) }; Thread.sleep(30) }
                said.append(", $what $most"); worst = maxOf(worst, most)
            }
            box.set(box.get().copy(lyricsKey = "2", ttml = { ttml(0.001) })); burst("times")
            // (a volume with it: an id alone waits for the next word sent)
            box.set(box.get().copy(volume = 0.4, row = box.get().row!!.copy(sp = "3eekarcy7kvN4yt5ZFzltW"))); burst("id")
            assertTrue("the id arrived", host.playing()?.spotify == "3eekarcy7kvN4yt5ZFzltW")
            android.util.Log.i("LyricsAgain", "$renderer: $said")
            assertTrue("the page moved: $said", worst < still + 0.6)
            box.set(box.get().copy(lyricsKey = "3", ttml = { ttml(0.0, "z") })); Thread.sleep(2500); shot("words", screen())
        } finally { feed.interrupt(); set.renderer = was; unpair(); pc.close() }
    }
}
