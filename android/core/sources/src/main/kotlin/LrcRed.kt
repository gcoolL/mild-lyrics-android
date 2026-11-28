package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.parseTtml
import java.util.concurrent.ConcurrentHashMap

/**
 * lrc.red: Apple Music's own sync by ISRC, and -- through the same reply --
 * its in-house model's word sync, a source of its own.
 *
 * Ported from `_lrcred_songs`, `_lrcred_fetch`, `_lrcred_best`, `from_lrcred`,
 * `from_lrcred_model` and `from_apple` in `lyric_sources.py`. One
 * `/s/<ISRC>.song.json` answers both doors, so it is asked once per song
 * however many doors want it.
 */
const val LRCRED_BASE = "https://lrc.red"

/** lrc.red's API terms want a link and a contact address. */
const val LRCRED_UA = "mild-lyrics/1.0 (+https://github.com/gcoolL/mild-lyrics; gcoolltm@gmail.com)"

private val LRCRED_ISRC = Regex("^[A-Z]{2}[A-Z0-9]{3}\\d{7}$")
private const val LRCRED_KEEP_MS = 10 * 60_000L

private class Asked(val at: Long, val songs: Lazy<List<Pair<Boolean, String>>>)
private val asked = ConcurrentHashMap<String, Asked>()

private fun Http.lrcredJson(url: String): JsonObject? =
    get(url, "application/json", mapOf("User-Agent" to LRCRED_UA))
        ?.let { runCatching { Json.parseToJsonElement(it.decodeToString()) as? JsonObject }.getOrNull() }

/** lrc.red's songs for this track, as (byModel, TTML), asked once. */
internal fun lrcredSongs(meta: Track, http: Http, store: Store, isrc: String): List<Pair<Boolean, String>> {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    val code = isrc.trim().uppercase()
    val key = listOf("lrc.red", norm(title), norm(artist), code, pyRound(meta.length)).joinToString("\u0001")
    val now = System.currentTimeMillis()
    asked.values.removeIf { now - it.at > LRCRED_KEEP_MS }
    val got = asked.computeIfAbsent(key) { Asked(now, lazy { lrcredFetch(meta, http, store, title, artist, code) }) }
    return got.songs.value
}

/** Up to three pressings, stopping at the first hand-timed word sync. */
private fun lrcredFetch(meta: Track, http: Http, store: Store, title: String, artist: String,
                        isrc: String): List<Pair<Boolean, String>> {
    var want = meta.length
    val out = mutableListOf<Pair<Boolean, String>>()
    val tried = mutableSetOf<String>()

    fun ask(codes: List<String>): Boolean {
        for (code in codes.filter { LRCRED_ISRC.matches(it) && it !in tried }.take(3)) {
            tried.add(code)
            val song = http.lrcredJson("$LRCRED_BASE/s/$code.song.json") ?: continue
            val raw = (song["source"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() } ?: continue
            val model = (song["byModel"] as? JsonPrimitive)?.booleanOrNull == true
            out.add(model to raw)
            if (!model && quality(parseTtml(raw)) == "syllable") return true
        }
        return false
    }

    if (ask(if (isrc.isNotEmpty()) listOf(isrc) else appleSong(meta, http, store).first) ||
        title.isEmpty() || artist.isEmpty()) return out
    if (want <= 0) want = 0.0
    val got = http.lrcredJson("$LRCRED_BASE/search.json?${qs("q" to "$title $artist")}")
    val hits = (got?.get("hits") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        .filter { h ->
            sameSong(h.textOf("title"), title) && sameArtist(h.textOf("artist"), artist).second &&
                !guestHalves(h.textOf("title"), h.textOf("artist"), title, artist).first &&
                near(h.numOf("duration"), want)
        }
        // Length, then a guest our title names that the hit lacks (desktop).
        .sortedWith(compareBy({ Math.abs(it.numOf("duration") - want) },
                              { guestHalves(it.textOf("title"), it.textOf("artist"), title, artist).second }))
    ask(hits.map { it.textOf("isrc").uppercase() })
    return out
}

/** The best-timed of lrc.red's documents that are (or are not) its model's. */
private fun lrcredBest(songs: List<Pair<Boolean, String>>, model: Boolean): JsonObject? {
    var best: JsonObject? = null
    for ((byModel, raw) in songs) {
        if (byModel != model) continue
        val doc = parseTtml(raw) ?: continue
        if (best == null || (RANK[quality(doc)] ?: 0) > (RANK[quality(best)] ?: 0)) best = doc
    }
    return best
}

/**
 * Apple Music's TTML: lrc.red first, then BiniLyrics, never both. BiniLyrics
 * is only asked where lrc.red has no song at all: where it has only its
 * model's sync, BiniLyrics links that same file.
 */
fun fromApple(meta: Track, http: Http, store: Store = NoStore, isrc: String = "", walk: Walk? = null): JsonObject? {
    val songs = lrcredSongs(meta, http, store, isrc)
    lrcredBest(songs, model = false)?.let { return JsonObject(it + ("_door" to JsonPrimitive("lrc.red"))) }
    if (songs.isNotEmpty()) return null
    return fromBini(meta, http, store, isrc, walk)?.let { JsonObject(it + ("_door" to JsonPrimitive("BiniLyrics"))) }
}

/** lrc.red's in-house model word sync (`byModel`), a source of its own. */
fun fromLrcredModel(meta: Track, http: Http, store: Store = NoStore, isrc: String = ""): JsonObject? =
    lrcredBest(lrcredSongs(meta, http, store, isrc), model = true)
        ?.let { JsonObject(it + ("_by_model" to JsonPrimitive(true))) }
