package lyrics.syllables

/**
 * Readings to set OVER the text, per piece, for every script that has one.
 *
 * Ported from `furigana`, `_ruby`, `kana_cut` and `ruby` in
 * `aligner/spicy_lyrics.py`. Furigana is the Japanese case; the same shape
 * carries pinyin over the hanzi it reads and Revised Romanization over a
 * Hangul block, so the column draws all three without knowing which script it
 * is looking at.
 */

internal val KANJI_RE = Regex("[㐀-䶿一-鿿]")

/** Small kana and the long mark, which belong to the character before them. */
private const val TRAILING_KANA =
    "っゃゅょぁぃぅぇぉゎー" +
    "ッャュョァィゥェォヮ"

/** One reading, and the characters it is set over. */
data class Ruby(val from: Int, val to: Int, val text: String)

/**
 * Nudge a split point in a KANA reading onto a mora boundary.
 *
 * `moraCut` works on romaji, where a mora ends on a vowel. In kana the rule is
 * the other way round: small kana and the long mark belong to the character in
 * front of them, so 直結 = ちょっけつ divides ちょっ / けつ and never ちょ / っけつ.
 */
internal fun kanaCut(read: String, cut: Int, low: Int): Int {
    var at = cut
    while (at in (low + 1) until read.length && read[at] in TRAILING_KANA) at++
    return at
}

/**
 * Strip the okurigana off a segment: which slice of it needs a reading.
 *
 * A reading is set over the kanji only -- 動き is furigana'd as うご above 動,
 * not うごき above both characters, because the き is already there to read. So
 * peel matching kana off each end and keep what is left.
 */
internal fun rubyCore(src: String, hira: String): Triple<Int, Int, String> {
    var i = 0
    while (i < src.length && i < hira.length && src[i] == hira[i] &&
           !KANJI_RE.matches(src[i].toString())) i++
    var j = 0
    while (j < src.length - i && j < hira.length - i &&
           src[src.length - 1 - j] == hira[hira.length - 1 - j] &&
           !KANJI_RE.matches(src[src.length - 1 - j].toString())) j++
    return Triple(i, src.length - j, hira.substring(i, hira.length - j))
}

/**
 * Kana readings for the kanji in each piece of a line.
 *
 * The whole line goes to the segmenter at once, for the same reason the
 * romanisation does: 明日 read character by character is "mei nichi", and only
 * in context is it あした.
 */
fun furigana(texts: List<String>): List<List<Ruby>> {
    val out = List(texts.size) { mutableListOf<Ruby>() }
    val joined = texts.joinToString("")
    if (joined.isBlank() || !KANJI_RE.containsMatchIn(joined)) return out
    val spans = mutableListOf<Pair<Int, Int>>()
    var n = 0
    for (t in texts) { spans.add(n to n + t.length); n += t.length }

    var pos = 0
    for (seg in segments(joined)) {
        val src = seg.src
        val hira = seg.kana.trim()
        val a = pos
        val b = pos + src.length
        pos = b
        if (src.isEmpty() || hira.isEmpty() || !KANJI_RE.containsMatchIn(src)) continue
        val (loIn, hiIn, read) = rubyCore(src, hira)
        if (read.isEmpty() || hiIn <= loIn) continue
        val lo = a + loIn
        val hi = a + hiIn
        val touched = spans.indices.filter { spans[it].first < hi && spans[it].second > lo }
        if (touched.isEmpty()) continue
        if (touched.size == 1) {
            val i = touched[0]
            out[i].add(Ruby(lo - spans[i].first, hi - spans[i].first, read))
            continue
        }
        // A reading spanning several pieces is shared out by how much of it
        // each piece covers, then nudged onto a mora boundary.
        val total = touched.sumOf { minOf(hi, spans[it].second) - maxOf(lo, spans[it].first) }
            .coerceAtLeast(1)
        var acc = 0
        var prev = 0
        for ((m, i) in touched.withIndex()) {
            acc += minOf(hi, spans[i].second) - maxOf(lo, spans[i].first)
            var cut = if (m == touched.size - 1) read.length
                      else Math.rint(read.length.toDouble() * acc / total).toInt()
            cut = kanaCut(read, cut.coerceIn(prev, read.length), prev)
            val part = read.substring(prev, cut)
            prev = cut
            if (part.isNotEmpty()) {
                val (x, y) = spans[i]
                out[i].add(Ruby(maxOf(lo, x) - x, minOf(hi, y) - x, part))
            }
        }
    }
    return out.map { it.toList() }
}

/**
 * The same, for every script a reading exists for.
 *
 * Read a RUN at a time, not a piece at a time, for the reason the romanisation
 * is: the pieces handed in here are whatever the wrapper laid out, which on a
 * syllable-timed lyric is one character each, and 적 and 인 read apart come out
 * "jeok in" where 적인 together is "jeo gin".
 *
 * Hangul is annotated whole-block: a block IS a syllable, so there is nothing
 * to line up inside it, and a reading over each one is what a reader who does
 * not have the alphabet actually needs.
 */
fun ruby(texts: List<String>, japanese: Boolean = false): List<List<Ruby>> {
    val out = MutableList(texts.size) { emptyList<Ruby>() }
    val kinds = texts.filter { it.isNotBlank() }.map { scriptWanted(it, japanese) }.toSet()
    if (kinds.all { it == "ja" || it.isEmpty() }) return furigana(texts)
    val ja = if ("ja" in kinds) furigana(texts) else null
    for ((kind, run) in runsOf(texts, japanese)) {
        if (kind == "ja") {
            for (i in run) out[i] = ja?.get(i) ?: emptyList()
            continue
        }
        if (kind != "zh" && kind != "ko") continue
        val joined = run.joinToString("") { texts[it] }
        val marks = if (kind == "ko") koSpans(joined)
            else pinyinPieces(joined).mapIndexedNotNull { k, r ->
                if (r.isNotEmpty() && k < joined.length &&
                    HAN_RE.matches(joined[k].toString())) Triple(k, k + 1, r) else null
            }
        var at = 0
        for (i in run) {
            val here = texts[i].length
            out[i] = marks.filter { it.first >= at && it.first < at + here }
                .map { Ruby(it.first - at, it.second - at, it.third) }
            at += here
        }
    }
    return out
}
