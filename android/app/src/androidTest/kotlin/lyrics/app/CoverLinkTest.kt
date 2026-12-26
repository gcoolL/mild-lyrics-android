package lyrics.app

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import lyrics.connect.Hands
import lyrics.connect.Keep
import lyrics.connect.Row
import lyrics.connect.Session
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A computer that only shows the phone's own file gets a link to its cover ("cov"), and the link gives the picture.
 * Wants a file titled "Cover Test" with a red picture in it, and one titled "Bare Test" without, in the phone's music.
 */
@UnstableApi
class CoverLinkTest {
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
        override val me = "bbbb0000000000ab"
        override var name = "PC"
        override var key: ByteArray? = null
        override var on = false
        override var cloud = false
        override var known: Map<String, Pair<String, String>> = emptyMap()
        override var old: List<ByteArray> = emptyList()
    }

    @Test fun theCoverIsServed() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        val host = ConnectHost.current!!
        assumeTrue("the app here is paired already", !host.paired)
        val q = host.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(host) as Queue
        val pc = Session(Mem(), Pc(), okhttp3.OkHttpClient(), "pc", broadcasts = { emptyList() }, port = 45398,
            hints = listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), 45261)))
        val field = Session::class.java.getDeclaredField("state").apply { isAccessible = true }
        fun said(k: String) = (field.get(pc) as? JsonObject)?.get(k)?.jsonPrimitive?.content
        fun wait(what: String, secs: Int = 12, ok: () -> Boolean) {
            val end = System.nanoTime() + secs * 1_000_000_000L
            while (System.nanoTime() < end) { if (ok()) return; Thread.sleep(50) }
            throw AssertionError("timed out: $what (${field.get(pc)})")
        }
        try {
            var code = ""
            inst.runOnMainSync { q.rescan(); code = host.session.newKey(); host.start() }
            wait("the songs") { q.tracks.any { it.title == "Cover Test" } && q.tracks.any { it.title == "Bare Test" } }
            assertTrue(pc.useCode(code)); pc.start()
            wait("linked") { pc.deviceList().any { it.online && !it.here } }
            fun play(title: String) = inst.runOnMainSync {
                q.autoplay = false
                q.playList(listOf(q.tracks.first { it.title == title }), 0, false, here = true)
            }
            play("Cover Test")
            wait("the cover") { said("title") == "Cover Test" && said("cov") != null }
            assertNull(said("art"))
            val link = said("cov")!!
            assertTrue(link, Regex("http://[0-9.]+:[0-9]+/s/[0-9a-f]+\\.jpg").matches(link))
            // As a computer asks for it (the app itself refuses plain http).
            val u = java.net.URI(link)
            val answer = Socket(u.host, u.port).use { s ->
                s.getOutputStream().write("GET ${u.path} HTTP/1.1\r\nHost: ${u.host}\r\n\r\n".toByteArray())
                s.getInputStream().readBytes()
            }
            val body = answer.toString(Charsets.ISO_8859_1).indexOf("\r\n\r\n") + 4
            val head = String(answer, 0, body, Charsets.ISO_8859_1)
            assertTrue(head, head.startsWith("HTTP/1.1 200") && "image/jpeg" in head)
            val pic = BitmapFactory.decodeByteArray(answer, body, answer.size - body)
            assertNotNull("no picture in ${answer.size - body} bytes", pic)
            val c = pic.getPixel(pic.width / 2, pic.height / 2)
            assertTrue("colour ${Integer.toHexString(c)}", android.graphics.Color.red(c) > 200 && android.graphics.Color.blue(c) < 60)
            play("Bare Test")
            wait("the bare one") { said("title") == "Bare Test" }
            Thread.sleep(1500)
            assertNull(said("cov"))
        } finally {
            inst.runOnMainSync { q.setPlaying(false); host.session.forget() }
            Thread.sleep(1000)
            pc.close()
        }
    }
}
