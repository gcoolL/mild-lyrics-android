package lyrics.sources

import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.Request
import java.util.Base64

/**
 * Spotify, for finding a song's Spotify id when the player playing it is NOT
 * Spotify, so Spicy Lyrics (which is asked by Spotify id) can answer for it --
 * by the web player's own search ([SpotifyPartner]), and, where the reader
 * logged in with a Client ID, the Web API: what their account is playing
 * right now, and ISRC searches.
 *
 * A refresh token is only exchanged for an access token together with the id
 * of the app that issued it, so that is asked for too; the secret only where
 * that app has one (a token from a PKCE login needs none). Spotify may hand
 * back a NEW refresh token when it refreshes -- [onRotate] is told, so the
 * setting is kept current and the token does not stop working next time.
 */
private const val REFRESH = "refresh"

class SpotifyWeb(
    private val refresh: () -> String,
    private val clientId: () -> String,
    private val secret: () -> String = { "" },
    private val onRotate: (String) -> Unit = {},
    /** The in-app login's `sp_dc` cookie; only to tell when the reader logs in again or out. */
    private val spDc: () -> String = { "" },
    /**
     * The web player's own token, where one can be had ("" otherwise) -- the
     * phone's stand-in for the desktop taking the running Spotify app's. Only
     * for searching (see [SpotifyPartner]): the public Web API turns it away.
     */
    webToken: (() -> String)? = null,
) {
    private val partner = webToken?.let { SpotifyPartner(it) }
    @Volatile private var token = ""
    @Volatile private var expires = 0L
    @Volatile var lastFault = ""
        private set

    /** Which login this is; changes when the reader logs in, out, or as someone else. */
    val signature get() = spDc().trim() + "|" + refresh().trim()

    val configured get() = refresh().isNotBlank() && clientId().isNotBlank()

    /** Whether a song can be looked up at all: through the web player's search, or a login. */
    val canSearch get() = partner != null || configured

    /**
     * A live Web API token, from the Client ID login; "" while Spotify has
     * asked it to wait (a 429). The web player's token is not one: the Web
     * API turns it away, so it only ever searches ([SpotifyPartner]).
     */
    fun accessToken(): String {
        waitNote = null
        if (configured && !hushed(REFRESH)) {
            val t = refreshed()
            if (t.isNotEmpty() && !hushed(t)) return t
        }
        waitNote?.let { lastFault = it }
        return ""
    }

    /** Per token (or [REFRESH] for the token endpoint): until when Spotify asked to be left alone. */
    private val hushUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var waitNote: String? = null

    private fun hushed(key: String): Boolean {
        val left = (hushUntil[key] ?: return false) - System.currentTimeMillis()
        if (left <= 0) { hushUntil.remove(key); return false }
        waitNote = "Spotify asked this login to wait; ${(left + 999) / 1000}s left"
        return true
    }

    /** Honour a 429: the login that got it is not used again until Spotify said it may be. */
    private fun heed(r: okhttp3.Response, key: String) {
        if (r.code != 429) return
        val secs = r.header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(1, 3600) ?: 30L
        hushUntil[key] = System.currentTimeMillis() + secs * 1000
    }

    @Volatile private var refreshFailedUntil = 0L

    @Synchronized
    private fun refreshed(): String {
        if (token.isNotEmpty() && System.currentTimeMillis() < expires - 60_000) return token
        if (System.currentTimeMillis() < refreshFailedUntil) return ""
        if (!configured) return ""
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh().trim())
            .add("client_id", clientId().trim())
            .build()
        val req = Request.Builder().url("https://accounts.spotify.com/api/token").post(form)
            .apply {
                if (secret().isNotBlank()) header("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString("${clientId().trim()}:${secret().trim()}".toByteArray()))
            }.build()
        return runCatching {
            Net.client.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                val o = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                if (!r.isSuccessful || o == null) {
                    lastFault = (o?.get("error_description") ?: o?.get("error"))?.jsonPrimitive?.contentOrNull
                        ?: "Spotify refused the token (HTTP ${r.code})"
                    heed(r, REFRESH)
                    refreshFailedUntil = System.currentTimeMillis() + 5 * 60_000L
                    return ""
                }
                token = o.textOf("access_token")
                expires = System.currentTimeMillis() + (o.numOf("expires_in").takeIf { it > 0 } ?: 3600.0).toLong() * 1000
                o.textOf("refresh_token").takeIf { it.isNotEmpty() && it != refresh() }?.let(onRotate)
                lastFault = ""
                token
            }
        }.getOrElse { lastFault = "could not reach Spotify (${it.message})"; "" }
    }

    fun forget() { token = ""; expires = 0L; refreshFailedUntil = 0L }

    /** A 401: the access token went stale. Only that is dropped -- not the failure memos. */
    private fun stale() { token = ""; expires = 0L }

    /** What the account is playing, as [playback] reports it. */
    data class Playback(
        val id: String, val title: String, val artist: String, val album: String,
        val art: String, val length: Double, val pos: Double, val playing: Boolean,
        /** System.nanoTime() / 1e9 when [pos] was true. */
        val at: Double,
    )

    /**
     * The account's playback on ANY device -- a PC, a speaker, this phone --
     * with where in the song it is. For following Spotify when no player on
     * this phone says anything. Null when nothing plays, or on any failure.
     */
    fun playback(): Playback? {
        val tok = accessToken().ifEmpty { return null }
        val asked = System.nanoTime() / 1e9
        val req = Request.Builder().url("https://api.spotify.com/v1/me/player/currently-playing")
            .header("Authorization", "Bearer $tok").build()
        return runCatching {
            Net.client.newCall(req).execute().use { r ->
                heed(r, tok); if (r.code == 401) stale()
                if (r.code != 200) {
                    if (r.code != 204) lastFault = "Spotify now-playing refused (HTTP ${r.code})"
                    return null
                }
                val back = System.nanoTime() / 1e9
                val o = Json.parseToJsonElement(r.body!!.string()).jsonObject
                val item = o["item"] as? JsonObject ?: return null
                if (item.textOf("type").let { it.isNotEmpty() && it != "track" }) return null
                val album = item["album"] as? JsonObject
                val art = ((album?.get("images") as? JsonArray)?.firstOrNull() as? JsonObject)?.textOf("url").orEmpty()
                Playback(
                    id = item.textOf("id"),
                    title = item.textOf("name"),
                    artist = (item["artists"] as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonObject)?.textOf("name") }.joinToString(", "),
                    album = album?.textOf("name").orEmpty(),
                    art = art,
                    length = item.numOf("duration_ms") / 1000.0,
                    pos = o.numOf("progress_ms") / 1000.0,
                    playing = o["is_playing"]?.jsonPrimitive?.booleanOrNull == true,
                    // Half the round trip: the best guess at when Spotify read its clock.
                    at = (asked + back) / 2,
                )
            }
        }.getOrNull()
    }

    /** The track this account is playing right now, anywhere, or null. */
    private fun playingNow(): JsonObject? {
        val tok = accessToken().ifEmpty { return null }
        val req = Request.Builder().url("https://api.spotify.com/v1/me/player/currently-playing")
            .header("Authorization", "Bearer $tok").build()
        return runCatching {
            Net.client.newCall(req).execute().use { r ->
                heed(r, tok)
                if (r.code != 200) return null
                Json.parseToJsonElement(r.body!!.string()).jsonObject["item"] as? JsonObject
            }
        }.getOrNull()
    }

    private fun search(q: String): List<JsonObject> = searchRaw(q).also { rows ->
        lastSearch = lastSearch + "search \"$q\": ${rows.size} result(s)${if (rows.isEmpty() && lastFault.isNotEmpty()) " ($lastFault)" else ""}" +
            rows.map { row ->
                val who = (row["artists"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.textOf("name") }.joinToString(", ")
                val len = (row.numOf("duration_ms") / 1000).toInt()
                "  ${row.textOf("name")} — $who (${len / 60}:${"%02d".format(len % 60)}) ${row.textOf("id")}"
            }
    }

    private fun searchRaw(q: String): List<JsonObject> {
        // The web player's search first. Not for an ISRC: its search box
        // does not take "isrc:" and would answer with whatever it guessed,
        // which the caller takes on trust.
        if (partner != null && !q.startsWith("isrc:")) {
            partner.search(q)?.let { lastFault = ""; return it }
            lastFault = partner.lastFault
            if (!configured) return emptyList()
            val web = lastFault
            return searchApi(q).also { if (it.isEmpty() && lastFault.isNotEmpty()) lastFault = "$web; $lastFault" }
        }
        return searchApi(q)
    }

    private fun searchApi(q: String): List<JsonObject> {
        val tok = accessToken().ifEmpty { return emptyList() }
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/search?${qs("q" to q, "type" to "track", "limit" to 10)}")
            .header("Authorization", "Bearer $tok").build()
        return runCatching {
            Net.client.newCall(req).execute().use { r ->
                heed(r, tok); if (r.code == 401) stale()
                // A refusal is a fault, not "no such song": the caller must not
                // keep it as a miss, or the song never gets asked again.
                if (!r.isSuccessful) {
                    // Spotify's own reason, where it gave one: a 403 alone
                    // cannot say which of its several refusals this is.
                    val said = runCatching {
                        val e = Json.parseToJsonElement(r.body!!.string()).jsonObject["error"]
                        (e as? JsonObject)?.textOf("message") ?: (e as? JsonPrimitive)?.contentOrNull
                    }.getOrNull().orEmpty()
                    lastFault = "Spotify search refused (HTTP ${r.code})" + if (said.isNotEmpty()) ": $said" else ""
                    return emptyList()
                }
                val o = Json.parseToJsonElement(r.body!!.string()).jsonObject
                ((o["tracks"] as? JsonObject)?.get("items") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            }
        }.getOrElse { lastFault = "could not reach Spotify (${it.message})"; emptyList() }
    }

    /**
     * This song's Spotify track id, or null. By ISRC first where there is one
     * -- the same recording by its registration code -- and then by name,
     * checked the way every other source here checks a match: the title, an
     * artist on the byline, the length.
     */
    /** What the last [trackId] asked and got back, one line per result, for showing. */
    @Volatile var lastSearch: List<String> = emptyList()
        private set

    fun trackId(meta: Track, isrc: String = ""): String? {
        lastFault = ""
        lastSearch = emptyList()
        // What Lyricify's login is for: the account's own "now playing". When
        // Spotify on some device is playing this very song, that IS its id --
        // no search, no guessing between versions.
        playingNow()?.let { row ->
            if (sameSong(row.textOf("name"), meta.title.trim())) return row.textOf("id").ifEmpty { null }
        }
        if (isrc.isNotBlank()) search("isrc:${isrc.trim()}").firstOrNull()?.textOf("id")?.takeIf { it.isNotEmpty() }
            ?.let { return it }
        val title = meta.title.trim()
        val artist = meta.artist.trim()
        if (title.isEmpty()) return null
        val lead = artist.split(",", "&", " feat", " ft.").first().trim()
        val rows = search("$title $lead".trim()).ifEmpty { search(title) }
        val named = rows.filter { row ->
            val who = (row["artists"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.textOf("name") }
                .joinToString(", ")
            sameSong(row.textOf("name"), title) && (artist.isEmpty() || sameArtist(who, artist).second)
        }
        // The length decides between versions; an unknown length, or no
        // version close enough, falls back to the best-ranked named match
        // only when the lengths are at least in the same ballpark.
        val len = meta.length
        val hit = if (len <= 0) named.firstOrNull()
            else named.firstOrNull { near(it.numOf("duration_ms") / 1000.0, len) }
                ?: named.firstOrNull { kotlin.math.abs(it.numOf("duration_ms") / 1000.0 - len) < 15 }
        return hit?.textOf("id")?.takeIf { it.isNotEmpty() }
    }
}
