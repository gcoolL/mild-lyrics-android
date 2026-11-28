package lyrics.connect

import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.*

/**
 * The phone's session against the desktop's own connect.py (scratchpad pc_peer.py, started first
 * with the key file and a TTML). Skipped unless MILD_PC_INTEROP names the key file.
 */
class InteropTest {
    @Test fun phoneAgainstPc() {
        val keyFile = System.getenv("MILD_PC_INTEROP") ?: return
        val ttml = File(System.getenv("MILD_PC_TTML")!!).readText()
        val lo = InetAddress.getLoopbackAddress()
        val p = SessionTest.Player("phone")
        val k = SessionTest.Mem("aaaa00000000bbbb", "Test Phone")
        // MILD_PC_CLOUD: no LAN between them, everything through a local `wrangler dev` of the Worker.
        val cloud = System.getenv("MILD_PC_CLOUD")
        k.cloud = cloud != null
        val s = if (cloud != null) Session(k, p, OkHttpClient(), "phone", broadcasts = { emptyList() }, port = 45441,
            base = cloud)
        else Session(k, p, OkHttpClient(), "phone", broadcasts = { emptyList() }, port = 45341,
            hints = listOf(InetSocketAddress(lo, 45342)))
        fun wait(what: String, secs: Double = 10.0, ok: () -> Boolean) {
            val end = mono() + secs
            while (mono() < end) { if (ok()) { println("PHONE: ok $what"); return }; Thread.sleep(50) }
            fail("timed out: $what")
        }
        wait("key") { File(keyFile).let { it.exists() && it.readText().isNotEmpty() } }
        assertTrue(s.useCode(File(keyFile).readText()))
        val feed = Thread {
            while (!Thread.currentThread().isInterrupted) {
                val n = p.now()
                s.update(n.copy(ttml = { ttml }, lyricsSource = "Phone source",
                    lyricsMeta = { kotlinx.serialization.json.buildJsonObject { put("_source", "spicy") } }))
                if (p.playing) p.pos += 0.05
                runCatching { Thread.sleep(50) }
            }
        }.apply { isDaemon = true; start() }
        try {
            wait("PC's song") { s.playing()?.title == "PC Song" }
            wait("PC's lyrics") { s.lyrics?.second?.contains("<tt") == true }
            println("PHONE: meta ${s.lyricsMeta}")
            assertEquals("4uLU6hMCjMI75M1A2tKUQC", s.playing()!!.spotify)
            assertEquals(s.playing()!!.key, s.lyrics!!.first)
            assertEquals("apple", s.lyricsMeta.str("_source"))
            println("PHONE: lyrics ${s.lyrics!!.second.length} chars from '${s.lyricsSource}', queue ${s.playing()!!.queue.map { it.title }}")
            println("PHONE: position ${"%.1f".format(s.playing()!!.position())} device ${s.playing()!!.device}")
            s.command("toggle")
            wait("PC paused") { s.playing()?.playing == false }
            s.command("toggle")
            Thread.sleep(800)
            s.takeHere()
            wait("handed here") { p.row?.title == "PC Song" }
            println("PHONE: playing ${p.row} queue ${p.queue.map { it.title }} did ${p.did}")
            wait("next from PC", 12.0) { "next" in p.did }
            Thread.sleep(500)
            s.handTo("bbbb00000000aaaa")
            wait("handed back") { s.active == "bbbb00000000aaaa" && "pause" in p.did }
            wait("PC plays again") { s.playing()?.title == "PC Song" && s.playing()?.playing == true }
            println("PHONE: did ${p.did}")
        } finally {
            feed.interrupt()
            s.close()
        }
    }
}
