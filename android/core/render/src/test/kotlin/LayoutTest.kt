package lyrics.render

import android.graphics.Paint
import kotlinx.serialization.json.*
import lyrics.syllables.Piece
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The wrapping, against the desktop's, with the font taken out of it.
 *
 * Qt and Android do not measure text the same way and never will, so a fixture
 * of real pixel positions would be comparing two font stacks rather than two
 * implementations. Both sides measure in characters instead -- ten units each
 * -- and then the wrapping is a pure function of the text, the flags and the
 * width, and has to agree exactly.
 *
 * What that pins is everything the algorithm decides: which pieces are one
 * word, which word starts a new row, which piece is too wide to stand alone
 * and is cut per character, and where the split piece's timings land.
 */
class LayoutTest {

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

    private fun face() = Face(Ruler())

    private fun rows(): JsonArray? {
        val f = File("src/test/resources/goldens/layout.json")
        if (!f.isFile) {
            println("  -- no layout.json; run `python3 android/tools/dump_goldens.py`")
            return null
        }
        return Json.parseToJsonElement(f.readText()).jsonArray
    }

    private fun pieces(e: JsonElement): List<Piece> = e.jsonArray.map {
        val a = it.jsonArray
        Piece(a[0].jsonPrimitive.double, a[1].jsonPrimitive.double,
              a[2].jsonPrimitive.content, a[3].jsonPrimitive.boolean)
    }

    @Test
    fun wrapsTheColumnTheWayTheDesktopDoes() {
        val rows = rows() ?: return
        val faults = mutableListOf<String>()
        var wrapped = 0
        var cut = 0
        for (r in rows) {
            val o = r.jsonObject
            val where = "${o["file"]!!.jsonPrimitive.content}" +
                "[${o["line"]!!.jsonPrimitive.int}]@${o["width"]!!.jsonPrimitive.int}"
            val pcs = pieces(o["pieces"]!!)
            val width = o["width"]!!.jsonPrimitive.float
            // The desktop spells it "centre", the phone "center".
            val align = o["align"]?.jsonPrimitive?.content?.replace("centre", "center") ?: "left"
            val shape = wrapShape(pcs, face(), width, align)

            val wantRows = o["rows"]!!.jsonArray
            if (wantRows.size > 1) wrapped++
            if (o["chunks"]!!.jsonObject.isNotEmpty()) cut++
            if (shape.rows.size != wantRows.size) {
                faults.add("$where: ${shape.rows.size} row(s), wanted ${wantRows.size}")
                continue
            }
            var bad = false
            for (i in shape.rows.indices) {
                val want = wantRows[i].jsonArray
                val got = shape.rows[i]
                if (got.size != want.size) {
                    faults.add("$where row $i: ${got.size} fragment(s), wanted ${want.size}")
                    bad = true; break
                }
                for (k in got.indices) {
                    val w = want[k].jsonArray
                    val g = got[k]
                    if (Math.abs(w[0].jsonPrimitive.float - g.x) > 1e-4 ||
                        Math.abs(w[1].jsonPrimitive.float - g.w) > 1e-4 ||
                        w[2].jsonPrimitive.content != g.text ||
                        w[3].jsonPrimitive.int != g.piece ||
                        w[4].jsonPrimitive.int != g.chunk) {
                        faults.add("$where row $i[$k]: wanted " +
                            "${w[2].jsonPrimitive.content}@${w[0].jsonPrimitive.float}" +
                            " piece ${w[3]}/${w[4]}, got ${g.text}@${g.x} " +
                            "piece ${g.piece}/${g.chunk}")
                        bad = true; break
                    }
                }
                if (bad) break
            }
            if (bad) continue

            // The chunk lengths, and the times stamped back onto them.
            val wantChunks = o["chunks"]!!.jsonObject.entries.associate { (k, v) ->
                k.toInt() to v.jsonArray.map { it.jsonPrimitive.int }
            }
            if (shape.chunks != wantChunks) {
                faults.add("$where chunks: got ${shape.chunks}, wanted $wantChunks")
                continue
            }
            val stamped = stampRows(shape, pcs)
            val wantStamped = o["stamped"]!!.jsonArray
            for (i in stamped.indices) {
                val want = wantStamped[i].jsonArray
                for (k in stamped[i].indices) {
                    val w = want[k].jsonArray
                    val g = stamped[i][k]
                    val ws = w[3].jsonPrimitive.doubleOrNull
                    val we = w[4].jsonPrimitive.doubleOrNull
                    if ((ws == null) != (g.start == null) ||
                        (ws != null && Math.abs(ws - g.start!!) > 1e-9) ||
                        (we == null) != (g.end == null) ||
                        (we != null && Math.abs(we - g.end!!) > 1e-9)) {
                        faults.add("$where stamped $i[$k]: wanted $ws..$we, " +
                            "got ${g.start}..${g.end}")
                        bad = true; break
                    }
                }
                if (bad) break
            }
            if (faults.size > 8) break
        }
        println("  layout: ${rows.size} line(s), $wrapped wrapped, " +
            "$cut with a piece cut per character, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the wrapping disagrees with the desktop")
        assertTrue(wrapped > 0 && cut > 0, "a branch of the wrapping never ran")
    }
}
