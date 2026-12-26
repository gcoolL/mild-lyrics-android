package lyrics.render

import android.graphics.Paint
import kotlinx.serialization.json.*
import lyrics.syllables.wordStarts
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The amll column's held WORDS over whole rows, against the desktop's
 * `Amll.emph_plan` and `emph_glow` (amll.json, tools/dump_amll.py).
 *
 * [EmphasisTest] asks about one word at a time, which is how a column that
 * judged each SYLLABLE passed: what is a word is decided by the row.
 */
class AmllWordsTest {

    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getRunAdvance(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int,
                                   isRtl: Boolean, offset: Int): Float = 10f * (offset - start)
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    private class Look(private val o: JsonObject) : View {
        val ruler = Face(Ruler())
        private fun num(k: String) = o[k]!!.jsonPrimitive.float
        override val pop = num("pop")
        override val popMin = num("pop_min")
        override val popLinger = num("pop_linger")
        override val popGlow = num("pop_glow")
        override val glowScale = num("glow_scale")
        override val rise = 1f
        override val edge = 1f
        override val lines = emptyList<Line>()
        override val lyricWidth = 380f
        override val height = 800
        override val position = 0.0
        override val scroll = 0f
        override val sounding = listOf(0)
        override val focusIdx = 0
        override fun activation(i: Int) = 1f
        override val align = "left"
        override val blurScale = 1f
        override val lineDrop = 0f
        override val lineSpacing = 1f
        override val browse = 0f
        override fun face(background: Boolean) = ruler
        override fun romanFace(background: Boolean) = ruler
        override fun baseColor(line: Line) = -1
        override fun sungColor(line: Line) = -1
        override val density = 1f
        override val lyricPx = 10f
        override fun faceAt(px: Float, bold: Boolean) = ruler
        override fun focusLine(pos: Double) = 0
    }

    private fun golden(): JsonObject? {
        val f = File("src/test/resources/goldens/amll.json")
        if (!f.isFile) {
            println("  -- no amll.json; run `python3 android/tools/dump_amll.py`")
            return null
        }
        return Json.parseToJsonElement(f.readText()).jsonObject
    }

    private fun rowsOf(line: JsonElement): List<List<Stamped>> = line.jsonArray.map { row ->
        row.jsonArray.map { f ->
            val a = f.jsonArray
            Stamped(a[0].jsonPrimitive.float, a[1].jsonPrimitive.float, a[2].jsonPrimitive.content,
                    a[3].jsonPrimitive.double, a[4].jsonPrimitive.double)
        }
    }

    private fun planOf(rows: List<List<Stamped>>, fm: Face) = Flow.Plan(listOf(
        Flow.Placed(0f, 10f, 0f, 380f, rows, fm, emptyList(), null, emptyList(), null, 0f)), 10f)

    @Test
    fun bendsAndLightsTheWordsTheDesktopDoes() {
        val g = golden() ?: return
        val lines = g["lines"]!!.jsonObject.mapValues { rowsOf(it.value) }
        val faults = mutableListOf<String>()
        var words = 0
        var crossed = 0
        for ((look, set) in g["looks"]!!.jsonObject) {
            val view = Look(set.jsonObject)
            val fm = view.ruler
            for ((name, rows) in lines) {
                val amll = Amll(view)
                amll.readWords(planOf(rows, fm)) { it() }
                for (fr in g["frames"]!!.jsonArray.map { it.jsonObject }) {
                    if (fr["look"]!!.jsonPrimitive.content != look || fr["line"]!!.jsonPrimitive.content != name) continue
                    val pos = fr["pos"]!!.jsonPrimitive.double
                    val at = "$look, $name @$pos"
                    val got = amll.emphPlan(rows, pos, fm, 1f)
                    val want = fr["words"]!!.jsonArray.map { it.jsonObject }
                        .associateBy { it["row"]!!.jsonPrimitive.int to it["frag"]!!.jsonPrimitive.int }
                    if (got.keys != want.keys) { faults.add("$at: bends ${got.keys}, wanted ${want.keys}"); continue }
                    for ((k, w) in want) {
                        words++
                        val em = got.getValue(k)
                        val f = rows[k.first][k.second]
                        val parts = w["parts"]!!.jsonArray.map { it.jsonArray }
                        val until = w["until"]!!.jsonPrimitive.double
                        if (abs(until - em.until!!) > 1e-3) faults.add("$at $k: until ${em.until}, wanted $until")
                        if (em.parts.map { it.text } != parts.map { it[0].jsonPrimitive.content }) {
                            faults.add("$at $k: letters ${em.parts.map { it.text }}"); continue
                        }
                        for ((i, p) in em.parts.withIndex()) {
                            val v = parts[i].drop(1).map { it.jsonPrimitive.float }
                            if (abs(p.dx - v[0]) > 0.01f || abs(p.up - v[1]) > 2e-3f || abs(p.scale - v[2]) > 2e-4f ||
                                abs(p.light - v[3]) > 1e-3f) faults.add("$at $k[$i]: $p, wanted $v")
                        }
                        // The light behind each letter, as the fill crosses the word.
                        val s = f.start!!; val e = f.end!!
                        val frac = if (pos >= e) 1f else if (pos <= s) 0f else ((pos - s) / (e - s)).toFloat()
                        val soft = amll.fadeOf(fm)
                        val edge = amll.fillEdge(amll.sweepOf(rows[k.first], 0f, pos), f.x, f.w, frac, soft)
                        val lights = w["lights"] as? JsonArray
                        if ((lights == null) != edge.isNaN()) { faults.add("$at $k: fill at $edge, wanted ${w["lights"]}"); continue }
                        if (lights == null) continue
                        val shifts = amll.letterShifts(em, f.text, fm)
                        for ((i, p) in em.parts.withIndex()) {
                            val x = f.x + p.dx
                            val ed = if (edge == Float.POSITIVE_INFINITY) null else edge + shifts[i]
                            val light = if (ed != null && ed + soft <= x) 0f
                                else spill(p.light, em.lit, ed, soft, amll.haloRight(p, x, amll.haloRadius(p, em, fm), fm))
                            if (light > p.light + 1e-3f) crossed++
                            val shown = if (light <= 0.004f) 0f else minOf(1f, light * amll.EMPH_HALO_SCALE)
                            val wanted = lights[i].jsonPrimitive.float
                            if (abs(shown - wanted) > 2e-3f) faults.add("$at $k[$i]: light $shown, wanted $wanted")
                        }
                    }
                }
            }
        }
        println("  words: $words held fragment(s), $crossed letter(s) lit by their word, ${faults.size} fault(s)")
        faults.take(10).forEach { println("    $it") }
        assertEquals(0, faults.size, "the amll column bends or lights other words than the desktop")
        assertTrue(words > 500 && crossed > 100, "nothing was asked")
    }

    /** Two dictionaries (Sudachi there, Kuromoji here), so nearly all rather than all. */
    @Test
    fun cutsJapaneseIntoTheDesktopsWords() {
        var same = 0
        val rows = (golden() ?: return)["splits"]!!.jsonArray.map { it.jsonObject }
        for (r in rows) {
            val text = r["text"]!!.jsonPrimitive.content
            val want = (r["starts"] as? JsonArray)?.map { it.jsonPrimitive.int }?.toSet()
            val got = wordStarts(text)
            if (got == want) same++ else println("    $text: $got, wanted $want")
        }
        println("  japanese words: $same of ${rows.size} lines cut the same")
        assertTrue(same >= rows.size - 1, "only $same of ${rows.size} lines are cut as the desktop cuts them")
    }

    /** Until the dictionary has been read, and for a run it could not read, a syllable at a time. */
    @Test
    fun goesASyllableAtATimeUntilTheWordsAreRead() {
        val g = golden() ?: return
        val rows = rowsOf(g["lines"]!!.jsonObject["Japanese"]!!)
        val view = Look(g["looks"]!!.jsonObject["the reader's"]!!.jsonObject)
        val amll = Amll(view)
        val run = Renderer.wordsOf(rows[0]).single()
        val later = mutableListOf<() -> Unit>()
        amll.readWords(planOf(rows, view.ruler)) { later.add(it) }
        assertEquals(rows[0].size, amll.cjkWords(run).size)
        later.single()()
        assertEquals(listOf("きのう", "の", "空", "は", "青かった"),
                     amll.cjkWords(run).map { r -> r.joinToString("") { it.second.text } })
    }
}
