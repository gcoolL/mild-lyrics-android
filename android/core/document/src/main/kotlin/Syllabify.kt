package lyrics.document

/**
 * The sung syllable rule and the punctuation peel it stands on, ported from
 * `peel` and `syllabify` in `aligner/spicy_lyrics.py`. A vowel group per
 * syllable, and a single consonant between two of them opens the NEXT one --
 * ne-ver, wai-tin' -- because that is where a singer puts it.
 *
 * The pieces ALWAYS rejoin to exactly the word that went in.
 */

private const val VOWELS = "aeiouyàáâäåèéêëìíîïòóôöøùúûüæœ"
const val HYPHENS = "-‑–"
private val DIGRAPHS = setOf("th", "ch", "sh", "ph", "wh", "gh", "ck", "qu")
private const val OPENERS = "\"'(¿¡[“‘«「『（【〔〈《〝"
private const val SAID_SYMBOLS = "$%#€£¥&"

/** `word` as (punctuation in front, the word itself, punctuation after). */
fun peel(word: String): Triple<String, String, String> {
    var core = word
    var tail = ""
    while (core.isNotEmpty()) {
        val c = core.last()
        val keep = c.isLetterOrDigit() || c == '\'' ||
            (c in SAID_SYMBOLS && core.length > 1 && core[core.length - 2].isLetterOrDigit())
        if (keep) break
        tail = c + tail
        core = core.dropLast(1)
    }
    var head = ""
    while (core.isNotEmpty() && (core[0] in OPENERS || core[0].isWhitespace() || core[0] == '​')) {
        head += core[0]
        core = core.substring(1)
    }
    return Triple(head, core, tail)
}

/** Heuristic English syllable split. Pieces always re-join to the input. */
fun syllabify(word: String): List<String> {
    val (head, core, tail) = peel(word)
    if ((head.isNotEmpty() || tail.isNotEmpty()) && core.isNotEmpty()) {
        val pieces = syllabify(core).toMutableList()
        pieces[0] = head + pieces[0]
        pieces[pieces.size - 1] = pieces.last() + tail
        return pieces
    }
    if (word.length > 1 && word.dropLast(1).any { it in HYPHENS }) {
        return byHyphens(word) { syllabify(it) }
    }

    val lw = word.lowercase()
    val n = word.length
    if (n <= 3 || lw.length != n) return listOf(word)
    val groups = mutableListOf<IntArray>()
    var i = 0
    while (i < n) {
        if (lw[i] in VOWELS) {
            var j = i
            while (j + 1 < n && lw[j + 1] in VOWELS) j++
            groups.add(intArrayOf(i, j))
            i = j + 1
        } else i++
    }
    val finalLe = n >= 4 && lw.endsWith("le") && lw[n - 3] !in VOWELS && lw[n - 3].isLetter()
    var silent = -1
    if (!finalLe && groups.size > 1) {
        if (lw.endsWith("e")) silent = n - 1
        else if (lw.endsWith("ed") && n > 3 && lw[n - 3] !in "td") silent = n - 2
        else if (lw.endsWith("es") && n > 3 && lw[n - 3] !in "sxzcg" &&
            lw.substring(n - 4, n - 2) !in setOf("ch", "sh")) silent = n - 2
    }
    if (silent >= 0 && groups.isNotEmpty() && groups.last()[0] == silent && groups.last()[1] == silent) {
        groups.removeAt(groups.size - 1)
    }
    if (groups.size < 2 && !finalLe) return listOf(word)
    var cuts = mutableListOf<Int>()
    for (k in 0 until groups.size - 1) {
        val endV = groups[k][1]
        val startNext = groups[k + 1][0]
        val units = mutableListOf<Int>()
        var at = endV + 1
        while (at < startNext) {
            val two = if (at + 2 <= n) lw.substring(at, at + 2) else ""
            val step = if (two in DIGRAPHS && at + 2 <= startNext) 2 else 1
            units.add(at)
            at += step
        }
        val cut = when {
            units.isEmpty() -> startNext
            units.size == 1 -> units[0]
            else -> units[units.size / 2]
        }
        if (cut > (cuts.lastOrNull() ?: 0)) cuts.add(cut)
    }
    if (finalLe) cuts = (cuts.filter { it < n - 3 } + (n - 3)).toMutableList()
    val pieces = mutableListOf<String>()
    var prev = 0
    for (c in cuts) {
        if (c > prev) {
            pieces.add(word.substring(prev, c))
            prev = c
        }
    }
    pieces.add(word.substring(prev))
    val out = mutableListOf<String>()
    for (p in pieces) {
        if (out.isNotEmpty() && p.lowercase().none { it in VOWELS }) out[out.size - 1] += p
        else out.add(p)
    }
    while (out.size > 1 && out[0].lowercase().none { it in VOWELS }) {
        out[1] = out[0] + out[1]
        out.removeAt(0)
    }
    return out.ifEmpty { listOf(word) }
}

/** Cut at the hyphens first, and each chunk by [rule], the hyphen riding on its piece. */
internal fun byHyphens(word: String, rule: (String) -> List<String>): List<String> {
    val chunks = mutableListOf<String>()
    var buf = ""
    for (ch in word) {
        buf += ch
        if (ch in HYPHENS) {
            chunks.add(buf)
            buf = ""
        }
    }
    if (buf.isNotEmpty()) chunks.add(buf)
    val pieces = mutableListOf<String>()
    for (chunk in chunks) {
        val mark = if (chunk.last() in HYPHENS) chunk.last().toString() else ""
        val body = if (mark.isNotEmpty()) chunk.dropLast(1) else chunk
        val got = if (body.isNotEmpty()) rule(body).toMutableList() else mutableListOf()
        if (got.isEmpty()) {
            if (pieces.isNotEmpty()) pieces[pieces.size - 1] += mark else pieces.add(mark)
            continue
        }
        got[got.size - 1] += mark
        pieces.addAll(got)
    }
    while (pieces.size > 1 && pieces[0].all { it in HYPHENS }) {
        pieces[1] = pieces[0] + pieces[1]
        pieces.removeAt(0)
    }
    return pieces
}
