package lyrics.connect

import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.*

/** The cover of a file only the playing device has goes out as "cov", never as `art` (which leaves the network). */
class CoverTest {
    @Test fun aFilesCoverIsToldOnceItIsThere() {
        val lo = InetAddress.getLoopbackAddress()
        val a = Session(SessionTest.Mem("aaaa000000000001", "Phone"), SessionTest.Player("A"), OkHttpClient(), "phone",
                        broadcasts = { emptyList() }, port = 45411, hints = listOf(InetSocketAddress(lo, 45412)))
        val b = Session(SessionTest.Mem("bbbb000000000002", "PC"), SessionTest.Player("B"), OkHttpClient(), "pc",
                        broadcasts = { emptyList() }, port = 45412, hints = listOf(InetSocketAddress(lo, 45411)))
        var row = Row("A File", "Someone", "Album", 200.0)
        var cover = ""
        fun until(what: String, ok: () -> Boolean) {
            val end = mono() + 8.0
            while (mono() < end) { a.update(Now(row, row.title, true, 5.0, 200.0, 0.5, cover = cover)); if (ok()) return; Thread.sleep(50) }
            fail("timed out: $what (${b.state})")
        }
        try {
            assertTrue(b.useCode(a.newKey()))
            until("heard") { b.state?.str("title") == "A File" }
            assertNull(b.state!!["cov"])
            // Found a moment after the song was first told.
            cover = "http://192.168.1.20:40001/s/abc.jpg"
            until("the cover") { b.state?.str("cov") == cover }
            assertNull(b.state!!["art"])
            // A song with a cover of its own online needs none.
            row = row.copy(title = "A Stream", art = "https://x/a.jpg")
            until("the next song") { b.state?.str("title") == "A Stream" }
            assertEquals("https://x/a.jpg", b.state!!.str("art"))
            assertNull(b.state!!["cov"])
        } finally { a.close(); b.close() }
    }
}
