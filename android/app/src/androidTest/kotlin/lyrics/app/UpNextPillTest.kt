package lyrics.app

import android.content.Intent
import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.net.InetAddress

/** The next song is named in a status popup as the song runs out, and the popup goes with a tap or a pause. */
@UnstableApi
class UpNextPillTest {
    /** The songs, served as a device on the network serves its files. */
    private class Host(val files: Map<String, ByteArray>) : AutoCloseable {
        private val me = java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .first { it is java.net.Inet4Address && it.isSiteLocalAddress }
        private val s = java.net.ServerSocket(0, 20, me)
        fun link(n: String) = "http://${me.hostAddress}:${s.localPort}/c/$n"
        init {
            Thread { while (!s.isClosed) runCatching { val c = s.accept(); Thread { runCatching { c.use(::answer) } }.start() } }.start()
        }
        private fun answer(c: java.net.Socket) {
            val head = c.getInputStream().bufferedReader().let { i -> generateSequence { i.readLine()?.ifEmpty { null } }.toList() }
            val b = files[head[0].split(" ")[1].substringAfterLast("/")] ?: return
            val range = head.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.split("-")
            val from = range?.get(0)?.toIntOrNull() ?: 0
            val to = minOf(range?.getOrNull(1)?.toIntOrNull() ?: (b.size - 1), b.size - 1)
            val o = c.getOutputStream()
            o.write(("HTTP/1.1 ${if (range != null) "206 Partial Content" else "200 OK"}\r\nContent-Type: audio/wav\r\nAccept-Ranges: bytes\r\n" +
                "Content-Length: ${to - from + 1}\r\nContent-Range: bytes $from-$to/${b.size}\r\nConnection: close\r\n\r\n").toByteArray())
            o.write(b, from, to - from + 1); o.flush()
        }
        override fun close() = s.close()
    }

    /** Half a minute of a quiet tone. */
    private fun wav(): ByteArray {
        val rate = 16000; val n = rate * 30; val b = java.nio.ByteBuffer.allocate(44 + n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) b.putShort((Math.sin(i * 0.17) * 900).toInt().toShort())
        return b.array()
    }

    @Test fun namesTheNextSong() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(2500)
        val host = ConnectHost.current!!
        val q = host.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(host) as Queue
        val songs = Host(mapOf("1" to wav(), "2" to wav()))
        fun shot(n: String) = File(ctx.filesDir, "upnext-$n.png").outputStream().use {
            inst.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        /** The mini player over the tabs, then Lyrics. */
        fun openLyrics() {
            val m = ctx.resources.displayMetrics
            val b = inst.uiAutomation.takeScreenshot()
            inst.uiAutomation.executeShellCommand("input tap ${b.width * 3 / 10} ${(b.height - 118 * m.density).toInt()}").close()
            Thread.sleep(1500)
            inst.uiAutomation.executeShellCommand("input tap ${b.width * 156 / 1000} ${b.height * 957 / 1000}").close()     // Lyrics, at the foot
        }
        fun pill() = Pills.now?.text?.takeIf { it.startsWith("Up next") }
        fun wait(what: String, secs: Int, ok: () -> Boolean) {
            val end = System.nanoTime() + secs * 1_000_000_000L
            while (System.nanoTime() < end) { if (ok()) return; Thread.sleep(30) }
            shot("late"); throw AssertionError("timed out: $what (${Pills.now?.text})")
        }
        val long = "A Song With A Very Long Name That Never Fits On One Line (Extended Version)"
        try {
            inst.runOnMainSync {
                q.autoplay = false
                q.playList(listOf("Pill One" to "1", long to "2").map { (t, n) -> q.trackForRow(t, "Nobody", "", 30.0, "", "", songs.link(n)) },
                           0, false, here = true)
            }
            wait("the song plays", 10) { q.isPlayingNow(inst) }
            openLyrics(); Thread.sleep(2000); shot("open")
            assertNull("not yet", pill())
            inst.runOnMainSync { q.seekTo(16.0) }
            wait("the popup", 5) { pill() != null }
            assertEquals("Up next: $long \u00b7 Nobody", pill())
            Thread.sleep(700); shot("shown")
            // A tap puts it away, and it stays away.
            val b = inst.uiAutomation.takeScreenshot()
            inst.uiAutomation.executeShellCommand("input tap ${b.width / 2} ${b.height * 88 / 1000}").close()
            wait("a tap puts it away", 3) { pill() == null }
            Thread.sleep(800); assertNull(pill())
            // Sought back and there again: it comes again, and goes with a pause.
            inst.runOnMainSync { q.seekTo(5.0) }; Thread.sleep(1200)
            inst.runOnMainSync { q.seekTo(16.0) }
            wait("the popup again", 5) { pill() != null }
            inst.runOnMainSync { q.setPlaying(false) }
            wait("it goes with a pause", 4) { pill() == null }
            Thread.sleep(500); shot("paused")
        } finally { inst.runOnMainSync { q.setPlaying(false) }; songs.close() }
    }

    private fun Queue.isPlayingNow(inst: android.app.Instrumentation): Boolean { var on = false; inst.runOnMainSync { on = isPlaying }; return on }
}
