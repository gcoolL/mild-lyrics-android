package lyrics.render

import android.graphics.Paint
import kotlinx.serialization.json.*
import lyrics.syllables.Piece
import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Troll page: what is arithmetic against the desktop (tools/dump_troll.py), and what is chance by its rules. */
class TrollTest {
    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    private val golden: JsonObject? by lazy {
        val f = File("src/test/resources/goldens/troll.json")
        if (f.isFile) Json.parseToJsonElement(f.readText()).jsonObject
        else { println("  -- no troll.json; run tools/dump_troll.py"); null }
    }

    private fun check(what: String, faults: List<String>, of: Int) {
        println("  $what: $of case(s), ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertTrue(of > 0)
        assertEquals(0, faults.size, "$what differs from the desktop")
    }

    private val JsonElement.str get() = jsonPrimitive.content
    private val JsonElement.num get() = jsonPrimitive.double

    @Test
    fun spellsTheWordsInElements() {
        val g = golden ?: return
        val all = g["spell"]!!.jsonArray
        check("spell", all.mapNotNull { r ->
            val o = r.jsonObject
            val (spelt, marks) = Periodic.spell(o["text"]!!.str)
            val want = o["marks"]!!.jsonArray.map { m -> m.jsonArray.map { it.jsonPrimitive.int } }
            if (spelt == o["spelt"]!!.str && marks.map { listOf(it.from, it.to, it.number) } == want) null
            else "${o["text"]}: $spelt, wanted ${o["spelt"]}"
        }, all.size)
    }

    private fun piece(e: JsonElement) = e.jsonArray.let { Piece(it[0].num, it[1].num, it[2].str, it[3].jsonPrimitive.boolean) }

    @Test
    fun cutsThemIntoTheSamePieces() {
        val g = golden ?: return
        val all = g["pieces"]!!.jsonArray
        check("pieces", all.mapNotNull { r ->
            val o = r.jsonObject
            val got = Periodic.pieces(o["base"]!!.jsonArray.map(::piece), o["mode"]!!.str)
            val want = o["got"]!!.jsonArray.map(::piece)
            if (got == want) null else "${o["mode"]}: $got, wanted $want"
        }, all.size)
    }

    @Test
    fun putsTheNumbersWhereTheDesktopDoes() {
        val g = golden ?: return
        val fm = Face(Ruler())
        val all = g["rows"]!!.jsonArray
        check("readings", all.mapNotNull { r ->
            val o = r.jsonObject
            val rows = o["rows"]!!.jsonArray.map { row -> row.jsonArray.map { f ->
                f.jsonArray.let { Stamped(it[0].num.toFloat(), it[1].num.toFloat(), it[2].str, it[3].num, it[4].num) } } }
            val got = Periodic.readings(rows, fm, fm, o["mode"]!!.str)
            val want = o["marks"]!!.jsonArray
            val same = got.size == want.size && got.indices.all { i ->
                val w = want[i].jsonArray
                got[i].size == w.size && got[i].indices.all { k ->
                    val m = w[k].jsonArray
                    abs(got[i][k].cx - m[0].num) < 0.01 && got[i][k].text == m[1].str &&
                        got[i][k].start == m[2].num && got[i][k].end == m[3].num
                }
            }
            if (same) null else "${o["mode"]}: $got, wanted $want"
        }, all.size)
    }

    @Test
    fun bendsEveryWordUnderJelly() {
        val g = golden ?: return
        val fm = Face(Ruler())
        val all = g["jelly"]!!.jsonArray
        check("jelly", all.mapNotNull { r ->
            val o = r.jsonObject
            val bar = o["bar"]!!.num
            val got = emphOf(o["core"]!!.str, o["s"]!!.num, o["e"]!!.num, o["pos"]!!.num, fm, o["last"]!!.jsonPrimitive.boolean,
                             glowScale = 1f, pop = o["pop"]!!.num.toFloat(), linger = o["linger"]!!.num.toFloat(),
                             least = JELLY_BAR, jelly = o["jelly"]!!.num.toFloat(), note = if (bar > 0) bar else EMP_MIN)
            val want = o["parts"]!!
            val at = "${o["core"]} @${o["pos"]} jelly ${o["jelly"]}"
            if (want is JsonNull) return@mapNotNull if (got == null) null else "$at: moving, wanted still"
            if (got == null) return@mapNotNull "$at: still, wanted $want"
            val same = got.parts.size == want.jsonArray.size && abs(got.room - o["room"]!!.num) < 1e-4 &&
                got.parts.zip(want.jsonArray).all { (p, w) ->
                    val m = w.jsonArray
                    p.text == m[0].str && abs(p.light - m[1].num) < 1e-4 && abs(p.up - m[2].num) < 1e-3 && abs(p.scale - m[3].num) < 1e-4
                }
            if (same) null else "$at: $got, wanted $want"
        }, all.size)
    }

    // ---- by the desktop's rules, as test_troll.py asks them -----------------

    private class V(override val lines: List<Line>, override val offByOne: Float = 0f, override val searching: Float = 0f,
                    override val creditsPin: Boolean = false, override val creditsTop: Boolean = false) : View {
        val ruler = Face(Ruler())
        override var now = 0.0
        override var held = -1
        override var pinnedShift = 0f
        override val lyricWidth = 380f
        override val height = 800
        override val position = 0.0
        override val scroll = 0f
        override val sounding = emptyList<Int>()
        override val focusIdx = -1
        override fun activation(i: Int) = 1f
        override val align = "left"
        override val rise = 1f
        override val pop = 0f
        override val popMin = 0f
        override val glowScale = 0f
        override val blurScale = 1f
        override val edge = 1f
        override val lineDrop = 1f
        override val lineSpacing = 1f
        override val browse = 0f
        override fun face(background: Boolean) = ruler
        override fun romanFace(background: Boolean) = ruler
        override fun baseColor(line: Line) = -1
        override fun sungColor(line: Line) = -1
        override val density = 1f
        override val lyricPx = 10f
        override fun faceAt(px: Float, bold: Boolean) = ruler
        override fun focusLine(pos: Double) = -1
    }

    private fun lines(n: Int) = List(n) { Line(it, "line $it", false, false, it * 2.0, it * 2.0 + 2, emptyList(), emptyList()) }

    @Test
    fun sitsALineOutAsOftenAsAsked() {
        val off = Troll(Random(3))
        assertEquals((0 until 40).toList(), (0 until 40).map { off.aim(V(lines(40)), it) }, "off is off")
        val v = V(lines(4000), offByOne = 0.3f)
        val t = Troll(Random(3))
        val got = (0 until 4000).map { t.aim(v, it) - it }
        assertTrue(got.all { it in -1..1 })
        assertTrue(got.count { it != 0 } in 1300..2200, "wrong on ${got.count { it != 0 }} of 4000")      // 0.3, then 0.62 while it stays wrong
        assertEquals(0, t.aim(v, 0).coerceAtMost(0), "never past the start")
        val once = t.aim(v, 77)
        assertTrue((0 until 20).all { t.aim(v, 77) == once }, "one roll a line")
    }

    @Test
    fun goesLookingAndComesBack() {
        val v = V(lines(40), searching = 1f)
        val t = Troll(Random(5))
        val on = ArrayList<Double>()
        var where = 400f
        val seen = ArrayList<Float>()
        while (v.now < 240.0) {
            if (t.hunting(v, true)) { on.add(v.now); where = t.search(v, where, 6000f); seen.add(where) }
            v.now += 1 / 60.0
        }
        val share = on.size / (240.0 * 60)
        assertTrue(on.first() >= 6.0, "nothing in the first seconds")
        assertTrue(share in 0.1..0.6, "looking $share of the time")
        assertTrue(seen.all { it in -200f..(6000f - 240f) }, "never off the song: ${seen.min()}..${seen.max()}")
        assertTrue(seen.max() - seen.min() > 2500f, "across the song")
        v.held = 3
        while (v.now < 300.0) { assertTrue(!t.hunting(v, true), "a reader's own scroll is left alone"); v.now += 0.25 }
    }

    @Test
    fun aColumnThatMovesItselfEasesBack() {
        val v = V(lines(40), searching = 3f)
        val t = Troll(Random(9))
        var far = 0f
        var back = false
        while (v.now < 60.0 && !back) {
            val d = t.shift(v, 1000f, -200f, 5000f)
            far = maxOf(far, abs(d))
            if (far > 100f && d == 0f) back = true
            v.now += 1 / 60.0
        }
        assertTrue(far > 100f, "looked $far away")
        assertTrue(back, "and came back")
    }

    @Test
    fun pinsTheCreditsToTheEdge() {
        class R(val v: V) : Renderer() {
            override val name = "r"
            override fun paint(c: android.graphics.Canvas, x0: Float, width: Float, height: Int, at: Double) {}
            fun at(y: Float) = pinCredits(v, y, 100f, 800)
        }
        assertEquals(5000f, R(V(emptyList())).at(5000f))
        assertEquals(800f - 64f - 100f, R(V(emptyList(), creditsPin = true)).at(5000f))
        assertEquals(300f, R(V(emptyList(), creditsPin = true)).at(300f), "its own place, once that is on the screen")
        assertEquals(64f, R(V(emptyList(), creditsPin = true, creditsTop = true)).at(-900f))
        val moved = V(emptyList(), creditsPin = true).also { it.pinnedShift = 50f }
        assertEquals(800f - 64f - 100f - 50f, R(moved).at(5000f), "the edge stays put while the page is dragged")
    }
}
