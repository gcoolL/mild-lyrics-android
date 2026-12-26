package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.*

/** Spicy's search as the desktop asks it, and the album only where the name is ambiguous. */
class SpicySearchTest {

    @BeforeTest fun freshRelay() = spicyRelayReset()

    private fun hit(id: String, title: String, duration: Double, album: String = "A",
                    artists: List<String> = listOf("Band"), explicit: Boolean = false,
                    tier: String = "exact", variants: List<Pair<String, Double>> = emptyList()) = buildJsonObject {
        put("id", id); put("title", title); put("album", album); put("duration", duration)
        put("explicit", explicit); put("tier", tier)
        put("artists", JsonArray(artists.map { JsonPrimitive(it) }))
        put("variants", JsonArray(variants.map { (v, d) -> buildJsonObject { put("id", v); put("duration", d) } }))
    }

    /**
     * Answers a search by whether it carried an album; counts what was asked.
     * Through the relay, as every Spicy request goes: the decision hands out a
     * pass at once, and the relay host answers the API's paths.
     */
    private class Searches(val plain: List<JsonObject>, val withAlbum: List<JsonObject> = emptyList()) : Http {
        val asked = mutableListOf<String>()
        override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? = null
        override fun post(url: String, body: ByteArray, type: String, headers: Map<String, String>): Reply {
            if (url == SPICY_RELAY_DECISION)
                return Reply(200, """{"decisions":[{"tag":"api.hostrelay","data":{"host":"relay.test","pass":"p"}}]}""".toByteArray(), emptyMap())
            asked += url.removePrefix("https://relay.test/rl/pathfor")
            val rows = if ("album=" in url) withAlbum else plain
            val body = buildJsonObject { put("Body", buildJsonObject { put("results", JsonArray(rows)) }) }
            return Reply(200, body.toString().toByteArray(), emptyMap())
        }
    }

    // Each test its own title: the search is kept per run, keyed by what was asked.
    private fun id(n: Int) = "a".repeat(21) + "BCDEFGHIJKLMNOPQRSTUVWXYZ"[n]

    @Test
    fun oneCutIsAskedWithoutTheAlbum() {
        val http = Searches(listOf(hit(id(0), "One Cut", 200.0, variants = listOf(id(1) to 200.5))))
        assertEquals(id(0), spicyTrackId("One Cut", "Band", "One Cut (Deluxe)", 200.0, http))
        assertEquals(1, http.asked.size)
        assertFalse("album=" in http.asked.single())
    }

    @Test
    fun releasesOfOtherLengthsAskTheAlbum() {
        val http = Searches(
            listOf(hit(id(2), "Two Cuts", 200.0), hit(id(3), "Two Cuts", 215.0, album = "Single")),
            withAlbum = listOf(hit(id(3), "Two Cuts", 215.0, album = "Single")))
        assertEquals(id(3), spicyTrackId("Two Cuts", "Band", "Single", 200.0, http))
        assertTrue(http.asked.any { "album=Single" in it })
    }

    @Test
    fun anAlbumSearchNamingAnotherSongIsNotTaken() {
        val http = Searches(
            listOf(hit(id(4), "Three Cuts", 200.0), hit(id(5), "Three Cuts", 215.0)),
            withAlbum = listOf(hit(id(6), "Three Cuts (Remix)", 300.0)))
        assertEquals(id(4), spicyTrackId("Three Cuts", "Band", "Remixes", 200.0, http))
    }

    @Test
    fun aGuestMakesItAnotherRelease() {
        val rows = listOf(hit(id(7), "Guest", 200.0), hit(id(8), "Guest", 230.0, artists = listOf("Band", "Guest")))
        assertFalse(releasesDiffer(SpicyHit(id(7), "Guest", listOf("Band"), "A", 200.0, false, "exact", "", "", emptyList()),
            rows.map { o ->
                SpicyHit(o["id"]!!.jsonPrimitive.content, o["title"]!!.jsonPrimitive.content,
                         o["artists"]!!.jsonArray.map { it.jsonPrimitive.content }, "A",
                         o["duration"]!!.jsonPrimitive.double, false, "exact", "", "", emptyList())
            }))
    }

    @Test
    fun aKeptSearchedIdIsNotSearchedAgain() {
        val store = MemoryStore()
        val http = Searches(listOf(hit(id(9), "Kept", 180.0)))
        assertEquals(id(9), spicyIdFor("songkey-kept", Track("Kept", "Band", length = 180.0), http, store))
        val again = Searches(emptyList())
        assertEquals(id(9), spicyIdFor("songkey-kept", Track("Kept", "Band", length = 180.0), again, store))
        assertTrue(again.asked.isEmpty())
    }

    @Test
    fun theCardsNamesAreAskedFirst() {
        val http = Searches(listOf(hit(id(10), "Real Name", 180.0)))
        val got = spicyIdFor("songkey-card", Track("Track 03", "Band", length = 180.0), http, MemoryStore()) {
            Card(title = "Real Name", artist = "Band", length = 180.0)
        }
        assertEquals(id(10), got)
        assertTrue("title=Real%20Name" in http.asked.first())
    }

    @Test
    fun spotifyLinksAreRead() {
        val sid = "3n3Ppam7vgaVa1iaRUc9Lp"
        assertEquals(sid, spotifyTrackIdOf(sid))
        assertEquals(sid, spotifyTrackIdOf("spotify:track:$sid"))
        assertEquals(sid, spotifyTrackIdOf("https://open.spotify.com/track/$sid?si=abc123"))
        assertEquals(sid, spotifyTrackIdOf("https://open.spotify.com/intl-de/track/$sid"))
        assertNull(spotifyTrackIdOf("https://open.spotify.com/album/$sid"))
        assertNull(spotifyTrackIdOf("Mr. Brightside"))
    }
}
