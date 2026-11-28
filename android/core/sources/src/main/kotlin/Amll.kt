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

private const val WS = " \\t\\n\\u000b\\u000c\\r\\u00a0\\u2000-\\u200a\\u3000"

/** How a byline is written when it names more than one person. */
private val BYLINE = Regex("[$WS]*[,;/&][$WS]*|[$WS]+feat\\.?[$WS]+|[$WS]+x[$WS]+")

private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/**
 * title+artist -> raw lyric file, built from the db's own index.
 *
 * Kept for a week. Where the fetch fails, whatever was kept last is used
 * however old it is: a stale index answers for most songs, and no index
 * answers for none.
 */
fun amllIndex(http: Http, store: Store): Map<String, String> {
    val age = store.age(INDEX_KEY)
    if (age != null && age < INDEX_TTL) {
        store.read(INDEX_KEY)?.let { held ->
            runCatching { return Json.parseToJsonElement(held).jsonObject.mapValues {
                it.value.jsonPrimitive.content } }
        }
    }
    val blob = http.get("$AMLL_RAW/metadata/raw-lyrics-index.jsonl", "application/x-ndjson")
        ?: return store.read(INDEX_KEY)?.let { held ->
            runCatching { Json.parseToJsonElement(held).jsonObject.mapValues {
                it.value.jsonPrimitive.content } }.getOrNull()
        } ?: emptyMap()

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
