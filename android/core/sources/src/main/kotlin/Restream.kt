package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import lyrics.document.lineText

/**
 * Reading a donor as what it really is -- one stream of timed syllables.
 *
 * Ported from `_restream` in `aligner/lyric_sources.py`. Two sources can spell
 * a song identically and still pair badly, because where a line ENDS is an
 * editorial decision and they make it differently: one writes two lines where
 * the other writes one, or splits a couplet after a word instead of before it.
 * Matched line by line that reads as a song disagreeing with itself.
 *
 * So the donor's line breaks are thrown away and its syllables are cut again
 * at the base's own line ends. The alignment is over the letters of the whole
 * song, which makes a line break just another thing the two sides may disagree
 * about, and one that no longer matters.
 */

private val BRACKETED = Regex("\\s*[(\uff08\\[\u3010]([^)\uff09\\]\u3011]{1,60})[)\uff09\\]\u3011]")

/**
 * Whether two shouts are the same shout, however many times it is written.
 *
 * Containment alone is not enough for anything but a line already known to be
 * an ad-lib, so what is left of the longer one once the shorter is taken out
 * has to be next to nothing.
 */
internal fun kin(one: String, two: String): Boolean {
    if (one.isEmpty() || two.isEmpty()) return false
    val small = if (one.length <= two.length) one else two
    val big = if (one.length <= two.length) two else one
    return small in big && big.replace(small, "").length <= 0.2 * big.length
}

/**
 * The ad-libs a donor keeps out of its own line stream, by their words.
 *
 * A source that marks its backing vocals properly puts them in a group of
 * their own, beside the line rather than inside it. Their letters are
 * therefore not in the stream, and a base that writes the same ad-lib INSIDE
 * its line has letters with nothing to match against.
 */
fun filedApart(doc: JsonObject?): Set<String> {
    val got = mutableSetOf<String>()
    for (it in items(payload(doc))) {
        for (g in (it["Background"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()) {
            val syls = (g["Syllables"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: continue
            got.add(lineKey(syllablesText(syls)))
        }
    }
    got.remove("")
    return got
}

/** The words a run of syllables spells, for the callers that hold a list. */
internal fun syllablesText(syls: List<JsonObject>): String =
    lyrics.document.syllablesText(JsonArray(syls))

/**
 * A line without the ad-libs the donor files apart from its own words.
 *
 * ONLY those. A bracket the donor writes into its line like everybody else is
 * in the stream and has to stay here too, or the line loses the letters that
 * were going to fetch its timing.
 */
fun unaside(text: String, apart: Set<String>): String {
    if (apart.isEmpty()) return text
    return BRACKETED.replace(text) { m ->
        val key = lineKey(m.groupValues[1])
        if (key.isNotEmpty() && apart.any { kin(key, it) }) "" else m.value
    }
}

/**
 * The donor's syllables re-cut where the BASE breaks its lines.
 *
 * Spans are forced apart afterwards so no syllable lands in two lines: a letter
 * that matches in both places would otherwise time a word twice.
 */
fun restream(base: List<JsonObject>, donor: List<JsonObject>,
             floor: Double = 0.80): List<JsonObject?>? {
    val syls = donor.flatMap { it ->
        ((it["Lead"] as? JsonObject)?.get("Syllables") as? JsonArray)
            ?.filterIsInstance<JsonObject>() ?: emptyList()
    }.filter { (it["StartTime"] as? JsonPrimitive)?.doubleOrNull != null }
    if (syls.isEmpty() || base.isEmpty()) return null

    val apart = filedApart(buildJsonObject { put("Content", JsonArray(donor)) })

    val theirs = StringBuilder()
    val owner = mutableListOf<Int>()
    for ((i, y) in syls.withIndex()) {
        val k = lineKey(y.textOf("Text"))
        theirs.append(k)
        repeat(k.length) { owner.add(i) }
    }
    val ours = StringBuilder()
    val lineOf = mutableListOf<Int>()
    for ((i, it) in base.withIndex()) {
        val k = lineKey(unaside(lineText(it), apart))
        ours.append(k)
        repeat(k.length) { lineOf.add(i) }
    }
    if (ours.isEmpty() || theirs.isEmpty()) return null

    val sm = SeqMatch(ours.toString().toList(), theirs.toString().toList())
    if (sm.quickRatio() < floor || sm.ratio() < floor) return null

    val span = HashMap<Int, IntArray>()
    for ((i, j, n) in sm.matchingBlocks()) {
        for (k in 0 until n) {
            val li = lineOf[i + k]
            val si = owner[j + k]
            val got = span[li]
            span[li] = if (got == null) intArrayOf(si, si)
                       else intArrayOf(minOf(got[0], si), maxOf(got[1], si))
        }
    }

    var seen = -1
    val out = mutableListOf<JsonObject?>()
    for (i in base.indices) {
        val got = span[i]
        if (got == null || got[1] <= seen) { out.add(null); continue }
        val lo = maxOf(got[0], seen + 1)
        val take = syls.subList(lo.coerceAtMost(syls.size), (got[1] + 1).coerceAtMost(syls.size))
        if (take.isEmpty()) { out.add(null); continue }
        seen = got[1]
        val start = take.first().numOf("StartTime")
        val end = take.maxOf { y ->
            (y["EndTime"] as? JsonPrimitive)?.doubleOrNull ?: y.numOf("StartTime")
        }
        out.add(buildJsonObject {
            put("Text", syllablesText(take))
            put("_recut", true)
            put("StartTime", start); put("EndTime", end)
            put("Lead", buildJsonObject {
                put("Syllables", JsonArray(take))
                put("StartTime", start); put("EndTime", end)
            })
        })
    }
    return if (out.any { it != null }) out else null
}

/** How alike a line and the syllables offered for it have to be. */
fun alike(got: JsonObject?): Double =
    if (got?.get("_recut") != null) RECUT_LIKE else RELAY_LIKE

/**
 * The share of a line's words that would fill on an onset nobody measured.
 *
 * A donor that times three words of a nine-word line relays those three and
 * hangs everything after them off the last one; the unlump then shares that
 * single stamp among the six words left over, and they go past in a rush
 * somewhere the singing has already left. On screen it reads as the line coming
 * apart partway through, which is a different failure from a line landing in
 * the wrong place and invisible to any test that only looks at where it begins.
 *
 * Null where the donor has nothing to lay under this line at all: that is a
 * hole, and holes are already the second donor's business.
 */
fun guessed(text: String, group: JsonObject?): Double? {
    val syls = (group?.get("Syllables") as? JsonArray)?.filterIsInstance<JsonObject>()
        ?: return null
    if (syls.isEmpty()) return null
    val got = relay(text, syls) ?: return null
    if (got.isEmpty()) return null
    return got.count { it.guess }.toDouble() / got.size
}
