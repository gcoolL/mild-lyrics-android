package lyrics.syllables

import com.atilika.kuromoji.ipadic.Token
import com.atilika.kuromoji.ipadic.Tokenizer
import java.text.Normalizer

/**
 * Japanese in Latin letters.
 *
 * Ported from `line_readings` in `aligner/spicy_lyrics.py`, with one
 * substitution that cannot be avoided: the desktop segments with pykakasi and
 * this segments with Kuromoji. The spelling of a kana is identical -- see
 * `Kana.kt`, whose tables are generated from pykakasi -- but the decision that
 * an entry reads *ashita* rather than *mei nichi* is a dictionary's, and these
 * are two different dictionaries. Agreement is measured, not assumed.
 *
 * A reading belongs to the WORD, not to its characters: romanising the two
 * characters of "tomorrow" separately gives "mei nichi". So the joined line is
 * read for context and the result split back out -- where one word spans
 * several syllables its reading is divided by character share, which can land
 * the boundary a mora out inside that word but never gets the word itself
 * wrong.
 */

/** Said one way and written another. Grammar decides, and no table can. */
private val PARTICLES = mapOf("は" to "wa", "へ" to "e", "を" to "o")
private val PARTICLE_SAID = mapOf(
    "は" to ("ha" to "wa"), "へ" to ("he" to "e"), "を" to ("wo" to "o"))

private val ALL_KANA = Regex("^[぀-ゟ゠-ヿー]+$")

private val tokenizer by lazy { Tokenizer() }

/**
 * Fold look-alike codepoints onto the real kanji.
 *
 * Some lyric sources spell a character with its KANGXI RADICAL twin. It renders
 * identically, so nobody notices, but no dictionary matches it. NFKC per
 * character maps them back without changing the length, which the offset
 * arithmetic below depends on.
 */
fun canon(text: String): String = buildString {
    for (ch in text) {
        val fixed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFKC)
        append(if (fixed.length == 1) fixed else ch.toString())
    }
}

/**
 * The particle correction, applied where the reading is CUT rather than after.
 *
 * A dictionary gives these their spelling every time. As grammatical particles
 * they are said differently, and which one it is depends on the sentence.
 *
 * A lone particle segment, or a trailing one on an all-kana segment, is the
 * honest place to ask: where the segmenter has bound a particle into a word
 * with a kanji in it, it has made a judgement, and overriding that would be
 * guessing. [atStart] carries the one case where the topic marker opening the
 * text is not a particle -- nothing can be the topic before the topic is named.
 */
fun particleRom(src0: String, rom: String, atStart: Boolean = false): String {
    val src = src0.trim()
    if (src.isEmpty() || rom.isEmpty()) return rom
    PARTICLES[src]?.let { said ->
        return if (atStart && src == "は") rom else said
    }
    if (src.length > 1 && ALL_KANA.matches(src)) {
        val (said, want) = PARTICLE_SAID[src.takeLast(1)] ?: return rom
        if (rom.endsWith(said)) return rom.dropLast(said.length) + want
    }
    return rom
}

/**
 * Nudge a split point onto a mora boundary.
 *
 * Dividing a reading by character share alone lands mid-syllable. Japanese
 * mora end on a vowel or on n, so slide the cut to the nearest such position
 * and the karaoke fill steps in whole sounds.
 */
fun moraCut(rom: String, cut: Int, low: Int): Int {
    if (cut <= low || cut >= rom.length) return cut
    for (delta in intArrayOf(0, -1, 1, -2, 2)) {
        val i = cut + delta
        if (i > low && i < rom.length && seamOk(rom.lowercase(), i)) return i
    }
    return cut
}

/**
 * Whether a syllable may end before `rom[i]`: after a vowel, after an n that is
 * ん (not before a vowel: ni|ai), or inside a doubled consonant, which goes
 * hak|ka as がっ|こう does.
 */
private fun seamOk(rom: String, i: Int): Boolean {
    val a = rom[i - 1]
    val b = rom[i]
    if (b !in "aeiou" && (rom.getOrNull(i + 1) == b || rom.startsWith("tch", i))) return false
    if (a in "aeiou") return true
    if (a == 'n') return b !in "aeiouy'"
    return a == b || rom.startsWith("tch", i - 1)
}

private val UNVOICED = mapOf("g" to "k", "z" to "s", "j" to "sh", "d" to "t", "b" to "h", "p" to "h",
    "f" to "h", "ch" to "sh", "ts" to "s")

/**
 * X々 read as one sound twice (rara, taka|daka -- the second may be voiced):
 * what goes before, X's, 々's; or null. [before] letters at least are left for
 * the pieces in front.
 */
private fun kasane(rom: String, before: Int): Triple<String, String, String>? {
    fun onset(r: String): Pair<String, String> {
        val head = r.takeWhile { it !in "aeiou" }
        return (UNVOICED[head] ?: head) to r.substring(head.length)
    }
    for (j in rom.length - 1 downTo 1) {
        val second = onset(rom.substring(j))
        for (i in j - 1 downTo before) {
            if ((i > 0 && !seamOk(rom, i)) || !seamOk(rom, j)) continue
            val first = onset(rom.substring(i, j))
            if (first.second.isNotEmpty() && first == second)
                return Triple(rom.substring(0, i), rom.substring(i, j), rom.substring(j))
        }
    }
    return null
}

/**
 * The reading of a word with kanji in it, shared out over the pieces it was cut
 * into. Kana at either end read as themselves (寝転ぶ is ne|koro|bu, not
 * ne|ko|robu): only the kanji between share what is left.
 */
internal fun wordShares(pieces: List<String>, rom: String): List<String> {
    val kana = pieces.map { if (ALL_KANA.matches(it)) kanaToRomaji(it) else "" }.toMutableList()
    // A っ the word ends on is the consonant its reading stops at: 始|ま|っ ha|ji|mat.
    val last = pieces.last()
    if (last.last() in "っッ" && ALL_KANA.matches(last) && rom.isNotEmpty() && rom.last() !in "aeioun")
        kana[kana.lastIndex] = kanaToRomaji(last.dropLast(1)) + rom.last()
    var lo = 0
    var hi = pieces.size
    var rest = rom
    while (hi - lo > 1 && kana[hi - 1].isNotEmpty() && rest.endsWith(kana[hi - 1]) && rest.length > kana[hi - 1].length)
        rest = rest.dropLast(kana[--hi].length)
    while (hi - lo > 1 && kana[lo].isNotEmpty() && rest.startsWith(kana[lo]) && rest.length > kana[lo].length)
        rest = rest.drop(kana[lo++].length)
    val before = kana.subList(0, lo)
    val mid = pieces.subList(lo, hi)
    val after = kana.subList(hi, kana.size)

    if (mid.size in 2..3 && mid.last() == "々" && mid[mid.size - 2][0].let { it in '\u3400'..'\u4dbf' || it in '\u4e00'..'\u9fff' })
        kasane(rest, mid.size - 2)?.let { (a, b, c) ->
            if (a.isNotEmpty() == (mid.size == 3)) return before + listOf(a, b, c).filter { it.isNotEmpty() } + after
        }

    val total = mid.sumOf { it.length }.coerceAtLeast(1)
    val shares = mutableListOf<String>()
    var acc = 0
    var prev = 0
    for ((j, piece) in mid.withIndex()) {
        acc += piece.length
        val left = mid.size - 1 - j
        var cut = if (left == 0) rest.length else Math.rint(rest.length.toDouble() * acc / total).toInt()
        cut = moraCut(rest, cut, prev)
        cut = maxOf(cut, minOf(prev + 1, rest.length - left))
        if (left > 0) cut = minOf(cut, rest.length - left)
        cut = cut.coerceIn(prev, rest.length)
        shares.add(rest.substring(prev, cut))
        prev = cut
    }
    return before + shares + after
}

/**
 * One segment of a line: what was written, how it reads, and -- where the two
 * correspond character for character -- where each character's reading starts.
 *
 * [at] is null for a segment whose surface is kanji, because there is no
 * per-character correspondence to have: a kanji's reading belongs to the whole
 * word. It is present for kana and for Latin text, and it is what lets a
 * segment spanning several syllables be cut EXACTLY rather than by proportion.
 */
data class Segment(val src: String, val rom: String, val at: IntArray? = null,
                   /** The reading in hiragana, which is what furigana sets. */
                   val kana: String = "") {
    /** The reading of the characters in `[from, to)` of this segment. */
    fun slice(from: Int, to: Int): String? {
        val map = at ?: return null
        if (from !in 0..src.length || to !in 0..src.length || from > to) return null
        val a = map[from].coerceIn(0, rom.length)
        val b = map[to].coerceIn(a, rom.length)
        return rom.substring(a, b)
    }
}

/**
 * A whole line segmented and read, in order.
 *
 * The romaji is cut out of a reading of the WHOLE line rather than computed per
 * segment, because a sokuon doubles the consonant that follows it and the
 * segmenter is free to put those two in different segments. Kuromoji splits
 * "wakatta" into two, leaving the sokuon at the end of the first with nothing
 * to double onto -- read alone it comes out "wakatsu" + "ta". Romanising
 * cumulatively and taking the difference lets the gemination cross the join.
 */
/**
 * Katakana as hiragana, which is the alphabet furigana is set in.
 *
 * The two blocks run in parallel from U+30A1, so the whole conversion is a
 * subtraction -- except the marks past U+30F7, which have no hiragana of their
 * own and are left as they are.
 */
internal fun hiragana(text: String): String = buildString {
    for (ch in text) {
        append(if (ch in '\u30a1'..'\u30f6') (ch - 0x60) else ch)
    }
}

fun segments(line: String): List<Segment> {
    if (line.isBlank()) return emptyList()
    val tokens = tokenizer.tokenize(line)
    val kana = tokens.map { t ->
        // Kuromoji gives the reading in katakana; a token with no entry comes
        // back as "*", in which case the surface is already what is said.
        t.reading?.takeIf { it != "*" } ?: t.surface
    }
    // Romanise the whole reading once, then cut it on the kana boundaries.
    val joined = kana.joinToString("")
    val (rom, at) = kanaToRomajiMapped(joined)
    val out = mutableListOf<Segment>()
    var k = 0
    for ((i, t) in tokens.withIndex()) {
        val a = at[k.coerceAtMost(joined.length)]
        k += kana[i].length
        val b = at[k.coerceAtMost(joined.length)]
        val mine = rom.substring(a.coerceAtMost(rom.length), b.coerceAtMost(rom.length))
        // Where the surface IS the reading -- kana, or Latin words the
        // tokeniser passed through -- each character's romaji can be pointed
        // at exactly, and a segment spanning several syllables need not be
        // divided by guessing at proportions.
        val exact = if (t.surface == kana[i]) {
            val (_, map) = kanaToRomajiMapped(kana[i])
            map
        } else null
        out.add(Segment(t.surface, mine.trim(), exact, hiragana(kana[i])))
    }
    return out
}

/**
 * Readings for a run of syllable texts, one per text.
 *
 * The line is joined and read whole for context, then cut back apart on the
 * character spans the syllables occupy.
 */
fun lineReadings(texts: List<String>): List<String> = lineReadingsOwned(texts).first

/**
 * The same, and which segmenter word each syllable's reading came out of.
 *
 * A reading belongs to the WORD. Where one word spans several syllables they
 * share an owner, and the caller uses that to know which of them stand or fall
 * together: if the source's reading for any of them is unusable, the derived
 * reading is taken for all of them, or the line comes out half in one spelling
 * and half in the other.
 */
fun lineReadingsOwned(texts: List<String>): Pair<List<String>, List<Int>> {
    val n = texts.size
    if (n == 0) return emptyList<String>() to emptyList()
    val owner = MutableList(n) { -1 }
    val out = MutableList(n) { "" }
    val cleaned = texts.map { canon(it) }
    val joined = cleaned.joinToString("")
    if (joined.isBlank()) return out to owner

    val spans = mutableListOf<Pair<Int, Int>>()
    var at = 0
    for (t in cleaned) { spans.add(at to at + t.length); at += t.length }

    var pos = 0
    for ((si, seg) in segments(joined).withIndex()) {
        val src = seg.src
        val a = pos
        val b = pos + src.length
        pos = b
        if (src.isEmpty()) continue
        val rom = particleRom(src, seg.rom, atStart = a == 0)
        val touched = spans.indices.filter { spans[it].first < b && spans[it].second > a }
        if (touched.isEmpty()) continue
        for (i in touched) if (owner[i] < 0) owner[i] = si
        if (touched.size == 1) { out[touched[0]] += rom; continue }

        // An exact cut where the segment can offer one. Proportional division
        // shifts letters across syllable boundaries -- on a run of English
        // inside a Japanese line it turns "Hell yeah yeah" into
        // "Hell ye / a / h yea", which is what the screen showed.
        if (seg.at != null && rom == seg.rom) {
            var done = true
            for (i in touched) {
                val from = maxOf(a, spans[i].first) - a
                val to = minOf(b, spans[i].second) - a
                val piece = seg.slice(from, to)
                if (piece == null) { done = false; break }
                out[i] += piece
            }
            if (done) continue
        }

        val pieces = touched.map { src.substring(maxOf(a, spans[it].first) - a, minOf(b, spans[it].second) - a) }
        for ((i, share) in touched.zip(wordShares(pieces, rom))) out[i] += share
    }
    // A syllable that IS a particle is corrected whatever the segmenter did.
    for (i in cleaned.indices) {
        val stripped = cleaned[i].trim()
        val said = PARTICLES[stripped]
        if (said != null && (i > 0 || stripped != "は")) out[i] = said
    }
    return out to owner
}

/** A whole string's romaji, particles and all. */
fun japaneseReading(text: String): String {
    if (text.isBlank()) return ""
    val out = StringBuilder()
    var at = 0
    for (seg in segments(canon(text))) {
        out.append(particleRom(seg.src, seg.rom, atStart = at == 0))
        at += seg.src.length
    }
    return out.toString()
}

private val HAS_KANA = Regex("[\u3040-\u30FF]")

private val SHORT_ENDINGS = setOf("てる", "でる", "ちゃう", "じゃう", "とく", "どく", "ちまう", "じまう", "とる", "たげる")

/**
 * Whether a morpheme belongs to the word before it, the way a romanised lyric
 * spaces words: endings on (aruite iru -> aruiteiru), particles apart (machi o
 * aruku), a copula apart from its noun (ai da). The desktop's `_joins`, asked
 * of IPADIC's tags where it asks Sudachi's.
 */
private fun joins(t: Token, prev: Token): Boolean {
    val a = t.partOfSpeechLevel1
    val b = t.partOfSpeechLevel2
    val was = prev.partOfSpeechLevel1
    if (was == "接頭詞" || b == "接尾") return true
    if (a == "助動詞") return !(t.surface.first() in "だでじ" && was == "名詞")
    if (a == "助詞" && b == "接続助詞") return was != "名詞"
    // Said short, the ending carries its own て (掬っ|てる, 仕舞っ|ちゃう).
    return a == "動詞" && b == "非自立" &&
        (prev.surface == "て" || prev.surface == "で" || t.baseForm in SHORT_ENDINGS)
}

/** The bundled dictionary, for what is under this module ([lyrics.document.japaneseReader]). Loaded the first time it is asked. */
object DictionaryReader : lyrics.document.JapaneseReader {
    override fun words(text: String): List<String> {
        val out = mutableListOf<StringBuilder>()
        val tokens = tokenizer.tokenize(canon(text))
        for ((i, t) in tokens.withIndex())
            if (i > 0 && joins(t, tokens[i - 1])) out.last().append(t.surface) else out.add(StringBuilder(t.surface))
        return out.map { it.toString() }
    }

    override fun pieces(text: String): List<Pair<String, String>> =
        tokenizer.tokenize(canon(text)).map { t -> t.surface to hiragana(t.reading?.takeIf { it != "*" } ?: t.surface) }
}

/**
 * Where a word starts in [text], as character offsets, or null where the text
 * has no kana: what the AMLL column's emphasis takes for a word in a line
 * written without spaces (the desktop's `_ja_starts`). Chinese has no kana, so
 * it stays a syllable at a time, as there.
 *
 * Loads the dictionary the first time, so not for a frame to ask.
 */
fun wordStarts(text: String): Set<Int>? {
    if (!HAS_KANA.containsMatchIn(text)) return null
    val tokens = runCatching { tokenizer.tokenize(canon(text)) }.getOrNull() ?: return null
    if (tokens.sumOf { it.surface.length } != text.length) return null
    val out = LinkedHashSet<Int>()
    var at = 0
    for ((i, t) in tokens.withIndex()) {
        if (i == 0 || !joins(t, tokens[i - 1])) out.add(at)
        at += t.surface.length
    }
    return out
}
