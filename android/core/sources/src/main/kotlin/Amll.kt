package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.parseTtml
import java.net.URLEncoder

/**
 * amll-ttml-db, by Spotify id where it has one and by its own index otherwise.
 *
 * Ported from `from_amll` and `amll_index` in `aligner/lyric_sources.py`.
 * Only some of the entries are filed under a Spotify id, but every raw
 * submission is listed in the index with its title and artists -- on a real
 * library the id lookup alone finds almost nothing, and the index is what makes
 * this source worth having.
 */

const val AMLL_RAW = "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main"

private const val INDEX_KEY = "amll-index.json"
private const val INDEX_TTL = 7 * 86400.0

/** Until when a new index is not asked for, one having failed to come (ms). */
@Volatile private var indexRest = 0L
private const val INDEX_REST_MS = 10 * 60_000L
private val indexLock = Any()

/** For the tests: the index may be asked for again at once. */
internal fun amllRested() { indexRest = 0L }

private const val WS = " \\t\\n\\u000b\\u000c\\r\\u00a0\\u2000-\\u200a\\u3000"

/** How a byline is written when it names more than one person. */
private val BYLINE = Regex("[$WS]*[,;/&][$WS]*|[$WS]+feat\\.?[$WS]+|[$WS]+x[$WS]+")

private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/**
 * title+artist -> raw lyric file, built from the db's own index.
 *
 * Kept for a week. Where the fetch fails, whatever was kept last is used
 * however old it is: a stale index answers for most songs, and no index
 * answers for none. One download at a time, and none for [INDEX_REST_MS]
 * after one that failed.
 */
fun amllIndex(http: Http, store: Store): Map<String, String> = freshIndex(store) ?: synchronized(indexLock) {
    // Another walk may have fetched it while this one waited.
    freshIndex(store) ?: newIndex(http, store)
}

private fun heldIndex(store: Store): Map<String, String>? = store.read(INDEX_KEY)?.let { held ->
    runCatching { Json.parseToJsonElement(held).jsonObject.mapValues { it.value.jsonPrimitive.content } }.getOrNull()
}

private fun freshIndex(store: Store): Map<String, String>? =
    store.age(INDEX_KEY)?.takeIf { it < INDEX_TTL }?.let { heldIndex(store) }

private fun newIndex(http: Http, store: Store): Map<String, String> {
    val resting = System.currentTimeMillis() < indexRest
    val blob = if (resting) null else http.get("$AMLL_RAW/metadata/raw-lyrics-index.jsonl", "application/x-ndjson")
    if (blob == null) {
        if (!resting && http.wanted) indexRest = System.currentTimeMillis() + INDEX_REST_MS
        return heldIndex(store) ?: emptyMap<String, String>().also { if (resting) http.blame("its index could not be fetched") }
    }

    val out = linkedMapOf<String, String>()
    for (line in blob.decodeToString().lines()) {
        val rec = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
        val file = (rec["rawLyricFile"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: continue
        // metadata arrives as a list of [key, values] pairs, not an object.
        val meta = mutableMapOf<String, List<String>>()
        (rec["metadata"] as? JsonArray)?.forEach { entry ->
            val pair = entry as? JsonArray ?: return@forEach
            if (pair.size < 2) return@forEach
            val key = (pair[0] as? JsonPrimitive)?.content ?: return@forEach
            val values = (pair[1] as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: return@forEach
            meta[key] = values
        }
        for (name in meta["musicName"].orEmpty()) {
            for (art in meta["artists"].orEmpty()) {
                out.putIfAbsent("${songKeyOf(name)}\u0000${norm(art)}", file)
            }
        }
    }
    runCatching {
        store.write(INDEX_KEY, JsonObject(out.mapValues { JsonPrimitive(it.value) }).toString())
    }
    return out
}

fun fromAmll(tid: String, meta: Track, http: Http, store: Store = NoStore): JsonObject? {
    if (tid.isNotEmpty()) {
        val raw = http.get("$AMLL_RAW/spotify-lyrics/${esc(tid)}.ttml", "application/xml")
        if (raw != null) parseTtml(raw.decodeToString())?.let { return it }
    }
    val title = meta.title
    val artist = meta.artist
    if (title.isEmpty() || artist.isEmpty()) return null

    val idx = amllIndex(http, store)
    if (idx.isEmpty()) return null

    // A byline naming several people is asked about one at a time: the index
    // is keyed per artist, and any one of them finds the entry.
    for (art in BYLINE.split(artist)) {
        val file = idx["${songKeyOf(title)}\u0000${norm(art)}"] ?: continue
        val raw = http.get("$AMLL_RAW/raw-lyrics/${esc(file)}", "application/xml") ?: continue
        parseTtml(raw.decodeToString())?.let { return it }
    }
    return null
}
