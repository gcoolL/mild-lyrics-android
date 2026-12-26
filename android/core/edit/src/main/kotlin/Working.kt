package lyrics.edit

import lyrics.document.Doc
import lyrics.document.Group
import lyrics.document.Line
import lyrics.document.Syl

/**
 * The document as the ops change it: mutable, and compared by identity.
 *
 * The desktop's ops are written against mutable objects, and some of them
 * (`_where`, `move_words`) find a row again by asking whether it is the SAME
 * object it was. Porting them onto immutable data would mean rewriting every
 * one; porting them onto these keeps each op a line-for-line reading of the
 * original, which is what makes the goldens worth anything. The public face
 * stays immutable: [Ops] takes a [Doc] and hands one back.
 */
class WSyl(var text: String, var start: Double? = null, var end: Double? = null,
           var part: Boolean = false, var roman: String = "") {
    val timed: Boolean get() = start != null
    fun copy() = WSyl(text, start, end, part, roman)
}

class WGroup(syls: List<WSyl> = emptyList(), var leadIn: Boolean = false, var roman: String = "") {
    var syls: MutableList<WSyl> = syls.toMutableList()

    fun text(): String {
        val out = StringBuilder()
        for (s in syls) if (s.part) out.append(s.text) else out.append(s.text.trim()).append(' ')
        return out.toString().trim()
    }

    fun span(): Pair<Double?, Double?> {
        val t = syls.filter { it.timed }
        if (t.isEmpty()) return null to null
        return t.minOf { it.start!! } to t.maxOf { it.end ?: it.start!! }
    }

    fun words(): List<List<Int>> {
        val out = mutableListOf<List<Int>>()
        var cur = mutableListOf<Int>()
        for ((i, s) in syls.withIndex()) {
            cur.add(i)
            if (!s.part) { out.add(cur); cur = mutableListOf() }
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    /** How the whole group is read: its own per-line reading, else its syllables' joined the way the words are. */
    fun readAs(): String = roman.trim().ifEmpty {
        if (syls.none { it.roman.isNotBlank() }) ""
        else lyrics.document.joinReadings(syls.map { it.text }, syls.map { it.roman }, syls.map { it.part })
    }

    fun wordText(w: List<Int>): String = w.joinToString("") { syls[it].text }
    fun deep() = WGroup(syls.map { it.copy() }, leadIn, roman)
}

class WLine(var lead: WGroup = WGroup(), bg: List<WGroup> = emptyList(),
            var agent: String = "v1", var start: Double? = null, var end: Double? = null) {
    var bg: MutableList<WGroup> = bg.toMutableList()

    fun text() = lead.text()

    fun span(): Pair<Double?, Double?> {
        var (lo, hi) = lead.span()
        for (g in bg) {
            val (gs, ge) = g.span()
            if (gs != null && (lo == null || gs < lo)) lo = gs
            if (ge != null && (hi == null || ge > hi)) hi = ge
        }
        return if (lo == null) start to end else lo to hi
    }

    fun groups(): List<WGroup> = listOf(lead) + bg
    fun deep() = WLine(lead.deep(), bg.map { it.deep() }, agent, start, end)
}

class WDoc(lines: List<WLine>, val meta: Map<String, Any?>) {
    var lines: MutableList<WLine> = lines.toMutableList()

    fun group(idx: Int, voice: Int): WGroup? {
        if (idx !in lines.indices) return null
        val gs = lines[idx].groups()
        return if (voice in gs.indices) gs[voice] else null
    }
}

fun Doc.working() = WDoc(lines.map { ln ->
    WLine(ln.lead.working(), ln.bg.map { it.working() }, ln.agent, ln.start, ln.end)
}, meta)

private fun Group.working() = WGroup(syls.map { WSyl(it.text, it.start, it.end, it.part, it.roman) }, leadIn, roman)

fun WDoc.frozen() = Doc(lines.map { ln ->
    Line(ln.lead.frozen(), ln.bg.map { it.frozen() }, ln.agent, ln.start, ln.end)
}, meta)

private fun WGroup.frozen() = Group(syls.map { Syl(it.text, it.start, it.end, it.part, it.roman) }, leadIn, roman)
