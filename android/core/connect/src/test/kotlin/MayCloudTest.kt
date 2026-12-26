package lyrics.connect

import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The server is not reached without a yes, whatever "Also over the internet" says; a yes and a no work at once. */
class MayCloudTest {
    @Test fun askedFirst() {
        val door = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val knocks = AtomicInteger()
        Thread { while (true) runCatching { door.accept() }.onSuccess { knocks.incrementAndGet(); it.close() }.onFailure { return@Thread } }
            .apply { isDaemon = true; start() }
        val keep = SessionTest.Mem("aaaa0000000000c1", "Phone").apply { cloud = true }
        var may = false
        val s = Session(keep, SessionTest.Player("A"), OkHttpClient(), "phone", broadcasts = { emptyList() }, port = 45341, hints = emptyList())
        s.base = "http://127.0.0.1:${door.localPort}"
        s.mayCloud = { may }
        fun until(ok: () -> Boolean): Boolean { for (i in 0 until 100) { if (ok()) return true; Thread.sleep(50) }; return false }
        try {
            s.newKey()
            assertTrue(until { s.said().startsWith("looking") })
            Thread.sleep(500)
            assertEquals(0, knocks.get(), "paired and on, with no yes")
            may = true; s.serverMoved()
            assertTrue(until { knocks.get() > 0 }, "a yes connects")
            may = false; s.serverMoved()
            Thread.sleep(300)
            val then = knocks.get()
            Thread.sleep(2500)              // past the first back-off
            assertEquals(then, knocks.get(), "a no ends it for good")
            assertTrue(s.on, "the local network stays")
        } finally { s.close(); door.close() }
    }
}
