package lyrics.document

/**
 * The invisible characters, and the rules for reading through them.
 *
 * Ported from `aligner/spicy_lyrics.py`. The two ZWSP rules are deliberately
 * not the same rule and the difference is load-bearing, so both are here with
 * the reasoning that decides which one applies.
 */

/** Zero-width space. Drawn as nothing; still holds a place in the string. */
const val ZWSP = "​"

/** What counts as a separator when asking where a word ended. */
private const val SEPS = " \t\r\n\u000c\u000b$ZWSP"

/**
 * Chinese and Japanese, which are written with no space between words.
 *
 * Matters because a zero-width space between two of these characters IS the
 * whole word boundary -- widening it into a real space would respell the line.
 */
private val CJK = Regex("[぀-ヿ⺀-⿟㐀-䶿一-鿿]")

/**
 * Unicode whitespace, spelled out.
 *
 * Android's regex engine is ICU, not the JDK's, and ICU rejects the `(?U)`
 * inline flag outright -- a `PatternSyntaxException` at class-init time, which
 * on a phone is an app that closes the instant it opens. `\s` without that flag
 * is only the ASCII six on the JVM, and this code has to agree with Python's
 * `\s`, which is Unicode-aware. So the class is written out instead of asked
 * for by flag, and it means the same thing under both engines.
 *
 * Deliberately stops at U+200A: the zero-width space at U+200B is NOT
 * whitespace here. It is the character every rule in this file is about.
 */
private const val WS =
    " \t\n\u000b\u000c\r\u001c\u001d\u001e\u001f\u0085\u00a0" +
        "\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000"

/** A ZWSP with something other than whitespace on both sides of it. */
private val BETWEEN = Regex("(?<=[^$WS$ZWSP])$ZWSP(?=[^$WS$ZWSP])")

/**
 * `text` with the zero-width spaces taken out.
 *
 * They arrive from several sources -- Spicy Lyrics' own cache writes "go! ​",
 * NetEase and QQ Music mark word breaks with them -- and they defeat a word
 * match and ride out into every file written from here.
 *
 * [spaced] is for text already written with spaces in it: a whole line. There
 * a zero-width space standing between two letters is the only thing holding
 * two words apart, so a real space takes its place. Within a single syllable
 * it is the opposite -- sources write it as GLUE, "my-" then "​​self"
 * -- and a space there would cut a word in half. So the substitution is asked
 * for, never assumed.
 */
fun unzwsp(text: String?, spaced: Boolean = false): String {
    val got = text ?: ""
    if (!got.contains(ZWSP)) return got
    if (!spaced) return got.replace(ZWSP, "")
    return BETWEEN.replace(got) { m ->
        val before = got[m.range.first - 1]
        val after = got[m.range.last + 1]
        // Never between Chinese or Japanese characters: there the mark is the
        // boundary itself and a space would be a different line.
        if (CJK.matches(before.toString()) && CJK.matches(after.toString())) "" else " "
    }.replace(ZWSP, "")
}

/** A syllable's text, without the whitespace or the invisible characters. */
fun trim(text: String?): String {
    val got = unzwsp(text)
    return got.trim().ifEmpty { got }
}

private fun stripSeps(s: String) = s.trim { it in SEPS }
private fun stripSepsEnd(s: String) = s.trimEnd { it in SEPS }
private fun stripSepsStart(s: String) = s.trimStart { it in SEPS }

/**
 * Whether the word ends after [text], whatever IsPartOfWord says.
 *
 * Some sources carry the word break in the syllable text instead of in the
 * flag: Apple Music writes "I ​", "saw ​", "the ​", "signs" with
 * every one marked part-of-word. The player trims each syllable -- its own
 * padding would otherwise be drawn twice over the space the flag already asks
 * for -- and the trimmed text then has nothing left to say the word ended, so
 * "I saw the signs" came out "Isawthesigns".
 *
 * So the separator is read before it is trimmed away, from either side of the
 * join. Only where both sides have something left afterwards: a syllable that
 * is nothing but a separator is padding, not a word.
 */
fun wordEnds(text: String?, next: String?): Boolean {
    val a = text ?: ""
    val b = next ?: ""
    if (stripSeps(a).isEmpty() || stripSeps(b).isEmpty()) return false
    return a != stripSepsEnd(a) || b != stripSepsStart(b)
}

private val TAIL_MARKS = "?!:;»"
private val HEAD_MARKS = "«"
private val TAIL = Regex("^[${Regex.escape(TAIL_MARKS)}]")
private val HEAD = Regex("[${Regex.escape(HEAD_MARKS)}]$")
private val WORDY = Regex("[\\p{L}\\p{N}]")

/**
 * Whether a source's "part of a word" between [text] and [next] is wrong: an opening
 * guillemet never sits against the word before it ("Dis-moi" + "« Merci »").
 */
fun opensApart(text: String?, next: String?): Boolean =
    (text ?: "").isNotBlank() && (next ?: "").trimStart().startsWith("«")

/** Nothing but punctuation French would space away from the word before. */
fun isTail(bit: String?): Boolean {
    val s = bit ?: ""
    return TAIL.containsMatchIn(s) && !WORDY.containsMatchIn(s)
}

/** Nothing but punctuation French would space away from the word after. */
fun isHead(bit: String?): Boolean {
    val s = bit ?: ""
    return HEAD.containsMatchIn(s) && !WORDY.containsMatchIn(s)
}

private val GAPS = Regex("([$WS]+)")

/**
 * [text] in words, keeping French's spaced punctuation on its word.
 *
 * The space is kept exactly as it was typed rather than normalised: where a
 * writer used a no-break space the mark stays unable to wrap away from its
 * word, and where they used a plain one nothing has been decided for them.
 */
fun wordsIn(text: String?): List<String> {
    val whole = (text ?: "").trim()
    if (whole.isEmpty()) return emptyList()

    // Python's re.split with a capturing group keeps the separators, at every
    // odd index. Rebuilt here rather than approximated, because which gap went
    // with which word is the whole point.
    val parts = mutableListOf<String>()
    var last = 0
    for (m in GAPS.findAll(whole)) {
        parts.add(whole.substring(last, m.range.first))
        parts.add(m.value)
        last = m.range.last + 1
    }
    parts.add(whole.substring(last))

    val out = mutableListOf<String>()
    var gap = ""
    for ((i, bit) in parts.withIndex()) {
        if (i % 2 == 1) {
            gap = bit
        } else if (bit.isEmpty()) {
            continue
        } else if (out.isNotEmpty() && (isTail(bit) || isHead(out.last()))) {
            out[out.size - 1] = out.last() + gap + bit
        } else {
            out.add(bit)
        }
    }
    return out
}

/**
 * A whole line of it, where a zero-width space stands in for a real one.
 *
 * A line is written with spaces already, so one that is invisible is there to
 * hold two words apart -- unlike inside a syllable, where the same mark is
 * glue.
 */
fun cleanLine(text: String?): String = unzwsp(text, true).trim()
