package lyrics.app

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import lyrics.player.Net
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * What is asked before anything goes to somebody else: the lyric sources, and Mild Lyrics' own
 * server (the desktop's `sends_told` and `our_server`). Until the first is agreed to the app is
 * offline underneath, whatever the Offline setting says, and [Gate] refuses every request on top.
 *
 * The answers are kept apart from the settings: they are this phone's, and go in no backup.
 */
@OptIn(UnstableApi::class)
object Sends {
    /** A first start; settings from before the question; a no, not asked again by itself; a yes. */
    const val SETUP = "setup"
    const val ASK = "ask"
    const val STAY = "offline"
    const val AGREED = "agreed"
    const val HELD_SAYS = "Nothing is looked up until you agree"

    var told by mutableStateOf(SETUP)
        private set

    /** Whether nothing may be looked up yet. */
    val held: Boolean get() = told != AGREED

    /** Whether the question has had an answer. */
    val answered: Boolean get() = told == AGREED || told == STAY

    /** Whether the question is up on its own, over the app. */
    var asking by mutableStateOf(false)

    /** Whether our own server may be reached; asked about by itself, and unanswered is a no. */
    var server by mutableStateOf(false)
        private set

    /** The server was refused: its switch in the question starts off. */
    var serverRefused = false
        private set

    /** What waits for a yes to the server. */
    var wanting by mutableStateOf<(() -> Unit)?>(null)

    /** Whether the microphone may listen and Shazam be asked (the desktop's "sound" in `sends_agreed`). */
    var sound by mutableStateOf(false)
        private set

    /** What waits for a yes to that. */
    var wantingSound by mutableStateOf<(() -> Unit)?>(null)

    /** "Update now" was pressed: that is a yes to GitHub's releases, whatever the rest says. */
    @Volatile var updating = false

    private var prefs: SharedPreferences? = null
    @Volatile private var mayServer = false

    /** Before anything else in the process runs. */
    fun start(ctx: Context) {
        if (prefs != null) return
        val p = ctx.getSharedPreferences("mild-sends", Context.MODE_PRIVATE).also { prefs = it }
        // Android can bring an app's files over to a new phone; the answers were given on the old one.
        val here = runCatching { android.provider.Settings.Secure.getString(ctx.contentResolver,
            android.provider.Settings.Secure.ANDROID_ID) }.getOrNull().orEmpty()
        val mine = p.getString("here", here) == here
        val set = lyrics.viewer.Settings(ctx)
        told = first(if (mine) p.getString("told", "").orEmpty() else "", set.onboarded)
        sound = soundAt(p.getString("sound", null), mine, set.recognise)
        val ours = if (mine) p.getString("server", "").orEmpty() else ""
        server = ours == "yes"; serverRefused = ours == "no"; mayServer = server
        asking = told == ASK
        Net.held = held
        p.edit().clear().putString("here", here).putString("told", told).putString("server", ours)
            .putString("sound", if (sound) "yes" else "no").apply()
        ProxySelector.setDefault(Gate(ProxySelector.getDefault()))
    }

    /** Where the question stands at a start, from the kept answer and whether the setup was finished. */
    fun first(kept: String, onboarded: Boolean): String = when {
        kept == AGREED || kept == STAY -> kept
        onboarded -> ASK
        else -> SETUP
    }

    /** Whether listening was agreed to: the setting being on from before it was asked is a yes, one restored later is not. */
    fun soundAt(kept: String?, mine: Boolean, settingOn: Boolean): Boolean =
        mine && (if (kept == null) settingOn else kept == "yes")

    /** They agreed to the sources that are on, and to our server or not. */
    fun agree(ctx: Context, withServer: Boolean) {
        put(AGREED)
        Thumbs.retry()
        allowServer(ctx, withServer)
        Follow.get(ctx).lyrics.warm()
    }

    /** A no. The lyrics, Home and the Offline setting each lead back to the question. */
    fun stay() = put(STAY)

    private fun put(now: String) {
        told = now
        asking = false
        Net.held = held
        prefs?.edit()?.putString("told", now)?.apply()
    }

    fun ask() { asking = true }

    fun allowServer(ctx: Context, on: Boolean) {
        server = on; serverRefused = !on; mayServer = on
        prefs?.edit()?.putString("server", if (on) "yes" else "no")?.apply()
        ConnectHost.current?.session?.serverMoved()
        if (!on) ListenAlong.get(ctx).let { if (it.role.isNotEmpty()) it.stop() }
    }

    /** Runs [then] if our server may be used, else asks, and runs it after a yes. */
    fun withServer(then: () -> Unit) { if (server) then() else wanting = then }

    fun allowSound() { sound = true; prefs?.edit()?.putString("sound", "yes")?.apply() }

    /** Runs [then] if listening was agreed to, else asks, and runs it after a yes. */
    fun withSound(then: () -> Unit) { if (sound) then() else wantingSound = then }

    /** Whether a request to [host] may leave. */
    fun may(host: String): Boolean = when {
        isLocal(host) -> true
        host == SERVER_HOST -> mayServer
        !Net.held -> true
        else -> updating && host in UPDATE_HOSTS
    }

    private val SERVER_HOST = URI(lyrics.connect.WORKER).host
    private val UPDATE_HOSTS = setOf("api.github.com", "github.com",
        "objects.githubusercontent.com", "release-assets.githubusercontent.com")

    /** This phone or its own network, by address: a paired device's files, a speaker. */
    fun isLocal(host: String): Boolean {
        val h = host.trim('[', ']').substringBefore('%')
        if (h == "localhost") return true
        if (!Regex("\\d+\\.\\d+\\.\\d+\\.\\d+").matches(h) && ':' !in h) return false
        val a = runCatching { InetAddress.getByName(h) }.getOrNull() ?: return false
        return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
            (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)
    }

    /**
     * Every request the app makes picks its proxy first, OkHttp's and Android's own alike, so this
     * is the one place that can refuse them all. As a protocol error, the one kind neither of them tries
     * again: refused as a failed connection, one cover was asked for thousands of times a second.
     */
    internal class Gate(private val was: ProxySelector?) : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host.orEmpty()
            if (!may(host)) {
                runCatching { android.util.Log.i("MildSends", "held: $host") }
                throw ProtocolException(if (host == SERVER_HOST) "Mild Lyrics' server is switched off" else HELD_SAYS)
            }
            return was?.select(uri) ?: listOf(Proxy.NO_PROXY)
        }
        override fun connectFailed(uri: URI?, sa: SocketAddress?, e: java.io.IOException?) { was?.connectFailed(uri, sa, e) }
    }
}
