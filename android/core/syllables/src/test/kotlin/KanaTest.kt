package lyrics.syllables

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Kana in Latin letters, against pykakasi's own spelling.
 *
 * The tables are generated from pykakasi, so what is really under test here is
 * the three rules written around them: the sokuon, the long mark, and the
 * moraic n.
 */
class KanaTest {

    @Test
    fun spellsKanaTheWayPykakasiDoes() {
        if (Goldens.skip("kana.json")) return
        val rows = Goldens.load("kana.json")
        val faults = mutableListOf<String>()

        for (row in rows) {
            val o = row.jsonObject
            val kana = o["kana"]!!.jsonPrimitive.content
            val want = o["romaji"]!!.jsonPrimitive.content
            val got = kanaToRomaji(kana)
            if (got != want) faults.add("\"$kana\": wanted \"$want\", got \"$got\"")
        }

        val agree = rows.size - faults.size
        println("  kana: ${rows.size} string(s), $agree agree " +
            "(${"%.1f".format(100.0 * agree / rows.size)}%), ${faults.size} differ")
        faults.take(14).forEach { println("    $it") }
        assertEquals(0, faults.size, "kana romanisation disagrees with pykakasi")
    }
}
