package lyrics.syllables

import java.util.zip.GZIPInputStream

/**
 * Chinese in Latin letters.
 *
 * The readings come from pypinyin's own dictionary, exported to a resource --
 * 47,111 phrases and 41,923 characters, 646 kB gzipped -- rather than from a
 * Java pinyin library. That is deliberate: `pinyin4j` was tried first and
 * cannot do the one thing this needs. Han characters cannot be read one at a
 * time, and pinyin4j has no phrase dictionary: asked about the character in
 * "bank" it answers with all five of its readings and no way to choose, so
 * "bank" and "one line" come out identical. It also writes the third tone with
 * a breve where the caron is correct.
 *
 * With the phrase table the rule is pypinyin's own: take the longest phrase
 * that matches here, else read the character alone.
 */

private class Table {
    val phrases = HashMap<String, List<String>>(64 * 1024)
    val singles = HashMap<Char, String>(48 * 1024)
    var longest = 1

    init {
        val stream = Table::class.java.getResourceAsStream("/pinyin.tsv.gz")
        stream?.use { raw ->
            GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).useLines { lines ->
                var inPhrases = true
                for (line in lines) {
                    if (line == "--") { inPhrases = false; continue }
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val key = line.substring(0, tab)
                    val value = line.substring(tab + 1)
                    if (inPhrases) {
                        phrases[key] = value.split(" ")
                        if (key.length > longest) longest = key.length
                    } else if (key.length == 1) {
                        singles[key[0]] = value
                    }
                }
            }
        }
    }
}

private val table by lazy { Table() }

private fun isHan(ch: Char) = ch in '一'..'鿿' || ch in '㐀'..'䶿'

/**
 * A line's pinyin, one string per character of [text].
 *
 * Handed the whole line, because that is the only way the polyphones come out
 * right, and handed back per character so a reading can be set over exactly the
 * character it belongs to. Anything that is not Han comes back as "".
 */
fun pinyinPieces(text: String): List<String> {
    val out = MutableList(text.length) { "" }
    var i = 0
    while (i < text.length) {
        if (!isHan(text[i])) { i++; continue }
        // The longest phrase that starts here wins, as pypinyin does it.
        var taken = 0
        val most = minOf(table.longest, text.length - i)
        for (len in most downTo 2) {
            val got = table.phrases[text.substring(i, i + len)] ?: continue
            for ((k, p) in got.withIndex()) if (i + k < out.size) out[i + k] = p
            taken = len
            break
        }
        if (taken == 0) {
            table.singles[text[i]]?.let { out[i] = it }
            taken = 1
        }
        i += taken
    }
    return out
}

/** A whole line's pinyin, spaced as the characters are read. */
fun pinyinReading(text: String): String =
    pinyinPieces(text).filter { it.isNotEmpty() }.joinToString(" ")
