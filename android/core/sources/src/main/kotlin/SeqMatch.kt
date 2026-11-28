package lyrics.sources

/**
 * Python's `difflib.SequenceMatcher`, over any list.
 *
 * Ported because the blend engine and the Genius search both lean on its exact
 * answers, and an edit-distance library gives different ones: this counts
 * MATCHING elements found by recursively taking the longest common block and
 * recursing either side of it. The thresholds throughout this project were
 * chosen against these numbers.
 *
 * `autojunk` is deliberately not implemented. Every caller here passes
 * `autojunk=False`, and with it on, an element appearing in more than 1% of a
 * long sequence is treated as noise -- which for lines of a lyric would throw
 * away the chorus.
 */
class SeqMatch<T>(private val a: List<T>, private val b: List<T>) {

    /** Where `b`'s elements live, so a block can be grown without a scan. */
    private val b2j: Map<T, List<Int>> by lazy {
        val out = HashMap<T, MutableList<Int>>()
        for ((j, x) in b.withIndex()) out.getOrPut(x) { mutableListOf() }.add(j)
        out
    }

    /** (i, j, size): the longest run shared by a[alo,ahi) and b[blo,bhi). */
    fun longestMatch(alo: Int, ahi: Int, blo: Int, bhi: Int): Triple<Int, Int, Int> {
        var bestI = alo
        var bestJ = blo
        var bestSize = 0
        var j2len = HashMap<Int, Int>()
        for (i in alo until ahi) {
            val next = HashMap<Int, Int>()
            for (j in b2j[a[i]] ?: emptyList()) {
                if (j < blo) continue
                if (j >= bhi) break
                val k = (j2len[j - 1] ?: 0) + 1
                next[j] = k
                if (k > bestSize) {
                    bestI = i - k + 1; bestJ = j - k + 1; bestSize = k
                }
            }
            j2len = next
        }
        return Triple(bestI, bestJ, bestSize)
    }

    /** Every matching block, in order, ending with the (ahi, bhi, 0) sentinel. */
    fun matchingBlocks(): List<Triple<Int, Int, Int>> {
        val out = mutableListOf<Triple<Int, Int, Int>>()
        val queue = ArrayDeque<IntArray>()
        queue.add(intArrayOf(0, a.size, 0, b.size))
        while (queue.isNotEmpty()) {
            val (alo, ahi, blo, bhi) = queue.removeLast()
            val got = longestMatch(alo, ahi, blo, bhi)
            val (i, j, size) = got
            if (size == 0) continue
            out.add(got)
            if (alo < i && blo < j) queue.add(intArrayOf(alo, i, blo, j))
            if (i + size < ahi && j + size < bhi) {
                queue.add(intArrayOf(i + size, ahi, j + size, bhi))
            }
        }
        out.sortWith(compareBy({ it.first }, { it.second }))

        // Adjacent blocks are joined, as Python does before handing them back.
        val joined = mutableListOf<Triple<Int, Int, Int>>()
        var i1 = 0; var j1 = 0; var k1 = 0
        for ((i2, j2, k2) in out) {
            if (i1 + k1 == i2 && j1 + k1 == j2) {
                k1 += k2
            } else {
                if (k1 > 0) joined.add(Triple(i1, j1, k1))
                i1 = i2; j1 = j2; k1 = k2
            }
        }
        if (k1 > 0) joined.add(Triple(i1, j1, k1))
        joined.add(Triple(a.size, b.size, 0))
        return joined
    }

    /**
     * The edits that turn `a` into `b`, as difflib spells them.
     *
     * (tag, i1, i2, j1, j2) with tag one of "equal", "replace", "delete",
     * "insert". Derived from the matching blocks: the gap before each block is
     * whatever kind of edit its two sides make it.
     */
    fun opcodes(): List<Opcode> {
        val out = mutableListOf<Opcode>()
        var i = 0
        var j = 0
        for ((ai, bj, size) in matchingBlocks()) {
            val tag = when {
                i < ai && j < bj -> "replace"
                i < ai -> "delete"
                j < bj -> "insert"
                else -> null
            }
            if (tag != null) out.add(Opcode(tag, i, ai, j, bj))
            i = ai + size
            j = bj + size
            if (size > 0) out.add(Opcode("equal", ai, i, bj, j))
        }
        return out
    }

    /**
     * An upper bound on [ratio], from the element counts alone.
     *
     * Cheap, and used as a gate: where even the best possible arrangement of
     * these elements cannot clear the floor, the real alignment is not worth
     * computing.
     */
    fun quickRatio(): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        val counts = HashMap<T, Int>()
        for (x in b) counts[x] = (counts[x] ?: 0) + 1
        var matches = 0
        for (x in a) {
            val n = counts[x] ?: 0
            if (n > 0) { counts[x] = n - 1; matches++ }
        }
        return 2.0 * matches / (a.size + b.size)
    }

    /** Matching elements, doubled over the combined length. */
    fun ratio(): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        val matches = matchingBlocks().sumOf { it.third }
        return 2.0 * matches / (a.size + b.size)
    }
}

data class Opcode(val tag: String, val i1: Int, val i2: Int, val j1: Int, val j2: Int)

/** [SeqMatch] over the characters of two strings. */
fun seqRatio(a: String, b: String): Double =
    SeqMatch(a.toList(), b.toList()).ratio()

private operator fun IntArray.component1() = this[0]
private operator fun IntArray.component2() = this[1]
private operator fun IntArray.component3() = this[2]
private operator fun IntArray.component4() = this[3]
