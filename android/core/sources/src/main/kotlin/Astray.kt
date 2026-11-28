package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * Lines a donor placed, and placed wrong.
 *
 * Ported from `_astray` and `_in_step` in `aligner/lyric_sources.py`. A donor
 * answers for a SONG, not for a line, and it can be right about the song and
 * wrong about one line of it -- matched to the wrong repeat of a chorus, or
 * carrying only half the words the base writes.
 */

/** How far apart two repeats have to be before one is not the other. */
const val BLEND_FAR = 1.5

/**
 * The lines the first donor timed, and timed wrong: i -> (drift, guessed).
 *
 * Two ways of being wrong, because they show up differently and neither test
 * sees the other: the line sits away from where its neighbours put this donor,
 * or the donor times only part of it and the rest fills on an onset it never
 * measured.
 *
 * Lines the donor cannot place AT ALL are left out. Those are holes, and the
 * caller asks about them separately -- on the same terms, since a hole is only
 * a line nobody has answered for yet.
 *
 * [apart] is the ad-libs the donors file beside their lines rather than inside
 * them, so the second test reads our line the way the bracket-peeling is about
 * to write it. Without it, a line whose bracket the donor keeps somewhere else
 * scores as barely timed and is handed over on the strength of words nothing
 * was ever going to relay.
 */
fun astray(bit: List<JsonObject>, qit: List<JsonObject>, qmap: Map<Int, Int>,
           apart: Set<String> = emptySet()): Map<Int, Pair<Double?, Double>> {
    if (qmap.isEmpty()) return emptyMap()
    val drifted = drift(bit, qit, qmap)
    val out = linkedMapOf<Int, Pair<Double?, Double>>()
    for ((i, j) in qmap) {
        if (j !in qit.indices || i !in bit.indices) continue
        val got = guessed(unaside(lineText(bit[i]), apart),
                          qit[j]["Lead"] as? JsonObject) ?: continue
        val was = drifted[i]
        if ((was != null && Math.abs(was) > BLEND_JUMP) || got > BLEND_PATCHY) {
            out[i] = was to got
        }
    }
    return out
}

/**
 * Lines that borrowed the wrong repeat of themselves, given back.
 *
 * A wrong repeat IS a repeat, so a line is only given back where the song says
 * the same words somewhere else AND this line has landed on top of that other
 * one's timing -- which is what borrowing the wrong repeat looks like from the
 * outside, and what a genuinely late line never looks like.
 *
 * Which lines are out of sequence is not a question the neighbours can answer
 * one pair at a time: read that way, a run accuses the honest line as readily
 * as the liar. The LONGEST RUN of starts that do ascend is the answer -- the
 * largest set of lines that can all be right together -- and a line outside it
 * is handed back to the base's own stamp, whole, because a start that landed on
 * the wrong repeat was carrying that repeat's syllables.
 *
 * Nothing is done where the base has no stamp to return to, or where the base's
 * own stamps are the ones out of order: there the sequence is not evidence.
 */
fun inStep(out: MutableList<JsonObject>, based: List<Pair<Double?, Double?>>) {
    val at = out.map { lineStart(it) }
    if (out.size != based.size || at.count { it != null } < 4) return
    val was = based.map { it.first }
    // The base disagreeing with itself is not evidence about the donor.
    for (i in 0 until was.size - 1) {
        val x = was[i]
        val y = was[i + 1]
        if (x != null && y != null && x > y) return
    }

    // Longest ascending run, by patience sorting, keeping back-pointers.
    val tails = mutableListOf<Int>()
    val back = IntArray(out.size) { out.size }
    for ((i, v) in at.withIndex()) {
        if (v == null) continue
        var lo = 0
        var hi = tails.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (at[tails[mid]]!! <= v) lo = mid + 1 else hi = mid
        }
        back[i] = if (lo > 0) tails[lo - 1] else out.size
        if (lo == tails.size) tails.add(i) else tails[lo] = i
    }
    val kept = mutableSetOf<Int>()
    var i = tails.lastOrNull() ?: out.size
    while (i < out.size) { kept.add(i); i = back[i] }

    // Where else the song says these same words, and when.
    val said = HashMap<String, MutableList<Double>>()
    for ((n, it) in out.withIndex()) {
        if (n in kept && at[n] != null) {
            said.getOrPut(lineKey(lineText(it))) { mutableListOf() }.add(at[n]!!)
        }
    }
    for ((n, span) in based.withIndex()) {
        if (n in kept || at[n] == null) continue
        val start = span.first ?: continue
        val twin = said[lineKey(lineText(out[n])).ifEmpty { "\u0000" }] ?: emptyList<Double>()
        if (twin.none { Math.abs(it - at[n]!!) <= BLEND_FAR }) continue
        val line = out[n].filterKeys {
            it !in setOf("Lead", "Background", "StartTime", "EndTime")
        }.toMutableMap()
        line["StartTime"] = JsonPrimitive(start)
        span.second?.let { line["EndTime"] = JsonPrimitive(it) }
        out[n] = JsonObject(line)
    }
}
