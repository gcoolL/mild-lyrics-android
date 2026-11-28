package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** The web player's search hit, turned into the Web API's row shape. */
class SpotifyPartnerTest {

    /** Trimmed from a real searchSuggestions answer (September 2026). */
    private val hit = Json.parseToJsonElement("""
        {"__typename":"Track",
         "artists":{"items":[{"profile":{"name":"The Weeknd"},"uri":"spotify:artist:1Xyo4u8uXC1ZmMpatF05PJ"}]},
         "duration":{"totalMilliseconds":200040},
         "id":"0VjIjW4GlUZAMYd2vXMi3b",
         "name":"Blinding Lights",
         "uri":"spotify:track:0VjIjW4GlUZAMYd2vXMi3b"}
    """).jsonObject

    @Test fun rowHasTheWebApiFields() {
        val row = SpotifyPartner.rowOf(hit)
        assertEquals("Blinding Lights", row.textOf("name"))
        assertEquals("0VjIjW4GlUZAMYd2vXMi3b", row.textOf("id"))
        assertEquals(200040.0, row.numOf("duration_ms"))
        assertEquals(listOf("The Weeknd"), row["artists"]!!.jsonArray.map { it.jsonObject.textOf("name") })
    }

    @Test fun idFallsBackToTheUri() {
        val row = SpotifyPartner.rowOf(JsonObject(hit - "id"))
        assertEquals("0VjIjW4GlUZAMYd2vXMi3b", row.textOf("id"))
    }
}
