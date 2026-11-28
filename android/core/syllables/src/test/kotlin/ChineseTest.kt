package lyrics.syllables

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Chinese against pypinyin, character by character.
 *
 * Unlike the Japanese one this IS an equality test: the readings come from
 * pypinyin's own exported dictionary, so the only thing that can differ is the
 * lookup rule, and that is meant to be pypinyin's too.
 */
class ChineseTest {

    @Test
    fun readsTheSameAsPypinyin() {
        if (Goldens.skip("chinese.json")) return
        val rows = Goldens.load("chinese.json")
        assertTrue(rows.isNotEmpty(), "no Chinese lines in the corpus")

        val faults = mutableListOf<String>()
        var characters = 0
        var matching = 0
        for (row in rows) {
            val o = row.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val want = o["pieces"]!!.jsonArray.map { it.jsonPrimitive.content }
            val got = pinyinPieces(text)
            if (got.size != want.size) {
                faults.add("\"$text\": ${got.size} pieces, wanted ${want.size}")
                continue
            }
            for (i in want.indices) {
                characters++
                if (got[i] == want[i]) matching++
                else if (faults.size < 12) {
                    faults.add("\"$text\" [$i] ${text.getOrNull(i)}: " +
                        "wanted \"${want[i]}\", got \"${got[i]}\"")
                }
            }
        }
        println("  chinese: ${rows.size} line(s), $matching of $characters characters agree " +
            "(${"%.1f".format(100.0 * matching / characters)}%)")
        faults.take(12).forEach { println("    $it") }
        assertEquals(0, faults.size, "Chinese readings disagree with pypinyin")
    }

    /** The polyphones are the whole reason there is a phrase table at all. */
    @Test
    fun contextDecidesAPolyphone() {
        // Two words sharing a character that is read differently in each.
        assertEquals("háng", pinyinPieces("银行")[1])
        assertEquals("xíng", pinyinPieces("一行")[1])
        // And the third tone is a caron, not a breve.
        assertTrue(pinyinReading("草").contains('ǎ'),
            "the third tone came out as something other than a caron")
    }
}
