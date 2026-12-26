package lyrics.edit

import kotlinx.serialization.json.JsonPrimitive
import lyrics.document.*
import kotlin.test.*

class AdlibRowTest {
    private fun g(vararg w: String, roman: String = "") = Group(w.map { Syl(it) }, false, roman)
    private fun doc(vararg l: Line, meta: Map<String, Any?> = emptyMap()) = Doc(l.toList(), meta)

    /** A row that is only an ad-lib stays one, and goes with its last word. */
    @Test fun anAdlibRowStaysOne() {
        val d = doc(Line(g("one", "two")), Line(g(), listOf(g("ooh", "yeah"))))
        val left = edit(d) { Ops.deleteWords(it, listOf(Pick(1, 1, 0))) }!!.doc
        assertTrue(left.lines[1].lead.syls.isEmpty())
        assertEquals("yeah", left.lines[1].bg.single().syls.single().text)
        assertEquals(1, edit(left) { Ops.deleteWords(it, listOf(Pick(1, 1, 0))) }!!.doc.lines.size)
        assertEquals(1, edit(left) { Ops.deleteSyllables(it, 1, 1, 0, 0) }!!.doc.lines.size)
        val moved = edit(d) { Ops.moveWords(it, listOf(Pick(1, 1, 0)), 0, 0, 2) }!!.doc
        assertTrue(moved.lines[1].lead.syls.isEmpty())
        assertEquals(1, moved.lines[1].bg.size)
        // A lead emptied still hands its place to the ad-lib.
        val led = edit(doc(Line(g("one"), listOf(g("ooh"))))) { Ops.deleteWords(it, listOf(Pick(0, 0, 0))) }!!.doc
        assertEquals("ooh", led.lines[0].lead.syls.single().text)
    }

    @Test fun aLinesReadingIsKept() {
        val d = doc(Line(g("愛", "を", roman = "ai o")), Line(g("歌う", roman = "utau")))
        val one = edit(d) { Ops.mergeLines(it, 0) }!!.doc
        assertEquals("ai o utau", one.lines[0].lead.roman)
        val two = edit(one) { Ops.splitLine(it, 0, 2) }!!.doc
        assertEquals(listOf("ai o", "utau"), two.lines.map { it.lead.roman })
    }

    /** One that only spaces its syllables' readings goes when the words change, and stays through any other edit. */
    @Test fun aSpacedReadingFollowsTheWords() {
        fun line(roman: String) = doc(Line(Group(listOf(Syl("君", 0.0, 1.0, true, "kimi"), Syl("歌", 1.0, 2.0, false, "uta")), false, roman)))
        fun reading(d: Doc, op: (WDoc) -> String?) = edit(d, op)!!.doc.lines[0].lead.roman
        val spaced = line("Kimi uta")
        assertEquals("Kimi uta", reading(spaced) { Ops.setTime(it, 0, 0, 0, 0.2, 0.9) })
        assertEquals("Kimi uta", reading(spaced) { Ops.mergeSyllables(it, 0, 0, 0, 1) })
        assertEquals("", reading(spaced) { Ops.setText(it, 0, 0, 0, "僕") })
        assertEquals("", reading(spaced) { Ops.replaceAll(it, listOf(0 to 0), "君", "僕") })
        // Another reading of the line is somebody's own, and is kept as it was.
        assertEquals("kimi no uta", reading(line("kimi no uta")) { Ops.setText(it, 0, 0, 0, "僕") })
    }

    /** Auto split cuts by the language the words are in, whatever the tag says. */
    @Test fun dutchIsCutAsDutch() {
        val words = "de oude liefde van mij is niet meer wat het was en ik weet niet waarom".split(' ').toTypedArray()
        val cut = edit(doc(Line(g(*words)), meta = mapOf("Language" to JsonPrimitive("en")))) { Ops.syllabify(it, 0, 0) }!!.doc
        val syls = cut.lines[0].lead.syls.map { it.text }
        assertTrue(syls.containsAll(listOf("ou", "de", "lief")), "$syls")
    }
}
