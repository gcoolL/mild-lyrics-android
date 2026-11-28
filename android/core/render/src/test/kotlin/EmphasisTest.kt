package lyrics.render

import android.graphics.Paint
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The held-word emphasis, against the desktop.
 *
 * This is the thing that makes the column read as Apple Music rather than as a
 * karaoke bar: a word the singer HOLDS lights one character at a time. Which
 * words qualify, how they are cut into characters, and how lit each character
 * is as the note runs are all arithmetic, and all three are checked here.
 */
class EmphasisTest {

    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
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
    fun agreesAboutWhichWordsAreBeingHeld() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        var lit = 0
        for (r in g["emph"]!!.jsonArray) {
            val o = r.jsonObject
            val core = o["core"]!!.jsonPrimitive.content
            val dur = o["dur"]!!.jsonPrimitive.double
            val want = o["emphasized"]!!.jsonPrimitive.boolean
            if (want) lit++
            val got = emphasized(core, dur)
            if (got != want) faults.add("\"$core\" held ${dur}s: $got, wanted $want")
            val wantG = o["graphemes"]!!.jsonArray.map { it.jsonPrimitive.content }
            val gotG = graphemes(core)
            if (gotG != wantG) faults.add("\"$core\": split $gotG, wanted $wantG")
        }
        println("  emphasized: ${g["emph"]!!.jsonArray.size} word(s), $lit held, " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the emphasis gate disagrees with the desktop")
        assertTrue(lit > 0, "not one word counted as held")
    }

    /**
     * The held word, frame by frame, against the desktop's `Amll.emph_of` as
     * it is now: which characters light and how much, how far each floats up,
     * how much it grows, and how wide the word opens -- at Pop linger 0, the
     * reader's 0.1, and AMLL's own 1. Recorded into emph.json by tools/dump_emph.py;
     * flow.json keeps the older desktop's other answers.
     */
    @Test
    fun lightsEachCharacterWhenTheDesktopDoes() {
        val f = File("src/test/resources/goldens/emph.json")
        if (!f.isFile) { println("  -- no emph.json"); return }
        val g = Json.parseToJsonElement(f.readText()).jsonObject
        val fm = Face(Ruler())
        val faults = mutableListOf<String>()
        var frames = 0
        var alive = 0
        for (r in g["lit"]!!.jsonArray) {
            val o = r.jsonObject
            val core = o["core"]!!.jsonPrimitive.content
            val s = o["s"]!!.jsonPrimitive.double
            val e = o["e"]!!.jsonPrimitive.double
            val last = o["last"]!!.jsonPrimitive.boolean
            val pos = o["pos"]!!.jsonPrimitive.double
            val linger = o["linger"]!!.jsonPrimitive.float
            frames++
            val got = emphOf(core, s, e, pos, fm, last, glowScale = 1f, pop = 1f, linger = linger)
            val want = o["parts"]
            val at = "\"$core\" @$pos linger $linger"
            if (want is JsonNull || want == null) {
                if (got != null) faults.add("$at: lit when the desktop did not")
                continue
            }
            alive++
            if (got == null) { faults.add("$at: dark when the desktop lit it"); continue }
            val wantParts = want.jsonArray
            if (got.parts.size != wantParts.size) {
                faults.add("$at: ${got.parts.size} characters, wanted ${wantParts.size}"); continue
            }
            if (got.radius != o["radius"]!!.jsonPrimitive.int) {
                faults.add("$at: radius ${got.radius}, wanted ${o["radius"]}"); continue
            }
            val room = o["room"]!!.jsonPrimitive.float
            if (Math.abs(room - got.room) > 1e-4) { faults.add("$at: room ${got.room}, wanted $room"); continue }
            for (i in got.parts.indices) {
                val w = wantParts[i].jsonArray
                val p = got.parts[i]
                if (w[0].jsonPrimitive.content != p.text ||
                    Math.abs(w[1].jsonPrimitive.float - p.light) > 1e-4 ||
                    Math.abs(w[2].jsonPrimitive.float - p.up) > 1e-3 ||
                    Math.abs(w[3].jsonPrimitive.float - p.scale) > 1e-4) {
                    faults.add("$at [$i]: got $p, wanted $w")
                    break
                }
            }
            if (faults.size > 8) break
        }
        println("  lit: $frames frame(s), $alive with something lit, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the characters move differently")
        assertTrue(alive > 0, "nothing ever lit")
    }

    @Test
    fun ridesTheSameCurvesTheDesktopDoes() {
        val g = golden() ?: return
        val faults = mutableListOf<String>()
        for (r in g["curves"]!!.jsonArray) {
            val o = r.jsonObject
            val x = o["x"]!!.jsonPrimitive.double
            if (Math.abs(empEasing(x) - o["emp"]!!.jsonPrimitive.double) > 1e-6)
                faults.add("emp($x): ${empEasing(x)}, wanted ${o["emp"]}")
            if (Math.abs(EASE_OUT(x) - o["ease_out"]!!.jsonPrimitive.double) > 1e-6)
                faults.add("ease_out($x): ${EASE_OUT(x)}, wanted ${o["ease_out"]}")
        }
        println("  curves: ${g["curves"]!!.jsonArray.size} point(s), " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the easings differ")
    }
}
