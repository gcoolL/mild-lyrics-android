package lyrics.sources

import kotlinx.serialization.json.JsonObject
import lyrics.document.lineStart

/**
 * How far apart two clocks over one recording are, and how steadily.
 *
 * Ported from `aligner/lyric_sources.py`. Nothing here is a distance in
 * itself: two copies of a song differ by an offset that drifts, so "off" only
 * ever means "off compared with the lines either side".
 */

/** How far a line may sit from its neighbours and still be placed by its own donor. */
const val BLEND_STEADY = 0.5

/** Above this share of a line guessed at, the line is only half timed. */
const val BLEND_PATCHY = 0.34

/** How much better a second donor has to be before it is worth swapping to. */
const val BLEND_BETTER = 0.2

/** Every paired line's distance from where the base puts it, in order. */
internal fun offsets(bit: List<JsonObject>, dit: List<JsonObject>,
                     dmap: Map<Int, Int>): List<Double> {
    val off = mutableListOf<Double>()
    for ((i, j) in dmap) {
        if (j !in dit.indices || i !in bit.indices) continue
        val a = lineStart(bit[i])
        val b = lineStart(dit[j])
        if (a != null && b != null) off.add(b - a)
    }
    off.sort()
    return off
}

/**
 * How much this donor's clock WANDERS against the base's line sync.
 *
 * Each paired line's offset, then the median distance of those from their own
 * median -- so the constant difference between two clocks is taken out and only
 * the inconsistency is left. Null where too little of the song is paired to say
 * anything.
 *
 * Asked of the PAIRING, before the re-stream and the filler have added to the
 * map: those add lines this donor could not place on its own, and counting them
 * measures something that is no longer one donor's clock.
 */
fun wander(bit: List<JsonObject>, dit: List<JsonObject>, dmap: Map<Int, Int>): Double? {
    val off = offsets(bit, dit, dmap)
    if (off.size < 6) return null
    val mid = off[off.size / 2]
    val apart = off.map { Math.abs(it - mid) }.sorted()
    return apart[apart.size / 2]
}

/**
 * How far each line sits from where the lines around it put this donor.
 *
 * `timely` asks the same question of the pairing and throws the number away,
 * keeping only the verdict; this asks it of the FINISHED map -- which the
 * re-stream and the filler have both added to -- and hands the number back,
 * because the caller wants to know how far off and not only whether.
 */
fun drift(bit: List<JsonObject>, dit: List<JsonObject>, dmap: Map<Int, Int>): Map<Int, Double> {
    val off = linkedMapOf<Int, Double>()
    for ((i, j) in dmap) {
        if (j !in dit.indices || i !in bit.indices) continue
        val s = lineStart(bit[i])
        val d = lineStart(dit[j])
        if (s != null && d != null) off[i] = d - s
    }
    val keys = off.keys.sorted()
    val out = linkedMapOf<Int, Double>()
    for ((pos, i) in keys.withIndex()) {
        val near = keys.subList(maxOf(0, pos - 3), minOf(keys.size, pos + 4))
            .filter { it != i }.map { off[it]!! }.sorted()
        if (near.isNotEmpty()) out[i] = off[i]!! - near[near.size / 2]
    }
    return out
}

/**
 * Whether a second donor's answer for one line beats the first's.
 *
 * Conservative on purpose. The second donor has to be placing the line itself
 * -- agreeing with its own neighbours to within [BLEND_STEADY] -- before
 * anything it says is worth hearing, which is what stops a bad line being
 * swapped for a differently bad one. Past that the failure decides: a line the
 * first donor put in the WRONG PLACE is simply handed over, since the second
 * demonstrably has it right; a line the first only HALF TIMED is handed over
 * only where the second really does time more of it.
 */
fun steadier(mine: Pair<Double?, Double>, theirs: Pair<Double?, Double?>): Boolean {
    val (drift, guessed) = mine
    val (other, patch) = theirs
    if (other == null || Math.abs(other) > BLEND_STEADY) return false
    if (drift != null && Math.abs(drift) > BLEND_JUMP) return true
    return patch != null && guessed > BLEND_PATCHY && patch <= guessed - BLEND_BETTER
}

/**
 * A time on the base's clock, read onto the donor's.
 *
 * The two do not differ by a constant -- where they cut the song into lines
 * differently the gap drifts -- so a time is placed by the matched lines either
 * side of it, and held to the nearest one's offset beyond both ends.
 */
fun between(anchors: List<Pair<Double, Double>>, t: Double): Double {
    if (anchors.isEmpty()) return t
    if (t <= anchors.first().first) return t + anchors.first().second - anchors.first().first
    if (t >= anchors.last().first) return t + anchors.last().second - anchors.last().first
    // The first anchor at or after t, as bisect_left finds it.
    var k = anchors.indexOfFirst { it.first >= t }
    if (k <= 0) k = 1
    val (s0, d0) = anchors[k - 1]
    val (s1, d1) = anchors[k]
    if (s1 == s0) return d1
    return d0 + (d1 - d0) * (t - s0) / (s1 - s0)
}
