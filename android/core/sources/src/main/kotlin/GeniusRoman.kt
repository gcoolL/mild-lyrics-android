package lyrics.sources

import java.text.Normalizer

/**
 * Putting a Genius romanisation under OUR lines -- `align`, `rebalance`,
 * `unmerge` and `_left_over` from the desktop's `genius_roman.py`.
 *
 * Genius breaks lines for the page, not for the voice: one sung line is often
 * printed as two, and two as one. So the match is a monotonic alignment in
 * which one of our lines may take a run of theirs, weak pairings are dropped
 * rather than forced, and then the boundaries between neighbours are slid to
 * where they read best.
 */
object GeniusRoman {
    private const val MAX_JOIN = 4
    private const val REBALANCE_GAIN = 0.05

    /** Letters only, accents folded, case dropped. */
    fun key(s: String): String {
        val n = Normalizer.normalize(s, Normalizer.Form.NFKD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        return n.lowercase().filter { (it in 'a'..'z') || (it in '0'..'9') }
    }

    fun similar(a: String, b: String): Double {
        val ka = key(a)
        val kb = key(b)
        if (ka.isEmpty() || kb.isEmpty()) return 0.0
        return ratio(ka, kb)
    }

    /** Our line index -> the romanised text for it. */
    fun align(ours: List<String>, theirs: List<String>, minScore: Double = 0.55): Map<Int, String> {
        val n = ours.size
        val m = theirs.size
        if (n == 0 || m == 0) return emptyMap()
        val kt = theirs.map { key(it) }
        val score = Array(n + 1) { DoubleArray(m + 1) }
        val move = Array(n + 1) { IntArray(m + 1) { 2 } }
        val runOf = Array(n + 1) { IntArray(m + 1) }
        for (i in 1..n) {
            val ko = key(ours[i - 1])
            val lb = ko.length
            for (j in 1..m) {
                val dropA = score[i - 1][j]
                val dropB = score[i][j - 1]
                var best: Double
                var mv: Int
                if (dropA >= dropB) { best = dropA; mv = 2 } else { best = dropB; mv = 3 }
                var run = 0
                var joined = ""
                for (k in 1..minOf(MAX_JOIN, j)) {
                    joined = kt[j - k] + joined
                    if (joined.isEmpty() || lb == 0) continue
                    val la = joined.length
                    if (la > lb && 2 * lb < minScore * (la + lb)) break
                    if (2.0 * minOf(la, lb) / (la + lb) < minScore) continue
                    val s = ratio(joined, ko)
                    if (s < minScore) continue
                    val take = score[i - 1][j - k] + (s - minScore)
                    if (take > best) { best = take; mv = 1; run = k }
                }
                score[i][j] = best
                move[i][j] = mv
                runOf[i][j] = run
            }
        }
        val out = HashMap<Int, String>()
        val used = HashSet<Int>()
        var i = n
        var j = m
        while (i > 0 && j > 0) {
            when (move[i][j]) {
                1 -> {
                    val run = runOf[i][j]
                    out[i - 1] = theirs.subList(j - run, j).joinToString(" ")
                    for (x in j - run until j) used.add(x)
                    i -= 1; j -= run
                }
                2 -> i -= 1
                else -> j -= 1
            }
        }
        val got = rebalance(unmerge(out, ours, minScore), ours)
        return leftOver(got, ours, theirs, used)
    }

    private fun leftOver(mapping: MutableMap<Int, String>, ours: List<String>, theirs: List<String>,
                         used: Set<Int>): Map<Int, String> {
        if (used.isEmpty()) return mapping
        val lo = used.min()
        val hi = used.max()
        for (j in lo + 1 until hi) {
            if (j in used || key(theirs[j]).isEmpty()) continue
            var best = 0.0
            var where: Int? = null
            for ((i, text) in mapping) {
                if (text.isEmpty()) continue
                val gain = similar(ours[i], "$text ${theirs[j]}") - similar(ours[i], text)
                if (gain > best) { best = gain; where = i }
            }
            if (where != null && best >= 0.05) mapping[where] = "${mapping[where]} ${theirs[j]}"
        }
        return mapping
    }

    fun rebalance(mapping: MutableMap<Int, String>, ours: List<String>): MutableMap<Int, String> {
        val idx = mapping.keys.sorted()
        for ((a, b) in idx.zipWithNext()) {
            if ((a + 1 until b).any { ours[it].isNotBlank() && it !in mapping }) continue
            val left = mapping.getValue(a).split(Regex("\\s+")).filter { it.isNotEmpty() }
            val right = mapping.getValue(b).split(Regex("\\s+")).filter { it.isNotEmpty() }
            val words = left + right
            if (words.size < 2) continue
            var bestScore = similar(ours[a], mapping.getValue(a)) + similar(ours[b], mapping.getValue(b))
            var bestCut = left.size
            for (cut in 1 until words.size) {
                if (cut == left.size) continue
                val s = similar(ours[a], words.subList(0, cut).joinToString(" ")) +
                    similar(ours[b], words.subList(cut, words.size).joinToString(" "))
                if (s > bestScore + REBALANCE_GAIN) { bestScore = s; bestCut = cut }
            }
            if (bestCut != left.size) {
                mapping[a] = words.subList(0, bestCut).joinToString(" ")
                mapping[b] = words.subList(bestCut, words.size).joinToString(" ")
            }
        }
        return mapping
    }

    fun unmerge(mapping: MutableMap<Int, String>, ours: List<String>, minScore: Double = 0.55,
                maxSplit: Int = 3): MutableMap<Int, String> {
        val base = HashMap(mapping)
        for (i in base.keys.sorted()) {
            val words = wordsOf(base.getValue(i))
            if (words.size < 2) continue
            fun free(x: Int) = x in ours.indices && x !in mapping && ours[x].isNotBlank()
            val spans = mutableListOf<List<Int>>()
            for (lo in (i - maxSplit + 1)..i) for (size in 2..maxSplit) {
                val rows = (lo until lo + size).toList()
                if (i in rows && rows.all { it == i || free(it) }) spans.add(rows)
            }
            var best = similar(ours[i], base.getValue(i))
            var cuts: List<String>? = null
            var where: List<Int>? = null
            for (rows in spans) {
                for (split in cutSets(words.size, rows.size)) {
                    val bounds = listOf(0) + split + words.size
                    val segs = bounds.zipWithNext().map { (a, b) -> joinWords(words.subList(a, b)) }
                    val scores = rows.zip(segs).map { (r, seg) -> similar(ours[r], seg) }
                    if (scores.min() < minScore && !carried(scores, minScore)) continue
                    val total = scores.average()
                    if (total > best) { best = total; cuts = segs; where = rows }
                }
            }
            if (cuts != null && where != null) for ((r, seg) in where.zip(cuts)) mapping[r] = seg
        }
        return mapping
    }

    private fun wordsOf(text: String): List<String> {
        val out = mutableListOf<String>()
        for (w in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val bits = w.split("-")
            out += bits.dropLast(1).filter { it.isNotEmpty() }.map { "$it-" }
            out += bits.last() + " "
        }
        return out.filter { it.trim(' ', '-').isNotEmpty() }
    }

    private fun joinWords(pieces: List<String>) = pieces.joinToString("").trim().trimEnd('-')

    private fun carried(scores: List<Double>, minScore: Double): Boolean {
        val weak = scores.filter { it < minScore }
        return weak.size == 1 && weak[0] >= 0.35 && scores.filter { it >= minScore }.all { it >= 0.85 }
    }

    private fun cutSets(nWords: Int, parts: Int): List<List<Int>> {
        if (parts <= 1 || nWords < parts) return emptyList()
        if (parts == 2) return (1 until nWords).map { listOf(it) }
        val out = mutableListOf<List<Int>>()
        for (a in 1..(nWords - parts + 1)) for (rest in cutSets(nWords - a, parts - 1))
            out.add(listOf(a) + rest.map { a + it })
        return out
    }
}
