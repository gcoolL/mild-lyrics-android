package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import lyrics.document.lineText

/**
 * When a blend is not worth having, and what to hand over instead.
 *
 * Ported from `stand_down`, `_reworded`, `_thinner`, `_shorter` and
 * `_short_of` in `aligner/lyric_sources.py`. A blend can come out worse than
 * the document it was built from -- most of its lines untimed, or a whole
 * section of the song missing -- and where it has, the donor's own document
 * is the better answer.
 */

/** Past this much of the blend left untimed, the donor wins outright. */
const val BLEND_THIN = 0.35

/** How much of the song one unbroken absence has to be to count. */
const val BLEND_SHORT = 0.85

/** How much of the blend has to be inside the donor to be the same lyric. */
const val BLEND_SAME_WORDS = 0.85

/** Every letter a document actually sings, punctuation and spacing gone. */
internal fun said(doc: JsonObject?): String =
    items(payload(doc)).joinToString("") { lineKey(lineText(it)) }

/** Whether the blend leaves a materially larger share of lines untimed. */
internal fun thinner(blend: JsonObject?, donor: JsonObject?): Boolean {
    fun share(doc: JsonObject?): Double {
        val rows = items(payload(doc))
        if (rows.isEmpty()) return 0.0
        return rows.count { leadSyls(it).isNotEmpty() }.toDouble() / rows.size
    }
    return share(donor) - share(blend) >= BLEND_THIN
}

/**
 * [shorter], once the two documents are down to their letters.
 *
 * Two questions, and both have to answer yes: is this the same lyric -- nearly
 * all of the blend's letters inside the donor's -- and is there one unbroken
 * stretch of the donor the blend has not got, big enough to be a section of
 * the song rather than a spelling difference.
 */
internal fun shortOf(a: String, b: String): Boolean {
    if (a.isEmpty() || b.isEmpty() || a.length >= b.length) return false
    val ops = SeqMatch(a.toList(), b.toList()).opcodes()
    val shared = ops.filter { it.tag == "equal" }.sumOf { it.i2 - it.i1 }
    if (shared < BLEND_SAME_WORDS * a.length) return false
    val absent = ops.filter { it.tag != "equal" }.maxOfOrNull { it.j2 - it.j1 } ?: 0
    return absent > (1 - BLEND_SHORT) * b.length
}

/** Whether the blend's words are missing a real part of the song. */
internal fun shorter(blend: JsonObject?, donor: JsonObject?): Boolean =
    shortOf(said(blend), said(donor))

/**
 * The donor's document, written the way the base writes it.
 *
 * Standing a blend down to the donor gets the song back whole, and throws away
 * the thing the base was chosen for: its wording. So the donor keeps its
 * lines, its coverage and its clock -- everything the stand-down was for --
 * and every line the base also has is re-lettered from the base, cut along the
 * donor's own syllables.
 *
 * A line the base does not have keeps the donor's words, because there is
 * nothing else to write it with. A line whose letters will not re-cut is left
 * alone rather than half-done.
 */
internal fun reworded(donor: JsonObject?, base: JsonObject?): JsonObject? {
    val dit = items(payload(donor))
    val bit = items(payload(base))
    if (dit.isEmpty() || bit.isEmpty()) return donor
    val a = dit.map { lineKey(lineText(it)) }
    val b = bit.map { lineKey(lineText(it)) }
    val mate = linkedMapOf<Int, Int>()
    for ((i, j, n) in SeqMatch(a, b).matchingBlocks())
        for (k in 0 until n) if (a[i + k].isNotEmpty()) mate[i + k] = j + k
    mate.putAll(nearPairs(a, b, mate))
    val out = mutableListOf<JsonObject>()
    var told = 0
    for ((i, it) in dit.withIndex()) {
        val lead = it["Lead"] as? JsonObject
        val syls = leadSyls(it)
        val text = mate[i]?.let { j -> lineText(bit[j]) } ?: ""
        val got = if (text.isNotEmpty() && syls.isNotEmpty()) relay(text, syls) else null
        if (got == null || lead == null) { out.add(it); continue }
        told++
        out.add(it.edit(
            "Text" to JsonPrimitive(text),
            "Lead" to lead.edit("Syllables" to JsonArray(got.map { p -> p.toJson() }))))
    }
    if (told == 0) return donor
    val doc = payload(donor)
    val key = if (doc["Content"] is JsonArray) "Content" else "Lines"
    // Spicy's words are in it now, where the base was Spicy's: kept to its terms too.
    return doc.edit(key to JsonArray(out), *spicyStamp(base))
}

/**
 * The blend, or the donor's own document where the blend was not worth it.
 *
 * Split out so a measurement can build a blend from documents already on disk
 * and still be measuring what the chain would really hand over.
 */
fun standDown(out: JsonObject?, donor: JsonObject?, base: JsonObject?,
              alone: String): JsonObject? {
    if (donor == null) return out
    // A donor carrying another song's words is never handed over in its place.
    if (otherSong(donor, base)) return out
    val better = rankOf(donor) > rankOf(out)
    if (better || thinner(out, donor) || shorter(out, donor))
        return (reworded(donor, base) ?: donor).edit("_alone" to JsonPrimitive(alone))
    return out
}
