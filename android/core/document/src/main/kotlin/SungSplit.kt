package lyrics.document

import java.text.Normalizer

/**
 * How one Latin-letter word is cut for a song in a given language -- the parts
 * of the desktop's `editor/syllables.py` around the sung rule ([syllabify]):
 * capitals inside a word, and Dutch, which has rules of its own.
 */
fun sungSplit(word: String, lang: String = ""): List<String> {
    val parts = camelCut(word)
    if (parts.size > 1) return parts.flatMap { sungSplit(it, lang) }
    if (lang.lowercase().replace('_', '-').substringBefore('-') != "nl") return syllabify(word)
    val (head, core, tail) = peel(word)
    if (core.isEmpty()) return listOf(word)
    val out = mutableListOf<String>()
    for (chunk in hyphenCut(core)) {
        val body = chunk.trimEnd { it in HYPHENS }
        val got = if (body.isEmpty()) listOf("") else if (englishInDutch(body)) syllabify(body) else dutch(body)
        out += got.dropLast(1)
        out += got.last() + chunk.substring(body.length)
    }
    out[0] = head + out[0]
    out[out.size - 1] = out.last() + tail
    return if (out.joinToString("") == word && out.all { it.isNotEmpty() }) out else listOf(word)
}

/** Words written together with capitals: Red|One, i|Phone; not talkIng. */
private val CAMEL = Regex("(?:[A-Z][a-z]*|[a-z]{1,2})(?:[A-Z][a-z]+)+(?:['\u2019][a-z]*)?")
private val HUMP = Regex("(?<=[a-z])(?=[A-Z])")

/** [word] cut before each capital inside it, punctuation kept on its end pieces: Red|One, Mc|Gra|dy. */
fun camelCut(word: String): List<String> {
    val (head, core, tail) = peel(word)
    if (!CAMEL.matches(core)) return listOf(word)
    val out = core.split(HUMP).toMutableList()
    out[0] = head + out[0]
    out[out.size - 1] = out.last() + tail
    return out
}

/** [word] cut after each hyphen inside it, and nowhere else: "brand-new," is "brand-", "new,". */
fun hyphenCut(word: String): List<String> {
    val out = mutableListOf<String>()
    var start = 0
    for (i in 1 until word.length - 1)
        if (word[i] in HYPHENS && word[i - 1].isLetterOrDigit() && word[i + 1].isLetterOrDigit()) {
            out.add(word.substring(start, i + 1)); start = i + 1
        }
    out.add(word.substring(start))
    return out
}

// ------------------------------------------------------------------------
// Dutch: a syllable per vowel sound, a trema opening a new one, every last e
// sung. Desktop notes: editor/syllables.md, 2026-12-23.

private val SOUNDS = listOf("aai", "ooi", "oei", "eeu", "eau", "aa", "ee", "oo", "uu", "ie",
    "oe", "eu", "ui", "ou", "au", "ei", "ij", "ai", "ay", "ey", "oy")
private const val NL_VOWELS = "aeiouy"
private const val TREMA = "äëïöü"
private val ONSETS = ("bl br cl cr dr dw fl fr gl gn gr kl kn kr kw pl pr ps sc sch schr sf sk sl sm sn sp spl " +
    "spr st str sj tj tr tw vl vr wr zw chr chl schl qu").split(' ').toSet()
private val UNITS = setOf("ch", "th", "ph", "qu")
/** A word in front of a word: op|hou|den, weg|lo|pen, not o|phou|den. */
private val FRONT = Regex("(?:op|af|uit|weg)(?=[hlr][aeiou])(?!rik)")
/** Read as a prefix and a word by the rule below, and neither. */
private val PLAIN = setOf("beste", "besten", "gespen", "vereren")
private val BEFORE = Regex("(?:aan|af|door|in|mee|na|om|op|over|toe|uit|voor|weg)(?=(?:ge|be)[^aeiouy])")
private val THERE = Regex("(?:waar|daar|hier)(?=(?:aa|a|i|o|ui)[a-z])")
private val WHOLE = "als|of op|eens zo|als van|af week|end week|ends".split(' ').associate { it.replace("|", "") to it.split('|') }
/** Words English shares with Dutch: in a Dutch song these are the Dutch ones. */
private val DUTCH_TOO = ("amateur ambulance bode brave broccoli casino centrale code complete " +
    "concrete dove elite episode etiquette extreme finale garage gave " +
    "gelatine hare horizon immense intense kale lame late machine mate mode " +
    "moderne note parade passage platinum pose pure rage rare rode rose " +
    "roulette route routine september serene sinister stage studio tale " +
    "ticket tickets tube type volume ware weekend weekends zone").split(' ').toSet()
/** Spelled as Dutch never is; not a bare sh or igh (huis|houden, hei|lig|heid). */
private val ALIEN = Regex("^(?:sh|wh)|ck|ight|th$|ay|'(?:ll|re|ve|d|m)$|n't$|in'$")
private val LAST = Regex("(?<=[a-z]{3})(?:avond|land)$|(?<=[a-z]{3}[gknt])rijke?$")      // Duits|land, be|lang|rijk
private val LIQUID = Regex("[bcdfgkpt][lr]")

private fun bare(c: Char): Char =
    if (c.code < 128) c else Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0].let { if (it.code < 128) it else c }

/** The words of the English songs the desktop's Learned rule was made from. */
private object EnglishWords {
    val all: Set<String> = EnglishWords::class.java.getResourceAsStream("/english-words.txt")
        ?.use { it.bufferedReader().readLines().toHashSet() } ?: emptySet()
}

private fun english(low: String): Boolean =
    String(CharArray(low.length) { bare(low[it]) }) in EnglishWords.all

/** Whether a word in a Dutch song is an English one: yeah, guys, life. */
private fun englishInDutch(word: String): Boolean {
    val low = word.lowercase().replace('\u2019', '\'')
    if (low in DUTCH_TOO) return false
    return english(low) || english(low.removeSuffix("'s")) ||
        (low.endsWith("ing") && english(low.dropLast(1) + "'")) || ALIEN.containsMatchIn(low)
}

/** (from, to) of each vowel sound. */
private fun nuclei(low: String, trema: Set<Int>): List<IntArray> {
    val out = mutableListOf<IntArray>()
    val n = low.length
    var i = 0
    while (i < n) {
        if (low[i] !in NL_VOWELS || (low[i] == 'u' && i > 0 && low[i - 1] == 'q')) { i++; continue }
        if (low[i] == 'y' && i + 1 < n && low[i + 1] in "aeiou") {
            if (i > 0 && low[i - 1] !in NL_VOWELS) out.add(intArrayOf(i, i + 1))    // hy|e|na: a vowel; yoghurt: a consonant
            i++
            continue
        }
        val beforeW = i + 3 < n && low[i + 3] == 'w'
        var size = 1
        for (snd in if (beforeW) SOUNDS + "ieu" else SOUNDS)
            if (snd.length > size && low.startsWith(snd, i) && (i + 1 until i + snd.length).none { it in trema }) size = snd.length
        if (size == 2 && low.startsWith("ieu", i) && !beforeW) size = 1             // mi|li|eu, se|ri|eus
        out.add(intArrayOf(i, i + size))
        i += size
    }
    return out
}

/** A Dutch word in its lettergrepen: zee|ën, ou|de, beet|je, be|treft. */
private fun dutch(word: String): List<String> {
    val lower = word.lowercase()
    if (lower.length != word.length) return listOf(word)
    val low = String(CharArray(lower.length) { bare(lower[it]) })
    val trema = lower.indices.filter { lower[it] in TREMA }.toSet()
    WHOLE[low]?.let { way ->
        var at = 0
        return way.map { word.substring(at, at + it.length).also { _ -> at += it.length } }
    }
    for (rx in listOf(BEFORE, THERE, FRONT)) {
        val end = rx.matchAt(low, 0)?.value?.length ?: continue
        if (nuclei(low.substring(end), emptySet()).isNotEmpty()) return listOf(word.substring(0, end)) + dutch(word.substring(end))
    }
    LAST.find(low)?.let { return dutch(word.substring(0, it.range.first)) + dutch(word.substring(it.range.first)) }
    val spots = nuclei(low, trema)
    if (spots.size < 2) return listOf(word)
    val out = mutableListOf<String>()
    var prev = 0
    for (k in 0 until spots.size - 1) {
        val c = seam(low, spots[k][1], spots[k + 1][0], k == 0, spots.size - k)
        if (c > prev) { out.add(word.substring(prev, c)); prev = c }
    }
    out.add(word.substring(prev))
    return if (out.all { it.isNotEmpty() }) out else listOf(word)
}

/**
 * Where the consonants `low[end:start]` come apart between two vowel sounds;
 * [left]: vowel sounds from the first of the two on.
 */
private fun seam(low: String, end: Int, start: Int, first: Boolean, left: Int): Int {
    val between = low.substring(end, start)
    val before = if (end >= 2) low[end - 2] else null
    if (first && low !in PLAIN) {
        // be-, ge-, ver-, ont- keep whole what follows: be|staat, ont|waken.
        if ((low.substring(0, end) == "be" || low.substring(0, end) == "ge") && between in ONSETS) return end
        if (low.startsWith("ver") && end == 2 && between == "r" && left > 2) return 3
        if (low.startsWith("ont") && end == 1 && between.length > 2) return 3
    }
    val rest = low.substring(start)
    if ((rest == "e" || rest == "es") && between.endsWith("j") && between.length > 1) {
        // -je is a piece; after a schwa its t comes along: ef|fe|tjes.
        val long = before == null || before in NL_VOWELS || low[end - 1] != 'e'
        if (between == "tj" && !long && left < 3 && end > 1) return end
        // taal|tje, but munt|je: after a short vowel the t is the word's own.
        val tie = between.endsWith("tj") && between.length > 2 &&
            ((before != null && before in NL_VOWELS) || (!first && low[end - 1] == 'e' && between[0] in "lr"))
        return start - if (tie) 2 else 1
    }
    val units = mutableListOf<Int>()
    var at = end
    while (at < start) {
        units.add(at)
        at += if (at + 2 <= start && low.substring(at, at + 2) in UNITS) 2 else 1
    }
    if (units.size < 2) return end
    if (units.size == 2 && LIQUID.matches(between) && (before == null || before !in NL_VOWELS) &&
        low.substring(0, end + 1).let { it != "af" && it != "op" }) return end          // e|mi|gre|ren, pro|bleem
    for (u in units.drop(1))
        if (low.substring(u, start) in ONSETS || u == units.last()) return if (units.size > 2) u else units[1]
    return units[1]
}
