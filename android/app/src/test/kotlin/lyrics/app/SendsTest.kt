package lyrics.app

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import lyrics.player.Net

class SendsTest {
    @After fun free() { Net.held = false; Sends.updating = false }

    @Test fun `where the question stands at a start`() {
        assertEquals(Sends.SETUP, Sends.first("", false))
        assertEquals("closed halfway through the setup", Sends.SETUP, Sends.first(Sends.SETUP, false))
        assertEquals("settings from before the question", Sends.ASK, Sends.first("", true))
        assertEquals(Sends.ASK, Sends.first(Sends.ASK, true))
        for (on in listOf(true, false)) for (a in listOf(Sends.STAY, Sends.AGREED)) assertEquals(a, Sends.first(a, on))
        assertEquals("an answer nobody gives", Sends.ASK, Sends.first("yes", true))
    }

    @Test fun `held, only this network is reached`() {
        Net.held = true
        for (h in listOf("api.deezer.com", "music.163.com", "github.com", "8.8.8.8", "raspy-snowflake-c23c.gcoolltm.workers.dev"))
            assertFalse(h, Sends.may(h))
        for (h in listOf("192.168.1.20", "10.0.0.4", "127.0.0.1", "localhost", "[fe80::1]", "[fd12::1]")) assertTrue(h, Sends.may(h))
        Sends.updating = true
        assertTrue(Sends.may("api.github.com"))
        assertFalse("AMLL's songs are on GitHub too", Sends.may("raw.githubusercontent.com"))
    }

    @Test fun `our server has an answer of its own`() {
        Net.held = false
        assertTrue(Sends.may("api.deezer.com"))
        assertFalse(Sends.may("raspy-snowflake-c23c.gcoolltm.workers.dev"))
    }

    @Test fun `listening is asked about once`() {
        assertTrue("on from before it was asked", Sends.soundAt(null, true, true))
        assertFalse("never used", Sends.soundAt(null, true, false))
        assertTrue(Sends.soundAt("yes", true, false))
        assertFalse("switched on by a restored backup", Sends.soundAt("no", true, true))
        assertFalse("the old phone's yes", Sends.soundAt("yes", false, true))
        assertFalse(Sends.soundAt(null, false, true))
    }

    @Test fun `held is offline whatever is set`() {
        Net.held = true
        for (m in listOf("on", "off", "auto")) assertTrue(m, Net.offline(m))
        Net.held = false
        assertFalse(Net.offline("off"))
    }

    @Test fun `the numbers follow the switches`() {
        val all = listOf("spicy", "apple", "amll", "unison", "netease", "kugou", "qq", "kuwo", "lrcred", "lrclib")
        val (t, w) = sentTo(all, true)
        assertEquals("What you play is sent to 10 services", t)
        assertTrue(w, ", four of them in China," in w && w.endsWith("Nothing is sent until you agree."))
        val (one, said) = sentTo(listOf("lrclib"), false)
        assertEquals("What you play is sent to 1 service", one)
        assertFalse("China" in said || "until you agree" in said)
        assertEquals("No lyric service is on", sentTo(emptyList(), true).first)
    }

    @Test fun `a refused request is refused once`() {
        Net.held = true
        var asked = 0
        val gate = Sends.Gate(null)
        val http = okhttp3.OkHttpClient.Builder().callTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .proxySelector(object : java.net.ProxySelector() {
                override fun select(uri: java.net.URI?) = run { asked++; gate.select(uri) }
                override fun connectFailed(u: java.net.URI?, a: java.net.SocketAddress?, e: java.io.IOException?) {}
            }).build()
        val e = runCatching { http.newCall(okhttp3.Request.Builder().url("https://example.com/").build()).execute() }.exceptionOrNull()
        assertTrue("$e", e is java.net.ProtocolException)
        assertEquals(1, asked)
    }
}
