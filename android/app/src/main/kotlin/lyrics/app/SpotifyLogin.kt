package lyrics.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import lyrics.sources.Net
import lyrics.viewer.Settings
import okhttp3.FormBody
import okhttp3.Request
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Logging in to Spotify the way Lyricify does: the browser opens Spotify's own
 * login page, and when the reader agrees, Spotify sends them back to this app
 * (`mildlyrics://spotify-callback`) with a code that is swapped for a refresh
 * token -- nothing to copy or paste.
 *
 * PKCE, so no client secret is needed or stored: the app proves it started
 * the login by the verifier only it holds. Spotify requires an app of the
 * reader's own (a Client ID from developer.spotify.com with this redirect URI
 * added); the token is only ever used to look up songs' Spotify ids.
 */
object SpotifyLogin {
    const val REDIRECT = "mildlyrics://spotify-callback"

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mild-spotify-login", Context.MODE_PRIVATE)

    /** Open Spotify's login page in the browser. */
    fun start(ctx: Context, clientId: String) {
        val verifier = b64(ByteArray(64).also { SecureRandom().nextBytes(it) })
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = b64(ByteArray(16).also { SecureRandom().nextBytes(it) })
        prefs(ctx).edit().putString("verifier", verifier).putString("state", state)
            .putString("client", clientId.trim()).apply()
        val url = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId.trim())
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT)
            // For "now playing": the exact id of what Spotify is playing, no search.
            .appendQueryParameter("scope", "user-read-currently-playing user-read-playback-state")
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", state)
            .build()
        ctx.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * The browser handed us back: swap the code for a refresh token and keep it.
     * Answers what to tell the reader.
     */
    suspend fun finish(ctx: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val p = prefs(ctx)
        uri.getQueryParameter("error")?.let { return@withContext "Spotify said no: $it" }
        val code = uri.getQueryParameter("code") ?: return@withContext "Spotify sent no code back"
        if (uri.getQueryParameter("state") != p.getString("state", null))
            return@withContext "That login was not started here; try again"
        val client = p.getString("client", "").orEmpty()
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code").add("code", code)
            .add("redirect_uri", REDIRECT).add("client_id", client)
            .add("code_verifier", p.getString("verifier", "").orEmpty()).build()
        runCatching {
            Net.client.newCall(Request.Builder().url("https://accounts.spotify.com/api/token").post(form).build())
                .execute().use { r ->
                    val o = Json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
                    val refresh = o["refresh_token"]?.jsonPrimitive?.content
                    if (!r.isSuccessful || refresh.isNullOrEmpty())
                        return@use "Spotify refused the login: " +
                            (o["error_description"] ?: o["error"])?.jsonPrimitive?.content.orEmpty()
                    val set = Settings(ctx)
                    set.spotifyRefresh = refresh
                    set.spotifyClient = client
                    set.spotifySecret = ""
                    // One login at a time: a stale web-player cookie beside it
                    // was tried (and failed) on every request.
                    set.spotifyDc = ""
                    p.edit().clear().apply()
                    "Logged in to Spotify"
                }
        }.getOrElse { "Could not reach Spotify: ${it.message}" }
    }
}
