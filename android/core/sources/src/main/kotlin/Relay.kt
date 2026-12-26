package lyrics.sources

import kotlinx.serialization.json.*

/**
 * Borrowing a donor's cut points without borrowing its words.
 *
 * Ported from `aligner/lyric_sources.py`. Only the TIMING is taken: the
 * donor's syllables are used purely as places to cut, and every character that
 * reaches the screen still comes from our own text -- one side capitalises
 * "Internet", the other does not, and the screen should show ours.
 */

/** How alike two spellings must be before their cuts are taken at all. */
const val RELAY_LIKE = 0.75

/** Looser, for a line the re-stream handed over rather than a pairing. */
const val RECUT_LIKE = 0.65

private val LUMP = Regex("[^\\s​]+[\\s​]*")
private const val CONTRACTED = "'’"

/** One timed piece of a line, while the engine is still assembling it. */
data class Piece(
    var text: String,
    var start: Double,
    var end: Double,
    var part: Boolean,
    var guess: Boolean = false,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("Text", text); put("StartTime", start)
        put("EndTime", end); put("IsPartOfWord", part)
        if (guess) put("Guess", true)
    }
}

/**
 * Cut positions in the donor's letters, moved onto ours.
 *
 * Letters only one side wrote have no position of their own, and a cut next to
 * a run of them can honestly go anywhere in it. [breaks] -- the offsets in
 * `ours` that fall between two words -- settles those, because the two live
 * cases pull in opposite directions: a donor writing "nothin" for "nothing"
 * leaves a "g" that has to stay with the word before it, and one writing
 * "****ing" for a word spelled out leaves four letters that have to go with
 * the syllable after.
 */
internal fun recut(theirs: String, ours: String, bounds: List<Int>,
                   breaks: Set<Int>, floor: Double = RELAY_LIKE): List<Int>? {
    val sm = SeqMatch(theirs.toList(), ours.toList())
    if (sm.ratio() < floor) return null

    val n = theirs.length + 1
    val at = IntArray(n)
    val lo = IntArray(n)
    val hi = IntArray(n)
    var loose: Int? = null
    for (op in sm.opcodes()) {
        if (op.tag == "equal") {
            for (k in 0 until (op.i2 - op.i1)) {
                at[op.i1 + k] = op.j1 + k
                lo[op.i1 + k] = op.j1 + k
                hi[op.i1 + k] = op.j1 + k
            }
            loose?.let { lo[op.i1] = it }
        } else if (op.i2 > op.i1) {
            val span = op.i2 - op.i1
            for (k in 0 until span) {
                at[op.i1 + k] = op.j1 + pyRound(k.toDouble() * (op.j2 - op.j1) / span).toInt()
                lo[op.i1 + k] = op.j1
                hi[op.i1 + k] = op.j2
            }
        }
        loose = if (op.tag == "equal") null else op.j1
    }
    at[n - 1] = ours.length
    lo[n - 1] = ours.length
    hi[n - 1] = ours.length
    loose?.let { lo[n - 1] = it }

    return bounds.map { b ->
        val free = (lo[b]..hi[b]).filter { it in breaks }
        // Nearest to where the letters put it; on a tie, the later one.
        free.minWithOrNull(compareBy({ Math.abs(it - at[b]) }, { -it })) ?: at[b]
    }
}

/**
 * Pieces of one word the letters were cut between, put back together.
 *
 * Two sources spell a contraction differently, and the letter alignment then
 * puts a cut inside OUR word, at the apostrophe: "It'" and "s" lighting a tenth
 * of a second apart, on a word nobody sings in two pieces.
 *
 * Only at the apostrophe, and only where the word runs on. A sub-word cut
 * anywhere else is the donor really having measured two syllables of one word,
 * which is the thing this whole file is for.
 */
internal fun unsplit(syls: List<Piece>): List<Piece> {
    val out = mutableListOf<Piece>()
    for (y in syls) {
        val was = out.lastOrNull()
        if (was != null && was.part && was.text.trimEnd().lastOrNull() in CONTRACTED.toList()) {
            out[out.size - 1] = was.copy(
                text = was.text + y.text,
                end = maxOf(was.end, y.end),
                part = y.part)
            continue
        }
        out.add(y.copy())
    }
    return out
}

/**
 * One timing covering several words, shared out among them.
 *
 * Where a donor holds two of our words in one token -- "let me", "that shit" --
 * those words fill as a single block: they all light at once and none of them
 * lights when it is sung.
 *
 * The share is by character count, wrong in the same small way `cut` is. It
 * cannot move a word's onset earlier than the donor put the group, nor push one
 * past the group's end, so the error is bounded by the length of the lump.
 */
fun unlumpPieces(syls: List<Piece>): List<Piece> {
    val out = mutableListOf<Piece>()
    for (y in syls) {
        var parts = LUMP.findAll(y.text).map { it.value }.toList()
        if (parts.size < 2) { out.add(y); continue }
        parts = joinMarks(parts)
        if (parts.size < 2) { out.add(y); continue }

        val span = maxOf(0.0, y.end - y.start)
        val total = parts.sumOf { it.trim().length }.coerceAtLeast(1)
        var at = y.start
        for ((k, piece) in parts.withIndex()) {
            val body = piece.trimEnd()
            val last = k == parts.size - 1
            val end = if (last) y.end else at + span * body.length / total
            out.add(Piece(
                text = if (last) body else piece,
                start = at,
                end = maxOf(end, at),
                part = if (last) y.part else piece == body,
                guess = k > 0))
            at = end
        }
    }
    return out
}

private val TAIL_ASIDE = Regex("""\s*[(（\[【][^)）\]】]{1,60}[)）\]】]\s*$""")

/**
 * [cutAlong], or failing that the line without a trailing bracket the donor
 * does not sing, the bracket riding on the last word as a guess (LUV U NEED
 * U's "Okay (oh-ooh)").
 */
fun relay(text: String, syls: List<JsonObject>, floor: Double = RELAY_LIKE): List<Piece>? {
    cutAlong(text, syls, floor)?.let { return it }
    val tail = TAIL_ASIDE.find(text)?.range?.first ?: return null
    if (lineKey(text.substring(0, tail)).isEmpty()) return null
    val got = cutAlong(text.substring(0, tail), syls, floor)?.toMutableList() ?: return null
    got[got.size - 1] = got.last().let { it.copy(text = it.text + text.substring(tail).trimEnd()) }
    return unlumpPieces(got)
}

/**
 * Re-cut [text] along [syls]' boundaries, keeping our own characters.
 *
 * The letters are lined up when they do not match outright, and the cuts come
 * across with them. Matching WORDS to words instead was tried and measured and
 * is worse: exact word matching drops every word the two sources spell
 * differently. The letters already carry the words with them.
 */
private fun cutAlong(text: String, syls: List<JsonObject>, floor: Double): List<Piece>? {
    val idx = text.indices.filter { text[it].isLetterOrDigit() }
    val spans = syls.map { it to lineKey(it.textOf("Text")) }.filter { it.second.isNotEmpty() }
    val ours = lineKey(text)
    if (spans.isEmpty() || idx.isEmpty() || ours.length != idx.size) return null

    val theirs = StringBuilder()
    val bounds = mutableListOf<Int>()
    var n = 0
    for ((_, k) in spans) { theirs.append(k); n += k.length; bounds.add(n) }

    val cuts = if (theirs.toString() == ours) bounds else {
        val breaks = mutableSetOf(0, ours.length)
        for (p in 1 until ours.length) if (idx[p] - idx[p - 1] > 1) breaks.add(p)
        recut(theirs.toString(), ours, bounds, breaks, floor) ?: return null
    }

    val out = mutableListOf<Piece>()
    var cut = 0
    var held: Double? = null
    for ((pairIdx, at) in cuts.withIndex()) {
        if (pairIdx >= spans.size) break
        val s = spans[pairIdx].first
        val st = (s["StartTime"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val en = (s["EndTime"] as? JsonPrimitive)?.doubleOrNull ?: return null
        var stop = if (at < idx.size) idx[at] else text.length
        if (at in 1 until idx.size) {
            // A mark that opens the next word goes with it, any other stays with this one.
            val lo = idx[at - 1] + 1
            var j = stop
            while (j > lo && (text[j - 1].isWhitespace() || text[j - 1] in OPENS && j >= 2 && text[j - 2].isWhitespace())) j--
            while (j < stop && text[j].isWhitespace()) j++
            stop = j
        }
        if (stop < cut) continue
        val piece = text.substring(cut, stop)
        if (lineKey(piece).isEmpty()) {
            // Nothing of ours in this span: give its time to the piece before,
            // or hold it for the piece after where there is none yet.
            if (out.isNotEmpty()) out[out.size - 1].end = maxOf(out.last().end, en)
            else held = if (held == null) st else minOf(held!!, st)
            continue
        }
        val body = piece.trimEnd()
        out.add(Piece(body, held ?: st, en, piece == body))
        held = null
        cut = stop
    }
    if (out.isEmpty()) return null
    if (cut < text.length) out[out.size - 1].text += text.substring(cut).trimEnd()
    out[out.size - 1].part = false
    return unlumpPieces(unsplit(out))
}
