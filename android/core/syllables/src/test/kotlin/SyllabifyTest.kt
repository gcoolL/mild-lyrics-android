package lyrics.syllables

import kotlinx.serialization.json.*
import lyrics.document.syllabify
import kotlin.test.Test
import kotlin.test.assertEquals

/** The sung rule against every word the desktop was asked to split. */
class SyllabifyTest {
    @Test
    fun matchesTheDesktop() {
        if (Goldens.skip("syllabify.json")) return
        val faults = mutableListOf<String>()
        val rows = Goldens.load("syllabify.json")
        for (row in rows) {
            val o = row.jsonObject
            val word = o["word"]!!.jsonPrimitive.content
            val want = o["syllables"]!!.jsonArray.map { it.jsonPrimitive.content }
            val got = syllabify(word)
            if (got != want) faults.add("$word: $want vs $got")
        }
        println("  syllabify: ${rows.size} word(s), ${faults.size} fault(s)")
        faults.take(20).forEach { println("    $it") }
        assertEquals(0, faults.size)
    }
}
