package lyrics.sources

import kotlinx.serialization.json.JsonObject

/*
 * Settings ▸ Sources ▸ Syncs, as the desktop's lyric_sources has them (2026-12):
 * each source's word-by-word ("@w"), line-by-line ("@l") and unsynced ("@u")
 * answers, switched on or off and ordered within their sync. Quality still
 * outranks the order (any word sync beats any line sync); the order decides
 * between answers timed alike. Blends are not in it (the blend switches govern
 * blends). Phone ids: lrc.red's model syncs are "lrcred" (the desktop's "lrcmodel").
 */

/** The syncs each source can answer with (`SRC_SYNCS`). */
val SRC_SYNCS: Map<String, String> = mapOf(
    "spicy" to "wlu", "apple" to "wlu", "amll" to "wl", "unison" to "wlu", "netease" to "wlu",
    "kugou" to "w", "qq" to "wu", "kuwo" to "wu", "lrcred" to "w", "lrclib" to "wlu", "genius" to "u")

/** A document's quality as a Syncs letter (`SYNC_OF`). */
val SYNC_OF: Map<String, String> = mapOf("syllable" to "w", "line" to "l", "static" to "u")

/** What each letter says in a row (`SYNC_SAYS`). */
val SYNC_SAYS: Map<String, String> = mapOf("w" to "word-by-word", "l" to "line-by-line", "u" to "unsynced")

/**
 * Entries the extended list starts with switched off, once (`SYNC_START_OFF`):
 * LRCLIB's word syncs are machine-aligned, ~200 ms off a word, and any word
 * sync outranks every line sync.
 */
val SYNC_START_OFF: Set<String> = setOf("lrclib@w")

/** Refused syncs, as "source@w/l/u" (`SYNC_OFF`). Empty under the simple list. */
@Volatile var syncsOff: Set<String> = emptySet()
    private set

/** The order within a sync; empty: the sources' own order (`SYNC_ORDER`). Empty under the simple list. */
@Volatile var syncsOrder: List<String> = emptyList()
    private set

/** Every "source@w/l/u" entry, word entries first, each in the sources' [order] (`sync_entries`). */
fun syncEntries(order: List<String>): List<String> =
    "wlu".flatMap { k -> order.filter { k in SRC_SYNCS[it].orEmpty() }.map { "$it@$k" } }

/** Which syncs are refused, and the order within a sync (`set_syncs`). */
fun setSyncs(off: Collection<String> = emptyList(), order: List<String> = emptyList()) {
    syncsOff = off.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    syncsOrder = order.map { it.trim() }.filter { it.isNotEmpty() }
}

/** The sync rules as a stored answer remembers them; "" while left as they come (`syncs_key`). */
fun syncsKey(): String =
    if (syncsOff.isEmpty() && syncsOrder.isEmpty()) ""
    else syncsOff.sorted().joinToString(",") + "|" + syncsOrder.joinToString(",")

/** The Syncs entry a source's answer falls under, or "" (a blend, or empty) (`sync_entry`). */
fun syncEntry(name: String, doc: JsonObject?): String {
    val k = SYNC_OF[if (doc != null) quality(doc) else "none"] ?: return ""
    if (name in BLENDS) return ""
    return "$name@$k"
}

/** Whether this answer's source and sync are switched off in Syncs (`sync_off`). */
fun syncRefused(name: String, doc: JsonObject?): Boolean = syncEntry(name, doc).let { it.isNotEmpty() && it in syncsOff }

/**
 * Where an answer of this rank from this source sits in the Syncs order (lower
 * wins a tie); [fallback] (its place in the walk) while the order is left alone.
 * A blend sits just above the first of its donors' word entries (`sync_place`).
 */
fun syncPlace(name: String, rank: Int, fallback: Double): Double {
    val order = syncsOrder
    if (order.isEmpty()) return fallback
    val k = when (rank) { RANK["syllable"] -> "w"; RANK["line"] -> "l"; RANK["static"] -> "u"; else -> "" }
    BLENDS[name]?.let { donors ->
        val at = donors.map { "${it.id}@w" }.filter { it in order }.map { order.indexOf(it) }
        return if (at.isNotEmpty() && k == "w") at.min() - 0.5 else order.size + fallback
    }
    val e = "$name@$k"
    return if (e in order) order.indexOf(e).toDouble() else order.size + fallback
}
