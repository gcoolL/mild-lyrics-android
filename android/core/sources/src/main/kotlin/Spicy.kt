package lyrics.sources

import kotlinx.serialization.json.*

/**
 * Spicy Lyrics, through its public API -- `spicy_lyrics`, `_spicy_fetch` and
 * `_spicy_docked` from the desktop's `lyric_sources.py`.
 *
 * The one source asked by Spotify track id rather than by title, artist and
 * length, so it answers only when the followed player hands over a Spotify id.
 * A 404 is an answer ("no lyrics"); everything else that is not a document is
 * a refusal worth saying and asking again later, never cached as a miss.
 */
const val SPICY_BASE = "https://api.spicylyrics.org"
private const val SPICY_KEY = "sl_pk_2fyQ-sFN0OnWEjG9WmusHHY9vS8Re7zHj3kSbJncHbM"
private val SPICY_ID = Regex("^[A-Za-z0-9]{22}$")
private val SPICY_CODES = mapOf("spicy_lyrics" to "spl", "apple_music" to "aml", "spotify" to "spt", "unknown" to "")
private const val SPICY_FAIL_WAIT = 30.0

/**
 * Whether [tid] is something Spicy Lyrics can be asked about at all.
 *
 * Not the app's own stand-in id (`songKey`): 22 lowercase hex characters, the
 * same length as Spotify's so everything downstream takes it -- including,
 * before this, this check, which then asked Spicy about an id Spotify never
 * issued and skipped the search that would have found the real one. A real
 * id is base62; 22 characters of nothing but 0-9a-f is vanishingly unlikely.
 */
fun spicyAsks(tid: String): Boolean {
    val t = tid.trim()
    return SPICY_ID.matches(t) && !SONG_KEY.matches(t)
}

private val SONG_KEY = Regex("^[0-9a-f]{22}$")

/** Tracks whose last ask failed temporarily, and when they may be asked again. */
private val spicyFailed = java.util.concurrent.ConcurrentHashMap<String, Long>()

fun fromSpicy(tid: String, http: Http, walk: Walk, key: String = ""): JsonObject? {
    val id = tid.trim()
    if (!SPICY_ID.matches(id)) return null
    spicyFailed[id]?.let { until ->
        val left = until - System.currentTimeMillis()
        if (left <= 0) spicyFailed.remove(id)
        else {
            // Said, not skipped quietly: a silent null here read as "Spicy has
            // nothing", and that miss was kept for six hours.
            walk.blame("waiting ${(left + 999) / 1000}s after Spicy refused", "spicy")
            return null
        }
    }
    val token = key.trim().ifEmpty { SPICY_KEY }
    val r = http.fetch("$SPICY_BASE/v1/lyrics/$id", mapOf("Authorization" to "Bearer $token")) ?: run {
        spicyFailed[id] = System.currentTimeMillis() + (SPICY_FAIL_WAIT * 1000).toLong()
        walk.blame("could not reach Spicy Lyrics", "spicy")
        return null
    }
    val body = r.body?.let { runCatching { Json.parseToJsonElement(it.decodeToString()).jsonObject }.getOrNull() }
    if (r.status != 200) {
        val err = body?.get("Body") as? JsonObject
        val code = (err?.get("error") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val said = (err?.get("message") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifEmpty { "HTTP ${r.status}" }
        if (r.status == 404 && code in setOf("lyrics_not_found", "not_found", "")) return null
        val temporary = r.status == 429 || r.status == 408 || r.status >= 500 || code.startsWith("upstream") || code == "rate_limited"
        if (temporary) {
            val after = Hush.asked({ r.header(it) }, SPICY_FAIL_WAIT)
            spicyFailed[id] = System.currentTimeMillis() + (maxOf(after, SPICY_FAIL_WAIT) * 1000).toLong()
        }
        // Filed either way: a fault is what stops a walk that found nothing
        // from being kept as "this song has no lyrics".
        walk.blame(said, "spicy")
        return null
    }
    // A spent window refuses whatever comes next; notice at zero, not at the first 429.
    if (r.header("RateLimit-Remaining")?.trim()?.toDoubleOrNull()?.let { it <= 0 } == true)
        Hush.quiet("api.spicylyrics.org", Hush.asked({ r.header(it) }, 60.0))
    val doc = body?.get("Body") as? JsonObject ?: run { walk.blame("the answer carried no document", "spicy"); return null }
    return spicyDocked(doc, id)
}

/** A Spicy document as this project keeps them: no zero-width spaces, a short catalogue code, credits where the readers look. */
internal fun spicyDocked(doc: JsonObject, tid: String): JsonObject {
    val out = LinkedHashMap<String, JsonElement>()
    for ((k, v) in unzwspBody(doc) as JsonObject) out[k] = v
    val was = (out["source"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    SPICY_CODES[was]?.let { out["source"] = JsonPrimitive(it) }
    val credit = out.remove("UploadAttribution")
    if (credit is JsonObject && credit.isNotEmpty() && "TTMLUploadMetadata" !in out) out["TTMLUploadMetadata"] = credit
    if ((out["id"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) out["id"] = JsonPrimitive(tid)
    return JsonObject(out)
}

/** Every zero-width space out of every string -- `unzwsp_body`: removal, never a space. */
fun unzwspBody(e: JsonElement): JsonElement = when (e) {
    is JsonPrimitive -> if (e.isString && '​' in e.content) JsonPrimitive(e.content.replace("​", "")) else e
    is JsonObject -> JsonObject(e.mapValues { unzwspBody(it.value) })
    is JsonArray -> JsonArray(e.map { unzwspBody(it) })
}

/*
 * Spicy Lyrics' own search -- `spicy_search`, `spicy_track_id` and the twin
 * swap from the desktop's `lyric_sources.py`. The service names the Spotify
 * track for a song known only by its title, artist and length, so a song from
 * any player (or the phone's own files) is asked about without a Spotify
 * login: Spotify does not have to be involved at all.
 */

/** One search result: the Spotify id, how sure the service is, and the other pressings it groups with it. */
data class SpicyHit(
    val id: String, val title: String, val artists: List<String>, val album: String,
    val duration: Double, val explicit: Boolean, val tier: String, val isrc: String,
    val artwork: String, val variants: List<Pair<String, Double>>,
)

private const val SPICY_SAME_CUT = 2.0   // seconds: another exact result this close is the same cut, pressed again
private const val TWIN_SLACK = 1.0       // seconds: a sync carried to another pressing must still line up
private const val TWIN_TRIES = 2

private val spicyFound = java.util.concurrent.ConcurrentHashMap<String, List<SpicyHit>>()
private val spicySearchFailed = java.util.concurrent.ConcurrentHashMap<String, Long>()

/** Thrown where Spicy could not be asked: not "no such song", which is an empty list. */
class SpicyRefused(why: String) : Exception(why)

/** Spicy's /v1/tracks/search, best first. One request per song a run; a refusal waits before asking again. */
fun spicySearch(title: String, artist: String, album: String, sec: Double, http: Http, key: String = ""): List<SpicyHit> {
    val t = title.trim()
    if (t.isEmpty()) return emptyList()
    val k = listOf(t.lowercase(), artist.trim().lowercase(), album.trim().lowercase(), "%.1f".format(java.util.Locale.ROOT, sec)).joinToString("\u0001")
    spicyFound[k]?.let { return it }
    spicySearchFailed[k]?.let { until ->
        if (System.currentTimeMillis() < until) throw SpicyRefused("waiting after Spicy refused a search")
        spicySearchFailed.remove(k)
    }
    val q = buildList {
        add("title" to t)
        if (artist.isNotBlank()) add("artist" to artist.trim())
        if (album.isNotBlank()) add("album" to album.trim())
        if (sec > 0) add("duration" to "%.3f".format(java.util.Locale.ROOT, sec))
    }.joinToString("&") { (a, b) -> a + "=" + java.net.URLEncoder.encode(b, "UTF-8").replace("+", "%20") }
    val token = key.trim().ifEmpty { SPICY_KEY }
    val r = http.fetch("$SPICY_BASE/v1/tracks/search?$q", mapOf("Authorization" to "Bearer $token", "Accept" to "application/json"))
        ?: run {
            spicySearchFailed[k] = System.currentTimeMillis() + (SPICY_FAIL_WAIT * 1000).toLong()
            throw SpicyRefused("could not reach Spicy Lyrics")
        }
    val body = r.body?.let { runCatching { Json.parseToJsonElement(it.decodeToString()).jsonObject }.getOrNull() }
    if (r.status != 200) {
        val err = body?.get("Body") as? JsonObject
        val said = (err?.get("message") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifEmpty { "HTTP ${r.status}" }
        val after = Hush.asked({ r.header(it) }, SPICY_FAIL_WAIT)
        spicySearchFailed[k] = System.currentTimeMillis() + (maxOf(after, SPICY_FAIL_WAIT) * 1000).toLong()
        throw SpicyRefused(said)
    }
    val rows = ((body?.get("Body") as? JsonObject)?.get("results") as? JsonArray).orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        fun s(n: String) = (o[n] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val id = s("id").takeIf { SPICY_ID.matches(it) } ?: return@mapNotNull null
        SpicyHit(
            id = id, title = s("title"),
            artists = (o["artists"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            album = s("album"), duration = s("duration").toDoubleOrNull() ?: 0.0,
            explicit = (o["explicit"] as? JsonPrimitive)?.booleanOrNull == true, tier = s("tier"),
            isrc = ((o["ids"] as? JsonObject)?.get("isrc") as? JsonPrimitive)?.contentOrNull.orEmpty(),
            artwork = s("artwork"),
            variants = (o["variants"] as? JsonArray).orEmpty().mapNotNull { v ->
                val vo = v as? JsonObject ?: return@mapNotNull null
                val vid = (vo["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { SPICY_ID.matches(it) } ?: return@mapNotNull null
                vid to ((vo["duration"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0)
            },
        )
    }
    if (spicyFound.size > 512) spicyFound.clear()
    spicyFound[k] = rows
    return rows
}

/**
 * The Spotify id Spicy's search names `exact` first, null where none is; the
 * explicit pressing of that cut where another exact result is one (the clean
 * one with [clean]).
 */
fun spicyTrackId(title: String, artist: String, album: String, sec: Double, http: Http, clean: Boolean = false): String? {
    val rows = spicySearch(title, artist, album, sec, http)
    val top = rows.firstOrNull()?.takeIf { it.tier == "exact" } ?: return null
    if (top.explicit == !clean) return top.id
    return rows.drop(1).firstOrNull {
        it.tier == "exact" && it.explicit == !clean && kotlin.math.abs(it.duration - top.duration) <= SPICY_SAME_CUT
    }?.id ?: top.id
}

/** Other pressings of [tid]'s recording, nearest length first, from a search already made this run. */
fun spicyTwins(tid: String): List<String> {
    for (rows in spicyFound.values) for (r in rows) {
        val group = listOf(r.id to r.duration) + r.variants
        val own = group.firstOrNull { it.first == tid }?.second ?: continue
        return group.filter { it.first != tid && kotlin.math.abs(it.second - own) <= TWIN_SLACK }
            .sortedBy { kotlin.math.abs(it.second - own) }.map { it.first }
    }
    return emptyList()
}

/** How much a Spicy answer is worth: a community syllable sync 3, a community line sync 2, a catalogue's 1, nothing 0. */
fun spicyRank(doc: JsonObject?): Int {
    if (doc == null) return 0
    if ((doc["source"] as? JsonPrimitive)?.contentOrNull != "spl") return 1
    return if ((doc["Type"] as? JsonPrimitive)?.contentOrNull == "Syllable") 3 else 2
}

/** [fromSpicy], swapped for a twin pressing's better sync where the search grouped one -- `spicy_best`. */
fun fromSpicyBest(tid: String, http: Http, walk: Walk): JsonObject? {
    val doc = fromSpicy(tid, http, walk)
    var rank = spicyRank(doc)
    if (rank >= 3) return doc
    var best = doc
    for (twin in spicyTwins(tid).take(TWIN_TRIES)) {
        val other = fromSpicy(twin, http, Walk({ walk.walking() })) ?: continue
        if (spicyRank(other) > rank) { best = other; rank = spicyRank(other); if (rank == 3) break }
    }
    return best
}
