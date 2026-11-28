package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The desktop's credits parsing (`tests/test_credits.py`), on stand-in answers. */
class CreditsTest {
    private fun j(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun appleSortsProductionIntoProducersAndEngineers() {
        val got = appleParse(j("""{"data":[
          {"attributes":{"kind":"composer-and-lyrics"},"relationships":{"credit-artists":{"data":[
            {"attributes":{"name":"Abel  Tesfaye","roleNames":["Composer","Lyricist"]}},
            {"attributes":{"name":"Max Martin","roleNames":["Composer"]}}]}}},
          {"attributes":{"kind":"production-and-engineering"},"relationships":{"credit-artists":{"data":[
            {"attributes":{"name":"Max Martin","roleNames":["Producer"]}},
            {"attributes":{"name":"Serban Ghenea","roleNames":["Mixing Engineer"]}}]}}},
          {"attributes":{"kind":"performer"},"relationships":{"credit-artists":{"data":[
            {"attributes":{"name":"The Weeknd","roleNames":["Vocals","Synthesizer"]}}]}}}]}"""))
        assertEquals(listOf("Written by", "Produced by", "Performed by", "Mixed and engineered by"), got.map { it.first })
        assertEquals("Abel Tesfaye", got[0].second[0].name)
        assertEquals("Composer, Lyricist", got[0].second[0].role)
        assertEquals("Max Martin", got[1].second.single().name)
        assertEquals("Serban Ghenea", got[3].second.single().name)
        assertEquals("Vocals, Synthesizer", got[2].second.single().role)
    }

    @Test fun musicBrainzReadsRecordingAndWorkRelations() {
        val got = mbParse(j("""{"relations":[
          {"type":"producer","artist":{"name":"P","id":"p1"}},
          {"type":"mix","artist":{"name":"M","id":"m1"}},
          {"type":"performance","work":{"relations":[
            {"type":"composer","artist":{"name":"W","id":"w1"}},
            {"type":"lyricist","artist":{"name":"W","id":"w1"}}]}}]}"""))
        assertEquals(listOf("Written by", "Produced by", "Mixed and engineered by"), got.map { it.first })
        assertEquals(1, got[0].second.size)       // the same person twice is listed once
        assertEquals("w1", got[0].second[0].mbid)
    }

    @Test fun recordingsByIsrcThenLengthNeverVideosOrPoorMatches() {
        val recs = listOf(
            j("""{"id":"a","score":100,"length":200000}"""),
            j("""{"id":"b","score":100,"length":200000,"isrcs":["USX"]}"""),
            j("""{"id":"c","score":100,"length":260000}"""),
            j("""{"id":"d","score":100,"video":true}"""),
            j("""{"id":"e","score":50}"""),
            j("""{"id":"f","score":95}"""))
        assertEquals(listOf("b", "a", "f"), mbOrder(recs, "usx", 201.0))
    }

    @Test fun writersFromTheLyricFile() {
        val got = creditsFromDoc(j("""{"SongWriters":["Max  Martin","max martin","Ali Payami"]}"""))!!
        assertEquals(listOf("Max Martin", "Ali Payami"), got.groups.single().second.map { it.name })
        assertNull(creditsFromDoc(j("""{}""")))
    }
}
