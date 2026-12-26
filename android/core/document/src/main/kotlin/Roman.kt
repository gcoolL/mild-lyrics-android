package lyrics.document

import java.text.Normalizer

/**
 * Which scripts have a romanisation, and the ones read a letter at a time.
 *
 * Ported from `lyric_doc.py` (`script_of`, `strays_only`, `needs_roman`,
 * `cyrillic_reading` and its neighbours, `join_readings`, `roman_lang`). Korean,
 * Chinese and Japanese need more than a table and are read in core/syllables.
 */

private val CYR_LATIN = mapOf(
    "\u0430" to "a", "\u0431" to "b", "\u0432" to "v", "\u0433" to "g", "\u0434" to "d", "\u0435" to "e",
    "\u0451" to "yo", "\u0436" to "zh", "\u0437" to "z", "\u0438" to "i", "\u0439" to "y", "\u043a" to "k",
    "\u043b" to "l", "\u043c" to "m", "\u043d" to "n", "\u043e" to "o", "\u043f" to "p", "\u0440" to "r",
    "\u0441" to "s", "\u0442" to "t", "\u0443" to "u", "\u0444" to "f", "\u0445" to "kh", "\u0446" to "ts",
    "\u0447" to "ch", "\u0448" to "sh", "\u0449" to "shch", "\u044a" to "", "\u044b" to "y", "\u044c" to "'",
    "\u044d" to "e", "\u044e" to "yu", "\u044f" to "ya", "\u0454" to "ye", "\u0456" to "i", "\u0457" to "yi",
    "\u0491" to "g", "\u045e" to "w", "\u0452" to "dj", "\u0458" to "j", "\u0459" to "lj", "\u045a" to "nj",
    "\u045b" to "c", "\u045f" to "dz", "\u0453" to "gj", "\u045c" to "kj", "\u0455" to "dz",
)

private val GR_LATIN = mapOf(
    "\u03b1" to "a", "\u03b2" to "v", "\u03b3" to "g", "\u03b4" to "d", "\u03b5" to "e", "\u03b6" to "z",
    "\u03b7" to "i", "\u03b8" to "th", "\u03b9" to "i", "\u03ba" to "k", "\u03bb" to "l", "\u03bc" to "m",
    "\u03bd" to "n", "\u03be" to "x", "\u03bf" to "o", "\u03c0" to "p", "\u03c1" to "r", "\u03c3" to "s",
    "\u03c2" to "s", "\u03c4" to "t", "\u03c5" to "y", "\u03c6" to "f", "\u03c7" to "ch", "\u03c8" to "ps",
    "\u03c9" to "o", "\u03ca" to "i", "\u03cb" to "y", ";" to "?", "\u00b7" to ";",
)

private const val GR_VOICELESS = "\u03b8\u03ba\u03be\u03c0\u03c2\u03c3\u03c4\u03c6\u03c7\u03c8"

private val AR_LATIN = mapOf(
    "\u0621" to "'", "\u0622" to "a", "\u0623" to "a", "\u0625" to "i", "\u0624" to "'", "\u0626" to "'",
    "\u0627" to "a", "\u0628" to "b", "\u0629" to "a", "\u062a" to "t", "\u062b" to "th", "\u062c" to "j",
    "\u062d" to "h", "\u062e" to "kh", "\u062f" to "d", "\u0630" to "dh", "\u0631" to "r", "\u0632" to "z",
    "\u0633" to "s", "\u0634" to "sh", "\u0635" to "s", "\u0636" to "d", "\u0637" to "t", "\u0638" to "z",
    "\u0639" to "'", "\u063a" to "gh", "\u0641" to "f", "\u0642" to "q", "\u0643" to "k", "\u0644" to "l",
    "\u0645" to "m", "\u0646" to "n", "\u0647" to "h", "\u0649" to "a", "\u0671" to "a", "\u067e" to "p",
    "\u0686" to "ch", "\u0698" to "zh", "\u06af" to "g", "\u06a9" to "k", "\u06a4" to "v", "\u06a8" to "g",
    "\u0679" to "t", "\u0688" to "d", "\u0691" to "r", "\u06ba" to "n", "\u06c1" to "h", "\u06be" to "h",
    "\u06c3" to "a", "\u06d2" to "e", "\u06c0" to "e", "\u060c" to ",", "\u061b" to ";", "\u061f" to "?",
    "\u066a" to "%", "\u0640" to "",
)

private val AR_HARAKA = mapOf(
    "\u064e" to "a", "\u064f" to "u", "\u0650" to "i", "\u064b" to "an", "\u064c" to "un", "\u064d" to "in",
    "\u0652" to "", "\u0670" to "a",
)

private val HE_LATIN = mapOf(
    "\u05d0" to "", "\u05d1" to "v", "\u05d2" to "g", "\u05d3" to "d", "\u05d4" to "h", "\u05d6" to "z",
    "\u05d7" to "ch", "\u05d8" to "t", "\u05db" to "kh", "\u05da" to "kh", "\u05dc" to "l", "\u05de" to "m",
    "\u05dd" to "m", "\u05e0" to "n", "\u05df" to "n", "\u05e1" to "s", "\u05e2" to "", "\u05e4" to "f",
    "\u05e3" to "f", "\u05e6" to "ts", "\u05e5" to "ts", "\u05e7" to "k", "\u05e8" to "r", "\u05e9" to "sh",
    "\u05ea" to "t", "\u05be" to "-", "\u05f3" to "", "\u05f4" to "",
)

private val HE_HARD = mapOf(
    "\u05d1" to "b", "\u05db" to "k", "\u05da" to "k", "\u05e4" to "p", "\u05e3" to "p",
)

private val HE_GERESH = mapOf(
    "\u05d2" to "j", "\u05d6" to "zh", "\u05e6" to "ch", "\u05e5" to "ch", "\u05ea" to "th",
)

private val HE_NIQQUD = mapOf(
    "\u05b0" to "", "\u05b1" to "e", "\u05b2" to "a", "\u05b3" to "o", "\u05b4" to "i", "\u05b5" to "e",
    "\u05b6" to "e", "\u05b7" to "a", "\u05b8" to "a", "\u05b9" to "o", "\u05ba" to "o", "\u05bb" to "u",
    "\u05c7" to "o",
)

private val HY_LATIN = mapOf(
    "\u0561" to "a", "\u0562" to "b", "\u0563" to "g", "\u0564" to "d", "\u0565" to "e", "\u0566" to "z",
    "\u0567" to "e", "\u0568" to "y", "\u0569" to "t", "\u056a" to "zh", "\u056b" to "i", "\u056c" to "l",
    "\u056d" to "kh", "\u056e" to "ts", "\u056f" to "k", "\u0570" to "h", "\u0571" to "dz", "\u0572" to "gh",
    "\u0573" to "ch", "\u0574" to "m", "\u0575" to "y", "\u0576" to "n", "\u0577" to "sh", "\u0578" to "o",
    "\u0579" to "ch", "\u057a" to "p", "\u057b" to "j", "\u057c" to "r", "\u057d" to "s", "\u057e" to "v",
    "\u057f" to "t", "\u0580" to "r", "\u0581" to "ts", "\u0582" to "v", "\u0583" to "p", "\u0584" to "k",
    "\u0585" to "o", "\u0586" to "f", "\u0587" to "ev", "\u0589" to ".", "\u055d" to ",", "\u055e" to "",
    "\u055c" to "", "\u055b" to "",
)

private val KA_LATIN = mapOf(
    "\u10d0" to "a", "\u10d1" to "b", "\u10d2" to "g", "\u10d3" to "d", "\u10d4" to "e", "\u10d5" to "v",
    "\u10d6" to "z", "\u10d7" to "t", "\u10d8" to "i", "\u10d9" to "k'", "\u10da" to "l", "\u10db" to "m",
    "\u10dc" to "n", "\u10dd" to "o", "\u10de" to "p'", "\u10df" to "zh", "\u10e0" to "r", "\u10e1" to "s",
    "\u10e2" to "t'", "\u10e3" to "u", "\u10e4" to "p", "\u10e5" to "k", "\u10e6" to "gh", "\u10e7" to "q'",
    "\u10e8" to "sh", "\u10e9" to "ch", "\u10ea" to "ts", "\u10eb" to "dz", "\u10ec" to "ts'",
    "\u10ed" to "ch'", "\u10ee" to "kh", "\u10ef" to "j", "\u10f0" to "h",
)

val SCRIPTED_LETTERS = Regex("[\u3040-\u30ff\u2e80-\u2fdf\u3400-\u4dbf\u4e00-\u9fff\u1100-\u11ff\u3131-\u318e\uac00-\ud7a3\ud7b0-\ud7fb\u0400-\u04ff\u0370-\u03ff\u1f00-\u1ffe\u0600-\u06ff\u0750-\u077f\u08a0-\u08ff\ufb50-\ufdff\ufe70-\ufeff\u0591-\u05c7\u05d0-\u05f4\ufb1d-\ufb4f\u0531-\u058f\u10a0-\u10ff\u1c90-\u1cbf\u3005\u3006]")
private val HANGUL = Regex("[\uac00-\ud7a3]")
private val KANA = Regex("[\u3040-\u309f\u30a0-\u30ff]")
private val HAN = Regex("[\u3400-\u4dbf\u4e00-\u9fff\u2e80-\u2fdf]")
private val CYRILLIC = Regex("[\u0400-\u04ff]")
private val GREEK = Regex("[\u0370-\u03ff\u1f00-\u1ffe]")
private val ARABIC = Regex("[\u0600-\u06ff\u0750-\u077f\u08a0-\u08ff\ufb50-\ufdff\ufe70-\ufeff]")
private val HEBREW = Regex("[\u0591-\u05c7\u05d0-\u05f4\ufb1d-\ufb4f]")
private val ARMENIAN = Regex("[\u0531-\u058f]")
private val GEORGIAN = Regex("[\u10a0-\u10ff\u1c90-\u1cbf]")

/** A Japanese dictionary, for the few questions this module and the editor have of one. */
interface JapaneseReader {
    /** [text] cut into its words, endings on. */
    fun words(text: String): List<String>
    /** [text] cut as finely as the dictionary does, each piece with its reading in hiragana. */
    fun pieces(text: String): List<Pair<String, String>>
}

/** core/syllables has it, and this module is under it: the app sets it; null reads Japanese unspaced. */
@Volatile var japaneseReader: JapaneseReader? = null

/** Which romanisation [text] wants: "ja", "zh", "ko", a letter-by-letter alphabet, or "". [japanese] says lone Han is Japanese. */
fun scriptOf(text: String?, japanese: Boolean = false): String {
    val s = text ?: ""
    return when {
        HANGUL.containsMatchIn(s) -> "ko"
        KANA.containsMatchIn(s) -> "ja"
        HAN.containsMatchIn(s) -> if (japanese) "ja" else "zh"
        CYRILLIC.containsMatchIn(s) -> "ru"
        GREEK.containsMatchIn(s) -> "el"
        ARABIC.containsMatchIn(s) -> "ar"
        HEBREW.containsMatchIn(s) -> "he"
        ARMENIAN.containsMatchIn(s) -> "hy"
        GEORGIAN.containsMatchIn(s) -> "ka"
        else -> ""
    }
}

/** The alphabets read a letter at a time. */
val LETTERWISE: Map<String, (String) -> String> = mapOf(
    "ru" to ::cyrillicReading, "el" to ::greekReading, "ar" to ::arabicReading,
    "he" to ::hebrewReading, "hy" to ::armenianReading, "ka" to ::georgianReading)

/** Whether the only non-Latin letters are Cyrillic or Greek look-alikes inside Latin words. */
fun straysOnly(text: String?): Boolean {
    var stray = false
    for (word in (text ?: "").split(Regex("\\s+"))) {
        val kinds = word.codePoints().toArray().filter { Character.isLetter(it) }.map { Character.UnicodeScript.of(it) }.toSet()
        val odd = kinds - Character.UnicodeScript.LATIN
        if (odd.isEmpty()) continue
        if (Character.UnicodeScript.LATIN !in kinds ||
            odd.any { it != Character.UnicodeScript.CYRILLIC && it != Character.UnicodeScript.GREEK }) return false
        stray = true
    }
    return stray
}

/** Whether a line is in a script a romanisation is for, and not an English one with a look-alike letter in it. */
fun needsRoman(text: String?): Boolean = SCRIPTED_LETTERS.containsMatchIn(text ?: "") && !straysOnly(text)

private fun low(ch: Char) = ch.toString().lowercase()
private fun cased(src: Char, r: String) = if (r.isNotEmpty() && src.toString() != low(src)) r.replaceFirstChar { it.uppercaseChar() } else r
private fun one(p: Regex, ch: Char) = p.matches(ch.toString())

/** Cyrillic in Latin letters, one character at a time, case kept. */
fun cyrillicReading(text: String): String = buildString { for (ch in text) append(CYR_LATIN[low(ch)]?.let { cased(ch, it) } ?: ch) }

/** Greek in Latin letters: ELOT 743, accents dropped, case kept. */
fun greekReading(text: String): String {
    val chars = text.map { ch ->
        val base = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
        Normalizer.normalize(base.take(1) + (if ('\u0308' in base) "\u0308" else ""), Normalizer.Form.NFC)[0]
    }
    val out = StringBuilder()
    var i = 0
    while (i < chars.size) {
        val ch = chars[i]
        val here = low(ch)
        val nxt = chars.getOrNull(i + 1)?.let(::low) ?: ""
        val after = chars.getOrNull(i + 2)?.let(::low) ?: ""
        val start = i == 0 || !chars[i - 1].isLetter()
        val r = when (here + nxt) {
            "\u03bf\u03c5" -> "ou"
            "\u03b1\u03c5", "\u03b5\u03c5", "\u03b7\u03c5" ->
                GR_LATIN.getValue(here) + if (after.isEmpty() || after[0] in GR_VOICELESS || !after[0].isLetter()) "f" else "v"
            "\u03bc\u03c0" -> if (start) "b" else "mp"
            "\u03bd\u03c4" -> if (start) "d" else "nt"
            "\u03b3\u03ba" -> if (start) "g" else "ng"
            "\u03b3\u03b3", "\u03b3\u03be", "\u03b3\u03c7" -> "n" + GR_LATIN.getValue(nxt)
            else -> null
        }
        if (r != null) { out.append(cased(ch, r)); i += 2; continue }
        out.append(GR_LATIN[here]?.let { cased(ch, it) } ?: ch)
        i++
    }
    return out.toString()
}

private const val VOWELS = "aeiou"

/** Arabic in Latin letters, a letter at a time (waw and ya by position, "al-", shadda doubles). */
fun arabicReading(text: String): String {
    val out = mutableListOf<String>()
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val start = !(i > 0 && one(ARABIC, text[i - 1])) && out.lastOrNull()?.lastOrNull()?.isLetter() != true
        if (start && text.startsWith("\u0627\u0644", i) && i + 2 < text.length && one(ARABIC, text[i + 2])) {
            out.add("al-"); i += 2; continue
        }
        val said = AR_LATIN[ch.toString()]
        when {
            ch.toString() in AR_HARAKA -> out.add(AR_HARAKA.getValue(ch.toString()))
            ch == '\u0651' -> out.lastOrNull()?.lastOrNull()?.let { if (it !in VOWELS) out.add(it.toString()) }
            ch == '\u0648' || ch == '\u064a' || ch == '\u06cc' -> {
                val nxt = text.getOrNull(i + 1)
                val before = out.lastOrNull { it.isNotEmpty() }?.last()
                val consonant = start || (before != null && before in VOWELS) ||
                    (nxt != null && (nxt.toString() in AR_HARAKA || nxt in "\u0627\u0648\u064a\u06cc\u0651"))
                out.add(if (ch == '\u0648') (if (consonant) "w" else "u") else if (consonant) "y" else "i")
            }
            said != null -> out.add(said)
            ch.isDigit() && ch.code > 127 -> out.add(Character.digit(ch, 10).toString())
            one(ARABIC, ch) -> out.add("")
            else -> out.add(ch.toString())
        }
        i++
    }
    return out.joinToString("")
}

/** Hebrew in Latin letters, a letter at a time: consonants, matres lectionis, niqqud, dagesh, sin dot, geresh. */
fun hebrewReading(text: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val marks = StringBuilder()
        var j = i + 1
        while (j < text.length && text[j] in '\u0591'..'\u05c7' && text[j] !in "\u05be\u05c0\u05c3\u05c6") marks.append(text[j++])
        if (j < text.length && text[j] in "\u05f3'") { marks.append('\u05f3'); j++ }
        val start = i == 0 || !one(HEBREW, text[i - 1])
        val last = j >= text.length || !one(HEBREW, text[j])
        val voweled = marks.any { !HE_NIQQUD[it.toString()].isNullOrEmpty() }
        val key = ch.toString()
        val r = when {
            ch == '\u05d5' -> when {
                '\u05bc' in marks && !start -> "u"
                '\u05b9' in marks -> "o"
                start || voweled -> "v"
                else -> "o"
            }
            ch == '\u05d9' -> if (start || voweled) "y" else "i"
            ch == '\u05e9' -> if ('\u05c2' in marks) "s" else "sh"
            ch == '\u05d0' && start && text.getOrNull(j).let { it != '\u05d5' && it != '\u05d9' } -> if (voweled) "" else "a"
            ch == '\u05d4' && last && !start -> "a"
            '\u05f3' in marks && key in HE_GERESH -> HE_GERESH.getValue(key)
            key in HE_HARD && ('\u05bc' in marks || start) -> HE_HARD.getValue(key)
            key in HE_LATIN -> HE_LATIN.getValue(key)
            one(HEBREW, ch) -> ""
            else -> key
        }
        out.append(r)
        for (m in marks) if (!(ch == '\u05d5' && m in "\u05b9\u05bc")) out.append(HE_NIQQUD[m.toString()] ?: "")
        i = j
    }
    return out.toString()
}

/** Armenian in Latin letters (Eastern), with the digraph as u and case kept. */
fun armenianReading(text: String): String = buildString {
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (low(ch) == "\u0578" && text.getOrNull(i + 1) == '\u0582') { append(cased(ch, "u")); i += 2; continue }
        append(HY_LATIN[low(ch)]?.let { cased(ch, it) } ?: ch)
        i++
    }
}

/** Georgian in Latin letters: the national system, ejectives marked '. */
fun georgianReading(text: String): String = buildString {
    for (ch in text) {
        val upper = ch in '\u1c90'..'\u1cbf'
        val r = KA_LATIN[(if (upper) ch - 0x0BC0 else ch).toString()]
        append(if (r == null) ch else if (upper) r.replaceFirstChar { it.uppercaseChar() } else r)
    }
}

private const val QUOTE_OPENS = "\u300c\u300e\""
private const val QUOTE_CLOSES = "\u300d\u300f"

/** Per-syllable readings as one line, spaced where the words part (Japanese by its dictionary's words). */
fun joinReadings(texts: List<String>, readings: List<String>, parts: List<Boolean>, japanese: Boolean = false): String {
    val cut = HashSet<Int>()
    if (japanese || texts.any { KANA.containsMatchIn(it) }) japaneseReader?.let { reader ->
        var at = 0
        runCatching { for (w in reader.words(texts.joinToString(""))) { at += w.length; cut.add(at) } }.onFailure { cut.clear() }
    }
    val out = StringBuilder()
    var pos = 0
    for (i in texts.indices) {
        out.append(readings[i].trim().ifEmpty { trim(texts[i]) })
        pos += texts[i].length
        if (i == texts.lastIndex) break
        val here = texts[i].trimEnd()
        val nxt = texts[i + 1].trimStart()
        val a = SCRIPTED_LETTERS.containsMatchIn(here)
        val b = SCRIPTED_LETTERS.containsMatchIn(nxt)
        if (!parts[i] || pos in cut && (a && b || a && nxt.firstOrNull()?.let { it in QUOTE_OPENS } == true ||
                here.lastOrNull()?.let { it in QUOTE_CLOSES } == true && b)) out.append(' ')
    }
    return out.toString().replace(Regex("\\s+"), " ").trim()
}

private val ROMAN_LANG = mapOf("ja" to "ja-Latn", "zh" to "zh-Latn-pinyin", "ko" to "ko-Latn")

/** The xml:lang a transliteration is filed under: the lyric's own language in Latin letters, asked of the words where the file does not say. */
fun romanLang(lang: String?, said: () -> String): String {
    var code = (lang ?: "").substringBefore('-').lowercase()
    if (code.isEmpty()) code = said().let { scriptOf(it, KANA.containsMatchIn(it)) }
    return ROMAN_LANG[code] ?: if (code.isNotEmpty()) "$code-Latn" else "und-Latn"
}
