package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.lineStart
import lyrics.document.lineText
import lyrics.document.payload

/**
 * Telling another song's words apart, and the small checks a blend is held
 * to -- ported from `other_song`, `_word_pairs`, `_english_against`,
 * `_cjk_made`, `_reference`, `_starts_only`, `unblended` and `_both_used` in
 * the desktop's `lyric_sources.py` (see its 2026-10-22 wrong-song notes).
 */

private const val STRAY_SHARE = 0.2
private const val STRAY_MIN = 8
private const val STRAY_ENGLISH = 0.25
private val STRAY_ENGLISH_WORDS = ("the you i and my me your it is that in of we be im dont its on all this what with just love " +
    "know cant so but for when like can now oh baby wanna want never got gonna yeah").split(" ").toSet()
// Python's `[^\W_]+` is Unicode letters and digits, spelled out: Android's ICU regex does not take the JDK's Unicode-class flag.
private val STRAY_TOK = Regex("[\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]|[\\p{L}\\p{N}]+")

/** The sources a blend may take its lines from, best first -- the desktop's `BASE_FROM`. */
val BASE_FROM = listOf(Source.APPLE, Source.LRCLIB, Source.GENIUS)

private fun cjkWord(w: String) = w.length == 1 && w[0].code >= 0x3040

/** A document's consecutive word pairs (a CJK character is a word), and whether it is mostly CJK. */
private fun wordPairs(doc: JsonObject?): Pair<Set<Pair<String, String>>, Boolean> {
    val words = items(payload(doc)).flatMap { STRAY_TOK.findAll(lineText(it)).map { m -> m.value.lowercase() } }
    val cjk = words.count(::cjkWord)
    return (0 until maxOf(0, words.size - 1)).map { words[it] to words[it + 1] }.toSet() to (2 * cjk > words.size)
}

/** Whether a mostly-CJK answer's pairs [a] cannot be romaji of base [ref]: the base reads as English. */
private fun englishAgainst(a: Set<Pair<String, String>>, b: Set<Pair<String, String>>, ref: JsonObject): Boolean {
    val words = items(payload(ref)).flatMap { STRAY_TOK.findAll(lineText(it).lowercase()).map { m -> m.value } }
    if (words.count { it in STRAY_ENGLISH_WORDS } < STRAY_ENGLISH * words.size) return false
    val latin = a.filter { (x, y) -> !cjkWord(x) && !cjkWord(y) }.toSet()
    return latin.size < STRAY_MIN || (latin intersect b).size < STRAY_SHARE * latin.size
}

/**
 * Whether [doc] carries some other song's words than [ref]: under a fifth of
 * word pairs shared. Never on a few words; across scripts only where [ref] is
 * [native] (Spicy's lines, which are never romaji).
 */
fun otherSong(doc: JsonObject?, ref: JsonObject?, native: Boolean = false): Boolean {
    if (doc == null || ref == null) return false
    val (a, aCjk) = wordPairs(doc)
    val (b, bCjk) = wordPairs(ref)
    val least = minOf(a.size, b.size)
    if (least < STRAY_MIN || (a intersect b).size >= STRAY_SHARE * least) return false
    if (native || aCjk == bCjk) return true
    return aCjk && englishAgainst(a, b, ref)
}

/** What a blend fell back to, if it handed over one source's document whole. */
private fun aloneOf(doc: JsonObject?): String =
    listOf(doc, payload(doc)).firstNotNullOfOrNull { (it?.get("_alone") as? JsonPrimitive)?.contentOrNull?.ifEmpty { null } } ?: ""

/** Whether an answer's words are QQ's, Kugou's, Kuwo's or NetEase's own. */
fun cjkMade(name: String, doc: JsonObject?): Boolean = name in CJK_MAKERS || aloneOf(doc) in CJK_MAKERS

/** The lines a CJK maker's answer is checked against: Spicy's, else a base's. */
fun reference(docs: Map<Source, JsonObject?>): JsonObject? {
    docs[Source.SPICY]?.takeIf { items(payload(it)).isNotEmpty() }?.let { return it }
    return BASE_FROM.firstNotNullOfOrNull { s -> docs[s]?.takeIf { items(payload(it)).isNotEmpty() } }
}

/** Whether a blend came back as nothing but its base's own lines. */
fun unblended(doc: JsonObject?): Boolean {
    val alone = aloneOf(doc)
    return alone.isNotEmpty() && (alone in setOf("bini", "lrclib", "genius", "spicy", "apple"))
}

/** Whether a three-way blend's words came from both donors; with one it is the two-way blend under the wrong name. */
fun bothUsed(doc: JsonObject?, vararg names: String): Boolean {
    val via = listOf(payload(doc), doc).firstNotNullOfOrNull { (it?.get("_via") as? JsonPrimitive)?.contentOrNull?.ifEmpty { null } } ?: ""
    val parts = via.split(" + ")
    return names.all { it in parts }
}

/**
 * lrc.red's model sync as Apple's lines and their starts, ended as LRC is:
 * the model's ends run well off; its line starts and Apple's words are good.
 */
fun startsOnly(doc: JsonObject?): JsonObject? {
    if (doc == null) return null
    val p = payload(doc)
    val rows = items(p).mapNotNull { it -> lineStart(it)?.let { t -> lineText(it).takeIf { x -> x.isNotEmpty() }?.let { x -> t to x } } }
        .sortedWith(compareBy<Pair<Double, String>>({ it.first }, { it.second }))
    if (rows.isEmpty()) return null
    val out = rows.mapIndexed { i, (t, x) ->
        val next = rows.getOrNull(i + 1)?.first
        buildJsonObject {
            put("Text", x); put("StartTime", t)
            put("EndTime", if (next != null) minOf(next, t + 10.0) else t + 6.0)
        }
    }
    val rest = p.filterKeys { it !in setOf("Type", "Content", "Lines", "_by_model") }
    return JsonObject(rest + mapOf("Type" to JsonPrimitive("Line"), "Content" to JsonArray(out)))
}
