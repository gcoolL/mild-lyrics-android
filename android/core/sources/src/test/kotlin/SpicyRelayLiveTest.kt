package lyrics.sources

import kotlin.test.Test

/** The real relay, once: only with MILD_LIVE_SPICY=1 (it spends a decision and a request). */
class SpicyRelayLiveTest {
    @Test fun askTheRealRelay() {
        if (System.getenv("MILD_LIVE_SPICY") != "1") return
        spicyRelayReset()
        spicyAppVersion = System.getenv("MILD_VERSION") ?: "1.0.01"
        val walk = Walk()
        val t0 = System.nanoTime()
        val doc = fromSpicy(System.getenv("MILD_TRACK") ?: "4cOdK2wGLETKBW3PvgPWqT", OkHttp(walk), walk)
        println("LIVE: ${(System.nanoTime() - t0) / 1_000_000} ms, faults ${walk.faultsNow()}, " +
                "type ${doc?.get("Type")}, source ${doc?.get("source")}, spicy ${doc?.get("_spicy")}, lines ${lyrics.document.items(doc).size}")
    }
}
