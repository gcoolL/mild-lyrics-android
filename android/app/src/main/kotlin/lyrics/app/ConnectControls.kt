package lyrics.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import lyrics.connect.Playing

/**
 * The song another device plays (Mild Connect), in the phone's own media
 * controls: the notification, the lock screen, Quick Settings. Play, pause,
 * next, previous and seeking go to that device, as Spotify Connect's do.
 *
 * Its own session in its own service, not the built-in player's session
 * pointed elsewhere: the app's queue talks to that one, and would have taken
 * the other device's song for its own. Here only while a device plays that
 * the phone follows ([ConnectHost] holds a controller to keep it up).
 * [lyrics.media.NowPlaying] leaves it out by its id: the phone's reading of
 * that song comes from Connect itself.
 */
@UnstableApi
class ConnectControls : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        // Its own notification: the built-in player's is 1001, and one id between them took turns.
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).setNotificationId(NOTE_ID).build())
        val open = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setId(ID).setSessionActivity(open).build()
    }

    override fun onGetSession(info: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }

    /** The other device as a player: what it plays, and presses sent on to it. Main thread. */
    class Remote : SimpleBasePlayer(Looper.getMainLooper()) {
        var source: () -> Playing? = { null }
        var send: (String, Double?) -> Unit = { _, _ -> }

        fun changed() = invalidateState()

        override fun getState(): State {
            val p = source() ?: return State.Builder()
                .setAvailableCommands(Player.Commands.EMPTY).setPlaybackState(Player.STATE_IDLE).build()
            val meta = MediaMetadata.Builder()
                .setTitle(p.title)
                // Where it plays, beside who sings: the controls look like the phone's own otherwise.
                .setArtist(listOf(p.artist, "on ${p.device}").filter { it.isNotBlank() }.joinToString(" · "))
                .setAlbumTitle(p.album.ifBlank { null })
                .setArtworkUri(p.art.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let(Uri::parse))
                .build()
            fun item(uid: String, m: MediaMetadata, len: Double) = MediaItemData.Builder(uid)
                .setMediaItem(MediaItem.Builder().setMediaId(uid).setMediaMetadata(m).build())
                .setMediaMetadata(m)
                .setDurationUs(if (len > 0) (len * 1_000_000).toLong() else androidx.media3.common.C.TIME_UNSET)
                .setIsSeekable(len > 0)
                .build()
            // A song either side, so previous and next are pressable: Media3 only skips to an item it
            // has. Which one is pressed never matters -- handleSeek sends "prev" or "next" and the
            // device says what plays then.
            val none = MediaMetadata.EMPTY
            val playlist = listOf(item("before", none, 0.0), item("now:${p.key}", meta, p.length), item("after", none, 0.0))
            return State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP,
                    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE,
                ).build())
                .setPlaylist(playlist)
                .setCurrentMediaItemIndex(1)
                .setPlaybackState(Player.STATE_READY)
                .setPlayWhenReady(p.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
                .setContentPositionMs(
                    if (p.playing) PositionSupplier { (p.position() * 1000).toLong() }
                    else PositionSupplier.getConstant((p.position() * 1000).toLong()))
                .build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            send(if (playWhenReady) "play" else "pause", null)
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            send("pause", null)
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> send("next", null)
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> send("prev", null)
                else -> if (positionMs >= 0) send("seek", positionMs / 1000.0)
            }
            return Futures.immediateVoidFuture()
        }
    }

    companion object {
        /** The session's id; its platform tag ends in it, which is how NowPlaying knows it. */
        const val ID = "mild-connect"
        private const val NOTE_ID = 1002

        /** One for the process, made on first use (main thread). */
        val player by lazy { Remote() }

        private var controller: ListenableFuture<MediaController>? = null

        /** Up while [on]: a controller of the app's own holds the service; let go, it goes. Main thread. */
        fun hold(context: Context, on: Boolean) {
            if (on == (controller != null)) return
            if (on) {
                controller = MediaController.Builder(context,
                    SessionToken(context, ComponentName(context, ConnectControls::class.java))).buildAsync()
            } else {
                controller?.let { MediaController.releaseFuture(it) }
                controller = null
            }
        }
    }
}
