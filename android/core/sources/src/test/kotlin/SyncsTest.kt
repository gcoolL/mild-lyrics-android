package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.*

/**
 * Settings ▸ Sources ▸ Syncs: the desktop's own answers (lyric_sources
 * sync_entries, syncs_key, sync_place) for the same input, 2026-12-18; the
 * desktop's "lrcmodel" is the phone's "lrcred".
 */
class SyncsTest {
    @AfterTest fun clear() = setSyncs()

    private val order = listOf("spicy", "apple", "amll", "unison", "netease", "kugou", "qq", "kuwo", "lrcred", "lrclib", "genius")

    @Test fun entriesAsTheDesktopListsThem() {
        assertEquals(listOf("spicy@w", "apple@w", "amll@w", "unison@w", "netease@w", "kugou@w", "qq@w", "kuwo@w",
            "lrcred@w", "lrclib@w", "spicy@l", "apple@l", "amll@l", "unison@l", "netease@l", "lrclib@l", "spicy@u",
            "apple@u", "unison@u", "netease@u", "qq@u", "kuwo@u", "lrclib@u", "genius@u"), syncEntries(order))
    }

    @Test fun keyAndPlacesAsTheDesktopHasThem() {
        assertEquals("", syncsKey())
        assertEquals(2.0, syncPlace("spicy", RANK["syllable"]!!, 2.0))
        setSyncs(setOf("lrclib@w", "spicy@w"), listOf("netease@w", "spicy@w", "apple@w", "qq@w", "spicy@l"))
        assertEquals("lrclib@w,spicy@w|netease@w,spicy@w,apple@w,qq@w,spicy@l", syncsKey())
        val w = RANK["syllable"]!!; val l = RANK["line"]!!
        assertEquals(0.0, syncPlace("netease", w, 4.0))
        assertEquals(1.0, syncPlace("spicy", w, 0.0))
        assertEquals(6.0, syncPlace("apple", l, 1.0))
        assertEquals(4.0, syncPlace("spicy", l, 0.0))
        assertEquals(-0.5, syncPlace("neblend", w, 3.5))
        assertEquals(2.5, syncPlace("blend", w, 5.5))
        assertEquals(9.5, syncPlace("kublend", w, 4.5))
        assertEquals(8.5, syncPlace("neblend", l, 3.5))
    }

    /** A one-line document in the phone's (Spicy's) shape, word-timed or line-timed. */
    private fun doc(words: Boolean): JsonObject = buildJsonObject {
        put("Type", if (words) "Syllable" else "Line")
        put("Content", buildJsonArray {
            add(buildJsonObject {
                put("Type", "Vocal")
                if (words) put("Lead", buildJsonObject {
                    put("Syllables", buildJsonArray {
                        add(buildJsonObject { put("Text", "hello"); put("StartTime", 1.0); put("EndTime", 1.5); put("IsPartOfWord", false) })
                        add(buildJsonObject { put("Text", "there"); put("StartTime", 1.5); put("EndTime", 2.0); put("IsPartOfWord", false) })
                    })
                    put("StartTime", 1.0); put("EndTime", 2.0)
                }) else {
                    put("Text", "hello there"); put("StartTime", 1.0); put("EndTime", 2.0)
                }
            })
        })
    }

    @Test fun aSyncSwitchedOffIsRefusedByItsKind() {
        val word = doc(true); val line = doc(false)
        assertEquals("syllable", quality(word)); assertEquals("line", quality(line))
        setSyncs(setOf("netease@w"), emptyList())
        assertTrue(syncRefused("netease", word))
        assertFalse(syncRefused("netease", line))
        assertFalse(syncRefused("neblend", word))      // blends answer to their own switches
        assertEquals("", syncEntry("neblend", word))
    }

    @Test fun theSyncsOrderDecidesBetweenAnswersTimedAlike() {
        // Two word-timed answers: the walk's order puts Apple first, the Syncs order NetEase.
        val apple = doc(true); val ne = doc(true)
        val walked = Found(apple, Source.APPLE, listOf(Answer(Source.APPLE, apple, "syllable"),
                                                       Answer(Source.NETEASE, ne, "syllable")), emptyMap())
        assertSame(apple, withBlends(walked, allowed = { false }).doc)
        // withBlends keeps the chain's pick; the place it compares blends against is the Syncs one.
        setSyncs(emptySet(), listOf("netease@w", "apple@w"))
        assertEquals(1.0, syncPlace("apple", RANK["syllable"]!!, 1.0))
        assertEquals(0.0, syncPlace("netease", RANK["syllable"]!!, 4.0))
    }
}
