package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import lyrics.document.lineEnd
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * The documents reconciled into one.
 *
 * Ported from `_blend` in `aligner/lyric_sources.py`. Apple's lines on
 * somebody else's clock: the words, the line splits and the casing are the
 * base's, and the timing comes from whoever measured this recording. Pure
 * computation -- nothing here asks a server anything.
 */

/** Past this, two clocks are not the same clock and the vote drops one. */
const val BLEND_NEAR = 0.35

/** A gap after the line big enough that its own end is worth keeping. */
const val BLEND_TAIL = 0.35

/** Under this, two ends are the same end and neither is worth arguing over. */
const val BLEND_HOLD = 0.15

/** How far a donor has to move a line's start before it is credited for it. */
const val BLEND_LENT = 0.1

/**
 * Whose time sits further than [BLEND_FAR] from every other vote.
 *
 * A vote that disagrees with one neighbour but not the other is a rounding
 * difference; one that disagrees with all of them is a different clock, and
 * including it in a min() would drag the whole line to where nobody sang.
 */
internal fun outliers(votes: Map<String, Double>): Set<String> =
    votes.filterKeys { k ->
        votes.size > 1 && votes.all { (j, u) -> j == k || Math.abs(votes[k]!! - u) > BLEND_FAR }
    }.keys

/**
 * Where a line begins, given up to three opinions about it.
 *
 * The ones that are not too far out are believed, and the earliest of them
 * wins -- a line that lights slightly early reads as anticipation, one that
 * lights late reads as lag. Where all three survive and still disagree by more
 * than a rounding difference, the middle one wins instead: the earliest of
 * three that genuinely disagree is the most likely to be the odd one out.
 *
 * With everyone an outlier there is nothing to average, and the line sync gets
 * the line -- it is the one that came with the words.
 */
internal fun agree(starts: Map<String, Double>): Double {
    val gone = outliers(starts)
    var keep = starts.filterKeys { it !in gone }
    if (keep.isEmpty())
        keep = starts["base"]?.let { mapOf("base" to it) } ?: starts
    val vals = keep.values.sorted()
    if (vals.size >= 3 && vals.last() - vals.first() > BLEND_NEAR)
        return vals[vals.size / 2]
    return vals.first()
}

/**
 * The line's end: the soonest anyone measured.
 *
 * The caller has already carried every end onto the line's agreed start, so
 * what is compared here is how long each source says the line runs. All three
 * pad and none of them pad the same lines: Apple holds a line open to where it
 * should stop being displayed, QQ pushes its last stamp out towards the line
 * after, NetEase invents an end from the next line's start. Taking the latest
 * found whichever source had padded that line more.
 *
 * Nothing measured is lost, because the caller then pushes the end back out to
 * the last syllable it is actually going to draw.
 */
internal fun lastEnd(ends: List<Double?>): Double? =
    ends.filterNotNull().minOrNull()

/**
 * A document with the syllables nobody has timed yet left out.
 *
 * The parser keeps those -- a file being written carries its words long before
 * it carries their timings -- and the blender is not written for them: every
 * question it asks of a syllable is where it sits in time. They come off here,
 * once, rather than being guarded against at each of the thirty places
 * downstream that ask.
 */
internal fun stamped(doc: JsonObject?): JsonObject? {
    if (doc == null) return null
    val body = payload(doc)
    fun bare(g: JsonObject?): Boolean =
        g != null && (g["Syllables"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .any { it.numOrNull("StartTime") == null }
    fun parts(it: JsonObject): List<JsonObject?> {
        val bg = it["Background"]
        return listOf(it["Lead"] as? JsonObject) + when (bg) {
            is JsonArray -> bg.map { g -> g as? JsonObject }
            is JsonObject -> listOf(bg)
            else -> emptyList()
        }
    }
    val its = items(body)
    if (its.none { parts(it).any { g -> bare(g) } }) return doc
    fun kept(g: JsonObject): JsonObject =
        if (!bare(g)) g else g.edit("Syllables" to JsonArray(
            (g["Syllables"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .filter { it.numOrNull("StartTime") != null }))
    val out = its.map { row ->
        var it = row
        (it["Lead"] as? JsonObject)?.let { g -> it = it.edit("Lead" to kept(g)) }
        when (val bg = it["Background"]) {
            is JsonArray -> it = it.edit("Background" to JsonArray(
                bg.map { g -> (g as? JsonObject)?.let(::kept) ?: g }))
            is JsonObject -> it = it.edit("Background" to kept(bg))
            else -> {}
        }
        it
    }
    val key = if (body.textOf("Type") == "Static") "Lines" else "Content"
    return body.edit(key to JsonArray(out))
}

/** What to call the document the lines were taken from. */
fun wordsFrom(doc: JsonObject?): String = when (doc?.textOf("source")) {
    "aml" -> "Apple Music"
    "spt" -> "Spotify"
    else -> "Spicy Lyrics"
}

/**
 * The documents reconciled into one.
 *
 * [ne] is a third opinion on line starts. Nothing passes one any more; the
 * parameter stays because every "who moved this line" branch below is written
 * around having more than one opinion to weigh, and collapsing that to a
 * single voice would rewrite the reconciling rather than simplify it.
 */
fun blend(base: JsonObject?, words: String, qq: JsonObject?, ne: JsonObject?,
          origin: String = "spicy", whose: String = "QQ Music",
          spare: JsonObject? = null, spareName: String = ""): JsonObject? {
    val baseD = stamped(base)
    val qqD = stamped(qq)
    val neD = stamped(ne)
    val spareD = stamped(spare)
    val bit = items(payload(baseD))
    if (bit.isEmpty()) return null
    val baseHad = quality(payload(baseD))
    var qit: List<JsonObject> = if (qqD != null) items(payload(qqD)) else emptyList()
    val qorig = qit.size
    val apart = filedApart(qqD) + filedApart(spareD)
    val nit: List<JsonObject> = if (neD != null) items(payload(neD)) else emptyList()

    /**
     * Whether line i would actually come out with words on it.
     *
     * Having a pairing is not the same as having timings. A donor with only
     * line stamps pairs with everything and places nothing; and a pairing to
     * the wrong line relays nothing. So this asks the question the loop below
     * will ask, rather than the one the map answers.
     */
    fun worded(m: Map<Int, Int>?, its: List<JsonObject>, i: Int): Boolean {
        val j = m?.get(i) ?: return false
        val got = its.getOrNull(j) ?: return false
        val syls = leadSyls(got)
        return syls.isNotEmpty() &&
            relay(unaside(lineText(bit[i]), apart), syls, alike(got)) != null
    }

    /** How many of line i's words its pairing times, and how far from the base's own span they sit. */
    fun timed(m: Map<Int, Int>, its: List<JsonObject>, i: Int): Pair<Int, Double> {
        val got = m[i]?.let { its.getOrNull(it) }
        val syls = leadSyls(got)
        val lent = if (syls.isEmpty()) null else relay(unaside(lineText(bit[i]), apart), syls, alike(got))
        if (lent.isNullOrEmpty()) return 0 to Double.POSITIVE_INFINITY
        val bS = lineStart(bit[i]) ?: return lent.size to 0.0
        val far = Math.abs(lent[0].start - bS) +
            (lineEnd(bit[i])?.let { e -> Math.abs(lent.maxOf { it.end } - e) } ?: 0.0)
        return lent.size to far
    }

    val qpairs = if (qit.isNotEmpty()) (pair(bit, qit) ?: emptyMap()) else emptyMap()
    var qmap: MutableMap<Int, Int>? =
        if (qit.isNotEmpty()) timely(qpairs, bit, qit).toMutableMap() else null
    val astrayQ = qpairs.filterKeys { it !in (qmap ?: emptyMap()) }
    if (qit.isNotEmpty() && (qmap?.size ?: 0) < bit.size) {
        val cutAgain = onClock(bit, qit, qmap ?: emptyMap(), restream(bit, qit))
        if (cutAgain != null) {
            val map = (qmap ?: mutableMapOf()).toMutableMap()
            val extra = mutableListOf<JsonObject>()
            for ((i, got) in cutAgain.withIndex()) {
                if (got == null || worded(map, qit, i)) continue
                extra.add(got)
                map[i] = qit.size + extra.size - 1
            }
            qmap = map
            if (extra.isNotEmpty()) {
                val (owned, lines) = oneOwner(map, qit + extra, cutAgain, ::timed)
                qmap = owned
                qit = lines
            }
        }
    }
    val steady = wander(bit, qit, qmap ?: emptyMap())

    val borrowed = mutableSetOf<Int>()
    val rhythm = mutableSetOf<Int>()
    val dropped = mutableListOf<JsonObject>()
    val spareLines: List<JsonObject> =
        if (spareD != null) items(payload(spareD)) else emptyList()
    val holes = bit.indices.filter { !worded(qmap, qit, it) }
    val wrong = if (spareD != null) astray(bit, qit, qmap ?: emptyMap(), apart)
                else emptyMap()
    val want = holes + wrong.keys.sorted()
    if (spareD != null && want.isNotEmpty()) {
        var sit = spareLines.toList()
        val smap = if (sit.isNotEmpty())
            timely(pair(bit, sit) ?: emptyMap(), bit, sit).toMutableMap()
        else mutableMapOf()
        if (sit.isNotEmpty() && smap.size < bit.size) {
            for ((i, got) in (onClock(bit, sit, smap, restream(bit, sit)) ?: emptyList()).withIndex()) {
                if (i !in smap && got != null) { sit = sit + got; smap[i] = sit.size - 1 }
            }
        }
        val sdrift = drift(bit, sit, smap)
        val map = (qmap ?: mutableMapOf()).toMutableMap()
        val extra = mutableListOf<JsonObject>()
        for (i in want) {
            if (!worded(smap, sit, i)) continue
            if (i in wrong) {
                val theirs = sdrift[i] to
                    guessed(unaside(lineText(bit[i]), apart),
                            sit[smap[i]!!]["Lead"] as? JsonObject)
                if (!steadier(wrong[i]!!, theirs)) continue
                map[i]?.let { if (it < qit.size) dropped.add(qit[it]) }
            } else if (Math.abs(sdrift[i] ?: 0.0) > BLEND_STEADY) {
                rhythm.add(i)
            }
            extra.add(sit[smap[i]!!])
            map[i] = qit.size + extra.size - 1
            borrowed.add(i)
        }
        qmap = map
        if (extra.isNotEmpty()) qit = qit + extra
    }
    val nmap = if (nit.isNotEmpty()) timely(pair(bit, nit) ?: emptyMap(), bit, nit)
               else null
    val neEnds = neD != null && quality(neD) == "syllable"

    val used = mutableSetOf<String>()
    val spoken = Ids()
    for (k in (qmap ?: emptyMap()).values) if (k in qit.indices) spoken.add(qit[k])
    for (d in dropped) spoken.add(d)
    val slid = mutableMapOf<Int, Double>()
    val over = mutableMapOf<Int, Double>()
    val pool = mutableListOf<Aside>()
    for (item in qit.take(qorig) + spareLines) {
        val parts = listOf(item) + (item["Background"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
        for (part in parts) {
            val syls = syllablesOf(part)
            val (at, done) = groupSpan(part, syls)
            if (syls.isNotEmpty() && at != null)
                pool.add(Aside(part, at, done,
                               lineKey(lineText(buildJsonObject { put("Lead", part) })),
                               syls))
        }
    }

    val out = mutableListOf<MutableMap<String, JsonElement>>()
    val based = mutableListOf<Pair<Double?, Double?>>()
    for ((i, it) in bit.withIndex()) {
        val bS = lineStart(it)
        val bE = lineEnd(it)
        val bNxt = if (i + 1 < bit.size) lineStart(bit[i + 1]) else null
        val q = qmap?.get(i)?.let { j -> qit.getOrNull(j) }
        val n = nmap?.get(i)?.let { j -> nit.getOrNull(j) }
        val qS = q?.let { lineStart(it) }
        val qE = q?.let { lineEnd(it) }
        val nS = n?.let { lineStart(it) }

        val starts = linkedMapOf<String, Double>()
        bS?.let { starts["base"] = it }
        qS?.let { starts["qq"] = it }
        nS?.let { starts["ne"] = it }
        val new = LinkedHashMap<String, JsonElement>()
        for ((k, v) in it) if (k !in SHED) new[k] = v
        new["Text"] = JsonPrimitive(lineText(it))
        if (starts.isEmpty()) { out.add(new); based.add(bS to bE); continue }

        var start = agree(starts)
        val lent = leadSyls(q)
        if (i in rhythm) { bS?.let { start = it } }
        else if (qS != null && relay(lineText(it), lent) != null) start = qS
        for (who in listOf("qq", "ne")) {
            if (who !in starts) continue
            val rest = starts.filterKeys { it != who }
            // A line the spare lent is the spare's doing, not the lead's (the
            // desktop's `_blend`): credited to the lead, a three-way blend whose
            // lead lent no words passed for one that used both.
            if (rest.isEmpty() || Math.abs(agree(rest) - start) >= BLEND_LENT)
                used.add(if (who == "qq" && i in borrowed) "spare" else who)
        }

        val asides = peelBracket(new, pool, start, lineEnd(it), spoken).toMutableList()
        if (q != null) peelAside(new, q, qit, start, lineEnd(it))?.let { (aside, at) ->
            asides.add(aside)
            qit.getOrNull(at)?.let { spoken.add(it) }
        }
        val qby = if (qS != null) start - qS else 0.0
        val ourText = (new["Text"] as? JsonPrimitive)?.contentOrNull ?: ""
        var syls: List<JsonObject> =
            relay(ourText, leadSyls(q), alike(q))?.map { it.toJson() } ?: emptyList()
        var relayed = false
        if (syls.isNotEmpty()) {
            syls = syls.map { slide(it, qby) }
            // A rhythm borrowed from the spare that will not fit the room it
            // is going into is no rhythm: better bare than stretched.
            if (i in rhythm && !fits(syls, start, bNxt)) syls = emptyList()
            else { used.add(if (i in borrowed) "spare" else "qq"); relayed = true }
        } else {
            val own = leadSyls(it)
            if (own.isNotEmpty() && bS != null) syls = own.map { y -> slide(y, start - bS) }
            else if (nS != null) {
                val borrowedSyls = relay(ourText, leadSyls(n))
                if (borrowedSyls != null) {
                    syls = borrowedSyls.map { p -> slide(p.toJson(), start - nS) }
                    used.add("ne")
                }
            }
            if (syls.isEmpty() && i in astrayQ) {
                val loose = qit[astrayQ[i]!!]
                val got = relay(ourText, leadSyls(loose))
                val dS = lineStart(loose)
                if (got != null && dS != null) {
                    val moved = got.map { p -> slide(p.toJson(), start - dS) }
                    if (fits(moved, start, bNxt)) {
                        syls = moved
                        spoken.add(loose)
                        used.add("qq")
                    }
                }
            }
        }

        val nE = if (neEnds) n?.let { lineEnd(it) } else null
        val ends = linkedMapOf<String, Double>()
        for ((who, e, was) in listOf(Triple("base", bE, bS), Triple("qq", qE, qS),
                                     Triple("ne", nE, nS)))
            if (e != null && was != null) ends[who] = e + (start - was)
        var end = lastEnd(ends.values.toList())
        for (who in listOf("qq", "ne")) {
            // A donor that only ended the line sooner (the soonest end wins) is not
            // credited for it; one whose end is the only end there is, is.
            if (who in ends && ends.size == 1)
                used.add(if (who == "qq" && i in borrowed) "spare" else who)
        }
        if (syls.isNotEmpty()) {
            val lastSyl = syls.last().numOrNull("EndTime")
            if (lastSyl != null) end = if (end != null) maxOf(end!!, lastSyl) else lastSyl
        }
        if (end == null || end!! <= start)
            end = syls.lastOrNull()?.numOrNull("EndTime") ?: (start + 4.0)
        end = maxOf(end!!, start + 0.05)

        // The base's own end, carried onto the agreed start.
        val ownEnd = ends["base"]
        val sung = if (syls.isNotEmpty())
            (syls.dropLast(1).mapNotNull { it.numOrNull("EndTime") }.maxOrNull() ?: start)
        else start
        val lastStart = syls.lastOrNull()?.numOrNull("StartTime")
        val lastEndSyl = syls.lastOrNull()?.numOrNull("EndTime")
        if (ownEnd != null && bE != null && bNxt != null && bNxt - bE >= BLEND_TAIL &&
            end!! - ownEnd > BLEND_HOLD &&
            (syls.isEmpty() || (lastStart != null && ownEnd >= maxOf(sung, lastStart + 0.05)))) {
            end = maxOf(ownEnd, start + 0.05)
            if (syls.isNotEmpty() && lastEndSyl != null && lastEndSyl > end!!)
                syls = syls.dropLast(1) +
                    syls.last().edit("EndTime" to JsonPrimitive(end!!))
        } else if (ownEnd != null && bE != null && bNxt != null &&
                   bE > bNxt + BLEND_HOLD && ownEnd > end!! + BLEND_HOLD) {
            end = ownEnd
            if (syls.isNotEmpty()) syls = syls.dropLast(1) + syls.last().edit(
                "EndTime" to JsonPrimitive(maxOf(lastEndSyl ?: end!!, end!!)))
        }

        new["StartTime"] = JsonPrimitive(start)
        new["EndTime"] = JsonPrimitive(end!!)
        over[out.size] = if (bE != null && bNxt != null) maxOf(0.0, bE - bNxt) else 0.0
        // qby is only a measured offset where the donor's words placed this
        // line; otherwise it slid strays 5.4 s on LUV U NEED U's intro (desktop).
        slid[out.size] = if (relayed) qby else 0.0
        if (syls.isNotEmpty()) new["Lead"] = buildJsonObject {
            put("StartTime", start); put("EndTime", end!!)
            put("Syllables", JsonArray(syls))
        }
        var bg = (it["Background"] as? JsonArray).orEmpty()
            .mapNotNull { g -> g as? JsonObject }
        if (bS != null) bg = bg.map { g -> slide(g, start - bS) }
        // The asides are the donor's, on the donor's clock, and move with its
        // words, not with the base's line ("All We Needed"'s "(cold light)").
        bg = bg + asides.map { g -> slide(g, qby) }
        if (bg.isNotEmpty()) new["Background"] = JsonArray(bg)
        out.add(new)
        based.add(bS to bE)
    }

    val lines = out.map { JsonObject(it) }.toMutableList()
    inStep(lines, based)
    val rows: MutableList<MutableMap<String, JsonElement>> =
        lines.mapTo(mutableListOf()) { LinkedHashMap<String, JsonElement>(it) }

    // No line drawn past the start of the line after it, except by as much as
    // the base itself overlapped them.
    for (i in 0 until rows.size - 1) {
        val at = lineStart(JsonObject(rows[i + 1]))
        val mine = lineStart(JsonObject(rows[i]))
        val done = lineEnd(JsonObject(rows[i]))
        if (at == null || mine == null || done == null) continue
        val room = at + (over[i] ?: 0.0)
        if (at <= mine || done <= room) continue
        val lead = rows[i]["Lead"] as? JsonObject
        var keep = maxOf(room, mine + 0.05)
        val syls = (lead?.get("Syllables") as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
        if (syls.isNotEmpty()) {
            syls.last().numOrNull("StartTime")?.let { keep = maxOf(keep, it + 0.05) }
            val lastE = syls.last().numOrNull("EndTime")
            if (lastE != null && lastE > keep) rows[i]["Lead"] = lead!!.edit(
                "EndTime" to JsonPrimitive(keep),
                "Syllables" to JsonArray(syls.dropLast(1) +
                    syls.last().edit("EndTime" to JsonPrimitive(keep))))
        }
        rows[i]["EndTime"] = JsonPrimitive(keep)
    }

    if (rows.isNotEmpty()) {
        for (donor in listOf(qit.take(qorig), nit, spareLines))
            if (donor.isNotEmpty()) placeDark(rows, donor, spoken)
        for (donor in listOf(qit.take(qorig), spareLines))
            if (donor.isNotEmpty()) liftStrays(rows, donor, spoken, slid)
    }
    if (rows.isEmpty()) return null

    val finished = rows.map { JsonObject(it) }
    val worded = finished.count { leadSyls(it).isNotEmpty() }
    val typed = when {
        worded >= WORDED_SHARE * finished.size -> "Syllable"
        finished.any { "StartTime" in it } -> "Line"
        else -> "Static"
    }
    var doc = payload(baseD).edit(
        "Type" to null, "Content" to null, "Lines" to null, "_via" to null)
    doc = doc.edit("Type" to JsonPrimitive(typed),
                   (if (typed == "Static") "Lines" else "Content")
                       to JsonArray(finished))
    if (writersOf(doc).isEmpty()) {
        val writers = writersOf(neD).ifEmpty { writersOf(qqD) }
        if (writers.isNotEmpty())
            doc = doc.edit("SongWriters" to JsonArray(writers.map { JsonPrimitive(it) }))
    }
    doc = unlump(doc) ?: doc
    if (steady != null && ("qq" in used || "spare" in used))
        doc = doc.edit("_steady" to JsonPrimitive(pyRound(steady, 4)))
    val parts = listOf(whose to "qq", spareName to "spare", "NetEase" to "ne")
        .filter { (name, key) -> key in used && name.isNotEmpty() }
        .map { it.first }
    doc = if (parts.isNotEmpty()) {
        val credited = doc.edit("_via" to JsonPrimitive((listOf(words) + parts).joinToString(" + ")))
        if (baseHad != "syllable") credited.edit("_lifted" to JsonPrimitive(true))
        else credited
    } else {
        val alone = doc.edit("_alone" to JsonPrimitive(origin))
        if (origin == "apple") alone.edit("_via" to JsonPrimitive("apple"))
        else alone.edit("_via" to null)
    }
    return doc
}

/** Fields the reconciled line builds fresh rather than carries over. */
private val SHED = setOf("StartTime", "EndTime", "Lead", "Background")
