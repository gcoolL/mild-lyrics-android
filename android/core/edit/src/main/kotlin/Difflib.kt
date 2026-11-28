package lyrics.edit

/**
 * Python's `difflib.SequenceMatcher` with `autojunk=False` -- only the parts
 * the editor's ops use: [opcodes] and [ratio]. Same algorithm (longest
 * matching block, then recurse either side), so the same answers.
 */
class Matcher<T>(private val a: List<T>, private val b: List<T>) {
    data class Op(val tag: String, val i1: Int, val i2: Int, val j1: Int, val j2: Int)

    private val b2j: Map<T, List<Int>> = HashMap<T, MutableList<Int>>().also { m ->
        for ((j, x) in b.withIndex()) m.getOrPut(x) { mutableListOf() }.add(j)
    }

    private fun longest(alo: Int, ahi: Int, blo: Int, bhi: Int): Triple<Int, Int, Int> {
        var bi = alo; var bj = blo; var size = 0
        var len = HashMap<Int, Int>()
        for (i in alo until ahi) {
            val next = HashMap<Int, Int>()
            for (j in b2j[a[i]].orEmpty()) {
                if (j < blo) continue
                if (j >= bhi) break
                val k = (len[j - 1] ?: 0) + 1
                next[j] = k
                if (k > size) { bi = i - k + 1; bj = j - k + 1; size = k }
            }
            len = next
        }
        return Triple(bi, bj, size)
    }

    val blocks: List<Triple<Int, Int, Int>> by lazy {
        val queue = ArrayDeque(listOf(intArrayOf(0, a.size, 0, b.size)))
        val got = mutableListOf<Triple<Int, Int, Int>>()
        while (queue.isNotEmpty()) {
            val (alo, ahi, blo, bhi) = queue.removeLast()
            val m = longest(alo, ahi, blo, bhi)
            val (i, j, k) = m
            if (k > 0) {
                got.add(m)
                if (alo < i && blo < j) queue.add(intArrayOf(alo, i, blo, j))
                if (i + k < ahi && j + k < bhi) queue.add(intArrayOf(i + k, ahi, j + k, bhi))
            }
        }
        got.sortWith(compareBy({ it.first }, { it.second }))
        // Collapse adjacent blocks, as difflib does.
        val out = mutableListOf<Triple<Int, Int, Int>>()
        var (i1, j1, k1) = Triple(0, 0, 0)
        for ((i2, j2, k2) in got) {
            if (i1 + k1 == i2 && j1 + k1 == j2) k1 += k2
            else {
                if (k1 > 0) out.add(Triple(i1, j1, k1))
                i1 = i2; j1 = j2; k1 = k2
            }
        }
        if (k1 > 0) out.add(Triple(i1, j1, k1))
        out.add(Triple(a.size, b.size, 0))
        out
    }

    fun opcodes(): List<Op> {
        var i = 0; var j = 0
        val out = mutableListOf<Op>()
        for ((ai, bj, size) in blocks) {
            val tag = when {
                i < ai && j < bj -> "replace"
                i < ai -> "delete"
                j < bj -> "insert"
                else -> ""
            }
            if (tag.isNotEmpty()) out.add(Op(tag, i, ai, j, bj))
            i = ai + size; j = bj + size
            if (size > 0) out.add(Op("equal", ai, i, bj, j))
        }
        return out
    }

    fun ratio(): Double {
        val m = blocks.sumOf { it.third }
        val t = a.size + b.size
        return if (t == 0) 1.0 else 2.0 * m / t
    }

    companion object {
        fun chars(a: String, b: String) = Matcher(a.toList(), b.toList())
    }
}

private operator fun IntArray.component5() = this[4]
