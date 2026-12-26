package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * Which line of one document answers for which line of another.
 *
 * Ported from `aligner/lyric_sources.py`. This is the floor the whole blend
 * engine stands on: two sources spell a song differently, split their lines
 * differently and mistype it differently, and none of that means they are
 * about different recordings -- but a donor that really IS about a different
 * recording has to be caught here, because every timing it offers afterwards
 * is noise.
 */

/** How much of the shorter document has to match for it to be this song. */
const val BLEND_SAME = 0.55

/** How far a pair may sit off its neighbours' offset before it is disbelieved. */
const val BLEND_JUMP = 0.75

private const val LIKE_LEN = 0.65
private const val FRAGMENT = 0.95

private const val COHERE_MIN = 8
private const val COHERE_TOL = 0.5
private const val COHERE_SHARE = 0.9

/** A line reduced to the letters and digits in it, for comparing by text. */
fun lineKey(s: String?): String =
    (s ?: "").lowercase().filter { it.isLetterOrDigit() }

/**
 * Whether the shorter of two lines is a piece cut out of the longer.
 *
 * Length alone cannot tell a line rewritten at the head from a line that is
 * half of another. What separates them is whether what they share is
 * CONTIGUOUS: a chorus fragment sits inside the longer line in one piece,
 * where a rewritten line agrees in scattered runs.
 */
internal fun fragment(one: String, other: String): Boolean {
    val short = if (one.length <= other.length) one else other
    val long = if (one.length <= other.length) other else one
    if (short.isEmpty()) return false
    val block = SeqMatch(short.toList(), long.toList())
        .longestMatch(0, short.length, 0, long.length)
    return block.third >= FRAGMENT * short.length
}

/**
 * Whether two line sequences are the same song, given what matched.
 *
 * Measured against the SHORTER of the two, not against the base: what is being
 * asked is whether the donor is about this recording, and a donor that carries
 * fewer lines is not thereby a stranger.
 */
internal fun shared(a: List<String>, b: List<String>, pairs: Map<Int, Int>,
                    floor: Double = BLEND_SAME): Boolean {
    val real = minOf(a.count { it.isNotEmpty() }, b.count { it.isNotEmpty() })
    return real > 0 && pairs.size >= floor * real
}

/**
 * Line pairings the exact match missed, taken on similarity instead.
 *
 * Community transcriptions differ by a character constantly -- a capital I
 * typed as a lowercase L, a censored word, a dropped pronoun -- and those are
 * plainly the same line.
 *
 * Safe to be loose because the exact matches have already pinned the song
 * down: an unmatched line can only pair inside the window its matched
 * neighbours leave.
 *
 * Length is checked BEFORE similarity and does the real work. "Caught in the
 * middle" sits inside "Two faced, caught in the middle" and scores 0.8 similar
 * while being a different line sung a bar later; pairing them put a chorus
 * 1.4s out. A mistyped line is still the same length; a shorter line is a
 * shorter line.
 */
internal fun nearPairs(a: List<String>, b: List<String>, mate: Map<Int, Int>,
                       floor: Double = 0.75): Map<Int, Int> {
    val taken = mate.values.toMutableSet()
    val anchors = mate.keys.sorted()
    val out = linkedMapOf<Int, Int>()
    for ((i, key) in a.withIndex()) {
        if (i in mate || key.isEmpty()) continue
        val lo = anchors.filter { it < i }.maxOfOrNull { mate[it]!! } ?: -1
        val hi = anchors.filter { it > i }.minOfOrNull { mate[it]!! } ?: b.size
        var best: Int? = null
        var score = floor
        for (j in (lo + 1) until hi) {
            if (j in taken || b[j].isEmpty()) continue
            if (minOf(key.length, b[j].length) < LIKE_LEN * maxOf(key.length, b[j].length)) continue
            if (key.length != b[j].length && fragment(key, b[j])) continue
            val r = seqRatio(key, b[j])
            if (r > score) { best = j; score = r }
        }
        if (best != null) { out[i] = best; taken.add(best) }
    }
    return out
}

/**
 * base line index -> the other document's, by text, or null if these are not
 * one song.
 */
fun pair(base: List<JsonObject>, other: List<JsonObject>): Map<Int, Int>? {
    val a = base.map { lineKey(lineText(it)) }
    val b = other.map { lineKey(lineText(it)) }
    val pairs = linkedMapOf<Int, Int>()
    for ((i, j, n) in SeqMatch(a, b).matchingBlocks()) {
        for (k in 0 until n) if (a[i + k].isNotEmpty()) pairs[i + k] = j + k
    }
    if (!shared(a, b, pairs)) return null
    pairs.putAll(nearPairs(a, b, pairs))
    return pairs
}

/**
 * Pairs whose timing disagrees with their neighbours', dropped.
 *
 * Two copies of one song drift against each other slowly, so every genuine
 * pair in a stretch shares roughly one offset; a pair matched to the wrong
 * repeat sits a bar or two off it. Compared against the median of its
 * neighbours rather than a figure for the whole song, so a document that
 * really does drift is not punished for it.
 */
fun timely(pairs: Map<Int, Int>, bit: List<JsonObject>, dit: List<JsonObject>,
           tol: Double = BLEND_JUMP): Map<Int, Int> {
    if (pairs.isEmpty()) return pairs
    val delta = linkedMapOf<Int, Double>()
    for ((i, j) in pairs) {
        val s = lineStart(bit[i])
        val d = lineStart(dit[j])
        if (s != null && d != null) delta[i] = d - s
    }
    val keys = delta.keys.sorted()
    if (keys.size < 4) return pairs
    /** Each line's words, which time it is said, and how many times in all. */
    fun nth(items: List<JsonObject>): List<Triple<String, Int, Int>> {
        val seen = HashMap<String, Int>()
        val at = items.map { x -> lineKey(lineText(x)).let { k -> k to seen.merge(k, 1, Int::plus)!! } }
        return at.map { (k, n) -> Triple(k, n, seen.getValue(k)) }
    }
    val a = nth(bit)
    val b = nth(dit)
    val out = LinkedHashMap(pairs)
    for ((pos, i) in keys.withIndex()) {
        // The same time of as many: it cannot be the wrong repeat.
        if (a[i] == b[pairs.getValue(i)]) continue
        val near = keys.subList(maxOf(0, pos - 3), minOf(keys.size, pos + 4))
            .filter { it != i }.map { delta[it]!! }.sorted()
        if (near.isNotEmpty() && Math.abs(delta[i]!! - near[near.size / 2]) > tol) {
            out.remove(i)
        }
    }
    return out
}

/**
 * Whether the matched lines agree about where they are in the song.
 *
 * A wrong donor does not reach this test: against a different recording the
 * aligner finds a handful of stock lines at most, scattered anywhere.
 */
fun coherent(pairs: Map<Int, Int>, bit: List<JsonObject>, dit: List<JsonObject>): Boolean {
    val off = mutableListOf<Double>()
    for ((i, j) in pairs) {
        val s = lineStart(bit[i])
        val d = lineStart(dit[j])
        if (s != null && d != null) off.add(d - s)
    }
    if (off.size < COHERE_MIN) return false
    off.sort()
    val mid = off[off.size / 2]
    return off.count { Math.abs(it - mid) <= COHERE_TOL } >= COHERE_SHARE * off.size
}
