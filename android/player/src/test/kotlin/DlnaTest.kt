package lyrics.player

import java.net.ServerSocket
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.test.*

/** Casting to a DLNA speaker, against a stand-in that answers as one ([FakeSpeaker]). */
class DlnaTest {
    private val main = Executors.newSingleThreadExecutor()
    private fun <T> on(f: () -> T): T = main.submit<T>(f).get()
    private fun wait(what: String, secs: Double = 5.0, ok: () -> Boolean) {
        val end = System.nanoTime() + (secs * 1e9).toLong()
        while (System.nanoTime() < end) { if (ok()) return; Thread.sleep(20) }
        fail("never: $what")
    }

    /** Somewhere for the speaker to fetch from. */
    private val songs = ServerSocket(0).also { s -> Thread { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break
        c.getInputStream().read(ByteArray(2048)); c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: audio/flac\r\nContent-Length: 5\r\n\r\nsound".toByteArray()); c.close() } }.apply { isDaemon = true; start() } }
    private fun song(n: String, secs: Double) = Served("http://127.0.0.1:${songs.localPort}/$n", "audio/flac", "Rock & \"Roll\" <$n>", "Someone", "https://x/y.jpg?a=1&b=2", secs)

    @Test fun readsATheClock() {
        assertEquals("0:03:25", Dlna.clock(205.9)); assertEquals(205.5, Dlna.seconds("0:03:25.5")); assertNull(Dlna.seconds("NOT_IMPLEMENTED"))
        assertFails { Dlna.open("http://example.com/desc.xml") }; assertFails { Dlna.open("file:///etc/hosts") }
    }

    @Test fun playsASongAndFollowsIt() {
        val f = FakeSpeaker(); val d = Dlna.open(f.location)
        assertEquals("Stand-in & Co", d.name)
        var ended = 0; var broke = ""
        val s = on { Speaker(d, { main.execute(it) }) }; s.ended = { ended++ }; s.broke = { broke = it }
        wait("volume") { on { s.volume } == 0.3f }
        on { s.load({ song("one", 60.0) }, 20.0, 60.0, true) }
        wait("sounding from 20 s") { on { !s.loading && s.position() > 20.5 } && f.place() > 20 }
        assertEquals("sound", String(f.fetched)); assertTrue("Rock &amp; &quot;Roll&quot; &lt;one&gt;" in f.meta && "a=1&amp;b=2" in f.meta, f.meta)
        // The place is right to a few tenths though the speaker tells whole seconds only.
        Thread.sleep(2500)
        val off = (0 until 10).map { Thread.sleep(60); on { s.position() } - f.place() }
        println("off by ${off.minOf { it }} to ${off.maxOf { it }} s"); assertTrue(off.all { abs(it) < 0.4 }, off.toString())
        on { s.volume(0.55f) }; wait("volume set") { f.volume == 55 }
        on { s.pause() }; wait("paused") { "Pause" in f.did }; val held = on { s.position() }; Thread.sleep(600); assertEquals(held, on { s.position() }, 1.01)
        on { s.play() }; Thread.sleep(400); on { s.seek(50.0) }; wait("seek") { "Seek 0:00:50" in f.did && f.place() > 50 }
        // Paused at the speaker, and played again there.
        Thread.sleep(2500); f.remote("PAUSED_PLAYBACK"); wait("pause from there") { on { !s.playing } }
        f.remote("PLAYING"); wait("play from there") { on { s.playing } }
        on { s.seek(58.0) }; wait("the end", 6.0) { ended == 1 }; assertEquals("", broke)
        on { s.close() }; wait("let go") { f.did.last() == "Stop" }; f.close()
    }

    @Test fun waitsPausedAndSaysWhatWentWrong() {
        val f = FakeSpeaker(); var broke = ""
        val s = on { Speaker(Dlna.open(f.location), { main.execute(it) }) }; s.broke = { broke = it }
        on { s.load({ song("two", 60.0) }, 12.0, 60.0, false) }; Thread.sleep(500)
        assertTrue(f.did.isEmpty()); assertEquals(12.0, on { s.position() })
        on { s.play() }; wait("from 12 s") { "Seek 0:00:12" in f.did }
        // Another song before that one is through: only the last sounds.
        on { s.load({ Thread.sleep(300); song("three", 60.0) }, 0.0, 60.0, true); s.load({ song("four", 60.0) }, 0.0, 60.0, true) }
        wait("the last one") { "four" in f.meta && on { !s.loading } }; assertFalse("three" in f.meta)
        on { s.load({ null }, 0.0, 0.0, true) }; wait("no sound for it") { broke == "no sound for this song" }
        f.refuse = true; on { s.load({ song("five", 60.0) }, 0.0, 60.0, true) }; wait("refused") { "714" in broke }
        f.refuse = false; f.dumb = true; on { s.load({ song("six", 60.0) }, 0.0, 60.0, true) }; wait("never started", 14.0) { "did not start" in broke }
        on { s.close() }; f.close()
    }
}
