package lyrics.syllables

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Japanese readings against pykakasi's, on a real hand-timed file.
 *
 * **This one measures rather than asserts equality, on purpose.** The desktop
 * segments with pykakasi and this segments with Kuromoji; two dictionaries
 * decide what a word is, and they will not always decide the same. The kana
 * spelling agrees by construction (see `KanaTest`), so what is measured here is
 * the segmenter's judgement.
 *
 * The bar is set where a regression would show without a dictionary difference
 * tripping it. If this fails, look at the lines it prints before assuming the
 * port is wrong -- Kuromoji being right where pykakasi is wrong is a real
 * outcome and has to be read, not silenced.
 */
class JapaneseTest {

    /**
     * Below this, something is broken rather than merely different.
     *
     * Low on purpose, and it is a canary rather than a correctness bar.
     * Measured on the one hand-timed Japanese file here, the two engines
     * disagree about a third of lines and **neither is reliably right**:
     * Kuromoji reads the pronoun as *kimi* and the day as *hi* where pykakasi
     * says *kun* and *nichi*, which is Kuromoji being correct; pykakasi reads
     * the numeral pair as *futari* where Kuromoji says *ninin*, which is
     * pykakasi being correct. pykakasi is not even consistent with itself --
     * it geminates one sokuon and writes "tsu" for another in the same file.
     *
     * So this number is watched for COLLAPSE, not for equality. A drop to the
     * floor means the segmenter stopped working or the romaniser broke; a few
     * points either way means two dictionaries disagreed, which they will.
     */
    private val floor = 0.60

    @Test
    fun readsRealJapaneseCloseToTheDesktop() {
        if (Goldens.skip("japanese.json")) return
        val rows = Goldens.load("japanese.json")
        assertTrue(rows.isNotEmpty(), "no Japanese lines in the corpus")

        var same = 0
        val differ = mutableListOf<Triple<String, String, String>>()
        for (row in rows) {
            val o = row.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val want = o["whole"]!!.jsonPrimitive.content
            val got = japaneseReading(text)
            if (got == want) same++ else differ.add(Triple(text, want, got))
        }
        val rate = same.toDouble() / rows.size
        println("  japanese whole-line: ${rows.size} line(s), $same identical " +
            "(${"%.0f".format(rate * 100)}%)")
        differ.take(6).forEach { (t, w, g) ->
            println("    ${t.take(28)}")
            println("      pykakasi ${w.take(60)}")
            println("      kuromoji ${g.take(60)}")
        }
        // Deliberately not asserted: whole-line equality is the wrong
        // question when both engines are wrong on different lines. The
        // per-syllable figure below is the one with a floor under it.
        println("    (not asserted -- see the note on `floor`)")
    }

    @Test
    fun cutsReadingsAcrossSyllablesTheSameWay() {
        if (Goldens.skip("japanese.json")) return
        val rows = Goldens.load("japanese.json")
        var lines = 0
        var same = 0
        var syllables = 0
        var matching = 0
        for (row in rows) {
            val o = row.jsonObject
            val syls = o["syllables"]!!.jsonArray.map { it.jsonPrimitive.content }
            val want = o["readings"]!!.jsonArray.map { it.jsonPrimitive.content }
            if (syls.isEmpty() || want.size != syls.size) continue
            val got = lineReadings(syls)
            lines++
            if (got == want) same++
            syllables += syls.size
            matching += syls.indices.count { got[it] == want[it] }
        }
        if (lines == 0) { println("  japanese per-syllable: no timed lines"); return }
        println("  japanese per-syllable: $lines line(s), $same whole lines identical; " +
            "$matching of $syllables syllables agree " +
            "(${"%.0f".format(100.0 * matching / syllables)}%)")
        assertTrue(matching.toDouble() / syllables >= floor,
            "per-syllable agreement with pykakasi fell to " +
                "${"%.0f".format(100.0 * matching / syllables)}%, under the " +
                "${"%.0f".format(floor * 100)}% floor -- that is a fault in the " +
                "romaniser or the segmenter, not two dictionaries differing")
    }

    /** The particle rule is ours, not the dictionary's, so it must be exact. */
    @Test
    fun particlesAreSaidNotSpelled() {
        assertTrue(particleRom("は", "ha") == "wa")
        assertTrue(particleRom("へ", "he") == "e")
        assertTrue(particleRom("を", "wo") == "o")
        // Opening the text, the topic marker is not a particle.
        assertTrue(particleRom("は", "ha", atStart = true) == "ha")
        // Trailing on an all-kana segment, it is.
        assertTrue(particleRom("には", "niha") == "niwa")
        // Bound into a word with a kanji in it, the segmenter has judged.
        assertTrue(particleRom("今日は", "kyouha") == "kyouha")
    }
}

/**
 * A segment spanning several syllables is cut where the characters are, not
 * where proportions suggest.
 *
 * This is a fault the desktop has and this does not. On a line mixing Japanese
 * with English, pykakasi makes the whole English run one segment, and dividing
 * its reading by character share moves letters across syllable boundaries:
 * "Hell yeah yeah yeah yeah" comes out "Hell ye / a / h yea / h yea / h yeah".
 * Reported from a screen, reproduced, and fixed here by cutting on the
 * position map the kana romaniser already builds.
 */
class MixedScriptTest {

    @Test
    fun latinInsideAJapaneseLineKeepsItsWords() {
        val texts = listOf(
            "宵", "を", "コンプリート",
            "オーライ", "Hell ", "yeah ", "yeah ", "yeah ", "yeah")
        val got = lineReadings(texts)

        // Every English syllable keeps its own word, whole.
        for (i in 4 until texts.size) {
            assertTrue(got[i].trim() == texts[i].trim(),
                "syllable $i came out \"${got[i]}\" for \"${texts[i]}\" -- " +
                    "letters moved across the boundary")
        }
    }

    @Test
    fun aKanaRunIsCutWhereItsCharactersAre() {
        // One segment, two syllables: the cut must fall between them.
        val got = lineReadings(listOf("コンプリート",
                                      "オーライ"))
        assertTrue(got[0].startsWith("konpu"), "first syllable read as \"${got[0]}\"")
        assertTrue(got[1].startsWith("o"),
            "second syllable read as \"${got[1]}\" -- the cut landed inside the first")
        // Nothing from the first run leaked into the second.
        assertTrue(!got[1].startsWith("to"), "a letter crossed the boundary")
    }
}

/** A word with kanji in it, cut into pieces: the seams fall where its sounds do. */
class WordSharesTest {
    @Test
    fun kanaReadAsThemselvesAndARepeatIsOneSoundTwice() {
        for ((pieces, rom, want) in listOf(
            Triple("寝|転|ぶ", "nekorobu", "ne|koro|bu"),
            Triple("常|々", "tsunezune", "tsune|zune"),
            Triple("高|々", "takadaka", "taka|daka"),
            Triple("始|ま|っ", "hajimat", "haji|ma|t"),
        )) {
            val got = wordShares(pieces.split('|'), rom).joinToString("|")
            assertTrue(got == want, "$pieces: $got, not $want")
        }
        assertTrue(lineReadings(listOf("常", "々")) == listOf("tsune", "zune"), "${lineReadings(listOf("常", "々"))}")
    }
}
