package lyrics.sources

import kotlinx.serialization.json.*

/**
 * Spicy Lyrics, through its relay (SpicyRelay.kt) -- `spicy_lyrics`,
 * `_spicy_fetch` and `_spicy_docked` from the desktop's `lyric_sources.py`.
 *
 * The one source asked by Spotify track id rather than by title, artist and
 * length, so it answers only when the followed player hands over a Spotify id.
 * A 404 is an answer ("no lyrics"); everything else that is not a document is
 * a refusal worth saying and asking again later, never cached as a miss.
 */
private val SPICY_ID = Regex("^[A-Za-z0-9]{22}$")
private val SPICY_CODES = mapOf("spicy_lyrics" to "spl", "apple_music" to "aml", "spotify" to "spt", "unknown" to "")
private const val SPICY_FAIL_WAIT = 30.0

/**
 * Of the window, kept for the song on screen: a look-ahead search and every
 * fetch made off the screen (a [Walk.background] one) wait below it. The
 * relay's window is small (30 a minute, for everything this phone asks), and
 * fetch-ahead spent it on the desktop until the song on screen got another
 * source first (2026-12-13).
 */
private const val SPICY_RESERVE = 10

/** What is left of the relay's Spicy window, as the last answer said -- `SPICY_LIMIT`. */
private object SpicyWindow {
    @Volatile var limit = 0
    @Volatile var left = 0
    @Volatile var reset = 0.0
    @Volatile var at = 0L
    /** Every Spicy request waits until then (wall ms) -- `_spicy_hushed`: a spent window or a 429. */
    @Volatile var hushUntil = 0L
    @Volatile var hushWhy = ""
}

/** Seconds every Spicy request still has to wait, and why. */
private fun spicyHushed(): Pair<Double, String>? {
    val left = (SpicyWindow.hushUntil - System.currentTimeMillis()) / 1000.0
    return if (left > 0) left to SpicyWindow.hushWhy.ifEmpty { "asked to wait" } else null
}

private fun spicyHush(secs: Double, why: String) {
    SpicyWindow.hushUntil = System.currentTimeMillis() + (secs.coerceIn(1.0, 3600.0) * 1000).toLong()
    SpicyWindow.hushWhy = why
}

/** The refusal for a request made off the screen while the window is low, else null -- `_spicy_reserved`. */
private fun spicyReserved(background: Boolean): String? {
    if (!background) return null
    val resetIn = SpicyWindow.reset - (System.currentTimeMillis() - SpicyWindow.at) / 1000.0
    return if (SpicyWindow.limit > 0 && SpicyWindow.left < SPICY_RESERVE && resetIn > 0)
        "${SpicyWindow.left} of the window left, kept for the song on screen" else null
}

/**
 * One GET of the API [path] through the relay -- `_spicy_ask`: the reply, or
 * why it could not be had. A 429 hushes every Spicy request for its wait.
 */
private fun spicyGet(path: String, http: Http): Pair<Reply?, String> {
    spicyHushed()?.let { (left, why) -> return null to "$why; ${left.toInt()}s left" }
    val r = try { spicyRelayed(path, http) } catch (e: SpicyRelayError) {
        return null to (e.message ?: "the Spicy relay refused").let { if (e.code == "relay_work") "bot check not passed: $it" else it }
    }
    spicyBudget(r)
    if (r.status == 429) spicyHush(Hush.asked({ r.header(it) }, 30.0), "rate limited")
    return r to ""
}

/** Note what is left of the window, and stop asking when it is spent -- `_spicy_budget`. */
private fun spicyBudget(r: Reply) {
    val left = r.header("RateLimit-Remaining")?.trim()?.toDoubleOrNull() ?: return
    val reset = r.header("RateLimit-Reset")?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }?.coerceAtMost(3600.0) ?: 0.0
    SpicyWindow.limit = r.header("RateLimit-Limit")?.trim()?.toDoubleOrNull()?.toInt() ?: 0
    SpicyWindow.left = left.toInt()
    SpicyWindow.reset = reset
    SpicyWindow.at = System.currentTimeMillis()
    // A spent window refuses whatever comes next; notice at zero, not at the first 429.
    if (left <= 0) spicyHush(if (reset > 0) reset else 60.0, "out of requests (${SpicyWindow.limit.takeIf { it > 0 } ?: "?"} a window)")
}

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

private val TRACK_LINK = Regex("(?:spotify:track:|open\\.spotify\\.com/(?:intl-[A-Za-z-]+/)?(?:embed/)?track/)([A-Za-z0-9]{22})")

/**
 * The Spotify track id in what the reader typed or pasted: the id itself,
 * `spotify:track:<id>`, or an open.spotify.com track link (with `?si=...`).
 * Null where it holds none.
 */
fun spotifyTrackIdOf(text: String): String? {
    val t = text.trim()
    if (SPICY_ID.matches(t)) return t
    return TRACK_LINK.find(t)?.groupValues?.get(1)
}

/** Tracks whose last ask failed temporarily, and when they may be asked again. */
private val spicyFailed = java.util.concurrent.ConcurrentHashMap<String, Long>()

fun fromSpicy(tid: String, http: Http, walk: Walk): JsonObject? {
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
    // Held back, not failed: the song on screen may still ask for this one.
    spicyReserved(walk.background)?.let { walk.blame(it, "spicy"); return null }
    val (r, why) = spicyGet("/v1/lyrics/$id", http)
    if (r == null) {
        spicyFailed[id] = System.currentTimeMillis() + (SPICY_FAIL_WAIT * 1000).toLong()
        walk.blame(why, "spicy")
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
    val doc = body?.get("Body") as? JsonObject ?: run { walk.blame("the answer carried no document", "spicy"); return null }
    return spicyDocked(doc, id, at = System.currentTimeMillis() / 1000.0)
}

/**
 * A Spicy document as this project keeps them: no zero-width spaces, a short
 * catalogue code, credits where the readers look -- and `_spicy` with the time
 * it was fetched (`_spicy_at`), whatever its catalogue code says: what marks it
 * as the API's (never saved or handed out) and what the keep limit reads.
 */
internal fun spicyDocked(doc: JsonObject, tid: String, at: Double = 0.0): JsonObject {
    val out = LinkedHashMap<String, JsonElement>()
    for ((k, v) in unzwspBody(doc) as JsonObject) out[k] = v
    val was = (out["source"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    SPICY_CODES[was]?.let { out["source"] = JsonPrimitive(it) }
    val credit = out.remove("UploadAttribution")
    if (credit is JsonObject && credit.isNotEmpty() && "TTMLUploadMetadata" !in out) out["TTMLUploadMetadata"] = credit
    if ((out["id"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) out["id"] = JsonPrimitive(tid)
    out["_spicy"] = JsonPrimitive(true)
    if (at > 0 || "_spicy_at" !in out) out["_spicy_at"] = JsonPrimitive(at)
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

/**
 * Spicy's /v1/tracks/search, best first. One request per song a run; a refusal
 * waits before asking again. [lookAhead] refuses while the window is low, so
 * lyrics keep their share.
 */
fun spicySearch(title: String, artist: String, album: String, sec: Double, http: Http,
                lookAhead: Boolean = false): List<SpicyHit> {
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
    spicyReserved(lookAhead)?.let { throw SpicyRefused(it) }
    val (r, why) = spicyGet("/v1/tracks/search?$q", http)
    if (r == null) {
        spicySearchFailed[k] = System.currentTimeMillis() + (SPICY_FAIL_WAIT * 1000).toLong()
        throw SpicyRefused(why)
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
 *
 * Asked without the album, as the desktop asks: an edition's name ("Hot Fuss
 * (Deluxe Edition)") makes the search miss the song outright. The album is
 * only sent where the name alone is ambiguous -- releases with the same title
 * and the same artists (featured ones included) that differ in length -- and
 * then only taken where that search names one of those same releases exact.
 */
fun spicyTrackId(title: String, artist: String, album: String, sec: Double, http: Http,
                 clean: Boolean = false, lookAhead: Boolean = false): String? {
    val rows = spicySearch(title, artist, "", sec, http, lookAhead = lookAhead)
    val top = rows.firstOrNull()?.takeIf { it.tier == "exact" } ?: return null
    if (album.isNotBlank() && releasesDiffer(top, rows)) {
        val named = runCatching { spicySearch(title, artist, album, sec, http, lookAhead = lookAhead) }.getOrDefault(emptyList())
        named.firstOrNull()?.takeIf { it.tier == "exact" && sameRelease(it, top) }?.let { return pressing(it, named, clean) }
    }
    return pressing(top, rows, clean)
}

/** [top]'s id, or the explicit (clean with [clean]) pressing of the same cut where another exact result is one. */
private fun pressing(top: SpicyHit, rows: List<SpicyHit>, clean: Boolean): String {
    if (top.explicit == !clean) return top.id
    return rows.firstOrNull {
        it !== top && it.tier == "exact" && it.explicit == !clean && kotlin.math.abs(it.duration - top.duration) <= SPICY_SAME_CUT
    }?.id ?: top.id
}

private fun plainName(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")

/** The same title (a "(feat. ...)" in it counts) by the same artists, featured ones included. */
internal fun sameRelease(a: SpicyHit, b: SpicyHit): Boolean =
    plainName(a.title) == plainName(b.title) && a.artists.map(::plainName).toSet() == b.artists.map(::plainName).toSet()

/** Whether [rows] hold releases of [top]'s name and artists whose lengths are not one cut. */
internal fun releasesDiffer(top: SpicyHit, rows: List<SpicyHit>): Boolean {
    val lengths = rows.filter { sameRelease(it, top) }
        .flatMap { r -> listOf(r.duration) + r.variants.map { it.second } }.filter { it > 0 }
    return lengths.size > 1 && lengths.max() - lengths.min() > SPICY_SAME_CUT
}

/*
 * What is kept between runs: Spotify ids found for songs from other players
 * (`spotify_id_known` / `spotify_id_keep`, with the "searched" mark) and the
 * twin pressings Spicy's search grouped (`spicy-twins.json`, a week).
 */

private const val IDS_KEY = "spotify-ids.json"
private const val TWINS_KEY = "spicy-twins.json"
private const val TWIN_TTL = 7 * 86400.0

private val keptLock = Any()
private val keptMaps = HashMap<String, MutableMap<String, JsonElement>>()

private fun keptMap(store: Store, key: String): MutableMap<String, JsonElement> =
    keptMaps.getOrPut(key) {
        runCatching { Json.parseToJsonElement(store.read(key) ?: "{}").jsonObject.toMutableMap() }.getOrNull() ?: mutableMapOf()
    }

private fun keptGet(store: Store, key: String, k: String): JsonElement? = synchronized(keptLock) { keptMap(store, key)[k] }

private fun keptPut(store: Store, key: String, values: Map<String, JsonElement>) = synchronized(keptLock) {
    val m = keptMap(store, key)
    m.putAll(values)
    runCatching { store.write(key, JsonObject(m).toString()) }
}

/** A Spotify id found for this song before, kept on disk. */
fun spotifyIdKnown(store: Store, tid: String): String? =
    (keptGet(store, IDS_KEY, tid) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }

/** Whether the kept id for this song came from (or was checked by) Spicy's search. */
fun spotifyIdSearched(store: Store, tid: String): Boolean = keptGet(store, IDS_KEY, "s:$tid") != null

fun spotifyIdKeep(store: Store, tid: String, sid: String, searched: Boolean = false) =
    keptPut(store, IDS_KEY, buildMap {
        put(tid, JsonPrimitive(sid))
        if (searched) put("s:$tid", JsonPrimitive(1))
    })

/**
 * The Spotify track a non-Spotify player's song is, or null: what Spicy
 * Lyrics' search names exact, by the Apple card's names first where it has
 * one -- the desktop's `_spotify_id`. A kept id is searched once more unless
 * the search found it: ids kept before can be another pressing's.
 *
 * Throws [SpicyRefused] where the search could not be made and nothing was
 * kept; a refusal with a kept id answers with that id, and keeps nothing.
 */
fun spicyIdFor(tid: String, meta: Track, http: Http, store: Store, card: ((Track) -> Card?)? = null): String? {
    val known = spotifyIdKnown(store, tid)
    if (known != null && spotifyIdSearched(store, tid)) return known
    if (meta.title.isBlank()) return known
    val metas = mutableListOf(meta)
    runCatching { card?.invoke(meta) }.getOrNull()?.let { c ->
        val named = meta.copy(title = c.title.ifEmpty { meta.title }, artist = c.artist.ifEmpty { meta.artist },
                              length = if (c.length > 0) c.length else meta.length)
        if (named != meta) metas.add(0, named)
    }
    var found: String? = null
    val seen = HashSet<Pair<String, String>>()
    for (m in metas) {
        if (!seen.add(m.title to m.artist)) continue
        found = try {
            spicyTrackId(m.title, m.artist, m.album, m.length, http, clean = m.explicit == false)
        } catch (e: SpicyRefused) {
            if (known != null) return known      // not asked: not kept as "none" either
            throw e
        }
        if (found != null) break
    }
    // Unfound now: the kept one stays, checked.
    val kept = found ?: known ?: return null
    spotifyIdKeep(store, tid, kept, searched = true)
    return kept
}

/** The other releases Spicy's search groups with [tid], nearest length first, within TWIN_SLACK; null where no result holds it. */
private fun twinGroup(tid: String, rows: List<SpicyHit>): List<String>? {
    for (r in rows) {
        val group = listOf(r.id to r.duration) + r.variants
        val own = group.firstOrNull { it.first == tid }?.second ?: continue
        return group.withIndex()
            .filter { (_, p) -> p.first != tid && kotlin.math.abs(p.second - own) <= TWIN_SLACK }
            .sortedWith(compareBy({ kotlin.math.abs(it.value.second - own) }, { it.index }))
            .map { it.value.first }
    }
    return null
}

/**
 * Other Spotify pressings of [tid]'s recording, from how Spicy's search groups
 * releases -- `spicy_twins`: a search this run made, else one asked by
 * [meta]'s name (look-ahead, so lyrics keep their share). Kept a week. A
 * search that could not be made goes into [misses] and is not kept.
 */
fun spicyTwins(tid: String, meta: Track? = null, http: Http? = null, store: Store = NoStore,
               misses: MutableList<String>? = null): List<String> {
    (keptGet(store, TWINS_KEY, "s:$tid") as? JsonObject)?.let { was ->
        val t = (was["t"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        if (System.currentTimeMillis() / 1000.0 - t < TWIN_TTL)
            return (was["ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }
    var got: List<String>? = null
    for (rows in spicyFound.values) {
        if (rows.any { r -> r.id == tid || r.variants.any { it.first == tid } }) { got = twinGroup(tid, rows); break }
    }
    if (got == null) {
        if (meta == null || meta.title.isBlank() || http == null) return emptyList()
        val rows = try {
            spicySearch(meta.title, meta.artist, "", meta.length, http, lookAhead = true)
        } catch (_: SpicyRefused) {
            misses?.add("search")
            return emptyList()                   // not asked: not kept as "none"
        }
        got = twinGroup(tid, rows).orEmpty()
    }
    keptPut(store, TWINS_KEY, mapOf("s:$tid" to buildJsonObject {
        put("ids", JsonArray(got.map { JsonPrimitive(it) }))
        put("t", System.currentTimeMillis() / 1000.0)
    }))
    return got
}

/*
 * The explicit pressing of a song, from Spotify's public pages -- the
 * desktop's `explicit_twin` (stream_source.py). No login: the track page, the
 * artist page and album embeds carry what it needs.
 */

private const val PAGE_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
private val INITIAL_STATE = Regex("<script id=\"initialState\" type=\"text/plain\">([^<]+)</script>")
private val NEXT_DATA = Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

private fun spPage(http: Http, path: String): String =
    http.get("https://open.spotify.com/$path", "text/html", mapOf("User-Agent" to PAGE_UA))?.decodeToString()
        ?: throw SpicyRefused("Spotify's page for $path did not load")

/** The data behind one of Spotify's public pages (its initialState). */
private fun spState(http: Http, path: String): JsonObject {
    val m = INITIAL_STATE.find(spPage(http, path)) ?: return JsonObject(emptyMap())
    return Json.parseToJsonElement(String(java.util.Base64.getDecoder().decode(m.groupValues[1].trim()))).jsonObject
}

private fun spEmbed(http: Http, kind: String, sid: String): JsonObject {
    val m = NEXT_DATA.find(spPage(http, "embed/$kind/$sid")) ?: return JsonObject(emptyMap())
    return Json.parseToJsonElement(m.groupValues[1]).jsonObject.at("props", "pageProps", "state", "data", "entity") ?: JsonObject(emptyMap())
}

private fun JsonObject.at(vararg path: String): JsonObject? {
    var o: JsonObject? = this
    for (k in path) o = o?.get(k) as? JsonObject
    return o
}

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.list(vararg path: String): List<JsonObject> {
    val parent = if (path.size > 1) at(*path.dropLast(1).toTypedArray()) else this
    return (parent?.get(path.last()) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
}

private fun lastPart(uri: String) = uri.substringAfterLast(':')
private fun firstWord(s: String) = s.lowercase().replace(Regex("\\W+"), " ").trim().split(" ").firstOrNull().orEmpty()

/**
 * The explicit Spotify pressing of [sid] (same name, same length) where [sid]
 * is not one; "" where it is, or none is found. Its artist's top tracks first,
 * then their releases, its own album's name first.
 */
internal fun explicitTwinOf(sid: String, http: Http): String {
    val tr = spState(http, "track/$sid").at("entities", "items", "spotify:track:$sid") ?: return ""
    if (tr.at("contentRating")?.str("label") == "EXPLICIT") return ""
    val name = tr.str("name").trim().lowercase()
    val ms = tr.at("duration")?.str("totalMilliseconds")?.toDoubleOrNull() ?: 0.0
    val aid = lastPart(tr.list("firstArtist", "items").firstOrNull()?.str("uri").orEmpty())
    if (name.isEmpty() || ms <= 0 || aid.isEmpty()) return ""
    fun same(n: String, dur: Double) = n.trim().lowercase() == name && kotlin.math.abs(dur - ms) <= TWIN_SLACK * 1000
    val d = spState(http, "artist/$aid").at("entities", "items", "spotify:artist:$aid", "discography") ?: return ""
    for (it in d.list("topTracks", "items")) {
        val t = it.at("track") ?: continue
        if (same(t.str("name"), t.at("duration")?.str("totalMilliseconds")?.toDoubleOrNull() ?: 0.0) &&
            t.at("contentRating")?.str("label") == "EXPLICIT") return lastPart(t.str("uri"))
    }
    val own = tr.at("albumOfTrack")?.str("uri").orEmpty()
    val stem = firstWord(tr.at("albumOfTrack")?.str("name").orEmpty())
    val rels = mutableListOf<JsonObject>()
    for (sec in listOf("popularReleasesAlbums", "albums", "singles")) {
        for (r in d.list(sec, "items")) {
            val xs = if ("releases" in r) r.list("releases", "items") else listOf(r)
            for (x in xs) {
                val uri = x.str("uri")
                if (uri.isNotEmpty() && uri != own && x.str("type") != "COMPILATION" && rels.none { it.str("uri") == uri }) rels.add(x)
            }
        }
    }
    for (x in rels.sortedBy { firstWord(it.str("name")) != stem }.take(8)) {
        for (t in spEmbed(http, "album", lastPart(x.str("uri"))).list("trackList")) {
            if ((t["isExplicit"] as? JsonPrimitive)?.booleanOrNull == true &&
                same(t.str("title"), t.str("duration").toDoubleOrNull() ?: 0.0)) return lastPart(t.str("uri"))
        }
    }
    return ""
}

/** [explicitTwinOf], kept a week; a lookup that failed is not kept, and asked again next play. */
fun explicitTwin(sid: String, http: Http, store: Store = NoStore): String {
    (keptGet(store, TWINS_KEY, "x:$sid") as? JsonObject)?.let { was ->
        val t = (was["t"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        if (System.currentTimeMillis() / 1000.0 - t < TWIN_TTL) return (was["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }
    val got = runCatching { explicitTwinOf(sid, http) }.getOrNull() ?: return ""
    keptPut(store, TWINS_KEY, mapOf("x:$sid" to buildJsonObject {
        put("id", got)
        put("t", System.currentTimeMillis() / 1000.0)
    }))
    return got
}

/** How much a Spicy answer is worth: a community syllable sync 3, a community line sync 2, a catalogue's 1, nothing 0. */
fun spicyRank(doc: JsonObject?): Int {
    if (doc == null) return 0
    if (!communitySync(doc)) return 1
    return if ((lyrics.document.payload(doc)["Type"] as? JsonPrimitive)?.contentOrNull == "Syllable") 3 else 2
}

/** The explicit pressing's document, kept per played track as the first uncensor donor; empty once swapped in. */
private val explicitDonors = java.util.concurrent.ConcurrentHashMap<String, JsonObject>()

/** Played tracks whose Spicy answer left a pressing unasked: shown, but not final. */
private val spicyUnsettledFor = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

/** The explicit pressing's words for [key]'s masked ones, or null -- `_EXPLICIT_DONOR`. */
fun explicitDonor(key: String): JsonObject? = explicitDonors[key]?.takeIf { it.isNotEmpty() }

/** Whether [key]'s Spicy answer may not be final (a pressing could not be asked) -- the desktop's `flawed`. */
fun spicyUnsettled(key: String): Boolean = key in spicyUnsettledFor

/** [fromSpicy] for [sid], and whether it was refused rather than answered "none". */
private fun spicyAsk(sid: String, http: Http, walk: Walk): Pair<JsonObject?, Boolean> {
    val w = Walk({ walk.walking() }).also { it.background = walk.background }
    val doc = fromSpicy(sid, http, w)
    return doc to (doc == null && w.faultsNow().isNotEmpty())
}

/**
 * [fromSpicy], swapped for a twin pressing's better sync or the explicit
 * pressing's unmasked one -- `spicy_best`. [key] is the played track, which
 * the explicit pressing's words are kept under for the uncensoring.
 */
fun fromSpicyBest(tid: String, http: Http, walk: Walk, meta: Track? = null, store: Store = NoStore,
                  key: String = tid): JsonObject? {
    spicyUnsettledFor.remove(key)
    explicitDonors.remove(key)
    val w = Walk({ walk.walking() }).also { it.background = walk.background }
    val doc = fromSpicy(tid, http, w)
    // The played id's own refusal is the walk's to show, and ends it: no swap without an answer.
    for ((who, why) in w.faultsNow()) walk.blame(why, who)
    if (doc == null && w.faultsNow().isNotEmpty()) return null
    val misses = mutableListOf<String>()
    val out = spicySwap(tid, doc, meta, http, walk, store, key, misses)
    if (misses.isNotEmpty()) spicyUnsettledFor.add(key)
    return out
}

private fun spicySwap(tid: String, first: JsonObject?, meta: Track?, http: Http, walk: Walk, store: Store,
                      key: String, misses: MutableList<String>): JsonObject? {
    var doc = first
    if (spicyRank(doc) < 3) {
        var best: JsonObject? = null
        var bestRank = spicyRank(doc)
        for (twin in spicyTwins(tid, meta, http, store, misses).take(TWIN_TRIES)) {
            val (other, refused) = spicyAsk(twin, http, walk)
            if (refused) { misses.add(twin); break }        // not asking the rest: the window is short
            if (spicyRank(other) > bestRank) {
                best = JsonObject(other!! + ("_twin" to JsonPrimitive(twin)))
                bestRank = spicyRank(other)
                if (bestRank == 3) break
            }
        }
        doc = best ?: doc
    }
    val sid = (doc?.get("_twin") as? JsonPrimitive)?.contentOrNull ?: tid
    return explicitWords(doc, sid, key, meta, http, walk, store, misses)
}

/**
 * A masked document for a pressing that is not the explicit one: the explicit
 * pressing's own where it is as good and less masked, else that one kept as
 * the first uncensor donor for [key]. Not where the player says its cut is clean.
 */
private fun explicitWords(doc: JsonObject?, sid: String, key: String, meta: Track?, http: Http, walk: Walk,
                          store: Store, misses: MutableList<String>): JsonObject? {
    explicitDonors.remove(key)
    if (doc == null || meta?.explicit == false || maskedWords(doc) == 0) return doc
    val ex = explicitTwin(sid, http, store)
    if (ex.isEmpty()) return doc
    val (other, refused) = spicyAsk(ex, http, walk)
    if (refused) misses.add(ex)
    if (other == null) return doc
    if (spicyRank(other) >= spicyRank(doc) && maskedWords(other) < maskedWords(doc)) {
        explicitDonors[key] = JsonObject(emptyMap())          // found: its leftover masks are still asked about
        return JsonObject(other + ("_twin" to JsonPrimitive(ex)))
    }
    explicitDonors[key] = other
    return doc
}

/*
 * What may not leave as a file -- `community_sync` and `spicy_made` from the
 * desktop's `lyric_sources.py`. Spicy Lyrics' terms let its syncs be shown,
 * not downloaded: so the editor takes none of its answers in (its Save and
 * Export would hand the sync over as a TTML), and the viewer's Save writes
 * Apple Music's sync in place of a community one.
 */

/** Whether this is a Spicy Lyrics community sync: shown here, never saved or handed out as a file. */
fun communitySync(body: JsonObject?): Boolean =
    (lyrics.document.payload(body)["source"] as? JsonPrimitive)?.contentOrNull == "spl"

/**
 * Whether the Spicy Lyrics API answered with this, whichever catalogue -- the
 * desktop's `spicy_made`. Its terms let these be shown, never downloaded:
 * nothing saves, exports, hands out or edits one; Apple Music's is offered instead.
 */
fun spicyMade(body: JsonObject?): Boolean {
    val said = lyrics.document.payload(body)
    fun mark(k: String) = (said[k] as? JsonPrimitive)?.contentOrNull
    // `_spicy`: stamped on every document the API answered with (spicyDocked),
    // whatever its catalogue code says -- an "unknown" one included -- and sent
    // by the other device beside lyrics it hands over (Mild Connect's meta).
    // `_alone`: a blend that lent nothing, so Spicy's sync as it came.
    return (said["_spicy"] as? JsonPrimitive)?.booleanOrNull == true || mark("_spicy") == "1" ||
        mark("_source") == "spicy" || mark("_alone") == "spicy" ||
        mark("source") in setOf("spl", "aml", "spt")
}

/** Spicy's terms: refetch or discard within 30 days of fetching -- `SPICY_MAX_AGE`. */
const val SPICY_MAX_AGE = 28 * 86400.0

/**
 * Whether [doc] holds anything of Spicy's fetched longer ago than the terms
 * let it be kept -- `spicy_stale`. A copy that cannot say when it was fetched
 * (kept before `_spicy_at` existed) is stale.
 */
fun spicyStale(doc: JsonObject?): Boolean {
    if (!spicyMade(doc)) return false
    val at = (lyrics.document.payload(doc)["_spicy_at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    return at <= 0 || System.currentTimeMillis() / 1000.0 - at > SPICY_MAX_AGE
}

/** The keys that say a document carries Spicy's data, copied from [src] where it does -- `spicy_stamp`. */
fun spicyStamp(src: JsonObject?): Array<Pair<String, JsonElement?>> {
    if (!spicyMade(src)) return emptyArray()
    val at = (lyrics.document.payload(src)["_spicy_at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    return arrayOf("_spicy" to JsonPrimitive(true), "_spicy_at" to JsonPrimitive(at))
}
