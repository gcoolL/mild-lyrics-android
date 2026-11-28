package lyrics.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Offline mode -- the desktop's `home_offline`: "on" keeps to what is on the
 * phone (search lists only its own songs, and autoplay does not fetch from
 * the network); "auto" does that while there is no connection; "off" never.
 */
object Offline {
    /** Whether the phone has a usable connection now. */
    var connected by mutableStateOf(true)
        private set

    private var watching = false

    fun watch(ctx: Context) {
        if (watching) return
        watching = true
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        fun check() {
            connected = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
        check()
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = check()
                override fun onLost(network: Network) = check()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = check()
            })
        }
    }

    /** Whether to keep to the phone, as [setting] (auto, on, off) says. */
    fun on(setting: String): Boolean = when (setting) {
        "on" -> true
        "off" -> false
        else -> !connected
    }
}
