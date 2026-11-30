package lyrics.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import lyrics.viewer.Settings

/**
 * Spotify's own login page, inside the app -- Lyricify's login. Once the
 * reader has logged in, Spotify sets its `sp_dc` cookie on open.spotify.com;
 * that is picked up, kept, and this page closes by itself. Nothing is typed
 * into this app and no developer app is needed.
 */
class SpotifyWebLogin : ComponentActivity() {
    private var done = false
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        // A fresh login every time: an old cookie in the jar would be picked
        // up before the reader had logged in as anybody.
        cookies.removeAllCookies(null)
        val web = WebView(this).also { this.web = it }
        cookies.setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) = check()
            override fun doUpdateVisitedHistory(view: WebView, url: String?, reload: Boolean) = check()
        }
        setContentView(web)
        web.loadUrl("https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F")
    }

    private fun check() {
        if (done) return
        val jar = CookieManager.getInstance().getCookie("https://open.spotify.com").orEmpty()
        android.util.Log.i("MildLyrics", "spotify login: at ${web?.url?.substringBefore('?')}, cookies " +
            jar.split(';').map { it.trim().substringBefore('=') }.filter { it.isNotEmpty() }.joinToString(","))
        val dc = jar.split(';').map { it.trim() }.firstOrNull { it.startsWith("sp_dc=") }
            ?.removePrefix("sp_dc=")?.takeIf { it.isNotBlank() } ?: return
        done = true
        Settings(this).spotifyDc = dc
        // A new login may be someone else: the kept token was the old one's.
        SpotifySession.forget(this)
        SpotifyLib.forget()
        CookieManager.getInstance().flush()
        Toast.makeText(this, "Logged in to Spotify", Toast.LENGTH_LONG).show()
        finish()
    }
}
