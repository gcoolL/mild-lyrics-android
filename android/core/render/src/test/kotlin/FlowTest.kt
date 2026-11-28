package lyrics.render

import android.graphics.Paint
import kotlinx.serialization.json.*
import lyrics.syllables.Piece
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The stack's arithmetic, against the desktop's.
 *
 * `Flow` draws through a window and almost all of it is pixels. Three things
 * in it are not, and they are the three that decide what the reader sees
 * moving: when each fragment sets off and in what order, how far along a row
 * the voice has got, and how far each fragment has actually travelled. None of
 * them touch a glyph, so all three are asked of a stub and compared exactly.
 */
class FlowTest {

    /**
     * A Paint that measures in characters, as the fixture's ruler does.
     *
     * The metrics are overridden too: a unit test's Paint returns null for
     * them, and the ruler on the other side reports a height of ten.
     */
    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    /** A view with just enough in it for the arithmetic to run. */
    private class Stub(
        override val lines: List<Line>,
        override val focus: Int = 0,
        override val floatUp: Float = 0f,
    ) : View {
        val ruler = Face(Ruler())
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
        override fun baseColor(line: Line) = 0xFFFFFFFF.toInt()
        override fun sungColor(line: Line) = 0xFF9FE3FF.toInt()
        override val density = 1f
        override val lyricPx = 10f
        override fun faceAt(px: Float, bold: Boolean) = ruler
        override fun focusLine(pos: Double) = -1
    }

    private fun golden(): JsonObject? {
        val f = File("src/test/resources/goldens/flow.json")
        if (!f.isFile) {
            println("  -- no flow.json; run `python3 android/tools/dump_goldens.py`")
            return null
        }
        return Json.parseToJsonElement(f.readText()).jsonObject
    }

    private fun stamped(e: JsonElement): List<List<Stamped>> =
        e.jsonArray.map { row ->
            row.jsonArray.map {
                val a = it.jsonArray
                Stamped(a[0].jsonPrimitive.float, a[1].jsonPrimitive.float,
                        a[2].jsonPrimitive.content,
                        (a[3] as? JsonPrimitive)?.doubleOrNull,
                        (a[4] as? JsonPrimitive)?.doubleOrNull)
            }
        }

    @Test
    fun risesAndFillsExactlyWhereTheDesktopDoes() {
        val g = golden() ?: return
        val flow = Flow(Stub(emptyList()))
        val faults = mutableListOf<String>()
        var moments = 0
        var moving = 0

        for (r in g["lines"]!!.jsonArray) {
            val o = r.jsonObject
            val where = "${o["file"]!!.jsonPrimitive.content}[${o["line"]!!.jsonPrimitive.int}]"
            val rows = stamped(o["rows"]!!)

            // The schedule, and its order.
            val wantPlan = o["rise_plan"]!!.jsonArray.map {
                val a = it.jsonArray
                Triple(a[0].jsonPrimitive.int, a[1].jsonPrimitive.int,
                       a[2].jsonPrimitive.double)
            }
            val gotPlan = flow.risePlan(rows)
            if (gotPlan.size != wantPlan.size) {
                faults.add("$where rise_plan: ${gotPlan.size} entries, wanted ${wantPlan.size}")
                continue
            }
            var bad = false
            for (i in wantPlan.indices) {
                val w = wantPlan[i]
                val a = gotPlan[i]
                if (w.first != a.first || w.second != a.second ||
                    Math.abs(w.third - a.third) > 1e-9) {
                    faults.add("$where rise_plan[$i]: wanted $w, got $a")
                    bad = true; break
                }
            }
            if (bad) continue

            for (ask in o["asks"]!!.jsonArray) {
                val a = ask.jsonObject
                val at = a["at"]!!.jsonPrimitive.double
                moments++

                val wantEdges = a["edges"]!!.jsonArray
                for (i in rows.indices) {
                    val w = (wantEdges[i] as? JsonPrimitive)?.takeIf { it !is JsonNull }
                        ?.floatOrNull
                    val got = flow.sungEdge(rows[i], at)
                    if ((w == null) != (got == null) ||
                        (w != null && Math.abs(w - got!!) > 1e-3)) {
                        faults.add("$where @$at edge[$i]: wanted $w, got $got")
                        bad = true; break
                    }
                }
                if (bad) break

                // The lifts, which is the schedule and the hold-down together.
                val wantLifts = a["lifts"]!!.jsonArray.mapIndexed { ri, d ->
                    d.jsonObject.entries.associate { (k, v) ->
                        (ri to k.toInt()) to v.jsonPrimitive.float
                    }
                }.fold(mapOf<Pair<Int, Int>, Float>()) { acc, m -> acc + m }
                if (wantLifts.isNotEmpty()) moving++
                val gotLifts = flow.wordLifts(rows, flow_face(), at, 1f, 0f)
                if (gotLifts.keys != wantLifts.keys) {
                    faults.add("$where @$at lifts: ${gotLifts.size} moving, " +
                        "wanted ${wantLifts.size}")
                    bad = true; break
                }
                for ((k, w) in wantLifts) {
                    if (Math.abs(w - gotLifts[k]!!) > 1e-4) {
                        faults.add("$where @$at lift$k: wanted $w, got ${gotLifts[k]}")
                        bad = true; break
                    }
                }
                if (bad) break
            }
            if (faults.size > 8) break
        }

        println("  flow: $moments moment(s), $moving with something in the air, " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the stack moves differently from the desktop")
        assertTrue(moving > 0, "nothing ever rose")
    }

    private fun flow_face(): Face = Face(Ruler())

    @Test
    fun lightsAWordTheWayTheDesktopDoes() {
        val g = golden() ?: return
        val fm = Face(Ruler())
        val faults = mutableListOf<String>()
        for (r in g["halo"]!!.jsonArray) {
            val o = r.jsonObject
            val core = o["core"]!!.jsonPrimitive.content
            val held = o["held"]!!.jsonPrimitive.float
            val got = glowOf(core, fm, held)
            val wantR = o["radius"]!!.jsonPrimitive.int
            val wantS = o["strength"]!!.jsonPrimitive.float
            if (got.radius != wantR || Math.abs(got.strength - wantS) > 1e-5)
                faults.add("\"$core\" held=$held: got ${got.radius}/${got.strength}, " +
                    "wanted $wantR/$wantS")
        }
        println("  halo: ${g["halo"]!!.jsonArray.size} case(s), ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the halo disagrees with the desktop")
    }

    @Test
    fun letsWordsGoTheWayTheDesktopDoes() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        var flew = 0
        for (r in g["flights"]!!.jsonArray) {
            val o = r.jsonObject
            val up = o["up"]!!.jsonPrimitive.float
            val flow = Flow(Stub(emptyList(), floatUp = up))
            val got = flow.floatOf(o["at"]!!.jsonPrimitive.double,
                                   o["pos"]!!.jsonPrimitive.double)
            val want = o["flight"]
            if (want is JsonNull || want == null) {
                if (got != null) faults.add("up=$up @${o["pos"]}: flew when it should not")
                continue
            }
            flew++
            if (got == null) { faults.add("up=$up @${o["pos"]}: did not fly"); continue }
            val a = want.jsonArray
            if (Math.abs(a[0].jsonPrimitive.float - got.lift) > 1e-3 ||
                Math.abs(a[1].jsonPrimitive.float - got.left) > 1e-5 ||
                Math.abs(a[2].jsonPrimitive.float - got.grow) > 1e-5)
                faults.add("up=$up @${o["pos"]}: wanted $a, got $got")
        }

        // The three dots of an interlude, which leave at the END together.
        var dotted = 0
        for (r in g["dots"]!!.jsonArray) {
            val o = r.jsonObject
            val flow = Flow(Stub(emptyList(), floatUp = 1f))
            val l = o["line"]!!.jsonObject
            val ln = Line(0, "", false, false,
                          (l["start"] as? JsonPrimitive)?.doubleOrNull,
                          (l["end"] as? JsonPrimitive)?.doubleOrNull,
                          emptyList(), emptyList(), dots = true)
            val got = flow.dotFlights(ln, o["pos"]!!.jsonPrimitive.double)
            val want = o["dots"]
            if (want is JsonNull || want == null) {
                if (got != null) faults.add("dots @${o["pos"]}: flew when it should not")
                continue
            }
            if (got == null) { faults.add("dots @${o["pos"]}: did not fly"); continue }
            for (k in 0 until 3) {
                val w = want.jsonArray[k]
                val a = got[k]
                if ((w is JsonNull) != (a == null)) {
                    faults.add("dots @${o["pos"]}[$k]: one side flew"); break
                }
                if (w is JsonNull || a == null) continue
                dotted++
                if (Math.abs(w.jsonArray[0].jsonPrimitive.float - a.lift) > 1e-3) {
                    faults.add("dots @${o["pos"]}[$k]: wanted ${w.jsonArray}, got $a")
                    break
                }
            }
        }
        println("  flights: $flew word(s) in the air, $dotted dot(s), " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "words leave differently from the desktop")
        assertTrue(flew > 0 && dotted > 0, "nothing ever left")
    }

    @Test
    fun trimsToTheFocusBandTheWayTheDesktopDoes() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        var dropped = 0
        for (r in g["focus"]!!.jsonArray) {
            val o = r.jsonObject
            val flow = Flow(Stub(emptyList(), focus = o["focus"]!!.jsonPrimitive.int))
            val got = flow.focusTrim(o["dist"]!!.jsonPrimitive.int)
            val want = o["trim"]
            if (want is JsonNull || want == null) {
                dropped++
                if (got != null) faults.add("focus=${o["focus"]} dist=${o["dist"]}: kept")
                continue
            }
            if (got == null) {
                faults.add("focus=${o["focus"]} dist=${o["dist"]}: dropped"); continue
            }
            val a = want.jsonArray
            if (Math.abs(a[0].jsonPrimitive.float - got.first) > 1e-5 ||
                a[1].jsonPrimitive.boolean != got.second)
                faults.add("focus=${o["focus"]} dist=${o["dist"]}: wanted $a, got $got")
        }
        println("  focus: ${g["focus"]!!.jsonArray.size} case(s), " +
            "$dropped taken off the screen, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the focus band disagrees with the desktop")
        assertTrue(dropped > 0, "focus never took a line off the screen")
    }

    @Test
    fun fadesWithDistanceTheWayTheDesktopDoes() {
        val g = golden() ?: return
        val flow = Flow(Stub(emptyList()))
        val faults = mutableListOf<String>()
        for (r in g["depth"]!!.jsonArray) {
            val o = r.jsonObject
            val dist = o["dist"]!!.jsonPrimitive.int
            val act = o["act"]!!.jsonPrimitive.float
            val wantBlur = o["blur"]!!.jsonPrimitive.float
            val got = flow.distanceBlur(dist, act)
            if (Math.abs(wantBlur - got) > 1e-4)
                faults.add("dist=$dist act=$act: blur $got, wanted $wantBlur")
        }
        println("  depth: ${g["depth"]!!.jsonArray.size} case(s), ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the depth cue disagrees with the desktop")
    }
}
