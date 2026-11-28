package lyrics.syllables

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
        if (i > low && i < rom.length && rom[i - 1].lowercaseChar() in "aeioun") return i
    }
    return cut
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

        val total = touched.sumOf { minOf(b, spans[it].second) - maxOf(a, spans[it].first) }
            .coerceAtLeast(1)
        var acc = 0
        var prev = 0
        for ((j, i) in touched.withIndex()) {
            acc += minOf(b, spans[i].second) - maxOf(a, spans[i].first)
            var cut = if (j == touched.size - 1) rom.length
                      else Math.rint(rom.length.toDouble() * acc / total).toInt()
            cut = moraCut(rom, cut, prev)
            out[i] += rom.substring(prev, cut)
            prev = cut
        }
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
