package lyrics.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.*
import lyrics.clock.Reading
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Last.fm scrobbling: sign-in through the browser, "now playing", and a
 * scrobble at half the song or four minutes.
 *
 * Ported from the desktop's `lastfm.py`, with its API account -- scrobblers
 * ship theirs; the session key each listener allows is what speaks for them.
 * Plays that could not be sent wait on disk and go when Last.fm answers.
 */
class LastFm private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("mild-lastfm", Context.MODE_PRIVATE)
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "lastfm").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    /** Bumped on every change a screen shows. */
    var version by mutableIntStateOf(0)
        private set

    val user: String get() = prefs.getString("user", "").orEmpty()
    private val sk: String get() = prefs.getString("key", "").orEmpty()
    val signedIn: Boolean get() { @Suppress("UNUSED_EXPRESSION") version; return sk.isNotEmpty() }

    var scrobble: Boolean
        get() = prefs.getBoolean("scrobble", true)
        set(v) { prefs.edit().putBoolean("scrobble", v).apply(); version++ }

    /** Spotify scrobbles for itself when linked to Last.fm; off, so a play is not counted twice. */
    var spotifyToo: Boolean
        get() = prefs.getBoolean("spotify", false)
        set(v) { prefs.edit().putBoolean("spotify", v).apply(); version++ }

    /** The last failure, in words; empty when fine. */
    var note = ""
        private set
    @Volatile private var token = ""
    @Volatile private var tokenUntil = 0L

    // ------------------------------------------------------------ the API

    private class Failed(val code: Int, msg: String) : Exception(msg)

    private fun sign(p: Map<String, String>): String {
        val raw = p.keys.filter { it != "format" && it != "callback" }.sorted().joinToString("") { it + p[it] }
        return MessageDigest.getInstance("MD5").digest((raw + SECRET).toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun call(method: String, params: Map<String, String> = emptyMap(), post: Boolean = false): JsonObject {
        val p = linkedMapOf("method" to method, "api_key" to API_KEY) + params
        val all = p + ("api_sig" to sign(p)) + ("format" to "json")
        val body = all.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val c = (URL(if (post) API else "$API?$body").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 20_000
            setRequestProperty("User-Agent", "Mild Lyrics")
            if (post) { requestMethod = "POST"; doOutput = true }
        }
        // Connecting happens on the first write or read, so both stay inside the try:
        // with no network the DNS lookup throws here, and must not take the app down.
        val got = try {
            if (post) c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            runCatching { Json.parseToJsonElement(text.ifEmpty { "{}" }).jsonObject }
                .getOrElse { throw Failed(if (code >= 500) 0 else -code, "HTTP $code") }
        } catch (e: Failed) { throw e
        } catch (e: Exception) { throw Failed(0, if (e is java.net.UnknownHostException) "offline" else e.message ?: "no answer")
        } finally { c.disconnect() }
        got["error"]?.let { throw Failed((it as? JsonPrimitive)?.intOrNull ?: -1, got["message"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
        return got
    }

    // ------------------------------------------------------------ sign-in

    /** The button: sign in, open the page again, or sign out. */
    fun account(ctx: Context) {
        when {
            sk.isNotEmpty() -> signOut()
            token.isNotEmpty() && System.currentTimeMillis() < tokenUntil -> open(ctx, token)
            else -> signIn(ctx)
        }
    }

    private fun signIn(ctx: Context) {
        note = ""
        net.execute {
            val tok = try { call("auth.getToken")["token"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                      catch (e: Failed) { note = if (e.code != 0) "Last.fm refused: ${e.message}" else "Last.fm didn't answer"; bump(); return@execute }
            main.post { open(ctx, tok) }
        }
    }

    private fun open(ctx: Context, tok: String) {
        token = tok; tokenUntil = System.currentTimeMillis() + POLL_FOR_MS
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$AUTH_PAGE?api_key=$API_KEY&token=$tok"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        version++
        main.postDelayed(::check, POLL_MS)
    }

    /** Asked every few seconds until the page was allowed, or it is too late. */
    private fun check() {
        val tok = token
        if (sk.isNotEmpty() || tok.isEmpty()) return
        if (System.currentTimeMillis() > tokenUntil) { token = ""; note = "Sign-in timed out"; version++; return }
        net.execute {
            try {
                val s = call("auth.getSession", mapOf("token" to tok))["session"]?.jsonObject
                val key = s?.get("key")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (key.isNotEmpty()) {
                    prefs.edit().putString("user", s?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()).putString("key", key).apply()
                    token = ""; note = ""; bump(); return@execute
                }
            } catch (e: Failed) {
                if (e.code != NOT_YET && e.code != 0) { token = ""; note = "Sign-in failed: ${e.message}"; bump(); return@execute }
            }
            main.postDelayed(::check, POLL_MS)
        }
    }

    fun signOut() {
        prefs.edit().remove("user").remove("key").remove("queue").apply()
        token = ""; note = ""; version++
    }

    /** What the settings row says under "Last.fm". */
    fun said(): String {
        @Suppress("UNUSED_EXPRESSION") version
        val waiting = queue().size
        return when {
            sk.isNotEmpty() -> "Scrobbling as ${user.ifEmpty { "you" }}" + (if (waiting > 0) " · $waiting waiting" else "") +
                (if (note.isNotEmpty() && waiting == 0) " · $note" else "")
            token.isNotEmpty() -> "Allow Mild Lyrics in the page that opened"
            else -> note.ifEmpty { "Scrobble what you play, in any player" }
        }
    }

    fun button(): String {
        @Suppress("UNUSED_EXPRESSION") version
        return when { sk.isNotEmpty() -> "Disconnect"; token.isNotEmpty() -> "Open again"; else -> "Connect" }
    }

    private fun bump() = main.post { version++ }

    // ------------------------------------------------------------ playing

    private var playKey = ""
    private var heard = 0.0
    private var lastAt = 0L
    private var started = 0L
    private var np = false
    private var done = false

    /** Called on every poll with what the followed player is doing. */
    fun observe(r: Reading?) {
        if (sk.isEmpty()) return
        flushDue()
        if (r == null || !scrobble || r.meta.title.isBlank()) { lastAt = 0L; return }
        val key = "${r.tid}\u0001${r.meta.title}"
        val now = System.currentTimeMillis()
        if (key != playKey) { playKey = key; heard = 0.0; np = false; done = false; started = now; lastAt = 0L }
        val playing = r.status == "Playing"
        if (playing && lastAt > 0) heard += ((now - lastAt) / 1000.0).coerceAtMost(1.0)
        lastAt = if (playing) now else 0L
        if (!spotifyToo && r.who.lowercase().contains("spotify")) return
        val length = r.meta.length
        if (length in 0.1..SHORTEST) return
        val t = trackOf(r)
        if (!np && playing && heard >= NP_AFTER) { np = true; net.execute { send { call("track.updateNowPlaying", t + ("sk" to sk), post = true) } } }
        val due = if (length > 0) minOf(SCROBBLE_MAX, length / 2) else SCROBBLE_MAX
        if (!done && heard >= due) {
            done = true
            save(queue() + JsonObject((t + ("timestamp" to (started / 1000).toString())).mapValues { JsonPrimitive(it.value) }))
            retryAt = 0L
            flushDue()
        }
    }

    private fun trackOf(r: Reading): Map<String, String> = buildMap {
        put("artist", r.meta.artist.split(Regex("\\s*(?:,|&| feat\\.? | ft\\.? )\\s*")).first().ifBlank { r.meta.artist })
        put("track", r.meta.title)
        if (r.meta.album.isNotBlank()) put("album", r.meta.album)
        if (r.meta.length > 0) put("duration", r.meta.length.toInt().toString())
    }

    private fun send(act: () -> Unit) = try { act() } catch (e: Failed) { failed(e) }

    private fun failed(e: Failed) {
        if (e.code == BAD_SESSION) { prefs.edit().remove("user").remove("key").apply(); note = "Last.fm signed you out; connect again" }
        else if (e.code != 0) note = "Last.fm: ${e.message}"
        bump()
    }

    // ------------------------------------------------------------ the queue

    @Volatile private var sending = false
    @Volatile private var retryAt = 0L
    private var tries = 0

    private fun queue(): List<JsonObject> = runCatching {
        Json.parseToJsonElement(prefs.getString("queue", "[]")!!).jsonArray.map { it.jsonObject }
    }.getOrDefault(emptyList())

    @Synchronized private fun save(rows: List<JsonObject>) {
        prefs.edit().putString("queue", JsonArray(rows).toString()).apply(); bump()
    }

    private fun flushDue() {
        if (sending || queue().isEmpty() || System.currentTimeMillis() < retryAt) return
        sending = true
        net.execute {
            try {
                val cut = System.currentTimeMillis() / 1000 - TOO_OLD_S
                val rows = queue().filter { (it["timestamp"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0) > cut }
                val batch = rows.take(BATCH)
                if (batch.isEmpty() || sk.isEmpty()) { save(rows); return@execute }
                val p = mutableMapOf("sk" to sk)
                batch.forEachIndexed { i, s -> for ((k, v) in s) p["$k[$i]"] = v.jsonPrimitive.content }
                try {
                    call("track.scrobble", p, post = true)
                } catch (e: Failed) {
                    if (e.code == 0 || e.code in TRANSIENT) {
                        retryAt = System.currentTimeMillis() + BACK_OFF_S[minOf(tries, BACK_OFF_S.size - 1)] * 1000L
                        tries++; note = "${rows.size} waiting: ${e.message}"; save(rows); return@execute
                    }
                    failed(e)
                    if (sk.isNotEmpty()) save(rows.drop(batch.size))
                    return@execute
                }
                tries = 0; retryAt = 0L; note = ""
                save(rows.drop(batch.size))
            } finally { sending = false }
        }
    }

    companion object {
        private const val API_KEY = "f0b2729db92fcf514849073979e816ba"
        private const val SECRET = "d66f1cb1775f9c61d59c037d4df7b097"
        private const val API = "https://ws.audioscrobbler.com/2.0/"
        private const val AUTH_PAGE = "https://www.last.fm/api/auth/"
        private const val NP_AFTER = 3.0
        private const val SCROBBLE_MAX = 240.0
        private const val SHORTEST = 30.0
        private const val BATCH = 50
        private const val TOO_OLD_S = 14 * 86400L
        private const val POLL_MS = 4000L
        private const val POLL_FOR_MS = 300_000L
        private val BACK_OFF_S = listOf(60L, 300L, 900L, 3600L)
        private val TRANSIENT = setOf(8, 11, 16, 29)
        private const val NOT_YET = 14
        private const val BAD_SESSION = 9

        @Volatile private var one: LastFm? = null
        fun get(context: Context): LastFm = one ?: synchronized(this) { one ?: LastFm(context).also { one = it } }
    }
}
