package lyrics.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tapped line is gone to as the finger lifts; a second tap there makes it a play or pause where the song was. */
@UnstableApi
class TapLineTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun ttml(): String {
        fun t(s: Double) = String.format(java.util.Locale.ROOT, "%.3f", s)
        return "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" itunes:timing=\"Line\"><body><div>" +
            (0 until 10).joinToString("") { i -> "<p begin=\"${t(i * 3.0)}\" end=\"${t(i * 3.0 + 2.9)}\">Line number ${"abcdefghij"[i].toString().repeat(5)}</p>" } + "</div></body></tt>"
    }

    private fun touch(x: Float, y: Float): Long {
        val at = SystemClock.uptimeMillis()
        fun send(a: Int, t: Long) = MotionEvent.obtain(at, t, a, x, y, 0).also { it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; inst.uiAutomation.injectInputEvent(it, false) }
        send(MotionEvent.ACTION_DOWN, at)
        Thread.sleep(45)
        val up = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_UP, up)
        return up
    }

    @Test fun answersAsTheFingerLifts() {
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        val host = ConnectHost.current!!
        val q = host.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(host) as Queue
        val follow = Follow.get(ctx)
        val songs = Host(mapOf("1" to wav()))
        fun wait(what: String, ms: Long = 12_000, ok: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + ms
            while (!ok()) { if (SystemClock.uptimeMillis() > end) throw AssertionError("timed out: $what"); Thread.sleep(3) }
        }
        fun <T> main(f: () -> T): T { var r: T? = null; inst.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
        fun place() = follow.clock.position()
        fun plays() = main { q.isPlaying }
        fun screen() = inst.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        fun shot(n: String) = java.io.File(ctx.filesDir, "tap-$n.png").outputStream().use { screen().compress(Bitmap.CompressFormat.PNG, 90, it) }
        fun differs(a: Bitmap, b: Bitmap): Boolean {
            var d = 0
            for (y in a.height * 22 / 100 until a.height * 84 / 100 step 5) for (x in 0 until a.width step 5)
                if (Math.abs(android.graphics.Color.green(a.getPixel(x, y)) - android.graphics.Color.green(b.getPixel(x, y))) > 30) d++
            return d > 60
        }
        val said = StringBuilder()
        try {
            main { q.autoplay = false; q.playList(listOf(q.trackForRow("Tap Lines Qzx", "Nobody Qzx", "", 30.0, "", "", songs.link("1"))), 0, false, here = true) }
            wait("it plays") { plays() }
            wait("read") { follow.clock.tid != null }
            main { follow.lyrics.push(follow.clock.tid!!, ttml(), "Test", false) }
            Thread.sleep(2000)          // the mini player is up
            val m = ctx.resources.displayMetrics
            val b = screen()
            inst.uiAutomation.executeShellCommand("input tap ${b.width * 3 / 10} ${(b.height - 118 * m.density).toInt()}").close(); Thread.sleep(1500)
            inst.uiAutomation.executeShellCommand("input tap ${b.width * 156 / 1000} ${b.height * 957 / 1000}").close(); Thread.sleep(1500)
            val x = b.width * 0.3f
            val low = b.height * 0.62f; val high = b.height * 0.30f

            // Paused, and still for a while: every loop on the screen has slowed down.
            main { q.setPlaying(false); q.seekTo(1.0) }
            wait("paused") { !plays() && Math.abs(place() - 1.0) < 0.3 }
            Thread.sleep(3500); shot("paused")
            val before = screen(); val was = place()
            var up = touch(x, low)
            wait("the tapped line", 3000) { Math.abs(place() - was) > 1.5 }
            said.append("paused: clock ${SystemClock.uptimeMillis() - up} ms")
            // Pictures first, compared after: comparing one takes longer than the page does to move.
            val looks = List(10) { val a = SystemClock.uptimeMillis() - up; val p = screen(); Triple(a, SystemClock.uptimeMillis() - up, p) }
            val seen = looks.firstOrNull { differs(before, it.third) } ?: throw AssertionError("not seen in ${looks.last().second} ms")
            said.append(", seen in the picture taken at ${seen.first}-${seen.second} ms")
            assertTrue("seen late: $said", seen.first < 200)
            Thread.sleep(900); shot("tapped")
            val line = place()
            assertEquals("a line's own start", 0.0, Math.abs(line - Math.round(line / 3) * 3.0), 0.35)
            assertTrue(!plays())

            // Playing.
            main { q.seekTo(1.0); q.setPlaying(true) }
            wait("plays") { plays() && place() in 1.0..2.5 }; Thread.sleep(700)
            up = touch(x, low)
            wait("the tapped line", 3000) { place() > 5.0 }
            said.append("; playing: clock ${SystemClock.uptimeMillis() - up} ms")
            wait("the player there", 3000) { main { q.position() } > 5.0 }
            said.append(", player ${SystemClock.uptimeMillis() - up} ms")
            wait("it sounds", 3000) { val p = main { q.position() }; plays() && main { q.position() } > p }
            said.append(", sounding ${SystemClock.uptimeMillis() - up} ms")

            // Twice on one spot: paused where it was, not on the line; and again: plays on from there.
            main { q.seekTo(1.0) }; Thread.sleep(1200)
            val from = place()
            touch(x, low); Thread.sleep(90); touch(x, low)
            wait("paused by two taps", 2000) { !plays() }; Thread.sleep(500)
            said.append("; two taps: ${"%.2f".format(from)} -> ${"%.2f".format(main { q.position() })}")
            assertEquals("where it was", from, main { q.position() }, 0.5)
            assertEquals("the words too", from, place(), 0.5)
            assertTrue(!plays())
            touch(x, low); Thread.sleep(90); touch(x, low)
            wait("plays by two taps", 2000) { plays() }; Thread.sleep(600)
            assertTrue("from there: ${place()}", place() - from in 0.0..2.5)

            // Two lines one after the other are two taps: it plays on, at the second.
            touch(x, low); Thread.sleep(90); touch(x, high)
            Thread.sleep(700)
            assertTrue("two lines", plays())
        } finally {
            android.util.Log.i("TapLine", said.toString())
            main { q.setPlaying(false) }
            songs.close()
        }
    }
}
