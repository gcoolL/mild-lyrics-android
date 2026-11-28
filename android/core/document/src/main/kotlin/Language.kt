package lyrics.document

/**
 * What language a lyric is actually in, when the file's own answer is wrong.
 *
 * Ported from `aligner/language.py`. Every provider stamps a language code on
 * its documents and a good share of them are guesses made by a machine on a
 * few hundred words. The failure mode is specific and always the same shape:
 * an English lyric comes back as some other Latin-script language with a small
 * corpus behind it -- `pcm` (Nigerian Pidgin), `sco` (Scots), `nl`, `af`.
 *
 * That code is not decoration. It goes into the file as `xml:lang`, it picks
 * the hyphenation patterns a word is cut into syllables with, and it is what a
 * reader is told the song is. A wrong one is wrong three times over.
 *
 * The test is deliberately blunt -- script first, then how much of the text is
 * made of English function words -- because a subtle detector that is right
 * nine times in ten would introduce a new way to be wrong for songs whose code
 * was fine all along.
 */

private val ENGLISH: Set<String> = """
a about after all am an and any are as at back be because been before but by
can cause come could did do does don't down for from get go going got had has
have he her here him his how i i'm if in is it it's just know let like ll me
more my never no not now of oh on one only or our out over re said say see she
should so some still take tell than that the them then there these they this
through time to too up us ve want was way we well were what when where which
who why will with would you your
""".trim().split(Regex("\\s+")).toSet()

private val NEAR_ENGLISH: Set<String> = setOf(
    "sco", "pcm", "jam", "gd", "ga", "cy", "af", "fy",
    "lb", "nds", "bar", "gsw", "en-x", "und", "unknown")

private val WORD = Regex("\\p{L}+(?:'\\p{L}+)?")

/** Where a share this high says the words are English whatever the code says. */
const val ENGLISH_AT = 0.20

/**
 * The dominant writing system, by character counts.
 *
 * Read off each character's Unicode NAME rather than its script property, the
 * way the desktop does -- the two disagree about a handful of marks (the
 * prolonged sound mark is script COMMON and named KATAKANA-HIRAGANA), and
 * agreeing with the desktop is the point.
 */
fun scriptOf(text: String?): String {
    val tally = linkedMapOf<String, Int>()
    var i = 0
    val s = text ?: ""
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        if (!Character.isLetter(cp)) continue
        val name = Character.getName(cp) ?: continue
        for ((key, mark) in MARKS) {
            if (name.contains(mark)) {
                tally[key] = (tally[key] ?: 0) + 1
                break
            }
        }
    }
    return tally.maxByOrNull { it.value }?.key ?: ""
}

// Order matters and the first match wins, exactly as the desktop walks it.
private val MARKS = listOf(
    "hangul" to "HANGUL", "cjk" to "CJK",
    "kana" to "HIRAGANA", "kana" to "KATAKANA",
    "cyrillic" to "CYRILLIC", "arabic" to "ARABIC",
    "hebrew" to "HEBREW", "greek" to "GREEK",
    "thai" to "THAI", "devanagari" to "DEVANAGARI",
    "latin" to "LATIN",
)

/** How much of the text is made of English function words, 0..1. */
fun englishShare(text: String?): Double {
    val words = WORD.findAll(text ?: "").map { it.value.lowercase() }.toList()
    if (words.size < 12) return 0.0
    return words.count { it in ENGLISH }.toDouble() / words.size
}

/**
 * The language to use, and why -- [claimed] unless the text says otherwise.
 *
 * The reason is empty when the claim stands, and a sentence worth showing when
 * it does not: a code being quietly rewritten is exactly as unhelpful as a
 * code being quietly wrong.
 */
fun checkLanguage(claimed: String?, text: String): Pair<String, String> {
    val want = (claimed ?: "").trim()
    val short = want.lowercase().replace("_", "-").substringBefore("-")
    val script = scriptOf(text)
    if (script.isEmpty()) return want to ""
    val share = englishShare(text)
    if (share >= ENGLISH_AT && script == "latin") {
        if (short == "en" || short.isEmpty()) return want to ""
        if (short in NEAR_ENGLISH) return "en" to
            ("the words are English (${Math.round(share * 100)}% function " +
                "words) — “$want” looks like a provider's guess")
        return want to ""
    }
    if (short == "en" && script != "latin" && script.isNotEmpty())
        return want to "marked English but written in $script"
    return want to ""
}
