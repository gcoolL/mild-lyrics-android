package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineText

/**
 * Kugou/NetEase/QQ/Kuwo lines nobody sings, taken out -- the desktop's
 * `_furniture` (with `_translations`, `_squeezed` and `_script`): the
 * "title - artist" card at the top, credit runs at either edge, section
 * headers, and translations filed as lines of their own. A TME AI
 * transcription is all taken out: on instrumentals it hears "啦啦啦" and "The
 * yeah", and as word timing it outranked real lyrics.
 */

private val SECTION_HEAD = Regex(
    "^\\s*[\\[［【(（<]\\s*(?:verse|chorus|pre-?chorus|post-?chorus|bridge|intro" +
        "|outro|hook|drop|refrain|interlude|break(?:down)?|build-?up|instrumental" +
        "|solo|rap|skit|副歌|主歌|间奏|前奏|尾奏|桥段|说唱|念白)\\b[^\\]］】)）>]{0,40}" +
        "[\\]］】)）>]\\s*$" +
        "|^\\s*(?:verse|chorus|pre-?chorus|post-?chorus|bridge|intro|outro|hook" +
        "|refrain|interlude|副歌|主歌|间奏|前奏|尾奏)(?:\\s*\\d+)?\\s*[:：]?\\s*$",
    RegexOption.IGNORE_CASE)

private val EDGE_CREDIT = Regex(
    "^\\s*[一-鿿]{1,6}\\s*[:：]\\s*\\S|^\\s*(?:OP|SP|ISRC)\\s*[:：]" +
        // Kuwo's English credits: "Co-Producer：Name", "Vocals Produced by：Name".
        "|^\\s*\\p{L}[\\p{L}\\p{N}_&/'’.\\- ]{0,38}?\\s*：\\s*\\S|^.{0,40}\\bby\\s*[:：]" +
        "|^.{0,30}\\b(?:title|writer|publisher|lyrics?|composer|arranger|producer" +
        "|vocals?|programming|engineer|mix|master)\\s*[:：]" +
        "|未经.{0,24}许可|著作权|版权所有|版权声明|不得.{0,12}(?:翻唱|翻录|使用)" +
        "|TME享有|本歌曲|本作品",
    RegexOption.IGNORE_CASE)

private val MACHINE_MADE = Regex("TME\\s*AI|AI\\s*技术生成", RegexOption.IGNORE_CASE)
private const val EDGE_REACH = 8

private val SCRIPT_OF = listOf(
    "ko" to Regex("[가-힣ᄀ-ᇿ㄰-㆏]"),
    "ja" to Regex("[぀-ヿㇰ-ㇿｦ-ﾟ]"),
    "zh" to Regex("[㐀-䶿一-鿿豈-﫿]"),
    "latin" to Regex("\\p{L}"))
private val SUNG_UNIT = Regex("[가-힣ᄀ-ᇿ㄰-㆏぀-ヿㇰ-ㇿｦ-ﾟ㐀-䶿一-鿿豈-﫿]|[A-Za-zÀ-ɏ']+")
private const val SQUEEZED = 0.06
private val TITLE_TAG = Regex("\\s*[(（\\[【]([^)）\\]】]{1,60})[)）\\]】]")

/** The writing a line is in: ko, ja, zh, latin, or "" for none. */
private fun script(text: String): String = SCRIPT_OF.firstOrNull { it.second.containsMatchIn(text) }?.first ?: ""

private fun JsonObject.num(k: String): Double? = (this[k] as? JsonPrimitive)?.doubleOrNull

/**
 * Whether line [i] goes by faster than anybody sings, under [SQUEEZED] a
 * syllable -- or, line-timed, shares its stamp with the line before it.
 */
private fun squeezed(items: List<JsonObject>, i: Int): Boolean {
    val it = items[i]
    val syls = (((it["Lead"] as? JsonObject)?.get("Syllables")) as? JsonArray)?.filterIsInstance<JsonObject>()
        ?.filter { y -> y.num("StartTime") != null && y.num("EndTime") != null }.orEmpty()
    val at = it.num("StartTime")
    val span = when {
        syls.isNotEmpty() -> syls.maxOf { y -> y.num("EndTime")!! } - syls.minOf { y -> y.num("StartTime")!! }
        at != null -> {
            val was = if (i > 0) items[i - 1].num("StartTime") else null
            if (was != null && Math.abs(was - at) < 0.01) return true
            val later = items.drop(i + 1).mapNotNull { n -> n.num("StartTime")?.takeIf { s -> s > at } }
            val end = later.firstOrNull() ?: it.num("EndTime") ?: return false
            end - at
        }
        else -> return false
    }
    val n = maxOf(syls.size, SUNG_UNIT.findAll(lineText(it)).count())
    return n >= 2 && span / n < SQUEEZED
}

/** Indexes of translation lines filed between the sung ones, if this document has them. */
private fun translations(items: List<JsonObject>): Set<Int> {
    val said = items.map { script(lineText(it)) }
    val turns = (1 until items.size).filter { said[it].isNotEmpty() && said[it - 1].isNotEmpty() && said[it] != said[it - 1] }
    val fast = turns.filter { squeezed(items, it) }
    if (fast.size < 3) return emptySet()
    fun most(of: List<String>) = of.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key
    val into = most(fast.map { said[it] })
    val sung = most(fast.map { said[it - 1] })
    val pairs = turns.filter { said[it] == into && said[it - 1] == sung }.toSet()
    val hit = (pairs intersect fast.toSet()).size
    if (hit < 3 || hit * 4 < pairs.size) return emptySet()
    return pairs
}

fun furniture(items: List<JsonObject>, title: String, artist: String): List<JsonObject> {
    fun text(it: JsonObject) = lineText(it).trim()
    if (items.take(EDGE_REACH).any { MACHINE_MADE.containsMatchIn(text(it)) }) return emptyList()

    fun card(t: String): Boolean {
        for (name in setOf(title, TITLE_TAG.replace(title, "")))
            if (norm(t) == norm("$artist$name") || norm(t) == norm("$name$artist")) return true
        val cut = t.lastIndexOf(" - ")
        if (cut < 0) return false
        val head = t.substring(0, cut)
        val tail = t.substring(cut + 3)
        // An exact title stands without the byline: Kugou bills TK from
        // 凛として時雨 as "TK from 凛冽时雨", which no name rule ties to ours.
        return listOf(head to tail, tail to head).any { (a, b) ->
            who(b).isNotEmpty() && sameSong(a, title) && (sameArtist(b, artist).second || norm(a) == norm(title))
        }
    }
    fun credit(t: String) = neCredit(t) || EDGE_CREDIT.containsMatchIn(t)

    var kept = items.filter { !SECTION_HEAD.containsMatchIn(text(it)) }
    val dropped = translations(kept)
    kept = kept.filterIndexed { i, _ -> i !in dropped }
    var lo = 0
    while (lo < minOf(kept.size, EDGE_REACH) && (credit(text(kept[lo])) || (title.isNotEmpty() && card(text(kept[lo]))))) lo++
    var hi = kept.size
    while (hi > maxOf(lo, kept.size - EDGE_REACH) && credit(text(kept[hi - 1]))) hi--
    return kept.subList(lo, hi)
}
