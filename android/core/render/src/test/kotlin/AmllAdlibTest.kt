package lyrics.render

import android.graphics.Paint
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Ad-libs only with their line, and the focus band's fade, in the AMLL column:
 * the answers the desktop's own `Amll.adlib_leads`, `shut_adlibs` and
 * `focus_trim` give for the same lines (scratchpad amll_adlib_cases.py,
 * 2026-12-18).
 */
class AmllAdlibTest {
    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    private class V(override val lines: List<Line>) : View {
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
        override val focus = 1
        override val adlibsWithLine = true
        override fun face(background: Boolean) = ruler
        override fun romanFace(background: Boolean) = ruler
        override fun baseColor(line: Line) = 0xFFFFFFFF.toInt()
        override fun sungColor(line: Line) = 0xFF9FE3FF.toInt()
        override val density = 1f
        override val lyricPx = 10f
        override fun faceAt(px: Float, bold: Boolean) = ruler
        override fun focusLine(pos: Double) = -1
    }

    private fun l(k: Int, start: Double, bg: Boolean = false, group: Int? = null, dots: Boolean = false) =
        Line(k, "x", background = bg, opposite = false, start = start, end = start + 2.0,
             syls = emptyList(), roman = emptyList(), dots = dots, group = group)

    private val lines = listOf(
        l(0, 0.0, group = 0), l(1, 1.0, true, 0), l(2, 4.0, group = 1), l(3, 7.9, true, 2), l(4, 8.0, group = 2),
        l(5, 12.0), l(6, 13.0, true), l(7, 15.0, dots = true), l(8, 16.5, true, 5), l(9, 20.0, group = 6),
        l(10, 21.0, true, 5))

    @Test fun leadsAsTheDesktopFindsThem() {
        // Its group's lead (3 opens before its lead 4), else the nearest lead above (6 -> 5);
        // a group with no lead (8, 10) never folds.
        assertEquals(mapOf(1 to 0, 3 to 4, 6 to 5), Amll(V(lines)).adlibLeads())
    }

    @Test fun aSungAdlibLightsItselfOnly() {
        val a = Amll(V(lines))
        assertEquals(listOf(0, 0, 1, 2, 2, 3, 3, 4, 5, 6, 7), a.places().toList())
        // The lines round 0 are as far with its ad-lib sung as without.
        val rest = listOf(2, 3, 4, 5, 6, 7)
        assertEquals(rest.map { a.away(it, listOf(0)) }, rest.map { a.away(it, listOf(0, 1)) })
        assertEquals(0, a.away(1, listOf(0, 1)))
        assertEquals(1, a.away(1, listOf(0)))
        // Alone it is all there is to measure from.
        assertEquals(1, a.away(2, listOf(1)))
        assertEquals(6, a.away(2, emptyList()))
    }

    @Test fun shutAsTheDesktopShutsThem() {
        val a = Amll(V(lines))
        assertEquals(setOf(3, 6), a.shutAdlibs(listOf(0), 0, 0.5))
        assertEquals(setOf(1, 3, 6), a.shutAdlibs(listOf(2), 2, 5.0))
        assertEquals(setOf(1, 6), a.shutAdlibs(listOf(2), 2, 7.85))     // 3 opens 0.12 s ahead of its own start
        assertEquals(setOf(1, 6), a.shutAdlibs(listOf(4), 4, 9.0))
        assertEquals(setOf(1, 3), a.shutAdlibs(listOf(5), 5, 12.5))
        assertEquals(setOf(1, 3, 6), a.shutAdlibs(listOf(9), 9, 20.5))
    }

    @Test fun anInterludeBetweenKeepsItToItsOwnClock() {
        val a = Amll(V(listOf(l(0, 0.0, group = 7), l(1, 3.0, dots = true), l(2, 9.0, true, 7))))
        assertEquals(mapOf(2 to 0), a.adlibLeads())
        assertEquals(setOf(2), a.shutAdlibs(listOf(0), 0, 1.0))
        assertEquals(emptySet(), a.shutAdlibs(listOf(2), 2, 9.5))
    }

    @Test fun focusFadesOverThreeMoreLines() {
        val a = Amll(V(lines))
        val want = listOf(1.0f to false, 1.0f to false, 0.35f to true, 0.196875f to true,
                          0.0875f to true, 0.021875f to true, null, null)
        for ((d, w) in want.withIndex()) {
            val got = a.focusTrim(d)
            if (w == null) assertEquals(null, got, "dist $d")
            else { assertEquals(w.second, got!!.second, "dist $d"); assertEquals(w.first, got.first, 1e-6f, "dist $d") }
        }
    }
}
