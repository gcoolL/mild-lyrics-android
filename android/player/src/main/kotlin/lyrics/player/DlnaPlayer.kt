package lyrics.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.roundToInt

/**
 * A queue played on a DLNA speaker, as the session's player: the device knows one song at a time, so the
 * queue is kept here and each next song is given to it when the last one ends. [serve] makes a song
 * something the speaker can fetch, on a thread that may block. The volume is the device's own.
 */
@UnstableApi
class DlnaPlayer(val dev: Dlna, private val serve: (MediaItem) -> Served?, private val lengthOf: (MediaItem) -> Double,
                 /** The phone was told to stop after this song. */
                 private val stopAfter: () -> Boolean,
                 private val broke: (String) -> Unit) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val main = Handler(Looper.getMainLooper())
    private val speaker = Speaker(dev, { main.post(it) })
    private var items = listOf<MediaItem>()
    private var rows = listOf<MediaItemData>()
    private var uids = listOf<Any>()
    private var index = 0
    private var repeat = Player.REPEAT_MODE_OFF
    private var over = false

    init {
        speaker.changed = ::invalidateState
        speaker.ended = ::ended
        speaker.broke = { broke(it) }
    }

    private fun put(list: List<Pair<Any, MediaItem>>) {
        uids = list.map { it.first }; items = list.map { it.second }
        rows = list.map { (uid, it) ->
            val secs = lengthOf(it)
            MediaItemData.Builder(uid).setMediaItem(it).setMediaMetadata(it.mediaMetadata).setIsSeekable(true)
                .setDurationUs(if (secs > 0) (secs * 1e6).toLong() else C.TIME_UNSET).build()
        }
    }

    private fun load(i: Int, from: Double, play: Boolean) {
        if (i !in items.indices) return
        index = i; over = false
        val it = items[i]
        speaker.load({ serve(it) }, from, lengthOf(it), play)
    }

    private fun ended() {
        val next = if (repeat == Player.REPEAT_MODE_ONE) index else if (index + 1 < items.size) index + 1 else if (repeat == Player.REPEAT_MODE_ALL) 0 else -1
        if (next < 0) { over = true; speaker.pause(); invalidateState() } else load(next, 0.0, !stopAfter())
    }

    override fun getState(): State {
        val v = speaker.volume ?: 1f
        return State.Builder().setAvailableCommands(COMMANDS).setPlaylist(rows)
            .setCurrentMediaItemIndex(if (items.isEmpty()) C.INDEX_UNSET else index)
            .setPlayWhenReady(speaker.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else if (over) Player.STATE_ENDED else if (speaker.loading) Player.STATE_BUFFERING else Player.STATE_READY)
            .setContentPositionMs { (speaker.position() * 1000).toLong() }
            .setRepeatMode(repeat).setDeviceInfo(DEVICE).setDeviceVolume((v * 100).roundToInt()).setVolume(v)
            .build()
    }

    private fun done(f: () -> Unit): ListenableFuture<*> { f(); invalidateState(); return Futures.immediateVoidFuture() }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = done {
        if (over && playWhenReady) load(index, 0.0, true) else if (playWhenReady) speaker.play() else speaker.pause()
    }
    override fun handlePrepare() = done { }
    override fun handleStop() = done { speaker.pause() }
    override fun handleRelease() = done { speaker.close() }
    override fun handleSetRepeatMode(repeatMode: Int) = done { repeat = repeatMode }
    override fun handleSetVolume(volume: Float) = done { speaker.volume(volume) }
    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int) = done { speaker.volume(deviceVolume / 100f) }
    override fun handleIncreaseDeviceVolume(flags: Int) = done { speaker.volume(((speaker.volume ?: 0.3f) + 0.03f).coerceAtMost(1f)) }
    override fun handleDecreaseDeviceVolume(flags: Int) = done { speaker.volume(((speaker.volume ?: 0.3f) - 0.03f).coerceAtLeast(0f)) }
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = done {
        val to = if (positionMs == C.TIME_UNSET) 0.0 else positionMs / 1000.0
        if (mediaItemIndex == index && !over) speaker.seek(to) else load(mediaItemIndex, to, speaker.playing || over)
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) = done {
        put(mediaItems.map { Any() to it })
        load(if (startIndex == C.INDEX_UNSET) 0 else startIndex, if (startPositionMs == C.TIME_UNSET) 0.0 else startPositionMs / 1000.0, speaker.playing)
    }
    /** The queue changed around the song: it plays on, unless it went itself. */
    private fun changedTo(list: List<Pair<Any, MediaItem>>) {
        val cur = uids.getOrNull(index)
        put(list)
        val at = uids.indexOf(cur)
        if (at >= 0) index = at else if (items.isNotEmpty()) load(index.coerceAtMost(items.size - 1), 0.0, speaker.playing) else { index = 0; speaker.pause() }
    }
    private fun now() = uids.zip(items).toMutableList()
    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>) = done {
        val was = items.isEmpty()
        changedTo(now().apply { addAll(index.coerceAtMost(size), mediaItems.map { Any() to it }) })
        if (was) load(0, 0.0, speaker.playing)
    }
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int) = done { changedTo(now().apply { subList(fromIndex, toIndex.coerceAtMost(size)).clear() }) }
    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) = done {
        changedTo(now().apply { val part = subList(fromIndex, toIndex).toList(); subList(fromIndex, toIndex).clear(); addAll(newIndex.coerceAtMost(size), part) })
    }
    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>) = done {
        changedTo(now().apply { for ((k, it) in mediaItems.withIndex()) { if (fromIndex + k < toIndex) set(fromIndex + k, this[fromIndex + k].first to it) else add(fromIndex + k, Any() to it) } })
    }

    private companion object {
        val DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(100).build()
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_RELEASE,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_GET_VOLUME, Player.COMMAND_SET_VOLUME, Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS).build()
    }
}
