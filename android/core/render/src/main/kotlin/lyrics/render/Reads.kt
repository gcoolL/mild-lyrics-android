package lyrics.render

/**
 * The small rows of readings: kana over the kanji they read, and the Periodic
 * table troll's numbers. One place for how they are found and where they
 * stand, for every renderer.
 */

/** One reading over (or under) a wrapped row: its centre, and the time of what it reads. */
data class Reading(val cx: Float, val text: String, val start: Double?, val end: Double?)

/** Readings pushed apart where they would overlap, the run shifted back from the right [edge] if it must be. */
internal fun spread(marks: List<Reading>, small: Face, edge: Float, gap: Float = 2f): List<Reading> {
    if (marks.size < 2) return marks
    val wide = marks.map { small.advance(it.text) }
    val left = FloatArray(marks.size) { marks[it].cx - wide[it] / 2 }
    for (i in 1 until left.size) left[i] = maxOf(left[i], left[i - 1] + wide[i - 1] + gap)
    val over = left.last() + wide.last() - edge
    if (over > 0) {
        left[left.size - 1] -= over
        for (i in left.size - 2 downTo 0) left[i] = minOf(left[i], left[i + 1] - wide[i] - gap)
    }
    return marks.mapIndexed { i, m -> m.copy(cx = left[i] + wide[i] / 2) }
}

/**
 * The readings to set over one wrapped row.
 *
 * A reading belongs to a run of CHARACTERS inside a syllable, and the
 * wrapper works in fragments -- so each reading is placed over the middle
 * of its own slice of the fragment it landed in, measured rather than
 * guessed, because a proportional face does not put the third character of
 * a word a third of the way along it.
 */
internal fun setsOver(rows: List<List<Stamped>>, ln: Line, fm: Face, small: Face): List<List<Reading>> {
    val out = mutableListOf<List<Reading>>()
    for (row in rows) {
        val mine = mutableListOf<Reading>()
        for (f in row) {
            // The readings are kept by syllable, and each fragment knows the one it was cut from.
            val reads = ln.ruby.getOrNull(f.piece) ?: continue
            for (r in reads) {
                // The reading's span is in the SYLLABLE's characters; this
                // fragment may be a slice of that syllable, so what falls
                // outside the fragment belongs to a different one.
                val from = (r.from - f.from).coerceIn(0, f.text.length)
                val to = (r.to - f.from).coerceIn(from, f.text.length)
                if (to <= from) continue
                val before = fm.advance(f.text.substring(0, from))
                val wide = fm.advance(f.text.substring(from, to))
                mine.add(Reading(f.x + before + wide / 2, r.text, f.start, f.end))
            }
        }
        out.add(spread(mine, small, row.lastOrNull()?.let { it.x + it.w } ?: 0f))
    }
    return out
}

/** A reading's baseline, from its row's own baseline [gy]: over it in a [band] of its own, under it, or at the corner. */
internal fun readBase(gy: Float, fm: Face, band: Float, small: Face, place: String): Float = when (place) {
    "under" -> gy + fm.descent() + small.ascent() * 0.9f
    "corner" -> gy - fm.capital - fm.height() * 0.12f
    else -> gy - fm.ascent() - band + small.ascent()
}

/** The Periodic table troll's readings for wrapped rows set in [fm], and the face they are set in at [px]; null for none. */
internal fun readsOf(v: View, rows: List<List<Stamped>>, fm: Face, px: Float): Pair<List<List<Reading>>, Face>? {
    if (!Periodic.reads(v.periodic) || rows.isEmpty()) return null
    val small = v.faceAt(px)
    return Periodic.readings(rows, fm, small, v.periodic).takeIf { got -> got.any { it.isNotEmpty() } }?.let { it to small }
}

/** Where a reading belongs in its row: a number at a symbol's corner starts where the symbol ends, so just inside that. */
internal fun readAt(r: Reading, small: Face, place: String): Float =
    if (place == "corner") r.cx - small.advance(r.text) / 2 - 1f else r.cx

/** The readings of one laid-out line, for the renderers that lay their own out: a row of them per row of words. */
internal class Reads(val rows: List<List<Reading>>, val face: Face, val place: String) {
    /** The room row [ri] keeps for its readings. */
    fun band(ri: Int): Float = if (rows.getOrNull(ri).isNullOrEmpty()) 0f else face.height()

    /** How far below its row's top the text starts. */
    fun lead(ri: Int): Float = if (place == "under") 0f else band(ri)

    /** Each of row [ri]'s readings with its left edge, baseline and width, under a row of [fm] with its baseline at [gy]. */
    inline fun each(ri: Int, ox: Float, gy: Float, fm: Face, body: (Reading, Float, Float, Float) -> Unit) {
        val got = rows.getOrNull(ri).orEmpty()
        if (got.isEmpty()) return
        val by = readBase(gy, fm, face.height(), face, place)
        for (r in got) { val w = face.advance(r.text); body(r, ox + r.cx - w / 2, by, w) }
    }
}

/** What goes over (or under) the words of a line laid out in [fm] at [px]: the troll's numbers, else its furigana. */
internal fun readsFor(v: View, ln: Line, rows: List<List<Stamped>>, fm: Face, px: Float): Reads? {
    readsOf(v, rows, fm, px * 0.34f)?.let { (got, face) ->
        return Reads(got, face, if (v.periodic == "top right") "corner" else "under")
    }
    if (ln.ruby.isEmpty() || v.rubyFace(ln.background) == null) return null
    val small = v.faceAt(px * 0.34f, false)
    return setsOver(rows, ln, fm, small).takeIf { got -> got.any { it.isNotEmpty() } }?.let { Reads(it, small, "over") }
}
