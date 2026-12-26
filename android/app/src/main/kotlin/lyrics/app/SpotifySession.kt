package lyrics.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import lyrics.sources.Net
import lyrics.viewer.Settings
import okhttp3.Request
import java.io.ByteArrayInputStream

/**
 * Spotify's own access token, taken from its own client -- the desktop's
 * `_grab_spotify_token`, which reads the running Spotify app's session through
 * Spicetify. The phone has no Spicetify, so the client is the web player:
 * open.spotify.com is loaded out of sight with the cookies the in-app login
 * left, and the one request in which it fetches its token is made for it and
 * read on the way through. The page does its own signing, so nothing here
 * has to keep up with how Spotify signs that request.
 *
 * Only for the web player's own search ([lyrics.sources.SpotifyPartner]):
 * the public Web API turns this token away. Searching needs no account, so a
 * logged-out page's token does too -- with no login, the page is simply
 * loaded logged out. Kept on disk like the desktop keeps its token, and taken
 * again once it is within ten minutes of running out.
 */
object SpotifySession {
    @Volatile private var token = ""
    @Volatile private var expires = 0L
    @Volatile private var loaded = false
    @Volatile private var failedUntil = 0L
    @Volatile private var grabbing = false
    @Volatile var lastFault = ""
        private set
    /** Whether the last token Spotify gave was a logged-out one. */
    @Volatile var anonymous = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null

    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/126.0.0.0 Safari/537.36"

    /**
     * A live token, or "" where there is none to be had. Off the main thread
     * this waits (up to 25 s) for a grab when there is no live one; on it,
     * the grab is only started.
     */
    fun token(ctx: Context): String {
        if (lyrics.player.Net.held) return ""          // its web view does not pass the gate in Sends
        restore(ctx)
        val now = System.currentTimeMillis()
        if (token.isNotEmpty() && now < expires - 10 * 60_000L) return token
        renew(ctx)
        if (Looper.myLooper() != Looper.getMainLooper()) {
            val until = now + 25_000
            while (grabbing && System.currentTimeMillis() < until) Thread.sleep(200)
        }
        return live()
    }

    private fun live() = if (token.isNotEmpty() && System.currentTimeMillis() < expires - 60_000) token else ""

    fun forget(ctx: Context) {
        token = ""; expires = 0L; failedUntil = 0L
        Settings(ctx).spotifySession = ""
    }

    private fun restore(ctx: Context) {
        if (loaded) return
        loaded = true
        val kept = Settings(ctx).spotifySession.split('|')
        if (kept.size == 2) { token = kept[0]; expires = kept[1].toLongOrNull() ?: 0L }
    }

    /** Loads the web player out of sight, unless a grab is running or recently failed. */
    private fun renew(ctx: Context) {
        if (grabbing || System.currentTimeMillis() < failedUntil) return
        grabbing = true
        val app = ctx.applicationContext
        main.post { start(app) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(app: Context) {
        val w = runCatching { WebView(app) }.getOrElse {
            fail("could not open a WebView (${it.message})"); return
        }
        web = w
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.userAgentString = UA
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                val u = req.url
                if (u.host != "open.spotify.com" || u.path != "/api/token" || req.method != "GET") return null
                return runCatching { relay(app, req) }.getOrNull()
            }
        }
        w.loadUrl("https://open.spotify.com/")
        main.postDelayed({
            if (grabbing && web === w) fail("the Spotify web player gave no token")
        }, 25_000)
    }

    /** Makes the web player's token request for it, keeping the token it gets. */
    private fun relay(app: Context, req: WebResourceRequest): WebResourceResponse {
        val url = req.url.toString()
        val b = Request.Builder().url(url)
        req.requestHeaders.forEach { (k, v) -> b.header(k, v) }
        CookieManager.getInstance().getCookie(url)?.let { b.header("Cookie", it) }
        Net.client.newCall(b.build()).execute().use { r ->
            val body = r.body?.bytes() ?: ByteArray(0)
            val o = runCatching { Json.parseToJsonElement(String(body)).jsonObject }.getOrNull()
            val tok = o?.get("accessToken")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (r.isSuccessful && tok.isNotEmpty()) {
                // Read as Spotify sends it, but never as already over: in seconds, missing, or behind
                // the phone's clock, a fresh token was taken for an expired one and every ask said
                // "no Spotify web-player token" (Liked Songs and Home never came).
                val now = System.currentTimeMillis()
                val said = o?.get("accessTokenExpirationTimestampMs")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
                val inMs = said?.let { if (it in 1..99_999_999_999L) it * 1000 else it }
                val exp = inMs?.takeIf { it > now + 5 * 60_000L } ?: (now + 3_000_000)
                if (inMs != exp) android.util.Log.w("MildLyrics", "spotify token: expiry said ${said ?: "nothing"}, kept for 50 min")
                token = tok; expires = exp; lastFault = ""
                anonymous = o?.get("isAnonymous")?.jsonPrimitive?.contentOrNull == "true"
                android.util.Log.i("MildLyrics", "spotify token: " + (if (anonymous) "anonymous" else "logged in") +
                    ", sp_dc " + (if (Settings(app).spotifyDc.isBlank()) "absent" else "present") +
                    ", cookie jar " + (if (CookieManager.getInstance().getCookie(url).orEmpty().contains("sp_dc=")) "has sp_dc" else "no sp_dc"))
                Settings(app).spotifySession = "$tok|$exp"
                main.post { finish() }
            }
            val type = (r.header("Content-Type") ?: "application/json").substringBefore(';').trim()
            val headers = r.headers.names().associateWith { r.header(it).orEmpty() }
                .filterKeys { !it.equals("Content-Type", true) && !it.equals("Content-Length", true) }
            return WebResourceResponse(type, "utf-8", r.code, r.message.ifBlank { "OK" }, headers,
                ByteArrayInputStream(body))
        }
    }

    private fun finish() {
        grabbing = false
        web?.destroy(); web = null
    }

    private fun fail(why: String) {
        lastFault = why
        failedUntil = System.currentTimeMillis() + 5 * 60_000L
        finish()
    }
}
