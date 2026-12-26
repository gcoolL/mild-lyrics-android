package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import lyrics.document.lineEnd
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * Lines the two sides cut in different places, and repeats put on the wrong
 * one of themselves.
 *
 * Ported from `_retime` and `_regroup` in `aligner/lyric_sources.py`. Both are
 * the same problem seen from two ends: pairing one line with one line cannot
 * describe a line the donor writes as two, and aligning by text alone cannot
 * tell one chorus from the next.
 */

/** How alike a run has to read before it is one line written as several. */
const val REGROUP_LIKE = 0.88

/** The most lines either side may join into one. */
const val REGROUP_SPAN = 4

/** Alike enough to place on its own, where the clock cannot vouch for it. */
const val REGROUP_SURE = 0.97

/** How far off the interpolated clock such a line may still sit. */
const val REGROUP_FAR = 2.5

/**
 * Re-pair lines the aligner put on the wrong repeat of themselves.
 *
 * Aligning by text alone cannot tell one chorus from the next, and the aligner
 * reads the two sides in order, so it can only use each donor line once and
 * takes them in the order it meets them. Where the base sings a line more
 * times than the donor writes it, that pairs early repeats with late ones.
 * `timely` throws those out, correctly -- but a rejected pair simply became no
 * pair, and everything after the last surviving anchor fell back to
 * interpolated word timing.
 *
 * Exact text only, and a donor line only once: this runs after the decision
 * about whether the two documents are the same recording has already been
 * made, and must not be able to revisit it.
 */
fun retime(a: List<String>, b: List<String>, bit: List<JsonObject>,
           dit: List<JsonObject>, mate: Map<Int, Int>,
           tol: Double = BLEND_JUMP): Map<Int, Int> {
    val anchors = mate.entries.mapNotNull { (i, j) ->
        val s = lineStart(bit[i]) ?: return@mapNotNull null
        val d = lineStart(dit[j]) ?: return@mapNotNull null
        s to d
    }.sortedWith(compareBy({ it.first }, { it.second }))
    if (anchors.isEmpty()) return emptyMap()
    val where = linkedMapOf<String, MutableList<Int>>()
    for ((j, key) in b.withIndex())
        if (key.isNotEmpty()) where.getOrPut(key) { mutableListOf() }.add(j)
    val taken = mate.values.toMutableSet()
    val out = linkedMapOf<Int, Int>()
    for ((i, key) in a.withIndex()) {
        if (i in mate || key.isEmpty()) continue
        val s = lineStart(bit[i]) ?: continue
        val want = between(anchors, s)
        var best: Int? = null
        var gap = tol
        for (j in where[key] ?: emptyList()) {
            if (j in taken) continue
            val d = lineStart(dit[j]) ?: continue
            if (Math.abs(d - want) < gap) { best = j; gap = Math.abs(d - want) }
        }
        if (best != null) { out[i] = best; taken.add(best) }
    }
    return out
}

/** A line the regrouping managed to place: where it starts, ends, and says. */
data class Placed(val start: Double?, val end: Double, val syls: List<JsonObject>)

/**
 * Time the lines the two sides cut in different places.
 *
 * Everything up to here pairs one line with one line, so a line the donor
 * writes as two -- or two it writes as one -- has no counterpart and gets no
 * words, however plainly it is the same singing. Koven's "Gold" is 24 lines
 * against NetEase's 34, and after every other pass has run, EVERY line still
 * missing from it is one Apple writes whole and NetEase breaks in two.
 *
 * One of ours and several of theirs: their syllables are concatenated in order
 * and re-cut onto our line. Several of ours and one of theirs: their syllables
 * are shared out between our lines in proportion to how much of the text each
 * carries, and each share is re-cut onto its own line.
 */
fun regroup(a: List<String>, b: List<String>, bit: List<JsonObject>,
            dit: List<JsonObject>, mate: Map<Int, Int>): Map<Int, Placed> {
    val taken = mate.values.toMutableSet()
    val anchors = mate.keys.sorted()
    val clock = mate.entries.mapNotNull { (i, j) ->
        val s = lineStart(bit[i]) ?: return@mapNotNull null
        val d = lineStart(dit[j]) ?: return@mapNotNull null
        s to d
    }.sortedWith(compareBy({ it.first }, { it.second }))
    val out = linkedMapOf<Int, Placed>()
    val spoken = mutableSetOf<Int>()

    fun window(i: Int): Pair<Int, Int> {
        val lo = (anchors.filter { it < i }.mapNotNull { mate[it] }.maxOrNull() ?: -1) + 1
        val hi = anchors.filter { it > i }.mapNotNull { mate[it] }.minOrNull() ?: b.size
        return lo to hi
    }

    /**
     * Is donor line j where the matched lines say base line i should be?
     *
     * Against the interpolated clock rather than against zero, so a donor that
     * genuinely drifts against ours is not punished for it.
     */
    fun onTime(i: Int, j: Int): Boolean {
        if (clock.isEmpty()) return true
        val s = lineStart(bit[i]) ?: return true
        val d = lineStart(dit[j]) ?: return true
        return Math.abs(d - between(clock, s)) <= BLEND_JUMP
    }

    fun syllables(j: Int): List<JsonObject> = leadSyls(dit[j])

    for ((i, key) in a.withIndex()) {
        if (i in mate || i in spoken || key.isEmpty()) continue
        val (lo, hi) = window(i)

        // --- one of ours, a run of theirs ---------------------------------
        val cands = mutableListOf<Triple<Double, Int, Int>>()
        for (j in lo until minOf(hi + 1, b.size)) {
            if (j in taken || b[j].isEmpty()) continue
            val acc = StringBuilder()
            for (k in j until minOf(j + REGROUP_SPAN, b.size)) {
                if (k in taken || b[k].isEmpty()) break
                acc.append(b[k])
                if (acc.length > key.length * 1.4) break
                if (k == j) continue
                val r = seqRatio(key, acc.toString())
                if (r > REGROUP_LIKE) cands.add(Triple(r, j, k))
            }
        }
        var span: Pair<Int, Int>? = null
        // Python's sort is stable, so equal ratios keep the order they were
        // found in; sortedByDescending is stable here too.
        val ranked = cands.sortedByDescending { it.first }
        val agreed = ranked.filter { onTime(i, it.second) }
        if (agreed.isNotEmpty()) span = agreed[0].second to agreed[0].third
        else if (ranked.isNotEmpty()) {
            val s = lineStart(bit[i])
            val want = if (clock.isNotEmpty() && s != null) between(clock, s) else null
            val close = mutableListOf<Triple<Double, Int, Int>>()
            for (c in ranked) {
                if (c.first < REGROUP_SURE) continue
                val d = lineStart(dit[c.second])
                if (want == null || d == null) close.add(c)
                else if (Math.abs(d - want) <= REGROUP_FAR) close.add(c)
            }
            // One candidate and no choice to make, or none at all.
            if (close.size == 1) span = close[0].second to close[0].third
        }
        if (span != null) {
            val (j0, j1) = span
            val syls = (j0..j1).flatMap { syllables(it) }
            val cut = if (syls.isNotEmpty()) relay(lineText(bit[i]), syls) else null
            if (cut != null) {
                val start = lineStart(dit[j0])
                val end = dit[j1].numOrNull("EndTime") ?: cut.last().end
                out[i] = Placed(start, end, cut.map { it.toJson() })
                for (j in j0..j1) taken.add(j)
                spoken.add(i)
                continue
            }
        }

        // --- a run of ours, one of theirs ---------------------------------
        for (n in 2..REGROUP_SPAN) {
            if (i + n > a.size) break
            val run = (i until i + n).toList()
            if (run.any { it in mate || it in spoken || a[it].isEmpty() }) break
            val joined = run.joinToString("") { a[it] }
            var pick: Int? = null
            for (j in lo until minOf(hi + 1, b.size)) {
                if (j in taken || b[j].isEmpty() || !onTime(i, j)) continue
                if (seqRatio(joined, b[j]) >= REGROUP_LIKE) { pick = j; break }
            }
            val at = pick ?: continue
            val syls = syllables(at)
            if (syls.isEmpty()) continue
            val shares = mutableListOf<MutableList<JsonObject>>()
            var cut = 0
            for (x in run) {
                val want = a[x].length.toDouble() / joined.length
                val takeN = maxOf(1, pyRound(want * syls.size).toInt())
                shares.add(syls.subList(minOf(cut, syls.size),
                                        minOf(cut + takeN, syls.size)).toMutableList())
                cut += takeN
            }
            if (cut < syls.size) shares.last().addAll(syls.subList(cut, syls.size))
            val cuts = run.zip(shares).map { (x, s) ->
                if (s.isNotEmpty()) relay(lineText(bit[x]), s) else null
            }
            if (cuts.any { it == null }) continue
            for ((x, c) in run.zip(cuts)) {
                out[x] = Placed(c!!.first().start, c.last().end, c.map { it.toJson() })
                spoken.add(x)
            }
            taken.add(at)
            break
        }
    }
    return out
}


private val WHOLE_ASIDE = Regex("\\s*[(（\\[【]([^)）\\]】]{1,60})[)）\\]】]")

/**
 * Lines still bare after the pairing: the donor's stream cut at our breaks, as
 * the blends do (Hurricane's "And when you shoot"), and an echo we write as a
 * line of its own where the donor files it as a backing group ("(All I want)"
 * on Conro's All I Want).
 */
private fun lendRest(bit: List<JsonObject>, dit: List<JsonObject>, mate: Map<Int, Int>,
                     take: MutableMap<Int, Placed>) {
    fun JsonObject.at() = numOf("StartTime")
    fun JsonObject.till() = numOf("EndTime")
    fun next(i: Int) = bit.getOrNull(i + 1)?.let { lineStart(it) }
    val held = take.values.map { it.syls.first().at() to it.syls.last().till() }.toMutableList()
    fun ms(t: Double) = Math.round(t * 1000)

    /** Whether the relay kept to the donor's own onsets: the first two words on
     *  them, and under a quarter of the words cut out of another's. */
    fun sung(got: List<JsonObject>, lent: List<JsonObject>): Boolean {
        val at = lent.map { ms(it.at()) }.toSet()
        val new = got.map { ms(it.at()) !in at }
        return new.take(2).none { it } && new.count { it } < new.size / 4.0
    }
    fun taken(s: List<JsonObject>) = held.any { (a, e) -> minOf(e, s.last().till()) - maxOf(a, s.first().at()) > 0.05 }

    if (take.size < bit.size) {
        val cut = onClock(bit, dit, mate, restream(bit, dit) ?: List(bit.size) { null })
        for ((i, got) in (cut ?: emptyList()).withIndex()) {
            if (i in take || got == null) continue
            val free = leadSyls(got).filter { y -> held.none { (s, e) -> s <= y.at() && y.at() < e - 0.05 } }
            val syls = (if (free.isEmpty()) null else relay(lineText(bit[i]), free, RECUT_LIKE))
                ?.map { it.toJson() } ?: continue
            if (!sung(syls, free) || !fits(syls, lineStart(bit[i]), next(i)) || taken(syls)) continue
            take[i] = Placed(got.at(), got.till(), syls)
            held.add(syls.first().at() to syls.last().till())
        }
    }
    val clock = take.entries.mapNotNull { (i, p) -> lineStart(bit[i])?.let { s -> p.start?.let { s to it } } }
        .sortedWith(compareBy({ it.first }, { it.second }))
    if (clock.isEmpty()) return
    val groups = dit.flatMap { (it["Background"] as? JsonArray).orEmpty() }
        .mapNotNull { (it as? JsonObject)?.let(::syllablesOf) }.filter { it.isNotEmpty() }
    for ((i, it) in bit.withIndex()) {
        val bS = lineStart(it)
        if (i in take || bS == null || !WHOLE_ASIDE.matches(lineText(it))) continue
        val want = between(clock, bS)
        for (gs in groups) {
            if (want < gs.first().at() - BLEND_JUMP || want > gs.last().till()) continue
            val syls = relay(lineText(it), gs)?.map { y -> y.toJson() } ?: continue
            if (!sung(syls, gs) || !fits(syls, bS, next(i)) || taken(syls)) continue
            take[i] = Placed(syls.first().at(), syls.last().till(), syls)
            held.add(syls.first().at() to syls.last().till())
            break
        }
    }
}

/**
 * Lend a word-timed document's timings to a line-timed one's own lines.
 *
 * Ported from `graft_syllables` in `aligner/lyric_sources.py`. The base's
 * lyrics are the ones actually chosen for display -- its wording, its line
 * splits, its casing -- but where it only has line stamps it cannot say when
 * inside a line each word lands. A word-timed source can, without having to
 * supply the words as well.
 *
 * The whole result is put on the donor's clock, including the lines that did
 * not match: a line still timed by the base would sit against a different
 * reading of the song, and the seam is audible where they meet.
 */
fun graftSyllables(base: JsonObject?, donor: JsonObject?): JsonObject? {
    val bdoc = payload(base)
    val ddoc = payload(donor)
    if (quality(bdoc) != "line" || quality(ddoc) != "syllable") return null
    val bit = items(bdoc)
    val dit = items(ddoc)
    if (bit.isEmpty() || dit.isEmpty()) return null

    val a = bit.map { lineKey(lineText(it)) }
    val b = dit.map { lineKey(lineText(it)) }
    val pairs = linkedMapOf<Int, Int>()
    for ((i, j, n) in SeqMatch(a, b).matchingBlocks())
        for (k in 0 until n) if (a[i + k].isNotEmpty()) pairs[i + k] = j + k
    if (!(shared(a, b, pairs, floor = 0.6) || coherent(pairs, bit, dit))) return null

    val mate = linkedMapOf<Int, Int>()
    mate.putAll(pairs)
    mate.putAll(nearPairs(a, b, mate))
    val settled = timely(mate, bit, dit).toMutableMap()
    settled.putAll(retime(a, b, bit, dit, settled))

    val take = linkedMapOf<Int, Placed>()
    for ((i, it) in bit.withIndex()) {
        val d = settled[i]?.let { j -> dit.getOrNull(j) } ?: continue
        val lead = d["Lead"] as? JsonObject ?: continue
        val syls = (lead["Syllables"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            ?: emptyList()
        val cut = if (syls.isEmpty()) null else relay(lineText(it), syls)
        if (cut == null) continue
        take[i] = Placed(d.numOrNull("StartTime") ?: cut.first().start,
                         d.numOrNull("EndTime") ?: cut.last().end,
                         cut.map { it.toJson() })
    }
    for ((i, got) in regroup(a, b, bit, dit, settled)) take.putIfAbsent(i, got)
    lendRest(bit, dit, settled, take)
    if (take.isEmpty()) return null

    val anchors = take.entries.mapNotNull { (i, p) ->
        val s = lineStart(bit[i]) ?: return@mapNotNull null
        val d = p.start ?: return@mapNotNull null
        s to d
    }.sortedWith(compareBy({ it.first }, { it.second }))

    val out = mutableListOf<JsonObject>()
    var grafted = 0
    for ((i, it) in bit.withIndex()) {
        var new: JsonObject = it
        var by: Double? = null
        val placed = take[i]
        if (placed != null) {
            var syls = placed.syls
            var end: Double? = placed.end
            val start = placed.start
            val own = it.numOrNull("EndTime")
            val bE = lineEnd(it)
            val bNxt = if (i + 1 < bit.size) lineStart(bit[i + 1]) else null
            val sung = syls.dropLast(1).mapNotNull { y -> y.numOrNull("EndTime") }
                .maxOrNull() ?: syls.first().numOrNull("StartTime") ?: 0.0
            val here = lineStart(it)
            val shift = if (here != null && start != null) start - here else 0.0
            val lastStart = syls.last().numOrNull("StartTime")
            if (own != null && bE != null && bNxt != null && bNxt - bE >= BLEND_TAIL &&
                end != null && end - (bE + shift) > BLEND_HOLD &&
                lastStart != null && (bE + shift) >= maxOf(sung, lastStart + 0.05)) {
                end = bE + shift
                val lastEnd = syls.last().numOrNull("EndTime")
                if (lastEnd != null && lastEnd > end)
                    syls = syls.dropLast(1) +
                        syls.last().edit("EndTime" to JsonPrimitive(end))
            }
            val made = LinkedHashMap<String, JsonElement>(new)
            for ((attr, v) in listOf("StartTime" to start, "EndTime" to end)) {
                if (v == null) continue
                if (by == null) new.numOrNull(attr)?.let { by = v - it }
                made[attr] = JsonPrimitive(v)
            }
            made["Lead"] = buildJsonObject {
                put("Syllables", JsonArray(syls))
                put("StartTime", syls.first().numOrNull("StartTime"))
                put("EndTime", syls.last().numOrNull("EndTime"))
            }
            new = JsonObject(made)
            grafted++
        } else {
            val here = lineStart(it)
            val there = settled[i]?.let { j -> lineStart(dit[j]) }
            by = if (here != null && there != null) there - here
                 else if (here != null) between(anchors, here) - here
                 else 0.0
            new = slide(JsonObject(LinkedHashMap(new).also { it.remove("Lead") }), by!!)
        }
        (new["Background"] as? JsonArray)?.let { bg ->
            new = new.edit("Background" to JsonArray(
                bg.mapNotNull { g -> g as? JsonObject }.map { g -> slide(g, by ?: 0.0) }))
        }
        out.add(new)
    }
    if (grafted == 0) return null

    return bdoc.edit("Type" to null, "Content" to null, "Lines" to null)
        .edit("Type" to JsonPrimitive("Syllable"),
              "Content" to JsonArray(out),
              "_timing" to JsonPrimitive("netease"),
              "_lifted" to JsonPrimitive(true))
}
