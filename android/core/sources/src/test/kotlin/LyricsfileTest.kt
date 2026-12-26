package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.*

/** LRCLIB's word files, against the documents the desktop reads out of the same ones. */
class LyricsfileTest {
    @Test fun realFilesReadAsOnTheDesktop() {
        if (Goldens.skip("lyricsfile.json")) return
        val rows = Goldens.load("lyricsfile.json")
        val off = rows.mapNotNull { r ->
            val want = r.jsonObject["doc"] as? JsonObject
            val got = parseLyricsfile(r.str("file"))
            if (got == want) null else "${r.str("id")}: ${got?.toString()?.take(300)}\n   wanted ${want?.toString()?.take(300)}"
        }
        assertTrue(off.isEmpty(), "${off.size} of ${rows.size}\n" + off.take(3).joinToString("\n"))
        println("  ${rows.size} files")
    }

    private fun file(words: String, head: String = "version: '1.0'\n") =
        head + "lines:\n- text: a line\n  start_ms: 1000\n  end_ms: 3000\n  words:\n" + words

    @Test fun plainWordsThatLookLikeYesAndNoAreWords() {
        val doc = parseLyricsfile(file("  - text: 'on '\n    start_ms: 1000\n  - text: no\n    start_ms: 1500\n"))!!
        assertEquals("on no", doc["Content"]!!.jsonArray[0].str("Text"))
    }

    @Test fun onlyTheRealFormatIsRead() {
        val w = "  - text: a\n    start_ms: 1000\n"
        assertNotNull(parseLyricsfile(file(w)))
        assertNull(parseLyricsfile(file(w, "version: '2.0'\n")))
        assertNull(parseLyricsfile(file(w, "version: '1.0'\nversion: '1.0'\n")), "a key twice")
        assertNull(parseLyricsfile(file(w, "version: '1.0'\nmetadata:\n  instrumental: true\n")))
        assertNull(parseLyricsfile(file("  - &a\n    text: a\n    start_ms: 1000\n  - *a\n")), "an alias")
        assertNull(parseLyricsfile("{ not: [yaml"))
        assertNull(parseLyricsfile(""))
    }

    @Test fun wordsOnlyWhereTheyAreWanted() {
        val rec = buildJsonObject { put("trackName", "T"); put("syncedLyrics", "[00:01.00] a line\n[00:04.00] another\n[00:07.00] a third"); put("hasWordSync", true)
            put("lyricsfile", file("  - text: 'a '\n    start_ms: 1000\n  - text: line\n    start_ms: 1500\n")) }
        val http = object : Http { override fun get(url: String, accept: String, headers: Map<String, String>) = rec.toString().toByteArray() }
        try {
            setSyncs(); assertEquals("syllable", quality(fromLrclib(Track("T", "A", length = 100.0), http)!!))
            setSyncs(SYNC_START_OFF); assertEquals("line", quality(fromLrclib(Track("T", "A", length = 100.0), http)!!))
        } finally { setSyncs() }
    }
}
