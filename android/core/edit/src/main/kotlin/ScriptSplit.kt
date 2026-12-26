package lyrics.edit

import lyrics.document.japaneseReader
import lyrics.document.peel
import lyrics.document.scriptOf

/**
 * Words not written in Latin letters, in the pieces they are sung in --
 * `editor/syllables.py`'s `_cjk`, `_ja_syllables`, `_with_ruby` and
 * `_vowel_split`: kana a syllable each (small kana, ん, っ and ー on the one
 * before, long vowels joined), kanji, hanzi and Hangul one piece a character,
 * Cyrillic and Greek by the sung rule with their own vowels.
 */

private const val SMALL_KANA = "ぁぃぅぇぉゃゅょゎゕゖァィゥェォャュョヮヵヶㇰㇱㇲㇳㇴㇵㇶㇷㇸㇹㇺㇻㇼㇽㇾㇿー゛゜ゝゞヽヾ" + "ｧｨｩｪｫｬｭｮｰﾞﾟ"
private const val OPENING = "(¿¡[“‘«「『（【〔〈《〝"
private val VOWELS = mapOf("ru" to "аеёиоуыэюяіїєўӣӯ", "el" to "αεηιουωάέήίόύώϊϋΐΰ")

private fun kana(ch: Char) = ch in '\u3040'..'\u30ff' || ch in '\u31f0'..'\u31ff' || ch in '\uff66'..'\uff9f'
private fun han(ch: Char) = ch in '\u3400'..'\u4dbf' || ch in '\u4e00'..'\u9fff' || ch in '\uf900'..'\ufaff' || ch in '\u2e80'..'\u2fdf' || ch in "々〆〇"
private fun hangul(ch: Char) = ch in '\uac00'..'\ud7af' || ch in '\u1100'..'\u11ff' || ch in '\u3130'..'\u318f'
private fun cjk(ch: Char) = kana(ch) || han(ch) || hangul(ch)
private fun hira(ch: Char) = if (ch in '\u30a1'..'\u30f6') ch - 0x60 else ch

/** [word] in pieces where it is in one of these scripts, else null; [latin] cuts the Latin words inside it. */
internal fun scriptSplit(word: String, japanese: Boolean, latin: (String, Boolean) -> List<String>): List<String>? =
    if (word.any(::cjk)) withRuby(word, joinSyllables(word, morae(word, japanese, latin)))
    else VOWELS[scriptOf(word)]?.let { vowelSplit(word, it) }

/** A run of Japanese, Chinese or Korean a character at a time, punctuation on its word. */
private fun morae(word: String, japanese: Boolean, cut: (String, Boolean) -> List<String>): List<String> {
    val out = mutableListOf<String>()
    var latin = ""
    var held = ""                                   // an opening bracket, waiting for its word
    fun flush() {
        if (latin.isEmpty()) return
        var got = if (latin.isNotBlank()) cut(latin, japanese) else listOf(latin)
        if (out.isNotEmpty() && held.isEmpty() && got[0].none { it.isLetterOrDigit() }) {
            out[out.size - 1] += got[0]
            got = got.drop(1)
        }
        if (got.isNotEmpty()) { out.add(held + got[0]); held = ""; out.addAll(got.drop(1)) }
        latin = ""
    }
    for (ch in word) when {
        cjk(ch) -> {
            flush()
            if (ch in SMALL_KANA && out.isNotEmpty() && cjk(out.last().last()) && held.isEmpty()) out[out.size - 1] += ch
            else { out.add(held + ch); held = "" }
        }
        ch.isLetterOrDigit() || (latin.isNotEmpty() && ch in "'’-") -> {
            if (held.isNotEmpty() && latin.isEmpty()) { latin = held; held = "" }
            latin += ch
        }
        latin.isNotEmpty() && ch !in OPENING -> latin += ch
        ch in OPENING || held.isNotEmpty() -> { flush(); held += ch }      // は|「好, never は「|好
        out.isNotEmpty() -> out[out.size - 1] += ch
        else -> out.add(ch.toString())
    }
    flush()
    if (held.isNotEmpty()) out.add(held)
    while (out.size > 1 && out[0].none { it.isLetterOrDigit() }) { out[1] = out[0] + out[1]; out.removeAt(0) }
    return if (out.joinToString("") == word && out.all { it.isNotEmpty() }) out else listOf(word)
}

private val VOWEL_ROWS = mapOf(
    'a' to "あかがさざただなはばぱまやらわぁゃゎゕ", 'i' to "いきぎしじちぢにひびぴみりゐぃ",
    'u' to "うくぐすずつづぬふぶぷむゆるゔぅゅっ", 'e' to "えけげせぜてでねへべぺめれゑぇゖ",
    'o' to "おこごそぞとどのほぼぽもよろをぉょ")
private val VOWEL_OF = VOWEL_ROWS.flatMap { (v, row) -> row.map { it to v } }.toMap()
private val BARE = mapOf('あ' to 'a', 'い' to 'i', 'う' to 'u', 'え' to 'e', 'お' to 'o')
private val JOINS = setOf("aa", "ii", "uu", "ee", "oo", "ou", "ei", "ai", "oi", "ui")
private const val CLOSE = "んっー"
private const val LONE = "はがをにへのもとでや"

/** [morae] put together into syllables: ん, っ, ー close the one before; long vowels join, never across a word. */
private fun joinSyllables(word: String, morae: List<String>): List<String> {
    if (morae.size < 2 || word.none { it in '\u3040'..'\u30ff' || it in '\u31f0'..'\u31ff' || it in '\uff66'..'\uff9f' }) return morae
    val (cuts, reads) = segmentMarks(word)
    val out = mutableListOf<String>()
    val open = mutableListOf<Boolean>()
    val vowel = mutableListOf<Char?>()
    var at = 0
    for ((i, piece) in morae.withIndex()) {
        val start = at
        at += piece.length
        val after = morae.getOrNull(i + 1)?.map(::hira)?.joinToString("") ?: ""
        val lead = piece.indexOfFirst { it.isLetterOrDigit() }.let { if (it < 0) piece.length else it }
        val core = piece.substring(lead).trimEnd { !it.isLetterOrDigit() }
        val first = piece.getOrNull(lead)?.let(::hira)
        val prev = out.lastOrNull() ?: ""
        val joins = prev.isNotEmpty() && lead == 0 && cjk(prev.last())
        if (joins && first != null && first in CLOSE && cjk(piece[0])) {
            out[out.size - 1] += piece
            open[open.size - 1] = false
            continue
        }
        val bare = core.singleOrNull()?.let(::hira)
        val said = bare?.let { BARE[it] }
        if (joins && open.last() && said != null && "${vowel.last()}$said" in JOINS &&
            !(vowel.last() != said && after == bare.toString() && at !in cuts) && start !in cuts &&
            // いっそ, お似合い: a vowel opening a っ syllable, or お in front of a kanji, starts a word.
            after != "っ" && !(bare == 'お' && morae.getOrNull(i + 1)?.let { han(it[0]) } == true) &&
            !(prev.length == 1 && prev[0] in LONE && out.size > 1 && out[out.size - 2].last().let { han(it) || kana(it) && it !in '\u3040'..'\u309f' })) {
            out[out.size - 1] += piece
            open[open.size - 1] = false
            continue
        }
        out.add(piece)
        var last = core.lastOrNull()?.let(::hira)
        if (last != null && han(last)) last = reads[start + lead + core.length - 1]
        val v = VOWEL_OF[last]
        vowel.add(v)
        open.add(v != null && last != 'っ' && core.drop(1).none { hira(it) in CLOSE })
    }
    return if (out.joinToString("") == word && out.all { it.isNotEmpty() }) out else morae
}

/**
 * Where the dictionary's words of [word] begin, and for the last kanji of each
 * the last kana of its reading (思い: 思 is read ...も), so a vowel after it can
 * be told apart: 想い joins, 歌う does not.
 */
private fun segmentMarks(word: String): Pair<Set<Int>, Map<Int, Char>> {
    val reader = japaneseReader ?: return emptySet<Int>() to emptyMap()
    val words = runCatching { reader.words(word) }.getOrNull() ?: return emptySet<Int>() to emptyMap()
    val fine = runCatching { reader.pieces(word) }.getOrNull() ?: return emptySet<Int>() to emptyMap()
    if (words.joinToString("") != word || fine.joinToString("") { it.first } != word) return emptySet<Int>() to emptyMap()
    val cuts = HashSet<Int>()
    var at = 0
    for (w in words) {
        // A lone vowel after a word (どうだい, ざまあ) draws it out.
        if (!(w.length == 1 && hira(w[0]) in BARE) && at > 0) cuts.add(at)
        at += w.length
    }
    val reads = HashMap<Int, Char>()
    at = 0
    for ((orig, read) in fine) {
        val tail = orig.indexOfLast(::han) + 1
        val kana = orig.substring(tail).map(::hira).joinToString("")
        if (tail > 0 && read.endsWith(kana) && read.length > kana.length) reads[at + tail - 1] = read[read.length - kana.length - 1]
        at += orig.length
    }
    return cuts to reads
}

private val INLINE_RUBY = Regex("[(（]([\u3040-\u30ffー]+)[)）]")
private fun kanji(ch: Char) = ch in '\u3400'..'\u4dbf' || ch in '\u4e00'..'\u9fff'

/**
 * A reading written in brackets after kanji, 傾(かぶ): (where the kanji it
 * reads start, where the bracket opens, where it closes + 1).
 */
internal fun rubyBlocks(text: String): List<Triple<Int, Int, Int>> = INLINE_RUBY.findAll(text).mapNotNull { m ->
    val p0 = m.range.first
    if (p0 == 0 || !kanji(text[p0 - 1])) return@mapNotNull null
    var k0 = p0 - 1
    var at = 0
    for (w in runCatching { japaneseReader?.words(text.substring(0, p0)) }.getOrNull().orEmpty()) {
        if (at + w.length >= p0) { k0 = at; break }
        at += w.length
    }
    while (k0 < p0 - 1 && !text.substring(k0, p0).all(::kanji)) k0++
    Triple(k0, p0, m.range.last + 1)
}.toList()

/** 傾(かぶ) kept one piece: a reading written in brackets is sung once, as the kanji it reads. */
private fun withRuby(word: String, pieces: List<String>): List<String> {
    val blocks = rubyBlocks(word)
    if (blocks.isEmpty() || pieces.joinToString("") != word) return pieces
    val starts = pieces.runningFold(0) { at, p -> at + p.length }
    val out = mutableListOf<String>()
    var i = 0
    while (i < pieces.size) {
        val hit = blocks.firstOrNull { (k0, _, p1) -> starts[i] < p1 && starts[i + 1] > k0 }
        var j = i
        if (hit != null) while (j + 1 < pieces.size && starts[j + 1] < hit.third) j++
        out.add(pieces.subList(i, j + 1).joinToString(""))
        i = j + 1
    }
    return out
}

/** The sung rule's shape for an alphabet it was not written for. */
private fun vowelSplit(word: String, vowels: String): List<String> {
    val (head, core, tail) = peel(word)
    if ((head.isNotEmpty() || tail.isNotEmpty()) && core.isNotEmpty()) {
        val got = vowelSplit(core, vowels).toMutableList()
        got[0] = head + got[0]
        got[got.size - 1] += tail
        return got
    }
    val low = word.lowercase()
    val groups = Regex("[$vowels]+").findAll(low).map { it.range }.toList()
    if (groups.size < 2 || word.length <= 3) return listOf(word)
    val out = mutableListOf<String>()
    var prev = 0
    for ((a, b) in groups.zipWithNext()) {
        val c = if (b.first - a.last - 1 <= 1) a.last + 1 else b.first - 1
        if (c > prev) { out.add(word.substring(prev, c)); prev = c }
    }
    out.add(word.substring(prev))
    return if (out.joinToString("") == word && out.all { it.isNotEmpty() }) out else listOf(word)
}
