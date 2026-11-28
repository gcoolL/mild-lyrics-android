package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload

/**
 * A blend as a source in its own right: Apple's lines, somebody else's clock.
 *
 * Ported from `_blended`, `in_order` and `_clock` in
 * `aligner/lyric_sources.py`. Two documents, not three. NetEase used to vote
 * here on where each line begins, and it was a bad third opinion: it is the
 * source least likely to be holding the same master, so its vote pulled line
 * starts around on songs the other two already agreed about.
 */

/** How much nearer a donor's clock must be before it takes the lead. */
const val BLEND_LEAD = 0.05

/** How much less steady it may be while still taking it. */
const val BLEND_WOBBLE = 0.05

/** One donor, ready to be weighed against the other. */
data class Donor(val doc: JsonObject?, val name: String, val alone: String)

/**
 * Where this donor's clock sits against the base's line sync.
 *
 * (shift, wander): how far the whole document is out, and how much it wanders
 * about that. A donor's copy of a recording can be shifted bodily -- a
 * different master, a different cut, an intro the other pressing does not have
 * -- and a shift is invisible to every test the blend already runs. Each line
 * agrees with its neighbours, the pairing passes them all, nothing is astray,
 * and the finished document plays a second early from start to finish.
 *
 * Read off the pairing AND the donor's own stream re-cut, unlike `wander`: a
 * re-streamed line is still this donor's syllables at this donor's times,
 * which is all a shift is asking about.
 */
internal fun clockOf(bit: List<JsonObject>, doc: JsonObject?): Pair<Double?, Double?> {
    val d = stamped(doc)
    var it = if (d != null) items(payload(d)) else emptyList()
    if (bit.isEmpty() || it.isEmpty()) return null to null
    val dmap = timely(pair(bit, it) ?: emptyMap(), bit, it).toMutableMap()
    if (dmap.size < bit.size) {
        for ((i, got) in (restream(bit, it) ?: emptyList()).withIndex()) {
            if (got != null && i !in dmap) { it = it + got; dmap[i] = it.size - 1 }
        }
    }
    val off = offsets(bit, it, dmap)
    if (off.size < 6) return null to null
    val mid = off[off.size / 2]
    val apart = off.map { Math.abs(it - mid) }.sorted()
    return mid to apart[apart.size / 2]
}

/**
 * The blend's two donors, the one holding THIS recording first.
 *
 * A three-way blend takes its words from the first and asks the second only
 * about the lines the first could not place, so which of them leads is the
 * single biggest thing about the document that comes out. NetEase is the
 * steadier of the two in general, which is why it leads by default and still
 * does wherever there is nothing to choose between them -- but it is not the
 * steadier one on every song, and on the songs where it is not a fixed order
 * is simply wrong.
 *
 * The wobble guard earns its keep: a donor nearer the line sync overall but
 * visibly less steady about sitting there has not earned the song.
 */
fun inOrder(base: JsonObject?, first: Donor, second: Donor): Pair<Donor, Donor> {
    if (second.doc == null || first.doc == null) return first to second
    val bit = items(payload(stamped(base)))
    val (mine, myWobble) = clockOf(bit, first.doc)
    if (mine == null || Math.abs(mine) <= BLEND_LEAD) return first to second
    val (theirs, theirWobble) = clockOf(bit, second.doc)
    if (theirs == null || Math.abs(theirs) >= Math.abs(mine) - BLEND_LEAD)
        return first to second
    if (theirWobble != null && myWobble != null &&
        theirWobble > myWobble + BLEND_WOBBLE) return first to second
    return second to first
}

/** What a source is called when its document is handed over whole. */
val BASE_WORDS: Map<String, String> = mapOf(
    "apple" to "Apple Music", "bini" to "Apple Music",
    "amll" to "amll-ttml-db", "unison" to "Unison",
    "lyricsplus" to "LyricsPlus", "kugou" to "Kugou",
    "netease" to "NetEase", "lrclib" to "LRCLIB", "genius" to "Genius", "local" to "this machine")

/**
 * Apple Music's lines with somebody else's word timing under them -- the
 * desktop's `_blended`.
 *
 * [bases] are the documents the lines may come from, best first, as
 * [basesFor] picks them (the desktop's `_bases`). A blend that is only its
 * base's own lines is no blend, and a three-way blend that used one donor is
 * the two-way blend under the wrong name: both give way, to the donor's own
 * document where it is better ([standDown]).
 */
fun blended(timed: JsonObject?, whose: String, alone: String,
            bases: List<Triple<JsonObject, String, String>>,
            spare: JsonObject? = null, spareName: String = "",
            spareAlone: String = ""): JsonObject? {
    if (bases.isEmpty()) return null
    val (base, words, origin) = bases[0]
    val (lead, fill) = inOrder(base, Donor(timed, whose, alone),
                               Donor(spare, spareName, spareAlone))
    var out = blend(base, words, lead.doc, null, origin, lead.name,
                    fill.doc, fill.name)
    if (unblended(out) || (spareName.isNotEmpty() && !bothUsed(out, whose, spareName))) out = null
    return standDown(out, lead.doc, base, lead.alone)
}

/**
 * The documents a blend may take its lines from, best first -- the desktop's
 * `_bases`: Spicy's where its words are Apple's, then Apple, LRCLIB and
 * Genius, whichever the reader allows. One ranked below the blend counts only
 * while nothing line-timed is in hand yet, as on the desktop, which asks
 * those only then. With no Apple lines, lrc.red's model sync lends Apple's
 * words and line starts.
 */
fun basesFor(had: Map<Source, JsonObject?>, home: Int, order: List<Source>,
             baseOn: (String) -> Boolean): List<Triple<JsonObject, String, String>> {
    val picks = mutableListOf<Triple<JsonObject, String, String>>()
    val spicy = had[Source.SPICY]
    if (spicy != null && baseOn(Source.APPLE.id) && wordsFrom(spicy) == "Apple Music")
        picks.add(Triple(payload(spicy), "Apple Music", "spicy"))
    for (src in BASE_FROM) {
        if (!baseOn(src.id)) continue
        val above = src in order && order.indexOf(src) < home
        if (!above && picks.any { (RANK[quality(it.first)] ?: 0) >= RANK["line"]!! }) continue
        var doc = had[src]?.let { payload(it) }
        if (doc == null && src == Source.APPLE) doc = startsOnly(had[Source.LRCRED])
        if (doc != null) picks.add(Triple(doc, BASE_WORDS[src.id] ?: src.id,
                                          if (src == Source.APPLE) "bini" else src.id))
    }
    return picks.filter { quality(it.first) != "none" }.sortedByDescending { RANK[quality(it.first)] ?: 0 }
}
