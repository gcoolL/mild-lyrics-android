package lyrics.sources

/**
 * Korean, in Latin letters -- the Revised Romanization.
 *
 * Ported from `hangul_pieces` in `aligner/spicy_lyrics.py`, tables and all,
 * generated from them rather than typed out.
 *
 * Korean is the one script here that needs no dictionary. Hangul is an
 * alphabet written in syllable blocks, so a reading is the letters plus the
 * rules for what happens where two of them meet -- which is why this is fifty
 * lines where a Japanese reading is a whole package.
 *
 * The sound changes are the ones a reader would hear: a final sliding onto a
 * following ieung, assimilation across a boundary, and hieut aspirating what it
 * touches. What it does NOT do is palatalisation, or the tensing a native
 * compound puts in without writing it, because both need to know where the word
 * boundaries are and nothing here does. A source that ships its own
 * romanisation still wins; this is for the songs where none does.
 */

private val KO_LEAD = arrayOf("g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h")
private val KO_VOWEL = arrayOf("a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i")
private val KO_TAIL = arrayOf("", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l", "l", "l", "p", "l", "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t")
private val KO_MOVE = arrayOf("", "g", "kk", "ks", "n", "nj", "n", "d", "r", "lg", "lm", "lb", "ls", "lt", "lp", "r", "m", "b", "ps", "s", "ss", "ng", "j", "ch", "k", "t", "p", "")
private val KO_ASPIRATE = mapOf("g" to "k", "d" to "t", "j" to "ch", "b" to "p")
private val KO_BLEND = mapOf(("k" to "n") to ("ng" to "n"), ("k" to "m") to ("ng" to "m"), ("k" to "r") to ("ng" to "n"), ("n" to "r") to ("l" to "l"), ("l" to "n") to ("l" to "l"), ("l" to "r") to ("l" to "l"), ("p" to "n") to ("m" to "n"), ("p" to "m") to ("m" to "m"), ("p" to "r") to ("m" to "n"), ("t" to "n") to ("n" to "n"), ("t" to "m") to ("n" to "m"), ("t" to "r") to ("n" to "n"), ("ng" to "r") to ("ng" to "n"), ("m" to "r") to ("m" to "n"))

/** One character, and its (lead, vowel, tail) where it is a Hangul block. */
private class Block(val ch: String, val jamo: Triple<Int, Int, Int>?)

private fun koBlocks(text: String): List<Block> = text.map { ch ->
    val i = ch.code - 0xAC00
    Block(ch.toString(),
          if (i in 0 until 11172) Triple(i / 588, (i % 588) / 28, i % 28) else null)
}

/**
 * Revised Romanization, one string per character of [text].
 *
 * Per character rather than per line because a reading has to be drawable over
 * the block it belongs to, and the timed pieces of a Korean lyric are usually
 * single blocks.
 */
fun hangulPieces(text: String): List<String> {
    val parts = koBlocks(text)
    val out = MutableList(parts.size) { "" }
    var carried = ""
    for (n in parts.indices) {
        val jamo = parts[n].jamo
        if (jamo == null) {
            out[n] = parts[n].ch
            carried = ""
            continue
        }
        val (lead, vowel, tail) = jamo
        val nxt = parts.getOrNull(n + 1)?.jamo
        var head = carried.ifEmpty { KO_LEAD[lead] }
        carried = ""
        val prev = if (n > 0) parts[n - 1].jamo else null
        // Hieut before this block aspirates what it touches.
        if (prev != null && prev.third == 27 && KO_ASPIRATE.containsKey(head)) {
            head = KO_ASPIRATE[head]!!
        }
        out[n] = head + KO_VOWEL[vowel]
        if (tail == 0) continue

        if (nxt == null) { out[n] += KO_TAIL[tail]; continue }
        val nlead = nxt.first
        if (nlead == 11) {
            // A final sliding onto a following ieung.
            val move = KO_MOVE[tail]
            if (move.length > 1 && KO_TAIL[tail] == move.substring(0, 1)) {
                out[n] += move.substring(0, 1)
                carried = move.substring(1)
            } else {
                carried = move
            }
            continue
        }
        if (nlead == 18) { out[n] += KO_TAIL[tail]; continue }
        if (tail == 27) {
            if (!KO_ASPIRATE.containsKey(KO_LEAD[nlead])) out[n] += "t"
            continue
        }
        val blend = KO_BLEND[KO_TAIL[tail] to KO_LEAD[nlead]]
        if (blend == null) {
            out[n] += KO_TAIL[tail]
        } else {
            out[n] += blend.first
            carried = blend.second
        }
    }
    return out
}

/** [hangulPieces] as one string -- the whole line in Latin letters. */
fun hangulReading(text: String): String =
    if (text.isEmpty()) "" else hangulPieces(text).joinToString("")
