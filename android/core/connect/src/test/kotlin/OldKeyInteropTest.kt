package lyrics.connect

import okhttp3.OkHttpClient
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.*

/**
 * A device left on an old key, brought along -- the phone's session against the desktop's own
 * connect.py (scratchpad pc_oldkey_peer.py, started with the same folder and the other role).
 * MILD_PC_OLDKEY names the folder, MILD_PC_ROLE says which side the PHONE is: "fresh" (the phone
 * moves, the PC is brought along) or "stale". Skipped without them.
 */
class OldKeyInteropTest {
    @Test fun broughtAlongAcrossApps() {
        val dir = File(System.getenv("MILD_PC_OLDKEY") ?: return)
        val role = System.getenv("MILD_PC_ROLE") ?: return
        val lo = InetAddress.getLoopbackAddress()
        val k = SessionTest.Mem("aaaa000000000071", "Test Phone")
        val s = Session(k, SessionTest.Player("phone"), OkHttpClient(), "phone", broadcasts = { emptyList() },
            port = 45371, hints = listOf(InetSocketAddress(lo, 45372)))
        fun f(n: String) = File(dir, n)
        fun wait(what: String, secs: Double = 30.0, ok: () -> Boolean) {
            val end = mono() + secs
            while (mono() < end) { if (ok()) { println("PHONE: ok $what"); return }; Thread.sleep(100) }
            fail("timed out: $what")
        }
        fun pcOnline() = s.deviceList().any { !it.here && it.online }
        try {
            if (role == "fresh") {
                f("key").writeText(s.newKey())
                wait("PC linked") { pcOnline() }
                wait("PC off") { f("stopped").exists() }
                assertTrue(s.useCode(Code.of(Code.fresh())))
                f("moved").writeText("1")
                wait("PC brought along") { f("done").exists() && f("done").readText() == s.code() }
                wait("linked again") { pcOnline() }
            } else {
                wait("PC's code") { f("key").exists() }
                assertTrue(s.useCode(f("key").readText()))
                wait("PC linked") { pcOnline() }
                s.stop()
                f("stopped").writeText("1")
                wait("PC moved") { f("moved").exists() }
                s.start()
                wait("brought along") { s.code() == f("newcode").readText() }
                wait("linked again") { pcOnline() }
                f("done").writeText(s.code()!!)
            }
        } finally { s.close() }
    }
}
