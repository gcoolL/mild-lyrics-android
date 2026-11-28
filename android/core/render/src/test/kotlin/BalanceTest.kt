package lyrics.render

import android.graphics.Canvas
import android.graphics.Paint
import lyrics.syllables.Piece
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Every renderer leaves the canvas as it found it.
 *
 * A renderer that restores once more than it saved closes the app from inside
 * Compose ("Underflow in restore"), with nothing of the renderer left in the
 * trace. So every renderer draws a whole song, word-timed, with backing
 * vocals, a gap and credits, on a canvas that counts.
 */
class BalanceTest {

    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    private class Counting : Canvas() {
        var depth = 1
        var worst = 1
        private fun up(): Int { depth++; return depth - 1 }
        override fun save(): Int = up()
        override fun saveLayer(l: Float, t: Float, r: Float, b: Float, p: Paint?): Int = up()
        override fun saveLayer(l: Float, t: Float, r: Float, b: Float, p: Paint?, f: Int): Int = up()
        override fun saveLayer(b: android.graphics.RectF?, p: Paint?): Int = up()
        override fun saveLayer(b: android.graphics.RectF?, p: Paint?, f: Int): Int = up()
        override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, a: Int): Int = up()
        override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, a: Int, f: Int): Int = up()
        override fun saveLayerAlpha(b: android.graphics.RectF?, a: Int): Int = up()
        override fun saveLayerAlpha(b: android.graphics.RectF?, a: Int, f: Int): Int = up()
        override fun restore() { depth--; worst = minOf(worst, depth) }
        override fun restoreToCount(n: Int) { depth = n; worst = minOf(worst, depth) }
        override fun getSaveCount(): Int = depth
    }

    private class Held(override val lines: List<Line>, val bracc: Boolean) : View {
        val ruler = Face(Ruler())
        override var position = 0.0
        override val lyricWidth = 380f
        override val height = 800
        override val scroll = 0f
        override var sounding = emptyList<Int>()
        override var focusIdx = -1
        override fun activation(i: Int) = 1f
        override val align = "left"
        override val rise = 1f
        override val pop = 1f
        override val popMin = 0f
        override val glowScale = 1f
        override val blurScale = 1f
        override val edge = 1f
        override val lineDrop = 1f
        override val lineSpacing = 1f
        override val browse = 0f
        override val hideGaps = true
        override fun face(background: Boolean) = ruler
        override fun romanFace(background: Boolean) = ruler
        override fun baseColor(line: Line) = 0xFFFFFFFF.toInt()
        override fun sungColor(line: Line) = 0xFF9FE3FF.toInt()
        override val density = 1f
        override val lyricPx = 10f
        override fun faceAt(px: Float, bold: Boolean) = ruler
        override fun focusLine(pos: Double) =
            lines.indexOfLast { it.start != null && it.start <= pos }
        var clock = 0.0
        override val now get() = clock
    }

    private fun song(): List<Line> {
        val out = mutableListOf<Line>()
        var t = 1.0
        for (i in 0 until 14) {
            if (i == 5) {
                out.add(Line(out.size, "", background = false, opposite = false, start = t, end = t + 6.0,
                             syls = emptyList(), roman = emptyList(), dots = true))
                t += 6.0
                continue
            }
            val words = listOf("Hold", "me", "closer", "tonight", "يا", "愛してる").take(3 + i % 4)
            val syls = mutableListOf<Piece>()
            var s = t
            for ((k, w) in words.withIndex()) {
                val d = if (k == 2) 2.0 else 0.4
                syls.add(Piece(s, s + d, if (k + 1 < words.size) "$w " else w, false))
                s += d
            }
            val bg = i % 4 == 3
            out.add(Line(out.size, words.joinToString(" "), background = bg, opposite = i % 2 == 1,
                         start = t, end = s, syls = syls,
                         roman = if (i == 7) syls else emptyList(), group = i))
            if (!bg) t = s + 0.3
        }
        out.add(Line(out.size, "", background = false, opposite = false, start = null, end = null,
                     syls = emptyList(), roman = emptyList(), credits = listOf("Written by Someone", "Synced by Someone")))
        return out
    }

    @Test
    fun everyRendererRestoresWhatItSaves() {
        val lines = song()
        val faults = mutableListOf<String>()
        for (name in RENDER_MODES) {
            val view = Held(lines, name == "braccato")
            val r = rendererNamed(name, view)
            var at = 0.0
            // Forward through the song, then a jump back, then paused frames.
            val times = generateSequence(0.0) { it + 1.0 / 30 }.takeWhile { it < 60.0 }.toList() +
                listOf(3.0, 3.1, 40.0, 0.0)
            for (pos in times) {
                at = pos
                view.position = pos
                view.clock += 1.0 / 30
                view.focusIdx = view.focusLine(pos)
                view.sounding = lines.indices.filter { lines[it].start != null && lines[it].end != null &&
                    pos >= lines[it].start!! && pos < lines[it].end!! }
                val c = Counting()
                val got = runCatching { r.paint(c, 0f, 380f, 800, pos) }
                got.exceptionOrNull()?.let { faults.add("$name @%.2f threw $it".format(pos)); }
                if (c.worst < 1 || c.depth != 1) faults.add("$name @%.2f: depth ended ${c.depth}, fell to ${c.worst}".format(pos))
                if (faults.size > 10) break
            }
        }
        faults.take(10).forEach { println("    $it") }
        assertTrue(faults.isEmpty(), "unbalanced canvas: ${faults.take(3)}")
    }
}
