package lyrics.syllables

/**
 * Kana in Latin letters, the way pykakasi spells it.
 *
 * The tables are GENERATED from pykakasi rather than typed out, by asking it
 * for every kana and every small-kana pair -- so the spellings agree with the
 * desktop by construction, and only the rules around them are written here.
 *
 * Three of those rules, all pinned by measurement against pykakasi:
 *
 *   - the small tsu doubles the consonant that follows it, except before
 *     "chi" where pykakasi writes "tchi" rather than "cchi";
 *   - the long mark repeats the vowel before it (koo, aa, ee) and is a
 *     literal hyphen where nothing precedes it;
 *   - the moraic n is always "n", never "m" -- pykakasi writes nba, nma, npa.
 */

private val KANA_PAIRS = mapOf(
    "\u30ad\u30e3" to "kya",
    "\u30ad\u30e5" to "kyu",
    "\u30ad\u30e7" to "kyo",
    "\u30ae\u30e3" to "gya",
    "\u30ae\u30e5" to "gyu",
    "\u30ae\u30e7" to "gyo",
    "\u30b7\u30e3" to "sha",
    "\u30b7\u30e5" to "shu",
    "\u30b7\u30e7" to "sho",
    "\u30b8\u30e3" to "ja",
    "\u30b8\u30e5" to "ju",
    "\u30b8\u30e7" to "jo",
    "\u30c1\u30a7" to "che",
    "\u30c1\u30e3" to "cha",
    "\u30c1\u30e5" to "chu",
    "\u30c1\u30e7" to "cho",
    "\u30c2\u30e3" to "ja",
    "\u30c2\u30e5" to "ju",
    "\u30c2\u30e7" to "jo",
    "\u30c7\u30a3" to "di",
    "\u30cb\u30e3" to "nya",
    "\u30cb\u30e5" to "nyu",
    "\u30cb\u30e7" to "nyo",
    "\u30d2\u30e3" to "hya",
    "\u30d2\u30e5" to "hyu",
    "\u30d2\u30e7" to "hyo",
    "\u30d3\u30e3" to "bya",
    "\u30d3\u30e5" to "byu",
    "\u30d3\u30e7" to "byo",
    "\u30d4\u30e3" to "pya",
    "\u30d4\u30e5" to "pyu",
    "\u30d4\u30e7" to "pyo",
    "\u30d5\u30a1" to "fa",
    "\u30d5\u30a3" to "fi",
    "\u30d5\u30a7" to "fe",
    "\u30d5\u30a9" to "fo",
    "\u30df\u30e3" to "mya",
    "\u30df\u30e5" to "myu",
    "\u30df\u30e7" to "myo",
    "\u30ea\u30e3" to "rya",
    "\u30ea\u30e5" to "ryu",
    "\u30ea\u30e7" to "ryo",
    "\u30f4\u30a1" to "va",
    "\u30f4\u30a3" to "vi",
    "\u30f4\u30a7" to "ve",
    "\u30f4\u30a9" to "vo")

private val KANA = mapOf(
    "\u30a1" to "a",
    "\u30a2" to "a",
    "\u30a3" to "i",
    "\u30a4" to "i",
    "\u30a5" to "u",
    "\u30a6" to "u",
    "\u30a7" to "e",
    "\u30a8" to "e",
    "\u30a9" to "o",
    "\u30aa" to "o",
    "\u30ab" to "ka",
    "\u30ac" to "ga",
    "\u30ad" to "ki",
    "\u30ae" to "gi",
    "\u30af" to "ku",
    "\u30b0" to "gu",
    "\u30b1" to "ke",
    "\u30b2" to "ge",
    "\u30b3" to "ko",
    "\u30b4" to "go",
    "\u30b5" to "sa",
    "\u30b6" to "za",
    "\u30b7" to "shi",
    "\u30b8" to "ji",
    "\u30b9" to "su",
    "\u30ba" to "zu",
    "\u30bb" to "se",
    "\u30bc" to "ze",
    "\u30bd" to "so",
    "\u30be" to "zo",
    "\u30bf" to "ta",
    "\u30c0" to "da",
    "\u30c1" to "chi",
    "\u30c2" to "ji",
    "\u30c4" to "tsu",
    "\u30c5" to "zu",
    "\u30c6" to "te",
    "\u30c7" to "de",
    "\u30c8" to "to",
    "\u30c9" to "do",
    "\u30ca" to "na",
    "\u30cb" to "ni",
    "\u30cc" to "nu",
    "\u30cd" to "ne",
    "\u30ce" to "no",
    "\u30cf" to "ha",
    "\u30d0" to "ba",
    "\u30d1" to "pa",
    "\u30d2" to "hi",
    "\u30d3" to "bi",
    "\u30d4" to "pi",
    "\u30d5" to "fu",
    "\u30d6" to "bu",
    "\u30d7" to "pu",
    "\u30d8" to "he",
    "\u30d9" to "be",
    "\u30da" to "pe",
    "\u30db" to "ho",
    "\u30dc" to "bo",
    "\u30dd" to "po",
    "\u30de" to "ma",
    "\u30df" to "mi",
    "\u30e0" to "mu",
    "\u30e1" to "me",
    "\u30e2" to "mo",
    "\u30e3" to "ya",
    "\u30e4" to "ya",
    "\u30e5" to "yu",
    "\u30e6" to "yu",
    "\u30e7" to "yo",
    "\u30e8" to "yo",
    "\u30e9" to "ra",
    "\u30ea" to "ri",
    "\u30eb" to "ru",
    "\u30ec" to "re",
    "\u30ed" to "ro",
    "\u30ee" to "wa",
    "\u30ef" to "wa",
    "\u30f0" to "i",
    "\u30f1" to "e",
    "\u30f2" to "wo",
    "\u30f3" to "n",
    "\u30f4" to "vu",
    "\u30f5" to "ka",
    "\u30f6" to "ke",
    "\u30f7" to "\u30f7",
    "\u30f8" to "\u30f8",
    "\u30f9" to "\u30f9",
    "\u30fa" to "\u30fa")

/**
 * What a sokuon actually doubles onto, and with which letter.
 *
 * Asked of pykakasi rather than reasoned about: a sokuon geminates before a
 * voiceless consonant and not before a voiced one or a nasal, and not before a
 * small kana at all -- so before those pykakasi reads the character itself,
 * "tsu". Deriving the set is exact where a hand-written rule was 97% right.
 */
private val GEMINATE = mapOf(
    "\u30ab" to "k",
    "\u30ac" to "g",
    "\u30ad" to "k",
    "\u30ae" to "g",
    "\u30af" to "k",
    "\u30b0" to "g",
    "\u30b1" to "k",
    "\u30b2" to "g",
    "\u30b3" to "k",
    "\u30b4" to "g",
    "\u30b5" to "s",
    "\u30b6" to "z",
    "\u30b7" to "s",
    "\u30b8" to "j",
    "\u30b9" to "s",
    "\u30ba" to "z",
    "\u30bb" to "s",
    "\u30bd" to "s",
    "\u30be" to "z",
    "\u30bf" to "t",
    "\u30c0" to "d",
    "\u30c1" to "t",
    "\u30c2" to "j",
    "\u30c4" to "t",
    "\u30c5" to "z",
    "\u30c6" to "t",
    "\u30c7" to "d",
    "\u30c8" to "t",
    "\u30c9" to "d",
    "\u30cf" to "h",
    "\u30d0" to "b",
    "\u30d1" to "p",
    "\u30d2" to "h",
    "\u30d3" to "b",
    "\u30d4" to "p",
    "\u30d5" to "f",
    "\u30d6" to "b",
    "\u30d7" to "p",
    "\u30d8" to "h",
    "\u30d9" to "b",
    "\u30da" to "p",
    "\u30db" to "h",
    "\u30dc" to "b",
    "\u30dd" to "p",
    "\u30e4" to "y",
    "\u30e6" to "y",
    "\u30e8" to "y",
    "\u30e9" to "r",
    "\u30ea" to "r",
    "\u30eb" to "r",
    "\u30ec" to "r",
    "\u30ed" to "r",
    "\u30f4" to "v")

/** Punctuation a romanised line should carry in Latin form. */
private val MARKS = mapOf(
    '\u300c' to "(", '\u300d' to ")", '\u300e' to "(", '\u300f' to ")",
    '\uff08' to "(", '\uff09' to ")", '\u3001' to ", ", '\u3002' to ". ",
    '\uff01' to "!", '\uff1f' to "?", '\u30fb' to " ")

private const val SMALL_TSU = '\u30c3'
private const val LONG_MARK = '\u30fc'

/** Hiragana folded onto katakana, so one table answers for both. */
private fun katakana(ch: Char): Char =
    if (ch in '\u3041'..'\u3096') (ch.code + 0x60).toChar() else ch

private fun isHiragana(ch: Char) = ch in '\u3041'..'\u3096'
private fun isKatakana(ch: Char) = ch in '\u30a1'..'\u30fa'

/** Whether two characters are written in the same kana. */
private fun sameScript(a: Char, b: Char) =
    (isHiragana(a) && isHiragana(b)) || (isKatakana(a) && isKatakana(b))

/** A kana string as romaji, and where each input character's output begins. */
fun kanaToRomaji(text: String): String = kanaToRomajiMapped(text).first

/**
 * [kanaToRomaji], plus the offset in the output at which each input character
 * starts.
 *
 * Needed because a sokuon is written into the character AFTER it, so a caller
 * cutting the reading at a character boundary cannot get there by romanising
 * the two halves separately -- romanise "da-tsu" and "ta" apart and the
 * gemination is lost, which is how a word came out "datsuta".
 */
fun kanaToRomajiMapped(text: String): Pair<String, IntArray> {
    val s = text.map { katakana(it) }
    val out = StringBuilder()
    val at = IntArray(text.length + 1)
    var i = 0
    var pendingTsu = false
    while (i < s.size) {
        at[i] = out.length
        val ch = s[i]
        if (ch == SMALL_TSU) {
            // Two in a row: the first had nothing to double onto.
            if (pendingTsu) out.append("tsu")
            // Its own output belongs to whatever follows it.
            pendingTsu = true
            i++
            continue
        }
        if (ch == LONG_MARK) {
            // A sokuon before the mark is read out, then the mark repeats it.
            if (pendingTsu) { out.append("tsu"); pendingTsu = false }
            // It repeats the last character written, whatever that was --
            // "koo", "nn", and an unmapped character doubled as itself. A
            // hyphen only where there is nothing in front of it.
            val last = out.lastOrNull()
            if (last != null) out.append(last) else out.append('-')
            i++
            continue
        }
        // Only combine a pair written in ONE kana. pykakasi does not read a
        // hiragana followed by a small katakana as one sound -- it reads them
        // as two -- and mixed runs like that do turn up in lyrics.
        val pair = if (i + 1 < s.size && sameScript(text[i], text[i + 1]))
            KANA_PAIRS[s[i].toString() + s[i + 1]] else null
        val got = pair ?: KANA[ch.toString()] ?: MARKS[ch]
        if (got == null) {
            out.append(text[i])
            pendingTsu = false
            i++
            continue
        }
        if (pendingTsu) {
            // Only where this kana is one a sokuon can double onto; otherwise
            // the sokuon is read as the character it is.
            // Across a script boundary a sokuon does not geminate: pykakasi
            // reads a katakana sokuon before a hiragana as "tsu".
            val joins = i > 0 && sameScript(text[i - 1], text[i])
            val doubled = if (pair == null && joins) GEMINATE[ch.toString()] else null
            out.append(doubled ?: "tsu")
            pendingTsu = false
        }
        out.append(got)
        if (pair != null) at[i + 1] = out.length
        i += if (pair != null) 2 else 1
    }
    // A sokuon with nothing after it is just the character, read aloud.
    if (pendingTsu) out.append("tsu")
    for (j in i..text.length) at[j] = out.length
    return out.toString() to at
}
