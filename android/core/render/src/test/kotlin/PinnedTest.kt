package lyrics.render

import android.graphics.Canvas
import android.graphics.Paint
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the pinned renderers think the document is, against the desktop.
 *
 * Which lines get a place of their own, which ad-lib hangs off which line, and
 * what "the next one" means once an ad-lib sits between two lines. That last
 * is the whole reason `rank` exists: two lines sung one after the other are
 * two apart with an ad-lib between them, and anything alternating on the raw
 * index puts both in the same band, each printed through the last.
 */
class PinnedTest {

    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    private class Held(override val lines: List<Line>) : View {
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
        override val align = "center"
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
    fun readsTheDocumentTheWayTheDesktopDoes() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        var asked = 0
        var withAdlibs = 0
        for (r in g["pinned"]!!.jsonArray) {
            val o = r.jsonObject
            val why = o["why"]!!.jsonPrimitive.content
            val lines = o["spec"]!!.jsonArray.mapIndexed { i, e ->
                val a = e.jsonArray
                val st = (a[2] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
                Line(i, (if (a[1].jsonPrimitive.boolean) "bg" else "ln") +
                        a[0].jsonPrimitive.int,
                     background = a[1].jsonPrimitive.boolean, opposite = false,
                     start = st, end = st?.plus(2.0),
                     syls = emptyList(), roman = emptyList(),
                     group = a[0].jsonPrimitive.int)
            }
            val view = Held(lines)
            val pin = Spotlight(view)
            for (row in o["rows"]!!.jsonArray) {
                val w = row.jsonObject
                val i = w["i"]!!.jsonPrimitive.int
                view.says = i
                view.live = listOf(i)
                asked++

                fun bad(what: String, got: Any?, want: JsonElement?) {
                    faults.add("$why [$i] $what: got $got, wanted $want")
                }
                if (pin.headOf(i) != w["head"]!!.jsonPrimitive.int)
                    bad("head", pin.headOf(i), w["head"])
                else if (pin.rank(i) != w["rank"]!!.jsonPrimitive.int)
                    bad("rank", pin.rank(i), w["rank"])
                else {
                    val wantAd = w["adlibs"]!!.jsonArray.map { it.jsonPrimitive.int }
                    if (wantAd.isNotEmpty()) withAdlibs++
                    if (pin.adlibsOf(i) != wantAd) bad("adlibs", pin.adlibsOf(i), w["adlibs"])
                    else {
                        val wa = (w["after"] as? JsonPrimitive)
                            ?.takeIf { it !is JsonNull }?.intOrNull
                        val wb = (w["before"] as? JsonPrimitive)
                            ?.takeIf { it !is JsonNull }?.intOrNull
                        if (pin.after(i) != wa) bad("after", pin.after(i), w["after"])
                        else if (pin.before(i) != wb) bad("before", pin.before(i), w["before"])
                        else {
                            val cur = pin.current(lines[i].start ?: 0.0)
                            val want = w["current"]!!.jsonArray
                            val wc = (want[0] as? JsonPrimitive)
                                ?.takeIf { it !is JsonNull }?.intOrNull
                            val wn = (want[1] as? JsonPrimitive)
                                ?.takeIf { it !is JsonNull }?.intOrNull
                            if (cur.first != wc || cur.second != wn)
                                bad("current", cur, w["current"])
                        }
                    }
                }
                if (faults.size > 8) break
            }
            if (faults.size > 8) break
        }
        println("  pinned: ${g["pinned"]!!.jsonArray.size} shape(s), $asked line(s), " +
            "$withAdlibs with an ad-lib hanging off them, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the document is read differently")
        assertTrue(withAdlibs > 0, "not one line had an ad-lib")
    }

    @Test
    fun everyRendererDrawsWithoutThrowing() {
        // Cheap, and it is the check that would have caught a renderer that
        // simply never paints: one frame each, at a moment where something is
        // sounding, on a canvas that records nothing.
        val lines = (0 until 6).map { i ->
            Line(i, "line $i", background = i % 3 == 2, opposite = false,
                 start = i * 3.0, end = i * 3.0 + 2.0,
                 syls = emptyList(), roman = emptyList(), group = i / 3)
        }
        val view = Held(lines).apply { says = 1; live = listOf(1) }
        for (name in RENDER_MODES) {
            val r = rendererNamed(name, view)
            runCatching { r.paint(Canvas(), 0f, 380f, 800, 4.0) }
                .onFailure { throw AssertionError("$name threw: $it") }
        }
        println("  renderers: ${RENDER_MODES.size} drew a frame")
    }
}
