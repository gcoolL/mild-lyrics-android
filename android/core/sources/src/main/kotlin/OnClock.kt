package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineEnd
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * A re-cut donor held to the donor's own clock.
 *
 * Ported from `_steady_run`, `_on_clock` and `_one_owner` in
 * `lyric_sources.py`. The letters of a whole song line up well enough to cut a
 * donor's stream at our breaks, but a line sung twice can slip onto its other
 * time, and two lines can end up holding the same syllables.
 */

/** How far one kept line's donor offset may sit from the last one's. */
private const val CLOCK_STEP = 1.5

/** How much of our line's letters the syllables found near it have to hold. */
private const val NEAR_LIKE = 0.6

/** The share of lines that has to keep one clock before the clock is believed. */
private const val CLOCK_SHARE = 0.7

/** How much further from the base line a re-cut may sit and still beat a pairing that shares its syllables. */
private const val OWNER_SLACK = 0.5

/** The longest run of lines, in order, whose offsets move by [CLOCK_STEP] at most. */
private fun steadyRun(off: Map<Int, Double>): Set<Int> {
    val ks = off.keys.sorted()
    if (ks.isEmpty()) return emptySet()
    val best = IntArray(ks.size) { 1 }
    val prev = IntArray(ks.size) { -1 }
    for (a in ks.indices) for (b in a - 1 downTo 0)
        if (Math.abs(off.getValue(ks[a]) - off.getValue(ks[b])) <= CLOCK_STEP && best[b] + 1 > best[a]) {
            best[a] = best[b] + 1; prev[a] = b
        }
    var at = ks.indices.maxByOrNull { best[it] }!!
    val run = HashSet<Int>()
    while (at >= 0) { run.add(ks[at]); at = prev[at] }
    return run
}

/** The donor's syllables [take] as a line of our own, marked as re-cut. */
internal fun recutLine(take: List<JsonObject>): JsonObject {
    val start = take.first().numOf("StartTime")
    val end = take.maxOf { y -> y.numOrNull("EndTime")?.takeIf { it != 0.0 } ?: y.numOf("StartTime") }
    return buildJsonObject {
        put("Text", syllablesText(take)); put("_recut", true)
        put("StartTime", start); put("EndTime", end)
        put("Lead", buildJsonObject {
            put("Syllables", JsonArray(take)); put("StartTime", start); put("EndTime", end)
        })
    }
}

/**
 * [recut] without the repeated lines it slipped off the donor's clock, those
 * re-cut again from the syllables near where that clock puts them.
 */
internal fun onClock(bit: List<JsonObject>, dit: List<JsonObject>, pairs: Map<Int, Int>,
                     recut: List<JsonObject?>?): List<JsonObject?>? {
    if (recut.isNullOrEmpty()) return recut
    val off = HashMap<Int, Double>()
    for ((i, j) in pairs) {
        val s = lineStart(bit[i]) ?: continue
        val d = dit.getOrNull(j)?.let { lineStart(it) } ?: continue
        off[i] = d - s
    }
    for ((i, got) in recut.withIndex()) {
        val s = bit.getOrNull(i)?.let { lineStart(it) }
        if (got != null && i !in pairs && s != null) off[i] = got.numOf("StartTime") - s
    }
    val keep = steadyRun(off)
    if (keep.size < CLOCK_SHARE * off.size) return recut
    val keys = bit.map { lineKey(lineText(it)) }
    val said = keys.groupingBy { it }.eachCount()
    fun twice(i: Int) = said.getValue(keys[i]) > 1
    val out = (recut + List(maxOf(0, bit.size - recut.size)) { null }).toMutableList()
    val astray = off.keys.filter { it !in pairs && it !in keep }.toSet()
    val apart = filedApart(buildJsonObject { put("Content", JsonArray(dit)) })
    fun next(i: Int) = bit.getOrNull(i + 1)?.let { lineStart(it) }
    val unsure = LinkedHashMap<Int, JsonObject>()
    for (i in off.keys.sorted()) {
        if (i in pairs) continue
        val was = out[i] ?: continue
        val mine = leadSyls(was)
        val unlike = relay(unaside(lineText(bit[i]), apart), mine, RECUT_LIKE) == null ||
            !fits(mine, lineStart(bit[i]), next(i))
        // A lone outlier said once is the base's stamp wobbling, not a slip.
        val lone = !twice(i) && i - 1 !in astray && i + 1 !in astray
        if (i in astray && !lone) { out[i] = null; off.remove(i) }
        else if (unlike) { unsure[i] = was; out[i] = null; off.remove(i) }
    }
    val syls = dit.flatMap { leadSyls(it) }.filter { it.numOrNull("StartTime") != null }
    val owned = Ids()
    for (j in pairs.values) dit.getOrNull(j)?.let { leadSyls(it).forEach { y -> owned.add(y) } }
    for (x in out) if (x != null) leadSyls(x).forEach { owned.add(it) }
    val kept = off.keys.sorted()
    for (i in bit.indices) {
        val bS = lineStart(bit[i])
        if (i in pairs || out[i] != null || bS == null) continue
        val near = kept.sortedBy { Math.abs(it - i) }.take(6)
        if (near.isEmpty()) continue
        val o = near.map { off.getValue(it) }.sorted()[near.size / 2]
        val nxt = next(i)
        val bE = lineEnd(bit[i]) ?: nxt ?: (bS + 6.0)
        val cand = syls.filter { y ->
            y.numOf("StartTime") in (bS + o - BLEND_JUMP)..(bE + o + BLEND_JUMP) && y !in owned
        }
        val ours = lineKey(unaside(lineText(bit[i]), apart)).ifEmpty { keys[i] }
        val theirs = StringBuilder()
        val owner = ArrayList<Int>()
        for ((k, y) in cand.withIndex()) {
            val t = lineKey(y.textOf("Text"))
            theirs.append(t)
            repeat(t.length) { owner.add(k) }
        }
        if (ours.isEmpty() || owner.isEmpty()) continue
        val blocks = SeqMatch(ours.toList(), theirs.toList()).matchingBlocks().filter { it.third > 0 }
        // The line's opening has to be found, bar a short lead-in ("Ohhh").
        if (blocks.isEmpty() || blocks.sumOf { it.third } < NEAR_LIKE * ours.length ||
            blocks[0].first > maxOf(2, ours.length / 4)) continue
        val span = blocks.flatMap { (_, j, n) -> (0 until n).map { owner[j + it] } }
        val take = cand.subList(span.min(), span.max() + 1)
        if (Math.abs(take[0].numOf("StartTime") - (bS + o)) > BLEND_JUMP ||
            !fits(take, bS + o, nxt?.plus(o))) continue
        val got = take.joinToString("") { lineKey(it.textOf("Text")) }
        if (seqRatio(ours, got) < RELAY_LIKE) continue
        take.forEach { owned.add(it) }
        out[i] = recutLine(take)
    }
    // A re-cut that only failed the relay stays where nothing better was found.
    for ((i, was) in unsure)
        if (out[i] == null && leadSyls(was).none { it in owned }) out[i] = was
    return if (out.any { it != null }) out else null
}

/**
 * Paired lines whose donor syllables a re-cut line already took, re-cut too,
 * so no syllable times two lines (LUV U NEED U's "I do") -- where the re-cut
 * times as many words and sits about as near the base. [timed] is (how many of
 * a line's words its pairing times, how far from the base's own span).
 */
internal fun oneOwner(map: Map<Int, Int>, lines: List<JsonObject>, recut: List<JsonObject?>,
                      timed: (Map<Int, Int>, List<JsonObject>, Int) -> Pair<Int, Double>):
        Pair<MutableMap<Int, Int>, List<JsonObject>> {
    var qmap = LinkedHashMap(map)
    val qit = lines.toMutableList()
    fun again(k: Int) = (qit[k]["_recut"] as? JsonPrimitive)?.booleanOrNull == true
    while (true) {
        val taken = Ids()
        for (k in qmap.values) if (again(k)) leadSyls(qit[k]).forEach { taken.add(it) }
        var moved = false
        for ((i, k) in qmap.entries.map { it.key to it.value }.sortedBy { it.first }) {
            if (again(k)) continue
            val alt = recut.getOrNull(i) ?: continue
            if (leadSyls(qit[k]).none { it in taken }) continue
            val trial = LinkedHashMap(qmap).also { it[i] = qit.size }
            val (nNow, farNow) = timed(qmap, qit, i)
            val (nAlt, farAlt) = timed(trial, qit + alt, i)
            if (nNow == 0 || nAlt < nNow || farAlt > farNow + OWNER_SLACK) continue
            qit.add(alt)
            qmap = trial
            moved = true
            break
        }
        if (!moved) return qmap to qit
    }
}
