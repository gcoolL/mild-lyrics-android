package lyrics.viewer

import lyrics.syllables.Piece
import lyrics.syllables.Row

/**
 * "Merge flat splits" -- `merge_flat_splits`, `_join_flat` and `_flat_group`
 * from the desktop. A syllable split earns its keep by changing what is
 * drawn; where the word's fill would sweep across it the same to within [tol]
 * seconds at every corner, the split is only another fragment to lay out and
 * light, and it is taken back out. Applied to what is DRAWN only: the
 * document, seeking and the editor still see every syllable the source timed.
 *
 * Judged by time alone (each syllable an even share), as the desktop judges
 * it since 2026-10-31; the tolerance grows with the pace (PACE, PACE_MOST).
 */
private const val DASHES = "-‐‑‒–—"

fun mergeFlat(rows: List<Row>, tol: Double): List<Row> {
    if (tol <= 0) return rows
    return rows.map { r -> if (r.syls.size < 2) r else r.copy(syls = mergePieces(r.syls, tol)) }
}

internal fun mergePieces(pieces: List<Piece>, tol: Double): List<Piece> {
    val out = mutableListOf<Piece>()
    var run = mutableListOf<Piece>()
    for (y in pieces) {
        run.add(y)
        if (!y.part) { out.addAll(joinFlat(run, tol)); run = mutableListOf() }
    }
    if (run.isNotEmpty()) out.addAll(joinFlat(run, tol))
    return out
}

/** A merged run may stray this many times the tolerance from one sweep. */
private const val DRIFT = 2.0
/** The syllable length the setting's ms are meant at. */
private const val PACE = 0.25
/** Slower syllables get up to this much more of it. */
private const val PACE_MOST = 2.0
/** Float noise, not a break: TTML times are whole ms. */
private const val GAP_EPS = 0.0005

/**
 * How far run[i..j]'s corners stray from one sweep giving each syllable an
 * equal share of the time; the worst error in seconds, or null past [tol]
 * (widened for syllables slower than [PACE]).
 */
private fun flatGroup(run: List<Piece>, i: Int, j: Int, tol0: Double): Double? {
    val s = run[i].start
    val e = run[j].end
    val span = e - s
    if (span <= 0) return null
    val share = span / (j - i + 1)
    val tol = tol0 * minOf(PACE_MOST, maxOf(1.0, share / PACE))
    var worst = 0.0
    for (k in i..j) {
        val a = run[k].start
        val b = run[k].end
        if (b < a) return null
        val at = s + share * (k - i)
        for ((t, want) in listOf(a to at, b to at + share)) {
            val err = Math.abs(t - want)
            if (err > tol) return null
            worst = maxOf(worst, err)
        }
    }
    return worst
}

/**
 * One word's syllables with the flat splits taken out, each split judged
 * against its two neighbours; a merged run may stray [DRIFT] x tol from one
 * even sweep. Spelled-out and markless seams kept, and so is any seam with a
 * break between its syllables.
 */
private fun joinFlat(run: List<Piece>, tol: Double): List<Piece> {
    val n = run.size
    if (n < 2) return run
    val cores = run.map { it.text.trim() }
    if (cores.sumOf { it.length } == 0) return run
    val walls = (0 until n - 1).filter { k ->
        val a = cores[k]; val b = cores[k + 1]
        (a.isNotEmpty() && a.last() in DASHES) || (b.isNotEmpty() && b.first() in DASHES) ||
            a.none { it.isLetterOrDigit() } || b.none { it.isLetterOrDigit() } ||
            run[k].text.any { it.isWhitespace() } || run[k + 1].text.trimEnd().any { it.isWhitespace() } ||
            run[k + 1].start - run[k].end > GAP_EPS ||
            flatGroup(run, k, k + 1, tol) == null
    }.toSet()
    // best[j] = (fragments, worst error, where the last group starts)
    data class Best(val count: Int, val worst: Double, val from: Int)
    val best = arrayOfNulls<Best>(n + 1)
    best[0] = Best(0, 0.0, 0)
    for (j in 1..n) {
        for (i in j - 1 downTo 0) {
            if (i < j - 1 && i in walls) break
            val err = if (i == j - 1) 0.0 else flatGroup(run, i, j - 1, DRIFT * tol) ?: continue
            val prev = best[i] ?: continue
            val cand = Best(prev.count + 1, maxOf(prev.worst, err), i)
            val have = best[j]
            if (have == null || cand.count < have.count || (cand.count == have.count && cand.worst < have.worst))
                best[j] = cand
        }
    }
    val groups = mutableListOf<Pair<Int, Int>>()
    var j = n
    while (j > 0) {
        val i = best[j]!!.from
        groups.add(i to j - 1)
        j = i
    }
    return groups.reversed().map { (i, k) ->
        if (i == k) run[i]
        else Piece(run[i].start, run[k].end, run.subList(i, k + 1).joinToString("") { it.text }, run[k].part)
    }
}
