package lyrics.edit

import kotlinx.serialization.json.*
import lyrics.document.fromText
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The text and timing ops added for the editor, against `editor/ops.py` on the
 * same input: find/replace, edit as text, copy from a repeat, time from the
 * first word, and ad-libs written in a line. Fixtures from the scratch script
 * that runs the desktop's own code (see rewrite.json).
 */
class RewriteTest {
    private fun timed(text: String): WDoc {
        val d = fromText(text).working()
        var t = 0.0
        for (ln in d.lines) {
            for (g in ln.groups()) for (s in g.syls) {
                s.start = round(t * 1000) / 1000; s.end = round((t + 0.3) * 1000) / 1000; t += 0.4
            }
            val (a, b) = ln.span(); ln.start = a; ln.end = b
        }
        return d
    }

    private fun same(d: WDoc, want: JsonArray): String? {
        if (d.lines.size != want.size) return "lines ${d.lines.size} vs ${want.size}"
        for ((i, ln) in d.lines.withIndex()) {
            val w = want[i].jsonArray
            if (ln.agent != w[0].jsonPrimitive.content) return "agent $i"
            val gs = w[1].jsonArray
            if (ln.groups().size != gs.size) return "groups on $i"
            for ((v, g) in ln.groups().withIndex()) {
                val ss = gs[v].jsonArray
                if (g.syls.size != ss.size) return "line $i voice $v: ${g.syls.map { it.text }} vs ${ss.map { it.jsonArray[0].jsonPrimitive.content }}"
                for ((k, s) in g.syls.withIndex()) {
                    val x = ss[k].jsonArray
                    if (s.text != x[0].jsonPrimitive.content) return "text $i/$v/$k '${s.text}' vs '${x[0].jsonPrimitive.content}'"
                    fun eq(a: Double?, b: JsonElement) = if (b is JsonNull) a == null else a != null && abs(a - b.jsonPrimitive.double) < 1e-6
                    if (!eq(s.start, x[1]) || !eq(s.end, x[2])) return "time $i/$v/$k ${s.start},${s.end} vs ${x[1]},${x[2]}"
                    if (s.part != x[3].jsonPrimitive.boolean) return "part $i/$v/$k"
                }
            }
        }
        return null
    }

    @Test
    fun matchesTheDesktop() {
        if (Goldens.skip("rewrite.json")) return
        val bad = mutableListOf<String>()
        val counts = HashMap<String, Int>()
        for (c in Goldens.load("rewrite.json")) {
            val o = c.jsonObject
            val kind = o.str("kind")
            val d = timed(o.str("text"))
            when (kind) {
                "replace" -> {
                    val rows = d.lines.indices.flatMap { i -> d.lines[i].groups().indices.map { i to it } }
                    Ops.replaceAll(d, rows, o.str("q"), o.str("new"))
                }
                "text" -> Ops.applyText(d, o.str("edit"))
                "repeat" -> {
                    val i = o["i"]!!.jsonPrimitive.int
                    val g = d.lines[i].lead
                    for ((k, s) in g.syls.withIndex()) {
                        if (k == 0) { s.start = s.start!! + 1.0; s.end = null } else { s.start = null; s.end = null }
                    }
                    Ops.fillFromRepeat(d, i)
                }
                "first" -> {
                    val i = o["i"]!!.jsonPrimitive.int
                    val g = d.lines[i].lead
                    for (r in g.words().drop(1)) for (k in r) { g.syls[k].start = null; g.syls[k].end = null }
                    Ops.fromFirst(d, i, 0)
                }
                "adlib" -> Ops.gatherAdlibs(d, o["i"]!!.jsonPrimitive.int, o.str("how"))
            }
            counts[kind] = (counts[kind] ?: 0) + 1
            same(d, o["doc"]!!.jsonArray)?.let {
                bad.add("$kind ${o["q"] ?: o["i"] ?: ""}->${o["new"] ?: o["how"] ?: ""}: $it")
            }
        }
        println("  rewrite goldens: $counts, ${bad.size} off")
        bad.take(25).forEach { println("   $it") }
        assertTrue(bad.isEmpty(), "${bad.size} differ from the desktop")
    }
}
