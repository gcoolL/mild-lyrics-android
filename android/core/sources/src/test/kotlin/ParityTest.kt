package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.*

/** The new ports that have no desktop goldens yet, checked by hand-made cases. */
class ParityTest {

    private fun line(text: String, s: Double, words: List<String>, step: Double = 0.4) = buildJsonObject {
        put("Text", text)
        put("StartTime", s)
        put("EndTime", s + words.size * step)
        put("Lead", buildJsonObject {
            put("Syllables", JsonArray(words.mapIndexed { k, w -> buildJsonObject {
                put("Text", w); put("IsPartOfWord", false)
                put("StartTime", s + k * step); put("EndTime", s + (k + 1) * step)
            } }))
        })
    }

    private fun doc(vararg lines: JsonObject) = buildJsonObject {
        put("Type", "Syllable"); put("Content", JsonArray(lines.toList()))
    }

    @Test
    fun spicyDocumentIsDocked() {
        val raw = buildJsonObject {
            put("Type", "Syllable")
            put("source", "spicy_lyrics")
            put("UploadAttribution", buildJsonObject { put("Maker", buildJsonObject { put("username", "kiri") }) })
            put("Content", JsonArray(listOf(buildJsonObject { put("Text", "zero​width") })))
        }
        val got = spicyDocked(raw, "4uLU6hMCjMI75M1A2tKUQC")
        assertEquals("spl", got["source"]!!.jsonPrimitive.content)
        assertTrue("TTMLUploadMetadata" in got && "UploadAttribution" !in got)
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", got["id"]!!.jsonPrimitive.content)
        assertEquals("zerowidth", got["Content"]!!.jsonArray[0].jsonObject["Text"]!!.jsonPrimitive.content)
        assertTrue(spicyAsks("4uLU6hMCjMI75M1A2tKUQC"))
        assertFalse(spicyAsks("Artist - Title"))
    }

    @Test
    fun uncensorFillsAMaskFromTheDonor() {
        val ours = doc(line("what the f**k is this", 1.0, listOf("what", "the", "f**k", "is", "this")),
                       line("and more words follow here", 4.0, listOf("and", "more", "words", "follow", "here")))
        val donor = doc(line("what the fuck is this", 1.0, listOf("what", "the", "fuck", "is", "this")),
                        line("and more words follow here", 4.0, listOf("and", "more", "words", "follow", "here")))
        assertEquals(1, maskedWords(ours))
        val (got, n) = uncensor(ours, listOf(donor))
        assertEquals(1, n)
        assertEquals(0, maskedWords(got))
        val text = got!!["Content"]!!.jsonArray[0].jsonObject["Lead"]!!.jsonObject["Syllables"]!!.jsonArray
            .joinToString(" ") { it.jsonObject["Text"]!!.jsonPrimitive.content }
        assertEquals("what the fuck is this", text)
    }

    @Test
    fun uncensorLeavesACleanEditAlone() {
        val ours = doc(line("the f**k", 1.0, listOf("the", "f**k")))
        val donor = doc(line("the fuck", 1.0, listOf("the", "fuck")))
        assertEquals(0, uncensor(ours, listOf(donor), title = "Song (Clean)").second)
    }

    @Test
    fun geniusAlignsRunsAndSkipsWhatDoesNotMatch() {
        val ours = listOf("kuwabara kuwabara kuwabara me ni mo tomaran hayasa", "zzzz", "kyou mo uso wo tsuku no")
        val theirs = listOf("Kuwabara, kuwabara, kuwabara", "Me ni mo tomaran hayasa", "Kyou mo uso wo tsuku no")
        val got = GeniusRoman.align(ours, theirs)
        assertEquals("Kuwabara, kuwabara, kuwabara Me ni mo tomaran hayasa", got[0])
        assertNull(got[1])
        assertEquals("Kyou mo uso wo tsuku no", got[2])
    }

    @Test
    fun reviewFindsAnOverlapAndAnInvisibleCharacter() {
        val bad = doc(buildJsonObject {
            put("Text", "a b")
            put("StartTime", 1.0); put("EndTime", 3.0)
            put("Lead", buildJsonObject { put("Syllables", JsonArray(listOf(
                buildJsonObject { put("Text", "a‌"); put("IsPartOfWord", false); put("StartTime", 1.0); put("EndTime", 2.02) },
                buildJsonObject { put("Text", "b"); put("IsPartOfWord", false); put("StartTime", 2.0); put("EndTime", 3.0) },
            ))) })
        })
        val kinds = Review.of(bad).map { it.kind }.toSet()
        assertTrue("word-overlap" in kinds, "$kinds")
        assertTrue("character" in kinds, "$kinds")
    }
}

class ReviewSplitTest {
    private fun word(vararg pieces: String) = buildJsonObject {
        put("Type", "Syllable")
        put("Content", JsonArray(listOf(buildJsonObject {
            put("StartTime", 1.0); put("EndTime", 1.0 + pieces.size)
            put("Lead", buildJsonObject { put("Syllables", JsonArray(pieces.mapIndexed { k, p -> buildJsonObject {
                put("Text", p); put("IsPartOfWord", k < pieces.size - 1)
                put("StartTime", 1.0 + k); put("EndTime", 2.0 + k)
            } })) })
        })))
    }

    @Test
    fun aSeamTheSungRuleWouldNotMakeIsRaised() {
        assertTrue(Review.of(word("nev", "er")).any { it.kind == "split" })
        assertTrue(Review.of(word("ne", "ver")).none { it.kind.startsWith("split") })
        assertTrue(Review.of(word("tea", "c", "her")).any { it.kind == "no-vowel" || it.kind == "split-digraph" })
        assertTrue(Review.of(word("O", "D")).none { it.kind.startsWith("split") || it.kind == "no-vowel" })
    }
}
