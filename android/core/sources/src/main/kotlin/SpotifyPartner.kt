package lyrics.sources

import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Spotify's catalogue searched the way its own web player searches it -- the
 * search box's "searchSuggestions" query -- which is what the desktop's
 * JS_SEARCH asks through Spicetify, in the same row shape. The public Web API
 * turns the web player's token away (every web player shares its one quota,
 * so the answer is a 429 from the first request) and a developer app in
 * development mode is refused search outright; this is the door that works.
 *
 * Everything here goes to Spotify and nowhere else: the token to
 * api-partner.spotify.com, and the query's id is read from the web player's
 * own script on open.spotify.com / open.spotifycdn.com when first needed, so a
 * new web player does not strand the shipped id. That id is a persisted
 * query -- the web player's name for a search it is allowed to make -- and a
 * wrong one is answered with an error, never with someone else's results.
 */
class SpotifyPartner(private val token: () -> String) {
    @Volatile private var hash = ""
    @Volatile private var hashReadAt = 0L
    @Volatile var lastFault = ""
        private set

    private val ua = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    /**
     * Tracks for [q], in the Web API's row shape (name, id, duration_ms,
     * artists[].name) so the matching after it is shared; null where the
     * search could not be made at all -- no token, a refusal -- as against an
     * empty list, which is Spotify saying it has nothing.
     */
    fun search(q: String): List<JsonObject>? {
        val tok = token().ifEmpty {
            lastFault = "no Spotify web-player token"
            return null
        }
        val first = ask(q, tok, queryHash())
        if (first != null || !stale) return first
        // The shipped or remembered id no longer answers: read the web
        // player's current one and try once more.
        hashReadAt = 0L
        return ask(q, tok, queryHash(fresh = true))
    }

    @Volatile private var stale = false

    private fun ask(q: String, tok: String, h: String): List<JsonObject>? {
        stale = false
        val body = buildJsonObject {
            put("variables", buildJsonObject {
                put("query", q); put("limit", 10); put("numberOfTopResults", 10); put("offset", 0)
                put("includeAuthors", false); put("includeAlbumPreReleases", false)
                put("includeEpisodeContentRatingsV2", false)
            })
            put("operationName", "searchSuggestions")
            put("extensions", buildJsonObject {
                put("persistedQuery", buildJsonObject { put("version", 1); put("sha256Hash", h) })
            })
        }.toString()
        val req = Request.Builder().url("https://api-partner.spotify.com/pathfinder/v2/query")
            .post(body.toRequestBody("application/json;charset=UTF-8".toMediaType()))
            .header("Authorization", "Bearer $tok")
            .header("App-Platform", "WebPlayer")
            .header("User-Agent", ua)
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .build()
        return runCatching {
            Net.client.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                val data = (o?.get("data") as? JsonObject)?.get("searchV2") as? JsonObject
                if (!r.isSuccessful || data == null) {
                    val said = (o?.get("errors") as? JsonArray)?.firstOrNull()
                        ?.let { (it as? JsonObject)?.textOf("message") }.orEmpty()
                    stale = "PersistedQuery" in text || (r.isSuccessful && data == null)
                    lastFault = "Spotify web search refused (HTTP ${r.code})" + if (said.isNotEmpty()) ": $said" else ""
                    return null
                }
                lastFault = ""
                val items = ((data["topResultsV2"] as? JsonObject)?.get("itemsV2") as? JsonArray).orEmpty()
                items.mapNotNull { w ->
                    val t = ((w as? JsonObject)?.get("item") as? JsonObject)?.get("data") as? JsonObject
                        ?: return@mapNotNull null
                    if (t.textOf("__typename") != "Track") return@mapNotNull null
                    rowOf(t)
                }
            }
        }.getOrElse { lastFault = "could not reach Spotify (${it.message})"; null }
    }

    /** The persisted query's id: the web player's current one where it could be read, else the shipped one. */
    @Synchronized
    private fun queryHash(fresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!fresh && hash.isNotEmpty()) return hash
        if (fresh && now - hashReadAt < 10 * 60_000L) return hash.ifEmpty { SHIPPED }
        hashReadAt = now
        hash = runCatching { readHash() }.getOrNull() ?: hash.ifEmpty { SHIPPED }
        return hash
    }

    /** Reads the id out of the web player's main script, which open.spotify.com links. */
    private fun readHash(): String? {
        fun get(url: String) = Net.client.newCall(Request.Builder().url(url).header("User-Agent", ua).build())
            .execute().use { if (it.isSuccessful) it.body?.string() else null }
        val page = get("https://open.spotify.com/") ?: return null
        val scripts = SCRIPT.findAll(page).map { it.groupValues[1] }
            .filter { it.startsWith("https://open.spotifycdn.com/") && "web-player" in it }.toList()
        for (s in scripts) {
            val js = get(s) ?: continue
            QUERY.find(js)?.let { return it.groupValues[1] }
        }
        return null
    }

    // ---- any of the web player's queries -------------------------------

    private val hashes = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var scriptsAt = 0L
    @Volatile private var scripts: List<String> = emptyList()

    /**
     * One of the web player's own queries -- `fetchPlaylist`,
     * `fetchLibraryTracks`, `home` -- by name, its id read from the web
     * player's scripts as [search]'s is. The reply's `data`, or null.
     */
    fun query(op: String, variables: JsonObject): JsonObject? {
        val tok = token().ifEmpty { lastFault = "no Spotify web-player token"; return null }
        val known = hashes[op] ?: KNOWN[op]
        val first = known?.let { runQuery(op, variables, tok, it) }
        if (first != null) return first
        val fresh = readOp(op) ?: return null
        if (fresh == known) return null
        hashes[op] = fresh
        return runQuery(op, variables, tok, fresh)
    }

    private fun runQuery(op: String, variables: JsonObject, tok: String, h: String): JsonObject? {
        val body = buildJsonObject {
            put("variables", variables)
            put("operationName", op)
            put("extensions", buildJsonObject {
                put("persistedQuery", buildJsonObject { put("version", 1); put("sha256Hash", h) })
            })
        }.toString()
        val req = Request.Builder().url("https://api-partner.spotify.com/pathfinder/v2/query")
            .post(body.toRequestBody("application/json;charset=UTF-8".toMediaType()))
            .header("Authorization", "Bearer $tok").header("App-Platform", "WebPlayer")
            .header("User-Agent", ua).header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/").build()
        return runCatching {
            Net.client.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                val data = runCatching { Json.parseToJsonElement(text).jsonObject["data"] as? JsonObject }.getOrNull()
                if (!r.isSuccessful || data == null) {
                    lastFault = "Spotify refused $op (HTTP ${r.code}): " + text.take(300).replace('\n', ' ')
                    System.err.println("MildLyrics spotify $op: $lastFault")
                    null
                }
                else { lastFault = ""; data }
            }
        }.getOrElse { lastFault = "could not reach Spotify (${it.message})"; null }
    }

    /** [op]'s id, out of whichever of the web player's scripts names it. */
    @Synchronized
    private fun readOp(op: String): String? {
        fun get(url: String) = runCatching {
            Net.client.newCall(Request.Builder().url(url).header("User-Agent", ua).build())
                .execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull()
        val now = System.currentTimeMillis()
        if (scripts.isEmpty() || now - scriptsAt > 30 * 60_000L) {
            val page = get("https://open.spotify.com/") ?: return null
            scripts = SCRIPT.findAll(page).map { it.groupValues[1] }
                .filter { it.startsWith("https://open.spotifycdn.com/") && "web-player" in it }.toList()
            scriptsAt = now
        }
        val want = Regex(""""${Regex.escape(op)}","query","([0-9a-f]{64})"""")
        for (s in scripts) want.find(get(s) ?: continue)?.let { return it.groupValues[1] }
        return null
    }

    companion object {
        /** searchSuggestions as of web-player.da8b87c8.js (September 2026). */
        const val SHIPPED = "b50ebd72524415b132ddaca04158fd7aca529da28be322c9924643c0633df5bd"
        private val SCRIPT = Regex("""src="(https://[^"]+\.js)"""")
        private val QUERY = Regex(""""searchSuggestions","query","([0-9a-f]{64})"""")

        /** The ids as of web-player.2c9a67a0.js (November 2026); read afresh when refused. */
        private val KNOWN = mapOf(
            "fetchPlaylist" to "21ea11a6ac75a5f3e01fd365d29c18e0a4a8b7dc09f89bbb5d73910190c6acaf",
            "fetchLibraryTracks" to "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240",
            "home" to "5fb7da7a03ee2776c0670856609cb85a189a3cecc36cc160b91cde79063b9cf1",
            "queryAlbumTracks" to "0b6ce3511e1b02e4a40fa95440f992acbe85080eb308af9194322d708fc1914f")

        /** One search hit as the Web API would have given it. */
        fun rowOf(t: JsonObject): JsonObject {
            val uri = t.textOf("uri")
            val id = t.textOf("id").ifEmpty { uri.substringAfterLast(':') }
            val artists = ((t["artists"] as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapNotNull {
                ((it as? JsonObject)?.get("profile") as? JsonObject)?.textOf("name")?.takeIf { n -> n.isNotEmpty() }
            }
            val ms = ((t["duration"] as? JsonObject)?.get("totalMilliseconds") as? JsonPrimitive)?.longOrNull ?: 0L
            return buildJsonObject {
                put("name", t.textOf("name"))
                put("id", id)
                put("uri", uri)
                put("duration_ms", ms)
                put("artists", buildJsonArray { artists.forEach { n -> add(buildJsonObject { put("name", n) }) } })
            }
        }
    }
}
