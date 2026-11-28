package lyrics.app

import android.content.Context
import android.media.session.MediaSession
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors

/**
 * Shuffle and repeat in somebody else's player. The platform's own
 * controller has no such commands; Media3's, attached to the same session,
 * does -- and Spotify, YouTube Music and most players answer them. Where a
 * player does not, [canShuffle] / [canRepeat] say so and the buttons dim.
 */
@UnstableApi
class OtherControls(private val context: Context) {
    private var token: MediaSession.Token? = null
    private var controller: MediaController? = null

    var shuffle by mutableStateOf(false); private set
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF); private set
    var canShuffle by mutableStateOf(false); private set
    var canRepeat by mutableStateOf(false); private set

    /** Attach to [now], the followed session, if it is not the one already held. */
    fun follow(now: MediaSession.Token?) {
        if (now == token) return
        release()
        token = now
        if (now == null) return
        val future = SessionToken.createSessionToken(context, now)
        future.addListener({
            val st = runCatching { future.get() }.getOrNull() ?: return@addListener
            if (token != now) return@addListener
            val built = MediaController.Builder(context, st).buildAsync()
            built.addListener({
                val c = runCatching { built.get() }.getOrNull() ?: return@addListener
                if (token != now) { c.release(); return@addListener }
                controller = c
                c.addListener(object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) = read() })
                read()
            }, MoreExecutors.directExecutor())
        }, MoreExecutors.directExecutor())
    }

    private fun read() {
        val c = controller ?: return
        shuffle = c.shuffleModeEnabled
        repeat = c.repeatMode
        canShuffle = c.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)
        canRepeat = c.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)
    }

    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; read() } }

    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            read()
        }
    }

    fun release() {
        controller?.release(); controller = null
        canShuffle = false; canRepeat = false
    }
}
