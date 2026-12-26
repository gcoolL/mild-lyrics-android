package lyrics.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import lyrics.player.Net
import lyrics.player.Station
import lyrics.player.Track

/**
 * Offline mode -- the desktop's `home_offline`: "on" keeps to what is on the
 * phone (its files, downloads and the songs kept once heard); "auto" does that
 * while there is no connection; "off" never.
 */
@UnstableApi
object Offline {
    /** Whether the phone has a usable connection now. */
    var connected by mutableStateOf(true)
        private set

    /** The setting, as the screens have it. */
    var mode by mutableStateOf("auto")

    /** Whether to keep to the phone now. */
    val now: Boolean get() = on(mode)

    /** Whether Spotify is open here and plays its own songs: it has its own downloads. */
    var spotifyPlays by mutableStateOf(false)

    /** Bumped when a song is kept, or let go. */
    var kept by mutableIntStateOf(0)
        private set

    private var station: Station? = null

    fun watch(ctx: Context) {
        if (station != null) return
        station = Station.get(ctx).also { st -> st.heard.onChange = { kept++ } }
        Net.watch(ctx)
        connected = Net.up
        Net.onChange.add { connected = it }
    }

    /** Whether to keep to the phone, as [setting] (auto, on, off) says. */
    fun on(setting: String): Boolean = Sends.held || when (setting) {
        "on" -> true
        "off" -> false
        else -> !connected
    }

    /** Offline, whether a song will not play. */
    fun away(t: Track): Boolean = now && station?.ready(t) == false

    /** A song known only by name, as one to ask about. */
    fun named(title: String, artist: String, length: Double) =
        Track(-1L, "${Station.FIND}$title\u0001$artist", title, artist, "", -1L, length, 0, 0)

    /** What a page with nothing kept says offline, in place of "Loading…". */
    fun say(what: String) = "You're offline. $what once you're back online."
}
