package lyrics.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.*

class TextTest {
    @Test fun guillemetKeepsItsSpace() {
        // A source marking "Dis-moi" part of the word "« Merci »" ran them together.
        val syls = Json.parseToJsonElement("""[{"Text":"Dis-moi","IsPartOfWord":true},{"Text":"« Merci »","IsPartOfWord":false}]""")
        assertEquals("Dis-moi « Merci »", syllablesText(syls))
        assertTrue(opensApart("Dis-moi", "«"))
        assertTrue(!opensApart("wor", "ry,"))
    }


    @Test
    fun zwspMatchesTheDesktop() {
        if (Goldens.skip("zwsp.json")) return
        val rows = Goldens.load("zwsp.json")
        var bad = 0
        for (row in rows) {
            val text = row.str("text")
            val wantStripped = row.str("stripped")
            val wantSpaced = row.str("spaced")
            val gotStripped = unzwsp(text, false)
            val gotSpaced = unzwsp(text, true)
            if (gotStripped != wantStripped || gotSpaced != wantSpaced) {
                if (bad < 8) {
                    println("  ${esc(text)}")
                    if (gotStripped != wantStripped)
                        println("     stripped want ${esc(wantStripped)} got ${esc(gotStripped)}")
                    if (gotSpaced != wantSpaced)
                        println("     spaced   want ${esc(wantSpaced)} got ${esc(gotSpaced)}")
                }
                bad++
            }
        }
        println("  zwsp: ${rows.size} strings, $bad disagreeing")
        assertEquals(0, bad, "$bad of ${rows.size} ZWSP readings differ from the desktop")
    }

    @Test
    fun theTwoRulesAreNotTheSameRule() {
        // Inside a syllable the mark is glue; across a line it is the gap.
        assertEquals("ab", unzwsp("a${ZWSP}b", false))
        assertEquals("a b", unzwsp("a${ZWSP}b", true))
        // Never between CJK, where the mark is the whole word boundary.
        assertEquals("一二", unzwsp("一${ZWSP}二", true))
        // A mark with whitespace beside it was never holding anything apart.
        assertEquals("a b", unzwsp("a ${ZWSP} b", true).replace("  ", " "))
    }

    @Test
    fun trimKeepsASyllableThatIsNothingButSpace() {
        assertEquals("word", trim("  word  "))
        // strip() emptied it, so the untrimmed text stands -- padding is real.
        assertEquals(" ", trim(" "))
    }

    @Test
    fun wordEndsReadsTheSeparatorBeforeItIsTrimmed() {
        assertTrue(wordEnds("I${ZWSP}", "saw"), "a trailing mark ends the word")
        assertTrue(wordEnds("I ", "saw"), "and so does a trailing space")
        assertTrue(wordEnds("I", " saw"), "read from either side of the join")
        assertTrue(!wordEnds("my-", "self"), "glue is not a boundary")
        assertTrue(!wordEnds(" ", "saw"), "a syllable that is only padding is not a word")
    }

    @Test
    fun frenchPunctuationStaysOnItsWord() {
        assertEquals(listOf("Ma", "direction", "?"), wordsIn("Ma direction ?").let {
            // the mark joins the word before it, carrying the space it was typed with
            listOf(it[0], it[1].substringBefore(" "), it[1].substringAfter(" "))
        })
        assertEquals(listOf("a", "b"), wordsIn("  a   b  "))
        assertEquals(emptyList(), wordsIn(""))
    }

    private fun esc(s: String) =
        "\"" + s.replace(ZWSP, "<zwsp>").replace("\n", "\\n") + "\""
}

/** `words_in` and `_clean_line` over every line in the corpus. */
class WordsTest {
    @Test
    fun wordsInMatchesTheDesktop() {
        if (Goldens.skip("words_in.json")) return
        val rows = Goldens.load("words_in.json")
        val faults = mutableListOf<String>()
        for (row in rows) {
            val o = row.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val wantWords = o["words"]!!.jsonArray.map { it.jsonPrimitive.content }
            val wantClean = o["clean"]!!.jsonPrimitive.content
            val gotWords = wordsIn(text)
            val gotClean = cleanLine(text)
            if (gotWords != wantWords) faults.add("words ${q(text)}: wanted $wantWords, got $gotWords")
            if (gotClean != wantClean) faults.add("clean ${q(text)}: wanted ${q(wantClean)}, got ${q(gotClean)}")
        }
        println("  words: ${rows.size} line(s), ${faults.size} fault(s)")
        faults.take(10).forEach { println("    $it") }
        assertEquals(0, faults.size, "word splitting disagrees with the desktop")
    }

    private fun q(s: String) = "\"" + s.replace(ZWSP, "<zwsp>") + "\""
}
