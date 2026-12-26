package lyrics.document

/**
 * The document being edited, in the shape the rest of the project speaks.
 *
 * A line holds a [Line.lead] group of syllables and any number of background
 * groups, and a syllable carries its text, its times and whether the next
 * syllable is glued to it. Ported from `editor/model.py`, which is Qt-free and
 * network-free on purpose -- which is what makes it the one piece of the
 * editor that comes across whole.
 *
 * A **word is not stored anywhere**: it is the maximal run of syllables joined
 * by [Syl.part]. That is what makes "split this word into syllables" a change
 * to one flag rather than a change of representation, and it is the single
 * most important thing not to redesign while porting.
 */

/**
 * One sung piece of text, and when it was sung.
 *
 * [part] is the join to the NEXT syllable: true means no space between them,
 * which is how a word is spelled out of several timed pieces.
 */
data class Syl(
    val text: String,
    val start: Double? = null,
    val end: Double? = null,
    val part: Boolean = false,
    /** How it is read in Latin letters, where the file says. */
    val roman: String = "",
) {
    val timed: Boolean get() = start != null
}

/**
 * One voice inside a line: the lead, or one backing run.
 *
 * [leadIn] marks a backing run that comes in BEFORE the words it answers --
 * "(Promise I like it like-) Promise I like it like that". The player reads
 * those first, so the editor has to remember which they are or a round trip
 * through the text tab moves the ad-lib to the end of the line it opens.
 */
data class Group(
    val syls: List<Syl> = emptyList(),
    val leadIn: Boolean = false,
    /** The whole voice's reading, where the file gives one its syllables do not already spell. */
    val roman: String = "",
) {
    /** The syllables' readings alone, joined the way the words are. */
    fun romanOfSyls(): String =
        if (syls.all { it.roman.isBlank() }) "" else joinReadings(syls.map { it.text }, syls.map { it.roman }, syls.map { it.part })

    fun text(): String {
        val out = StringBuilder()
        for (s in syls) {
            if (s.part) out.append(s.text) else out.append(s.text.trim()).append(' ')
        }
        return out.toString().trim()
    }

    fun span(): Pair<Double?, Double?> {
        val timed = syls.filter { it.timed }
        if (timed.isEmpty()) return null to null
        return timed.minOf { it.start!! } to timed.maxOf { it.end ?: it.start!! }
    }

    /** Syllable indices, grouped into the words they spell. */
    fun words(): List<List<Int>> {
        val out = mutableListOf<List<Int>>()
        var cur = mutableListOf<Int>()
        for ((i, s) in syls.withIndex()) {
            cur.add(i)
            if (!s.part) {
                out.add(cur)
                cur = mutableListOf()
            }
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    fun wordText(w: List<Int>): String = w.joinToString("") { syls[it].text }
}

/** One `<p>`: a lead voice, its backing voices, and which side it sits on. */
data class Line(
    val lead: Group = Group(),
    val bg: List<Group> = emptyList(),
    val agent: String = "v1",
    val start: Double? = null,
    val end: Double? = null,
) {
    fun text(): String = lead.text()

    /** When this line sounds, counting every voice drawn inside it. */
    fun span(): Pair<Double?, Double?> {
        var (lo, hi) = lead.span()
        for (g in bg) {
            val (gs, ge) = g.span()
            if (gs != null && (lo == null || gs < lo!!)) lo = gs
            if (ge != null && (hi == null || ge > hi!!)) hi = ge
        }
        return if (lo == null) start to end else lo to hi
    }

    val timed: Boolean get() = span().first != null

    fun groups(): List<Group> = listOf(lead) + bg
}

/** A whole lyric: the lines, and what the file says about the song. */
data class Doc(
    val lines: List<Line> = emptyList(),
    val meta: Map<String, Any?> = emptyMap(),
) {
    /** Voice 0 is the lead; 1.. are the backing runs, in order. */
    fun group(idx: Int, voice: Int): Group? {
        if (idx !in lines.indices) return null
        val gs = lines[idx].groups()
        return if (voice in gs.indices) gs[voice] else null
    }

    fun timedLines(): Int = lines.count { it.timed }

    fun duration(): Double =
        lines.mapNotNull { it.span().second }.maxOrNull() ?: 0.0
}

/** How far ahead of its lead a backing run has to start to be a lead-in. */
const val BG_LEAD = 0.3
