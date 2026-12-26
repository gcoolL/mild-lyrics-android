package lyrics.player

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.test.Test

/** Live, only with MILD_LIVE=1: how YouTube treats the links it hands out -- each one's client, format and size, and what its ranges answer. */
class LinksProbe {
    private fun q(u: String, k: String) = Regex("[?&]$k=([^&]*)").find(u)?.groupValues?.get(1).orEmpty()
    private fun range(u: String, a: Long, b: Long): String {
        val t = System.nanoTime()
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.setRequestProperty("Range", "bytes=$a-$b")
        return runCatching {
            val code = c.responseCode
            val n = if (code < 400) c.inputStream.use { it.readBytes().size } else 0
            "$code/${n / 1024}K/${(System.nanoTime() - t) / 1_000_000}ms"
        }.getOrElse { it.javaClass.simpleName }.also { c.disconnect() }
    }

    @Test
    fun probe() {
        if (System.getenv("MILD_LIVE") != "1") return
        // MILD_IDS: those videos, once each (a block is not made worse by asking it often).
        val some = System.getenv("MILD_IDS")?.split(",")?.filter { it.isNotBlank() }
        val ids = some ?: listOf("kPa7bsKwL-c", "dQw4w9WgXcQ", "kJQP7kiw5Fk", "JGwWNGJdvx8", "fJ9rUzIMcZQ", "hT_nvWreIhg")
        val each = if (some != null) 1 else 3
        val yt = YouTubeMusic()
        val pool = Executors.newFixedThreadPool(3)
        ids.map { id -> pool.submit<String> {
            val page = "https://www.youtube.com/watch?v=$id"
            (1..each).joinToString("\n") { n ->
                val u = yt.resolve(Track(-1, page, "", "", "", -1, 0.0, 0, 0)) ?: return@joinToString "LINK $id #$n none"
                val size = q(u, "clen").toLongOrNull() ?: 0L
                val m = 1L shl 20
                val got = listOf(range(u, 0, m - 1), range(u, m, 2 * m - 1), range(u, size - m, size - 1))
                val again = if (got.any { it.startsWith("403") }) { Thread.sleep(3000); " after3s=" + range(u, 0, m - 1) } else ""
                "LINK $id #$n c=${q(u, "c")} itag=${q(u, "itag")} clen=$size lasts=${(q(u, "expire").toLongOrNull() ?: 0) - System.currentTimeMillis() / 1000}s pot=${q(u, "pot").isNotEmpty()} $got$again"
            }
        } }.forEach { println(runCatching { it.get() }.getOrElse { e -> "LINK failed $e" }) }
        pool.shutdown()
    }
}
