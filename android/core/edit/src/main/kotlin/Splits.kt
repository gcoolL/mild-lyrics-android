package lyrics.edit

import lyrics.document.isHead
import lyrics.document.isTail
import lyrics.document.peel
import lyrics.document.sungSplit

/**
 * Cutting a word into the pieces a singer sings it in -- `editor/syllables.py`.
 *
 * Only the `sung` rule comes across ([sungSplit], with its Dutch rules): the
 * desktop's Learned rule needs its trained model, and its third method is Liang
 * hyphenation through pyphen, which has no JVM twin worth its dictionary
 * weight, and the sung rule agrees with hand splits more often anyway (86%
 * against 78%, by the desktop's own measurement).
 *
 * [first] and [also] are the kept corrections, filed by the bare word --
 * "fallin'", "fallin'," and "fallin'!" are one entry. Where they are stored is
 * the app's business; this only reads and returns them.
 */
data class Splits(
    val first: Map<String, List<String>> = emptyMap(),
    val also: Map<String, List<List<String>>> = emptyMap(),
) {
    /** Every arrangement kept as right for this word, the rule's own first. */
    fun accepted(word: String): List<List<String>> {
        val k = key(word)
        val out = mutableListOf<List<String>>()
        first[k]?.let { out.add(it) }
        for (b in also[k].orEmpty()) if (b !in out) out.add(b)
        return out
    }

    fun isAccepted(word: String, pieces: List<String>): Boolean {
        val bits = if (pieces.joinToString("") == word) barePieces(word, pieces) else null
        if (bits == null) return false
        val low = bits.map { it.lowercase() }
        return accepted(word).any { w -> w.map { it.lowercase() } == low }
    }

    /** The kept arrangement for this word, re-cased onto it, or null. */
    fun overrideFor(word: String): List<String>? {
        val (head, core, tail) = peel(word)
        val got = if (core.isNotEmpty()) first[core.lowercase()] else null
        if (got == null || got.sumOf { it.length } != core.length) return null
        val out = mutableListOf<String>()
        var at = 0
        for (p in got) {
            out.add(core.substring(at, at + p.length))
            at += p.length
        }
        out[0] = head + out[0]
        out[out.size - 1] = out.last() + tail
        return if (out.joinToString("") == word && out.all { it.isNotEmpty() }) out else null
    }

    /** Keep this arrangement for this word; null if it does not spell it. */
    fun remember(word: String, pieces: List<String>): Splits? {
        if (word.isEmpty() || pieces.joinToString("") != word || pieces.any { it.isEmpty() }) return null
        val bits = barePieces(word, pieces) ?: return null
        return copy(first = first + (key(word) to bits))
    }

    fun forget(word: String): Splits = copy(first = first - key(word), also = also - key(word))

    /** `word` in pieces, for a song in [lang]. Always rejoins; never fewer than one piece. */
    fun split(word: String, japanese: Boolean = false, lang: String = ""): List<String> {
        if (word.isBlank()) return listOf(word)
        overrideFor(word)?.let { return it }
        scriptSplit(word, japanese) { w, ja -> split(w, ja, lang) }?.let { return it }
        if (word.none { it.isLetter() }) return listOf(word)
        if (word.any { it.isWhitespace() || it == '​' }) return splitRun(word, japanese, lang)
        return sungSplit(word, lang)
    }

    /** A piece holding more than one word: cut at the words, then by the rule. */
    private fun splitRun(word: String, japanese: Boolean, lang: String): List<String> {
        val out = mutableListOf<String>()
        for (chunk in chunks(word)) {
            val gap = chunk.isBlank() || chunk == "​"
            if (gap) {
                if (out.isNotEmpty()) out[out.size - 1] += chunk else out.add(chunk)
                continue
            }
            if (out.isNotEmpty() && isTail(chunk)) {
                out[out.size - 1] += chunk
                continue
            }
            if (out.isNotEmpty() && out.last().endsWith("​") && chunk.none { it.isLetterOrDigit() }) {
                out[out.size - 1] += chunk
                continue
            }
            val got = split(chunk, japanese, lang)
            val prev = out.lastOrNull()
            if (prev != null && (prev.isBlank() || prev == "​" || isHead(prev.trimEnd()))) {
                out[out.size - 1] += got[0]
                out.addAll(got.drop(1))
            } else out.addAll(got)
        }
        return if (out.joinToString("") == word && out.all { it.isNotEmpty() }) out else listOf(word)
    }

    companion object {
        /** What a correction is filed under: the word, without punctuation. */
        fun key(word: String) = peel(word).second.lowercase()

        /** `pieces` re-cut as a split of `word` without the punctuation around it. */
        fun barePieces(word: String, pieces: List<String>): List<String>? {
            val (head, core, _) = peel(word)
            val joined = pieces.joinToString("")
            if (core.isEmpty() || joined.length != word.length) return null
            val lo = head.length
            val hi = lo + core.length
            val cuts = sortedSetOf<Int>()
            var at = 0
            for (p in pieces.dropLast(1)) {
                at += p.length
                if (at in (lo + 1) until hi) cuts.add(at)
            }
            val out = mutableListOf<String>()
            var prev = lo
            for (c in cuts) {
                out.add(joined.substring(prev, c))
                prev = c
            }
            out.add(joined.substring(prev, hi))
            return if (out.all { it.isNotEmpty() }) out else null
        }

        /** `re.split(r"(\s+|​)", word)`, separators kept, empties dropped. */
        private fun chunks(word: String): List<String> {
            val out = mutableListOf<String>()
            var i = 0
            while (i < word.length) {
                val c = word[i]
                when {
                    c == '​' -> { out.add("​"); i++ }
                    c.isWhitespace() -> {
                        var j = i
                        while (j < word.length && word[j].isWhitespace() && word[j] != '​') j++
                        out.add(word.substring(i, j)); i = j
                    }
                    else -> {
                        var j = i
                        while (j < word.length && !word[j].isWhitespace() && word[j] != '​') j++
                        out.add(word.substring(i, j)); i = j
                    }
                }
            }
            return out
        }
    }
}
