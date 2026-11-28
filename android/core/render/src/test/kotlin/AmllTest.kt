package lyrics.render

import android.graphics.Paint
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The AMLL column's decisions, against the desktop, walked frame by frame.
 *
 * Is this a seek, did a tap land on a line, and which line is the column built
 * around. All three remember what they last answered -- the seek detector
 * remembers where the song was, the focus remembers what it said -- so like
 * the springs they are recorded as a WALK rather than as independent
 * questions, and this walks the same one.
 */
class AmllTest {

    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    /** A view a trace can drive: it says what the fixture said it said. */
    private class Driven(override val lines: List<Line>) : View {
        val ruler = Face(Ruler())
        var says = 0
        var live = emptyList<Int>()
        override val lyricWidth = 380f
        override val height = 800
        override val position = 0.0
        override val scroll = 0f
        override val sounding get() = live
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
        override fun focusLine(pos: Double) = says
    }

    private fun golden(): JsonObject? {
        val f = File("src/test/resources/goldens/flow.json")
        if (!f.isFile) {
            println("  -- no flow.json; run `python3 android/tools/dump_goldens.py`")
            return null
        }
        return Json.parseToJsonElement(f.readText()).jsonObject
    }

    @Test
    fun readsTheColumnTheWayTheDesktopDoes() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        var frames = 0
        var seeks = 0
        var taps = 0
        for (r in g["amll"]!!.jsonArray) {
            val o = r.jsonObject
            val why = o["why"]!!.jsonPrimitive.content
            val starts = o["starts"]!!.jsonArray.map {
                (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.doubleOrNull
            }
            val lines = starts.mapIndexed { k, st ->
                Line(k, "line $k", background = false, opposite = false,
                     start = st, end = st?.plus(2.0),
                     syls = emptyList(), roman = emptyList(), group = k)
            }
            val view = Driven(lines)
            val amll = Amll(view)
            for (f in o["walk"]!!.jsonArray) {
                val w = f.jsonObject
                view.says = w["focus"]!!.jsonPrimitive.int
                view.live = listOf(view.says)
                val pos = w["pos"]!!.jsonPrimitive.double
                frames++

                val sk = amll.seeking(pos, w["took"]!!.jsonPrimitive.double,
                                      w["playing"]!!.jsonPrimitive.boolean)
                if (sk) seeks++
                if (sk != w["seeking"]!!.jsonPrimitive.boolean) {
                    faults.add("$why @$pos: seeking=$sk, wanted ${w["seeking"]}")
                    break
                }
                val fc = amll.focal(pos, lines.size, sk)
                if (fc != w["focal"]!!.jsonPrimitive.int) {
                    faults.add("$why @$pos: focal=$fc, wanted ${w["focal"]}")
                    break
                }
                val clicked = amll.clicked(pos, lines.size)
                val wantClick = (w["clicked"] as? JsonPrimitive)
                    ?.takeIf { it !is JsonNull }?.intOrNull
                if (clicked != null) taps++
                if (clicked != wantClick) {
                    faults.add("$why @$pos: clicked=$clicked, wanted $wantClick")
                    break
                }
                val gap = amll.gapAt(fc)
                val wantGap = (w["gap"] as? JsonPrimitive)
                    ?.takeIf { it !is JsonNull }?.doubleOrNull
                if ((gap == null) != (wantGap == null) ||
                    (gap != null && Math.abs(gap - wantGap!!) > 1e-9)) {
                    faults.add("$why @$pos: gap=$gap, wanted $wantGap")
                    break
                }
            }
        }
        println("  amll: ${g["amll"]!!.jsonArray.size} walk(s), $frames frame(s), " +
            "$seeks called a seek, $taps landed on a line, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the column reads the song differently")
        assertTrue(seeks > 0 && taps > 0, "a branch of the reading never ran")
    }
}
