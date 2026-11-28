package lyrics.edit

/**
 * Drag sync, minus the widget: `syncbar.py`'s layout arithmetic and the
 * window's sweep handlers (`_sweep_begin/_to/_done/_cancelled`,
 * `advance_drag`), with no idea what draws them or where the clock comes from.
 *
 * Why slices and not the words themselves, in the desktop's own words:
 * "'cannot' is eighty pixels and 'I' is eighteen -- and the syllables you most
 * need to place accurately are, without fail, the short ones." So every
 * syllable gets an equal-width slice, and no slice goes under [Bar.minCell].
 */

/** Fit the wanted widths into [room] without any falling under [floor]. */
fun share(want: List<Double>, room: Double, floor: Double): List<Double> {
    val out = want.toMutableList()
    var free = want.indices.toList()
    var space = room
    while (free.isNotEmpty()) {
        val total = free.sumOf { want[it] }
        if (total <= 0) break
        val scale = space / total
        val small = free.filter { want[it] * scale < floor }
        if (small.isEmpty()) {
            for (i in free) out[i] = want[i] * scale
            break
        }
        for (i in small) {
            out[i] = floor
            space -= floor
        }
        val gone = small.toSet()
        free = free.filter { it !in gone }
    }
    return out
}

/** One slice of the bar, in the bar's own coordinates. */
data class Cell(val left: Double, val top: Double, val width: Double, val height: Double) {
    val right get() = left + width
}

/**
 * Where every slice goes, and which one a finger is on.
 *
 * All sizes in the same unit (px on the phone, already scaled from dp).
 * [cell] is the preferred drawn width, [stretch] adds that much per unit of a
 * syllable's own text width (0 = all equal, which is the point).
 */
class Bar(
    val width: Double,
    val pad: Double,
    val gap: Double,
    val cellH: Double,
    val cell: Double,
    val minCell: Double,
    val stretch: Double = 0.0,
    val top: Double = 0.0,
) {
    var cells: List<Cell> = emptyList()
        private set
    var rows = 1
        private set

    /** Lay out [n] slices whose texts measure [textW] (only read when [stretch] > 0). */
    fun layout(n: Int, textW: (Int) -> Double = { 0.0 }): Bar {
        if (n == 0) { cells = emptyList(); rows = 1; return this }
        val floor = minCell + gap
        val base = maxOf(floor, cell + gap)
        val want = (0 until n).map { base + maxOf(0.0, stretch) * textW(it) }
        val room = maxOf(floor, width - pad * 2)
        val need = want.map { maxOf(floor, it) }
        val grouped = mutableListOf<List<Int>>()
        var cur = mutableListOf<Int>()
        var used = 0.0
        for ((k, w) in need.withIndex()) {
            if (cur.isNotEmpty() && used + w > room) {
                grouped.add(cur); cur = mutableListOf(); used = 0.0
            }
            cur.add(k); used += w
        }
        if (cur.isNotEmpty()) grouped.add(cur)
        val out = mutableListOf<Cell>()
        for ((r, row) in grouped.withIndex()) {
            var widths = row.map { need[it] }
            if (widths.sum() > room) widths = share(row.map { want[it] }, room, floor)
            val drawn = widths.sum() - gap
            var x = pad + maxOf(0.0, (room - drawn) / 2.0)
            for ((_, w) in row.zip(widths)) {
                out.add(Cell(x, top + r * (cellH + gap), maxOf(1.0, w - gap), cellH))
                x += w
            }
        }
        cells = out
        rows = grouped.size
        return this
    }

    /** Total height the bar wants for its rows. */
    fun height() = top + rows * (cellH + gap) + pad

    /**
     * Which slice the finger is on, never falling between two: each gap
     * belongs to the slice AFTER it, the row is the nearest band, and left of
     * everything on a row is that row's first slice.
     */
    fun cellAt(x: Double, y: Double): Int? {
        if (cells.isEmpty()) return null
        val bands = LinkedHashMap<Long, MutableList<Int>>()
        for ((k, c) in cells.withIndex()) bands.getOrPut(Math.round(c.top)) { mutableListOf() }.add(k)
        val band = bands.minByOrNull { (t, _) -> Math.abs(y - (t + cellH / 2)) }!!.value
        var best: Int? = null
        for (k in band) if (x >= cells[k].left - gap) best = k
        return best ?: band[0]
    }
}

/**
 * One drag pass across a row's slices: the bar's four signals, and the
 * window's handling of them, in one place. It knows nothing about audio; the
 * caller passes `now` (lyric time, lag already taken off) with every event.
 */
class Sweep(private val history: History) {

    /** What the pass stamped, and where the finger is -- for drawing. */
    data class Pass(val line: Int, val voice: Int, val at: Int, val t: Double, val stamped: Set<Int>)

    var pass: Pass? = null
        private set

    val live get() = pass != null

    fun begin(line: Int, voice: Int, k: Int, now: Double) {
        history.mark()
        pass = Pass(line, voice, k, now, setOf(k))
        history.amend { Ops.setTime(it, line, voice, k, now, now) }
    }

    /**
     * The finger is on [k]. The bar never moves back past where the pass
     * began, so [k] is clamped; forward stamps what was crossed, backward
     * gives back only what THIS pass stamped. Returns true when the cell changed
     * (the caller's cue for a haptic tick).
     */
    fun moved(k0: Int, now: Double, from: Int): Boolean {
        val p = pass ?: return false
        val k = maxOf(k0, from)
        if (k == p.at) return false
        if (k > p.at) {
            history.amend { Ops.sweep(it, p.line, p.voice, p.at, k, p.t, now) }
            pass = p.copy(at = k, t = now, stamped = p.stamped + (p.at..k))
        } else {
            val gone = (k + 1..p.at).filter { it in p.stamped }
            history.amend {
                Ops.untime(it, p.line, p.voice, gone)
                Ops.setTime(it, p.line, p.voice, k, null, now)
                "timed"
            }
            pass = p.copy(at = k, t = now, stamped = p.stamped - gone.toSet())
        }
        return true
    }

    /** Let go: close the open syllable at [now]. Returns how many were dragged. */
    fun done(now: Double): Int {
        val p = pass ?: return 0
        pass = null
        history.amend { Ops.setTime(it, p.line, p.voice, p.at, null, now) }
        return p.stamped.size
    }

    /** Escape / a second finger / leaving the mode: the row goes back as it was. */
    fun cancel() {
        if (pass == null) return
        pass = null
        history.undo()
    }
}

/** What drag sync should do once a pass ends. */
sealed interface Next {
    /** Stay on this row: [left] syllables still have no time. */
    data class Same(val line: Int, val voice: Int, val left: Int) : Next
    /** Arm another row; [replay] when it sits inside the line just done. */
    data class Arm(val line: Int, val voice: Int, val replay: Boolean) : Next
    /** Nothing anywhere is untimed. */
    data class AllDone(val line: Int, val voice: Int) : Next
}

/** Every row as (line, voice), in the order it is drawn: each lead, then its ad-libs. */
fun rowOrder(doc: lyrics.document.Doc): List<Pair<Int, Int>> =
    doc.lines.flatMapIndexed { i, ln -> ln.groups().indices.map { i to it } }

/** Has every syllable of this row a time? An empty or missing row counts. */
fun rowFull(doc: lyrics.document.Doc, line: Int, voice: Int): Boolean =
    doc.group(line, voice)?.syls?.all { it.timed } ?: true

/** The first row past [after] that still has a syllable without a time. */
fun nextToTime(doc: lyrics.document.Doc, after: Pair<Int, Int>? = null): Pair<Int, Int>? {
    val order = rowOrder(doc)
    val start = after?.let { order.indexOf(it) }?.takeIf { it >= 0 }?.plus(1) ?: 0
    return order.drop(start).firstOrNull { !rowFull(doc, it.first, it.second) }
}

/**
 * `advance_drag`: arm whatever wants timing next. The drawn order puts a
 * line's ad-libs right after its lead, so the next row after a lead IS its
 * ad-lib -- and that can only be asking for seconds already gone by, so it
 * is played again. Past the last row it wraps to the top.
 */
fun advanceDrag(doc: lyrics.document.Doc, line: Int, voice: Int): Next {
    val g = doc.group(line, voice)
    val left = g?.syls?.count { !it.timed } ?: 0
    if (left > 0) return Next.Same(line, voice, left)
    val nxt = nextToTime(doc, line to voice) ?: nextToTime(doc) ?: return Next.AllDone(line, voice)
    return Next.Arm(nxt.first, nxt.second, replay = nxt.first == line)
}

/**
 * Tap timing (`fire` in the window): start / commit / end on the cursor
 * syllable at [pos]. Returns the sentence, and where the cursor went.
 */
fun tap(history: History, action: String, line: Int, voice: Int, k: Int, pos: Double,
        step: (Int, Int, Int) -> Triple<Int, Int, Int>?): Pair<String, Triple<Int, Int, Int>>? {
    val g = history.doc.group(line, voice) ?: return null
    if (k !in g.syls.indices) return null
    val s = g.syls[k]
    var cursor = Triple(line, voice, k)
    var said = ""
    history.apply { d ->
        if (action == "sync_start") {
            Ops.setTime(d, line, voice, k, pos, maxOf(pos, s.end ?: pos))
            said = "${s.text} starts at ${clock(pos)}"
        } else {
            Ops.setTime(d, line, voice, k, null, pos)
            said = "${s.text} ends at ${clock(pos)}"
            val moved = step(line, voice, k)
            if (moved != null) {
                cursor = moved
                if (action == "sync_next") {
                    val nxt = d.group(moved.first, moved.second)!!.syls[moved.third]
                    Ops.setTime(d, moved.first, moved.second, moved.third, pos, maxOf(pos, nxt.end ?: pos))
                    said += ", ${nxt.text} starts"
                }
            }
        }
        said
    }
    return said to cursor
}

/** The next syllable in drawn order, crossing into the next row -- the list's `step(1)`. */
fun stepSyllable(doc: lyrics.document.Doc, line: Int, voice: Int, k: Int, delta: Int = 1): Triple<Int, Int, Int>? {
    val order = rowOrder(doc).filter { (l, v) -> doc.group(l, v)?.syls?.isNotEmpty() == true }
    val flat = order.flatMap { (l, v) -> doc.group(l, v)!!.syls.indices.map { Triple(l, v, it) } }
    val at = flat.indexOf(Triple(line, voice, k))
    if (at < 0) return null
    return flat.getOrNull(at + delta)
}

fun clock(sec: Double): String {
    val m = (sec / 60).toInt()
    val s = sec - m * 60
    return String.format(java.util.Locale.ROOT, "%d:%06.3f", m, s)
}
