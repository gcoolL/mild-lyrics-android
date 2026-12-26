package lyrics.connect

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import kotlin.test.*

/** A computer says its new song at once, while its link is still looked for: "ld" (the desktop's connect.md, 2026-12-26). */
class LoadingTest {
    private val s = Session(SessionTest.Mem("aaaa000000000001", "Phone"), SessionTest.Player("phone"), OkHttpClient(), "phone",
                            broadcasts = { emptyList() }, port = 45391)

    private fun said(vararg more: Pair<String, JsonPrimitive>) = s.playingOf("pc", JsonObject(mapOf(
        "title" to JsonPrimitive("A Song"), "artist" to JsonPrimitive("Someone"), "art" to JsonPrimitive("https://x/a.jpg"),
        "playing" to JsonPrimitive(false), "pos" to JsonPrimitive(0.0)) + more))

    @Test fun aSongStillLookedForSaysSo() {
        val p = said("ld" to JsonPrimitive(1))
        assertTrue(p.loading)
        assertEquals("A Song", p.title)
        assertEquals("https://x/a.jpg", p.art)
    }

    @Test fun andNoLongerOnceItsIdIsThere() {
        val p = said("sp" to JsonPrimitive("4uLU6hMCjMI75M1A2tKUQC"))
        assertFalse(p.loading)
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", p.spotify)
        assertFalse(said("ld" to JsonPrimitive(0)).loading)
    }
}
