package lyrics.document

import kotlinx.serialization.json.*
import kotlin.test.*

class CutsTest {
    @Test fun cutsWordsAsTheDesktopDoes() {
        if (Goldens.skip("cuts.json")) return
        val rows = Goldens.load("cuts.json").map { it.jsonObject }
        val faults = rows.mapNotNull { o ->
            val word = o["word"]!!.jsonPrimitive.content
            val want = o["pieces"]!!.jsonArray.map { it.jsonPrimitive.content }
            val got = sungSplit(word, o["lang"]!!.jsonPrimitive.content)
            if (got == want) null else "$word: $want vs $got"
        }
        println("  cuts: ${rows.size} word(s), ${faults.size} fault(s)")
        faults.take(20).forEach { println("    $it") }
        assertEquals(0, faults.size)
    }

    @Test fun namesALanguageAsTheDesktopDoes() {
        if (Goldens.skip("languages.json")) return
        val rows = Goldens.load("languages.json").map { it.jsonObject }
        val faults = mutableListOf<String>()
        for (o in rows) {
            val text = o["text"]!!.jsonPrimitive.content
            val want = o["guess"]!!.jsonPrimitive.content
            val got = guessLanguage(text)
            if (got != want) faults.add("$want vs $got: ${text.take(50)}")
            for ((claim, said) in o["checks"]!!.jsonObject) {
                val mine = checkLanguage(claim, text).first
                if (mine != said.jsonPrimitive.content) faults.add("$claim: ${said.jsonPrimitive.content} vs $mine: ${text.take(50)}")
            }
        }
        println("  languages: ${rows.size} lyric(s), ${faults.size} fault(s)")
        faults.take(20).forEach { println("    $it") }
        assertEquals(0, faults.size)
    }

    @Test fun capitalsAndDutch() {
        fun cut(w: String, lang: String = "") = sungSplit(w, lang).joinToString("|")
        assertEquals("Red|One", cut("RedOne"))
        assertEquals("i|Phone", cut("iPhone"))
        assertEquals("Mc|Gra|dy", cut("McGrady"))
        assertEquals("ou|de", cut("oude", "nl"))
        assertEquals("lief|de", cut("liefde", "nl"))
    }

    /** Two lines at one time (a bilingual file) both last to the next different time. */
    @Test fun linesAtOneTimeLastAsLong() {
        val items = parseLrc("[00:10.00]Hello\n[00:10.00]Hallo\n[00:14.00]Bye")!!["Content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(14.0, 14.0, 20.0), items.map { it["EndTime"]!!.jsonPrimitive.double })
    }
}
