package lyrics.connect

import okhttp3.OkHttpClient
import java.net.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class StrangersTest {
    private fun waitFor(what: String, secs: Double = 8.0, ok: () -> Boolean) {
        val end = mono() + secs
        while (!ok()) { if (mono() > end) fail("never: $what"); Thread.sleep(20) }
    }

    /** Any host can call: one that never says who it is is let go, and only so many wait at once. */
    @Test fun callersWhoSayNothingAreLetGo() {
        val loop = Executors.newSingleThreadScheduledExecutor()
        val lo = InetAddress.getLoopbackAddress()
        val lan = Lan(Sealer(Code.fresh()), "aaaa000000000001", "A", "phone", loop, 45361, got = { _, _ -> }, changed = {},
                      broadcasts = { emptyList() }, hiWait = 1.0)
        val calls = (1..STRANGERS + 5).map { Socket(lo, lan.callAt) }
        try {
            waitFor("callers held") { lan.strangers.size == STRANGERS }
            Thread.sleep(200)
            assertEquals(STRANGERS, lan.strangers.size)
            waitFor("all let go") { lan.strangers.isEmpty() }
            for (c in calls) { c.soTimeout = 2000; assertTrue(runCatching { while (c.getInputStream().read() >= 0) Unit }.exceptionOrNull() !is SocketTimeoutException) }
        } finally { calls.forEach { it.close() }; lan.close(); loop.shutdownNow() }
    }

    /** Started before the Wi-Fi is up: it gives up after four tries, and starts again later. */
    @Test fun theInternetLinkStartsAgain() {
        val loop = Executors.newSingleThreadScheduledExecutor()
        val door = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val calls = AtomicInteger()
        Thread { while (true) { (runCatching { door.accept() }.getOrNull() ?: break).close(); calls.incrementAndGet() } }.apply { isDaemon = true; start() }
        val http = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        val cloud = Cloud(Sealer(Code.fresh()), "aaaa000000000001", loop, http, "http://127.0.0.1:${door.localPort}", { _, _ -> }, {}, {},
                          backOff = longArrayOf(20), againMs = 600)
        try {
            waitFor("four tries") { calls.get() == 4 }
            Thread.sleep(250)
            assertEquals(4, calls.get())
            waitFor("tries again") { calls.get() >= 8 }
        } finally { cloud.close(); door.close(); loop.shutdown() }
    }
}
