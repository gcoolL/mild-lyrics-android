package lyrics.sources

/**
 * QQ's DES, which is not DES.
 *
 * Generated from the tables in `aligner/lyric_sources.py` rather than typed
 * out, because a single wrong entry here produces plausible-looking rubbish
 * rather than an error.
 *
 * Two things make it QQ's and not the standard cipher, and both are why
 * `javax.crypto`'s DES cannot be used: **two typo'd entries in the S-boxes**,
 * and an **off-by-one in the key schedule** -- a correct DES takes the second
 * half of the compression permutation off the right register with `- 28`,
 * which is where that register's bits actually start, and this takes it with
 * `- 27`. Measured on a real payload: the platform's DES answers
 * `86e8b12dac89abe7` where QQ's answers `09992990799bed15`.
 */
private val SBOX = arrayOf(
    intArrayOf(14, 4, 13, 1, 2, 15, 11, 8, 3, 10, 6, 12, 5, 9, 0, 7, 0, 15, 7, 4, 14, 2, 13, 1, 10, 6, 12, 11, 9, 5, 3, 8, 4, 1, 14, 8, 13, 6, 2, 11, 15, 12, 9, 7, 3, 10, 5, 0, 15, 12, 8, 2, 4, 9, 1, 7, 5, 11, 3, 14, 10, 0, 6, 13),
    intArrayOf(15, 1, 8, 14, 6, 11, 3, 4, 9, 7, 2, 13, 12, 0, 5, 10, 3, 13, 4, 7, 15, 2, 8, 15, 12, 0, 1, 10, 6, 9, 11, 5, 0, 14, 7, 11, 10, 4, 13, 1, 5, 8, 12, 6, 9, 3, 2, 15, 13, 8, 10, 1, 3, 15, 4, 2, 11, 6, 7, 12, 0, 5, 14, 9),
    intArrayOf(10, 0, 9, 14, 6, 3, 15, 5, 1, 13, 12, 7, 11, 4, 2, 8, 13, 7, 0, 9, 3, 4, 6, 10, 2, 8, 5, 14, 12, 11, 15, 1, 13, 6, 4, 9, 8, 15, 3, 0, 11, 1, 2, 12, 5, 10, 14, 7, 1, 10, 13, 0, 6, 9, 8, 7, 4, 15, 14, 3, 11, 5, 2, 12),
    intArrayOf(7, 13, 14, 3, 0, 6, 9, 10, 1, 2, 8, 5, 11, 12, 4, 15, 13, 8, 11, 5, 6, 15, 0, 3, 4, 7, 2, 12, 1, 10, 14, 9, 10, 6, 9, 0, 12, 11, 7, 13, 15, 1, 3, 14, 5, 2, 8, 4, 3, 15, 0, 6, 10, 10, 13, 8, 9, 4, 5, 11, 12, 7, 2, 14),
    intArrayOf(2, 12, 4, 1, 7, 10, 11, 6, 8, 5, 3, 15, 13, 0, 14, 9, 14, 11, 2, 12, 4, 7, 13, 1, 5, 0, 15, 10, 3, 9, 8, 6, 4, 2, 1, 11, 10, 13, 7, 8, 15, 9, 12, 5, 6, 3, 0, 14, 11, 8, 12, 7, 1, 14, 2, 13, 6, 15, 0, 9, 10, 4, 5, 3),
    intArrayOf(12, 1, 10, 15, 9, 2, 6, 8, 0, 13, 3, 4, 14, 7, 5, 11, 10, 15, 4, 2, 7, 12, 9, 5, 6, 1, 13, 14, 0, 11, 3, 8, 9, 14, 15, 5, 2, 8, 12, 3, 7, 0, 4, 10, 1, 13, 11, 6, 4, 3, 2, 12, 9, 5, 15, 10, 11, 14, 1, 7, 6, 0, 8, 13),
    intArrayOf(4, 11, 2, 14, 15, 0, 8, 13, 3, 12, 9, 7, 5, 10, 6, 1, 13, 0, 11, 7, 4, 9, 1, 10, 14, 3, 5, 12, 2, 15, 8, 6, 1, 4, 11, 13, 12, 3, 7, 14, 10, 15, 6, 8, 0, 5, 9, 2, 6, 11, 13, 8, 1, 4, 10, 7, 9, 5, 0, 15, 14, 2, 3, 12),
    intArrayOf(13, 2, 8, 4, 6, 15, 11, 1, 10, 9, 3, 14, 5, 0, 12, 7, 1, 15, 13, 8, 10, 3, 7, 4, 12, 5, 6, 11, 0, 14, 9, 2, 7, 11, 4, 1, 9, 12, 14, 2, 0, 6, 10, 13, 15, 3, 5, 8, 2, 1, 14, 7, 4, 10, 8, 13, 15, 12, 9, 0, 3, 5, 6, 11))
private val PBOX = intArrayOf(15, 6, 19, 20, 28, 11, 27, 16, 0, 14, 22, 25, 4, 17, 30, 9, 1, 7, 23, 13, 31, 26, 2, 8, 18, 12, 29, 5, 21, 10, 3, 24)
private val EXPAND = intArrayOf(31, 0, 1, 2, 3, 4, 3, 4, 5, 6, 7, 8, 7, 8, 9, 10, 11, 12, 11, 12, 13, 14, 15, 16, 15, 16, 17, 18, 19, 20, 19, 20, 21, 22, 23, 24, 23, 24, 25, 26, 27, 28, 27, 28, 29, 30, 31, 0)
private val IP = intArrayOf(57, 49, 41, 33, 25, 17, 9, 1, 59, 51, 43, 35, 27, 19, 11, 3, 61, 53, 45, 37, 29, 21, 13, 5, 63, 55, 47, 39, 31, 23, 15, 7)
private val ORDER = intArrayOf(3, 2, 1, 0, 7, 6, 5, 4)
private val UNORDER = intArrayOf(4, 5, 6, 7, 0, 1, 2, 3)
private val PERM_C = intArrayOf(56, 48, 40, 32, 24, 16, 8, 0, 57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35)
private val PERM_D = intArrayOf(62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 60, 52, 44, 36, 28, 20, 12, 4, 27, 19, 11, 3)
private val SHIFT = intArrayOf(1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1)
private val SQUEEZE = intArrayOf(13, 16, 10, 23, 0, 4, 2, 27, 14, 5, 20, 9, 22, 18, 11, 3, 25, 7, 15, 6, 26, 19, 12, 1, 40, 51, 30, 36, 46, 54, 29, 39, 50, 44, 32, 47, 43, 48, 38, 55, 33, 52, 45, 41, 49, 35, 28, 31)
private const val M32 = 4294967295L

/** The fixed permutations, precomputed against the bytes they take. */
private class Tables {
    val sp = Array(8) { LongArray(64) }
    val exp = Array(4) { LongArray(256) }
    val ipl = Array(8) { LongArray(256) }
    val ipr = Array(8) { LongArray(256) }

    init {
        for (i in 0 until 8) {
            for (six in 0 until 64) {
                val row = (six and 0x20) or ((six and 0x1F) shr 1) or ((six and 1) shl 4)
                val state = SBOX[i][row].toLong() shl (28 - 4 * i)
                var v = 0L
                for ((k, b) in PBOX.withIndex()) {
                    v = v or (((state shr (31 - b)) and 1L) shl (31 - k))
                }
                sp[i][six] = v
            }
        }
        for ((k, b) in EXPAND.withIndex()) {
            val col = exp[b / 8]
            for (v in 0 until 256) {
                col[v] = col[v] or ((((v shr (7 - b % 8)).toLong()) and 1L) shl (47 - k))
            }
        }
        for ((i, b) in IP.withIndex()) {
            val lcol = ipl[ORDER[b / 8]]
            val rcol = ipr[ORDER[b / 8]]
            for (v in 0 until 256) {
                lcol[v] = lcol[v] or ((((v shr (7 - b % 8)).toLong()) and 1L) shl (31 - i))
                // The right half reads the bit one to the left. Python's %
                // is never negative; Kotlin's can be, and b is 0 for one entry.
                val shift = 7 - Math.floorMod(b - 1, 8)
                rcol[v] = rcol[v] or ((((v shr shift).toLong()) and 1L) shl (31 - i))
            }
        }
    }
}

private val T = Tables()

/**
 * Bit [at] of a byte string, counted from the left, moved to position [to].
 *
 * The byte is reached through ORDER, not directly: this cipher reads its key
 * with the bytes swapped, the same way it reads a block.
 */
private fun keyBit(key: ByteArray, at: Int, to: Int): Long =
    (((key[ORDER[at / 8]].toLong() and 0xFF) shr (7 - at % 8)) and 1L) shl to

/**
 * The sixteen round keys, in the order this direction wants them.
 *
 * The `+ 27` below is QQ's off-by-one, kept deliberately. See the note above.
 */
private fun schedule(key: ByteArray, decrypt: Boolean): Array<LongArray> {
    var c = 0L
    var d = 0L
    for (i in 0 until 28) {
        c = c or keyBit(key, PERM_C[i], 31 - i)
        d = d or keyBit(key, PERM_D[i], 31 - i)
    }
    val rounds = Array(16) { LongArray(6) }
    for ((i, shift) in SHIFT.withIndex()) {
        c = (((c shl shift) and M32) or (c ushr (28 - shift))) and 0xFFFFFFF0L
        d = (((d shl shift) and M32) or (d ushr (28 - shift))) and 0xFFFFFFF0L
        val into = rounds[if (decrypt) 15 - i else i]
        for (j in 0 until 24) {
            into[j / 8] = into[j / 8] or
                ((((c shr (31 - SQUEEZE[j])) and 1L) shl (7 - j % 8)))
        }
        for (j in 24 until 48) {
            into[j / 8] = into[j / 8] or
                ((((d shr (31 - SQUEEZE[j] + 27)) and 1L) shl (7 - j % 8)))
        }
    }
    return rounds
}

private fun packed(round: LongArray): Long {
    var v = 0L
    for (b in round) v = (v shl 8) or (b and 0xFF)
    return v
}

/** The halves put back, undoing the permutation and the byte swap at once. */
private fun join(left: Long, right: Long, out: ByteArray, at: Int) {
    for (k in 0 until 8) {
        var v = 0
        for (j in 0 until 4) {
            v = v or ((((right shr (31 - k - 8 * j)) and 1L).toInt()) shl (7 - 2 * j)) or
                ((((left shr (31 - k - 8 * j)) and 1L).toInt()) shl (6 - 2 * j))
        }
        out[at + UNORDER[k]] = v.toByte()
    }
}

/** DES-ECB over whole blocks, QQ's way. A trailing part-block is dropped. */
fun qrcDes(data: ByteArray, key: ByteArray, decrypt: Boolean): ByteArray {
    val rounds = schedule(key, decrypt).map { packed(it) }
    val last = rounds[15]
    val first = rounds.subList(0, 15)
    val n = data.size - data.size % 8
    val out = ByteArray(n)
    for (at in 0 until n step 8) {
        var left = 0L
        var right = 0L
        for (i in 0 until 8) {
            val b = data[at + i].toInt() and 0xFF
            left = left or T.ipl[i][b]
            right = right or T.ipr[i][b]
        }
        for (rk in first) {
            val bits = (T.exp[0][((right shr 24) and 0xFF).toInt()] or
                T.exp[1][((right shr 16) and 0xFF).toInt()] or
                T.exp[2][((right shr 8) and 0xFF).toInt()] or
                T.exp[3][(right and 0xFF).toInt()]) xor rk
            val next = (T.sp[0][((bits shr 42) and 0x3F).toInt()] or
                T.sp[1][((bits shr 36) and 0x3F).toInt()] or
                T.sp[2][((bits shr 30) and 0x3F).toInt()] or
                T.sp[3][((bits shr 24) and 0x3F).toInt()] or
                T.sp[4][((bits shr 18) and 0x3F).toInt()] or
                T.sp[5][((bits shr 12) and 0x3F).toInt()] or
                T.sp[6][((bits shr 6) and 0x3F).toInt()] or
                T.sp[7][(bits and 0x3F).toInt()]) xor left
            left = right
            right = next
        }
        val bits = (T.exp[0][((right shr 24) and 0xFF).toInt()] or
            T.exp[1][((right shr 16) and 0xFF).toInt()] or
            T.exp[2][((right shr 8) and 0xFF).toInt()] or
            T.exp[3][(right and 0xFF).toInt()]) xor last
        left = (T.sp[0][((bits shr 42) and 0x3F).toInt()] or
            T.sp[1][((bits shr 36) and 0x3F).toInt()] or
            T.sp[2][((bits shr 30) and 0x3F).toInt()] or
            T.sp[3][((bits shr 24) and 0x3F).toInt()] or
            T.sp[4][((bits shr 18) and 0x3F).toInt()] or
            T.sp[5][((bits shr 12) and 0x3F).toInt()] or
            T.sp[6][((bits shr 6) and 0x3F).toInt()] or
            T.sp[7][(bits and 0x3F).toInt()]) xor left
        join(left, right, out, at)
    }
    return out
}
