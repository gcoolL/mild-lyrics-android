import kotlinx.serialization.json.*
import lyrics.sources.communitySync
import lyrics.sources.spicyMade
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

/** What may not leave as a file: Spicy Lyrics' answers, whichever catalogue. */
class SpicyTermsTest {
    private fun doc(vararg marks: Pair<String, String>) =
        buildJsonObject { put("Type", "Syllable"); marks.forEach { (k, v) -> put(k, v) } }

    @Test fun everySpicyCatalogueIsSpicyMade() {
        for (code in listOf("spl", "aml", "spt")) assertTrue(spicyMade(doc("source" to code)), code)
        assertTrue(spicyMade(doc("_source" to "spicy")))
        assertTrue(spicyMade(doc("_alone" to "spicy", "_via" to "x")))
    }

    @Test fun onlyTheCommunityOneIsACommunitySync() {
        assertTrue(communitySync(doc("source" to "spl")))
        assertFalse(communitySync(doc("source" to "aml")))
    }

    @Test fun wordsLentBySpicyMarkTheSong() {
        fun song(word: String, vararg marks: Pair<String, JsonElement>) = buildJsonObject {
            put("Type", "Syllable"); marks.forEach { (k, v) -> put(k, v) }
            put("Content", buildJsonArray { add(buildJsonObject {
                put("Type", "Vocal")
                put("Lead", buildJsonObject {
                    put("StartTime", 1.0); put("EndTime", 3.0)
                    put("Syllables", buildJsonArray { listOf("what", "the", word, "is", "this").forEachIndexed { i, w -> add(buildJsonObject {
                        put("Text", w); put("IsPartOfWord", false); put("StartTime", 1 + i * 0.4); put("EndTime", 1.4 + i * 0.4) }) } })
                })
            }) })
        }
        val apple = song("f**k", "_source" to JsonPrimitive("apple"))
        val (lent, n) = lyrics.sources.uncensor(apple, listOf(song("fuck", "_spicy" to JsonPrimitive(true), "_spicy_at" to JsonPrimitive(5.0))))
        assertEquals(1, n)
        assertTrue(spicyMade(lent))
        val (free, m) = lyrics.sources.uncensor(apple, listOf(song("fuck", "_source" to JsonPrimitive("lrclib"))))
        assertEquals(1, m)
        assertFalse(spicyMade(free))
    }

    @Test fun othersLeaveFreely() {
        assertFalse(spicyMade(doc("_source" to "apple")))
        assertFalse(spicyMade(doc("_source" to "amll")))
        assertFalse(spicyMade(null))
    }
}

/** Spicy's marks where the desktop puts them: its fetches, the PC's handover, the editor's model, the keep limit. */
class SpicyMarksTest {
    private val ttml = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal">
        <body><div><p begin="1.0" end="2.0"><span begin="1.0" end="1.5">Hello</span> <span begin="1.5" end="2.0">there</span></p></div></body></tt>"""

    @Test fun thePcsSpicyFlagIsHonoured() {
        // What the PC's doc_meta sends with a Spicy sync whose catalogue code says nothing.
        val meta = buildJsonObject { put("_spicy", true); put("source", "") }
        val parsed = lyrics.document.parseTtml(ttml)!!
        assertFalse(spicyMade(parsed))
        assertTrue(spicyMade(lyrics.document.withDocMeta(parsed, meta)))
    }

    @Test fun theMarkSurvivesTheEditorsModel() {
        val body = lyrics.document.withDocMeta(lyrics.document.parseTtml(ttml)!!, buildJsonObject { put("_spicy", true) })
        assertTrue(spicyMade(lyrics.document.toBody(lyrics.document.fromBody(body))))
    }

    @Test fun everyFetchIsStampedWithWhenItCame() {
        val now = System.currentTimeMillis() / 1000.0
        val got = lyrics.sources.spicyDocked(buildJsonObject { put("Type", "Line"); put("source", "unknown") }, "x".repeat(22), now)
        assertTrue(spicyMade(got))
        assertFalse(lyrics.sources.spicyStale(got))
        assertTrue(lyrics.sources.spicyStale(JsonObject(got + ("_spicy_at" to JsonPrimitive(now - 29 * 86400)))))
        // Kept before the stamp existed: cannot say when it came, so it is walked again.
        assertTrue(lyrics.sources.spicyStale(buildJsonObject { put("source", "spl") }))
        assertFalse(lyrics.sources.spicyStale(buildJsonObject { put("_source", "apple") }))
    }

    @Test fun aStoredSpicyAnswerPastTheLimitIsNotReadBack() {
        val dir = kotlin.io.path.createTempDirectory("doccache").toFile()
        val cache = lyrics.sources.DocCache(dir)
        val old = buildJsonObject { put("Type", "Line"); put("_spicy", true); put("_spicy_at", 1.0)
            put("Content", buildJsonArray { add(buildJsonObject { put("Text", "a"); put("StartTime", 1.0); put("EndTime", 2.0) }) }) }
        cache.write("t1", lyrics.sources.Kept(old, "spicy", "Spicy Lyrics", "line"), listOf("spicy"), 2)
        assertEquals(null, cache.read("t1", listOf("spicy"), 2))
        assertFalse(java.io.File(dir, "t1.json").exists())
    }
}
