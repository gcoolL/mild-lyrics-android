package lyrics.sources

import kotlinx.serialization.json.JsonObject

/**
 * Asking the sources, in order, until one of them knows the song.
 *
 * The desktop's `fallback` walks providers in the order the reader ranked
 * them, lets quality outrank that order, and files what each one did to the
 * network so a failure can be named. This is that walk, minus the blends --
 * which are their own engine and are not ported yet.
 *
 * Spicy Lyrics Community is absent by necessity (it is read out of a running
 * desktop Spotify) and LyricsPlus by choice. See tools/NOTES.md.
 */

/** A source, as the reader ranks it. */
enum class Source(val id: String, val label: String) {
    SPICY("spicy", "Spicy Lyrics"),
    APPLE("apple", "Apple Music"),
    AMLL("amll", "amll-ttml-db"),
    UNISON("unison", "Unison"),
    NETEASE("netease", "NetEase"),
    KUGOU("kugou", "Kugou"),
    QQ("qq", "QQ Music"),
    KUWO("kuwo", "Kuwo"),
    LRCRED("lrcred", "lrc.red model syncs"),
    LRCLIB("lrclib", "LRCLIB"),
    GENIUS("genius", "Genius"),
}

/** The order the desktop ships, with LyricsPlus (not in this build) left out. */
val DEFAULT_ORDER: List<Source> = listOf(
    Source.SPICY, Source.APPLE, Source.AMLL, Source.UNISON, Source.NETEASE,
    Source.KUGOU, Source.QQ, Source.KUWO, Source.LRCRED, Source.LRCLIB, Source.GENIUS)

/** What one source had to say. */
data class Answer(
    val source: Source,
    val doc: JsonObject?,
    val quality: String,
    val why: String = "",
    /** Seconds the source took; negative where it was not asked. */
    val secs: Double = -1.0,
)

/** What the walk settled on, and what everybody else said. */
data class Found(
    val doc: JsonObject?,
    val source: Source?,
    val tried: List<Answer>,
    val faults: Map<String, String>,
)

/**
 * The best document these sources have for this track.
 *
 * Quality outranks order, as it does on the desktop: a word-timed document
 * from a source ranked lower wins over a line-timed one ranked higher, because
 * the difference between them is what the reader is actually looking at. Among
 * equal qualities the reader's order decides.
 *
 * The walk stops early on a syllable-timed answer -- nothing below it can beat
 * that, and every further request is a request nobody needed.
 */
fun fetch(
    tid: String,
    meta: Track,
    http: Http,
    walk: Walk,
    store: Store = NoStore,
    order: List<Source> = DEFAULT_ORDER,
    token: String = "",
    isrc: String = "",
    people: Roster = OpenRoster,
    /** Ask everybody at once (the app); the goldens replay the desktop's one-at-a-time walk. */
    parallelWalk: Boolean = false,
    /**
     * The Spotify id for a song a non-Spotify player is playing, so Spicy
     * Lyrics can be asked about it too; null where it cannot be found.
     */
    spotifyId: ((Track) -> String?)? = null,
    /**
     * A Spotify id the reader typed for this song (Search by hand): Spicy
     * Lyrics and amll-ttml-db are asked by it, before any search.
     */
    spotifyHand: String? = null,
    /**
     * Told each time the parallel walk's best answer so far improves, the
     * moment it lands -- the desktop's `report`, which draws the first good
     * answer while slower sources are still out. Called on the caller's thread.
     */
    onBetter: ((JsonObject, Source) -> Unit)? = null,
): Found {
    val tried = mutableListOf<Answer>()
    var best: JsonObject? = null
    var from: Source? = null
    var bestAt = Double.MAX_VALUE
    val hand = spotifyHand?.trim()?.takeIf { spicyAsks(it) }

    fun ask(source: Source): JsonObject? = walk.asks(source.id) {
        runCatching {
            when (source) {
                // Asked by Spotify id: one typed by hand first; a song from
                // anywhere else is named by Spicy's own search (the desktop's
                // `_spotify_id`, Apple's names first), then by Spotify where
                // logged in.
                Source.SPICY -> {
                    val id = hand ?: if (spicyAsks(tid)) tid else {
                        val searched = runCatching { spicyIdFor(tid, meta, http, store) { m -> appleCard(m, http, store) } }
                            .onFailure { walk.notes["spicy"] = "search: ${it.message}" }.getOrNull()
                        searched ?: spotifyId?.invoke(meta)
                    }
                    if (id == null) { walk.notes.putIfAbsent("spicy", "no match in Spicy's search"); null }
                    else fromSpicyBest(id, http, walk, meta, store, key = tid).also { if (it == null) walk.notes["spicy"] = "none for $id" }
                }
                Source.APPLE -> fromApple(meta, http, store, isrc, walk)
                Source.AMLL -> fromAmll(hand ?: tid, meta, http, store)
                Source.UNISON -> fromUnison(meta, http, people)
                Source.NETEASE -> fromNetease(meta, http)
                Source.KUGOU -> fromKugou(meta, http)
                Source.QQ -> fromQq(meta, http)
                Source.KUWO -> fromKuwo(meta, http)
                Source.LRCRED -> fromLrcredModel(meta, http, store, isrc)
                Source.LRCLIB -> fromLrclib(meta, http)
                Source.GENIUS -> if (token.isEmpty()) null
                                 else fromGenius(token, meta, http)
            }
        }.getOrElse { e ->
            walk.blame(why(e, TIMEOUT), source.id)
            null
        }
    }

    // Everybody at once, as the desktop's `_gather` does: nine sources asked
    // one after another on a phone's connection was minutes, and a skipped
    // song waited behind all of it. The pick afterwards is the same as ever --
    // quality first, then the reader's order -- so asking in parallel changes
    // how long it takes and nothing about what is chosen.
    val asked = if (order.size <= 1 || !parallelWalk) order.map { if (walk.walking()) ask(it) else null }
    else gather(order, walk, people, ::ask, onBetter)

    val faults = walk.faultsNow()
    // Answers from QQ, Kugou, Kuwo or NetEase that carry another song's words
    // are dropped, checked against Spicy's lines or else the first base's --
    // the desktop's wrong-song guard in `fallback` (`_reference`, `other_song`).
    val ref = reference(order.zip(asked).toMap())
    val spicyRef = ref != null && ref === order.zip(asked).toMap()[Source.SPICY]
    for ((source, doc0) in order.zip(asked)) {
        val doc = doc0?.takeUnless { cjkMade(source.id, it) && otherSong(it, ref, native = spicyRef) }
        // A refused sync is dropped outright: not shown, not a blend's base,
        // and not counted when deciding whether anybody better has answered.
        val refused = doc != null && people.refuses(doc)
        val kept = if (refused) null else doc
        // Switched off in Syncs: kept (a blend may still borrow its clock), never chosen.
        val off = kept != null && syncRefused(source.id, kept)
        tried.add(Answer(source, kept, if (kept == null) "none" else quality(kept),
                         if (refused) "refused: made by someone on your skip list"
                         else if (off) "switched off in Syncs"
                         else if (doc0 != null && doc == null) "another song's words"
                         else faults[source.id] ?: walk.notes[source.id] ?: "",
                         walk.took[source.id] ?: -1.0))
        // A preferred maker wins a TIE in quality, never more; then the Syncs
        // order where one is set, else the reader's order of the sources.
        if (kept != null && !off) {
            val at = syncPlace(source.id, rankOf(kept), order.indexOf(source).toDouble())
            val better = rankOf(kept) > rankOf(best) || (rankOf(kept) == rankOf(best) && (
                (people.prefers(kept) && !people.prefers(best)) ||
                    (people.prefers(kept) == people.prefers(best) && at < bestAt)))
            if (better) {
                best = kept
                from = source
                bestAt = at
            }
        }
        if (!parallelWalk && syncsOrder.isEmpty() && rankOf(best) >= RANK["syllable"]!!) break
    }
    return Found(best, from, tried, walk.faultsNow())
}

/** The seven blends, by the donors each one borrows from -- the desktop's `BLENDS`. */
val BLENDS: Map<String, List<Source>> = linkedMapOf(
    "blend" to listOf(Source.QQ),
    "kublend" to listOf(Source.KUGOU),
    "neblend" to listOf(Source.NETEASE),
    "triblend" to listOf(Source.NETEASE, Source.QQ),
    "kutriblend" to listOf(Source.NETEASE, Source.KUGOU),
    // Kuwo's word timing under Apple's lines: mostly QQ's numbers, another door.
    "kwblend" to listOf(Source.KUWO),
    "kwtriblend" to listOf(Source.NETEASE, Source.KUWO),
)

/** What each blend calls the clock it borrowed. */
private val BLEND_NAME: Map<Source, Pair<String, String>> = mapOf(
    Source.QQ to ("QQ Music" to "qq"),
    Source.KUGOU to ("Kugou" to "kugou"),
    Source.NETEASE to ("NetEase" to "netease"),
    Source.KUWO to ("Kuwo" to "kuwo"),
)

/**
 * Where a blend sits, read off the reader's ranking of its donors.
 *
 * There is no second list to keep in step. A blend is Apple's lines with
 * somebody else's clock under them, and "somebody else" is a source already
 * standing in an order the reader wrote.
 *
 * The TIMING donor decides, not the best-ranked of all of them: keying on the
 * best instead would hand a reader who ranked QQ Music first a NetEase-timed
 * document, on the strength of the QQ that only fills its gaps. A blend
 * carrying a filler goes ahead of the same blend without one -- it can only
 * cover more of the song -- and the filler breaks what is left of the tie.
 */
fun blendRank(order: List<Source>, name: String): Triple<Int, Int, List<Int>> {
    val uses = BLENDS[name]!!.map { order.indexOf(it).takeIf { at -> at >= 0 } ?: order.size }
    return Triple(uses[0], -uses.size, uses.drop(1))
}

/** Every blend, in the order that ranking puts them in. */
fun blendOrder(order: List<Source>): List<String> =
    BLENDS.keys.sortedWith(Comparator { a, b ->
        val x = blendRank(order, a)
        val y = blendRank(order, b)
        if (x.first != y.first) return@Comparator x.first - y.first
        if (x.second != y.second) return@Comparator x.second - y.second
        for (i in 0 until minOf(x.third.size, y.third.size))
            if (x.third[i] != y.third[i]) return@Comparator x.third[i] - y.third[i]
        x.third.size - y.third.size
    })

/**
 * The walk's answer, with the blends weighed against it.
 *
 * A blend is Apple's lines on somebody else's clock, built out of what the
 * walk collected, without going back to the network.
 *
 * A blend goes immediately above the highest-ranked source it borrows from
 * (the desktop's `provider_order`): above all of its donors, because it is
 * those donors' clock plus something they have not got; below everything
 * that is not one of them, because a document built out of two sources
 * cannot claim a place in front of a third that lent it nothing. So a
 * word-timed answer from one of its donors (or anything ranked below them)
 * still gives way to it -- the walk being word-timed already is no reason to
 * stop, which is what kept every blend off the phone.
 */
fun withBlends(found: Found, order: List<Source> = DEFAULT_ORDER,
               /** Which blends the reader has left switched on, by key. */
               allowed: (String) -> Boolean = { true },
               /** Whose lines may be a blend's base, by source id -- `blend_base_*`. */
               baseOn: (String) -> Boolean = { true }): Found {
    val had = found.tried.associate { it.source to it.doc }
    var best = found.doc
    var from = found.source
    // A source's place is its index; a blend's is half a step above its home --
    // or both in the Syncs order, where one is set (`sync_place`).
    var bestAt = from?.let { syncPlace(it.id, rankOf(best), order.indexOf(it).toDouble()) } ?: order.size.toDouble()
    val tried = found.tried.toMutableList()
    val ref = reference(had)
    val spicyRef = ref != null && ref === had[Source.SPICY]

    for (name in blendOrder(order)) {
        if (!allowed(name)) continue
        val donors = BLENDS[name]!!
        if (donors.any { it !in order }) continue
        val home = blendHome(order, name)
        val at = syncPlace(name, RANK["syllable"]!!, home - 0.5)
        // Word-timed already, from a place at or above this blend's.
        if (rankOf(best) >= RANK["syllable"]!! && bestAt <= at) continue
        val timing = had[donors[0]] ?: continue
        val spare = donors.getOrNull(1)?.let { had[it] }
        val bases = basesFor(had, home, order, baseOn)
        if (bases.isEmpty()) continue
        val (whose, alone) = BLEND_NAME[donors[0]] ?: continue
        val spareNamed = donors.getOrNull(1)?.let { BLEND_NAME[it] }
        val doc = runCatching {
            blended(timing, whose, alone, bases, spare,
                    spareNamed?.first ?: "", spareNamed?.second ?: "")
        }.getOrNull() ?: continue
        // A blend that fell back to a Chinese service's own words is held to
        // the same wrong-song check as that service.
        if (cjkMade(name, doc) && otherSong(doc, ref, native = spicyRef)) continue
        tried.add(Answer(donors[0], doc, quality(doc), "blend:$name"))
        // Quality first, then the slot the ranking gives it.
        val place = syncPlace(name, rankOf(doc), home - 0.5)
        if (rankOf(doc) > rankOf(best) || (rankOf(doc) == rankOf(best) && place < bestAt)) {
            best = doc
            from = donors[0]
            bestAt = place
        }
    }
    return Found(best, from, tried, found.faults)
}

/** The blend's home: the highest-ranked of its donors (`provider_order`). */
fun blendHome(order: List<Source>, name: String): Int =
    BLENDS[name]!!.map { order.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: order.size

/**
 * What the walk must hear back from before a word-timed answer at [at] is
 * final: a blend homed at or above it could still beat it, and it is built
 * from its donors and the bases.
 */
internal fun blendWaits(order: List<Source>, at: Int): Set<Int> {
    val out = HashSet<Int>()
    for ((name, donors) in BLENDS) {
        if (donors.any { it !in order } || blendHome(order, name) > at) continue
        donors.forEach { out.add(order.indexOf(it)) }
        (BASE_FROM + Source.SPICY + Source.LRCRED).forEach { s -> order.indexOf(s).takeIf { it >= 0 }?.let(out::add) }
    }
    return out
}


/**
 * Every source at once, read as each answers rather than all at the end.
 *
 * The walk used to wait for the slowest of twelve sources (up to its deadline)
 * before choosing, though the choice is usually settled within a second: it
 * stops as soon as nothing still out could change it -- the best so far is
 * word-timed, every source ranked above it has answered, and so has
 * everything a blend that could still outrank it is built from (its donors
 * and the bases, [blendWaits]) -- cutting Kuwo off there kept the Apple +
 * NetEase + Kuwo blend off the phone. The graft only touches line-timed
 * answers, so it cannot overturn it. What is chosen is what waiting for all
 * of them would have chosen.
 */
private fun gather(order: List<Source>, walk: Walk, people: Roster,
                   ask: (Source) -> JsonObject?, onBetter: ((JsonObject, Source) -> Unit)?): List<JsonObject?> {
    val n = order.size
    val got = arrayOfNulls<JsonObject>(n)
    val done = BooleanArray(n)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(n) { r ->
        Thread(r, "mild-walk").apply { isDaemon = true }
    }
    val cs = java.util.concurrent.ExecutorCompletionService<Pair<Int, JsonObject?>>(pool)
    order.forEachIndexed { i, src -> cs.submit { i to ask(src) } }
    var shown: JsonObject? = null
    var settled = false
    try {
        var left = n
        while (left > 0 && walk.walking()) {
            val wait = if (walk.deadline > 0) walk.deadline - System.currentTimeMillis() else Long.MAX_VALUE
            val f = if (wait == Long.MAX_VALUE) cs.take()
                    else cs.poll(wait.coerceAtLeast(1), java.util.concurrent.TimeUnit.MILLISECONDS) ?: break
            left--
            val (i, doc) = runCatching { f.get() }.getOrNull() ?: continue
            done[i] = true
            got[i] = doc
            // The best so far, by the same rule the pick uses.
            var best: JsonObject? = null
            var at = -1
            var place = Double.MAX_VALUE
            for (k in 0 until n) {
                val d = got[k]?.takeUnless { people.refuses(it) || syncRefused(order[k].id, it) } ?: continue
                val p = syncPlace(order[k].id, rankOf(d), k.toDouble())
                if (rankOf(d) > rankOf(best) || (rankOf(d) == rankOf(best) && (
                        (people.prefers(d) && !people.prefers(best)) ||
                            (people.prefers(d) == people.prefers(best) && p < place)))) { best = d; at = k; place = p }
            }
            if (best == null) continue
            if (best !== shown) { shown = best; runCatching { onBetter?.invoke(best, order[at]) } }
            // Nobody still out can do better: not in quality (it is word-timed),
            // not on order (everyone above has answered), not on a preferred
            // maker breaking a tie (none is preferred, or this one is).
            // Under a Syncs order "above" is that order's, and any blend may sit above.
            val above = if (syncsOrder.isEmpty()) (0 until at).toList()
                        else (0 until n).filter { syncPlace(order[it].id, RANK["syllable"]!!, it.toDouble()) < place }
            if (rankOf(best) >= RANK["syllable"]!! && above.all { done[it] } &&
                blendWaits(order, if (syncsOrder.isEmpty()) at else n).all { done[it] } &&
                (people.key().isEmpty() || people.prefers(best))) { settled = true; break }
        }
    } finally {
        pool.shutdownNow()
    }
    for (i in 0 until n) if (!done[i]) {
        if (settled) { walk.cut.add(order[i].id); walk.notes.putIfAbsent(order[i].id, "not waited for: a better answer was already in") }
        else if (walk.walking()) walk.blame("took too long", order[i].id)
    }
    return got.toList()
}

/** What the desktop's `source_name` calls each blend. */
val BLEND_LABEL: Map<String, String> = mapOf(
    "blend" to "Apple Music with QQ", "kublend" to "Apple Music with Kugou",
    "neblend" to "Apple Music with NetEase", "triblend" to "Apple Music with NetEase and QQ",
    "kutriblend" to "Apple Music with NetEase and Kugou", "kwblend" to "Apple Music with Kuwo",
    "kwtriblend" to "Apple Music with NetEase and Kuwo")

/**
 * A blend's name as the reader sees it -- the desktop's `source_name`.
 *
 * A blend that lent nothing stands under its base (`_alone`); one whose
 * lines are not Apple's says whose they are from `_via`.
 */
fun blendLabel(name: String, doc: JsonObject?): String {
    val d = doc?.let { lyrics.document.payload(it) }
    fun mark(k: String) = (d?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
    val alone = mark("_alone")
    if (alone.isNotEmpty()) {
        if (alone == "spicy") {
            val was = mapOf("spl" to "community", "aml" to "Apple Music", "spt" to "Spotify")[mark("source")] ?: mark("source")
            return if (was.isEmpty()) "Spicy Lyrics" else "Spicy Lyrics · $was"
        }
        return Source.entries.firstOrNull { it.id == alone }?.label ?: "unknown source"
    }
    val via = mark("_via")
    if (" + " in via) {
        val parts = via.split(" + ").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size > 1) {
            val first = mapOf("Spotify" to "Spicy Lyrics · Spotify",
                              "Spicy Lyrics community" to "Spicy Lyrics · community")[parts[0]] ?: parts[0]
            return "$first with ${parts.drop(1).joinToString(" and ")}"
        }
    }
    return BLEND_LABEL[name] ?: name
}

/** A stored label from before blends were named: the raw key, made readable. */
fun readableFrom(from: String, doc: JsonObject?): String = if (from in BLENDS) blendLabel(from, doc) else from
