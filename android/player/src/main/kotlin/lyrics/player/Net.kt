package lyrics.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.util.concurrent.CopyOnWriteArraySet

/** Whether there is a connection, and whether songs keep to what is on this phone (`home_offline`). */
object Net {
    /** Whether the internet answers now. */
    @Volatile var up = true
        private set

    /** Whether this connection is one that is paid for by its size. */
    @Volatile var metered = false
        private set

    /** Nothing may be looked up yet: the question about where it all goes has no yes. Offline underneath, whatever is set. */
    @Volatile var held = false

    /** Told, on any thread, when [up] changes. */
    val onChange = CopyOnWriteArraySet<(Boolean) -> Unit>()

    private var watching = false
    private val probing = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "net-probe").apply { isDaemon = true } }

    fun watch(context: Context) {
        synchronized(this) { if (watching) return; watching = true }
        val ctx = context.applicationContext
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        fun check(gone: Network? = null) {
            val at = cm.activeNetwork?.takeIf { it != gone }
            val caps = at?.let { cm.getNetworkCapabilities(it) }
            metered = caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            when {
                caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> say(false)
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> say(true)
                // Android's own check fails where its servers are blocked, and before it has run:
                // whether the songs' own host answers is what counts.
                else -> probing.execute { say(answers()) }
            }
        }
        check()
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = check()
                override fun onLost(network: Network) = check(network)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = check()
            })
        }
    }

    private fun answers(): Boolean = held || listOf("music.youtube.com", "1.1.1.1").any { host ->
        runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, 443), 4000) } }.isSuccess
    }

    private fun say(now: Boolean) {
        if (up == now) return
        up = now
        onChange.forEach { runCatching { it(now) } }
    }

    /** Whether to keep to the phone, as [mode] says: on, off, or auto while there is no connection. */
    fun offline(mode: String): Boolean = held || when (mode) {
        "on" -> true
        "off" -> false
        else -> !up
    }
}
