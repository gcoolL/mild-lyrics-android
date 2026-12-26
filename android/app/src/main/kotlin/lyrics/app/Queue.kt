package lyrics.app

import lyrics.document.writeWhole
import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import lyrics.player.*
import java.util.concurrent.Executors

private const val MUSIC = android.media.AudioManager.STREAM_MUSIC

/** How far a song's key can be moved, in semitones. */
const val KEY_MOST = 6

/**
 * The built-in player, driven from the screens.
 *
 * A `MediaController` bound to our own service -- the same interface the
 * viewer uses to read anybody else's player. The radio, the play history and
 * the background measuring live in [Station], inside the service, so they go
 * on working when no screen is open; this is only the remote control, plus
 * what the screens need to draw.
 */
@UnstableApi
class Queue(private val context: Context) {

    private val station = Station.get(context)
    private var controller: MediaController? = null
    private var pending: ListenableFuture<MediaController>? = null
    /** Actions asked for before the controller was ready, run once it is. */
    private val waiting = mutableListOf<(MediaController) -> Unit>()

    /** Bumped when the library scan lands, so a screen reading [tracks] redraws. */
    var scanned by mutableIntStateOf(0)
        private set

    /** Whether the library has been read at least once this session. */
    var libraryReady by mutableStateOf(station.tracks.isNotEmpty())
        private set

    /** Every song on the phone. */
    val tracks: List<Track> get() { @Suppress("UNUSED_EXPRESSION") scanned; return station.tracks }

    /** The folder the library is read from ("" for all of it); setting it reads the library again. */
    var folder: String
        get() = station.library.folder
        set(v) { station.library.folder = v; rescan() }

    /** Read the library again -- after the audio permission is granted, or on request. */
    fun rescan() = station.rescan { scanned++; libraryReady = true }

    /** What is queued after the current track, in PLAY order, for the screen. */
    var upNext by mutableStateOf<List<Track>>(emptyList())
        private set

    /** The song that will follow by itself, or null: repeat one and "stop after this song" have none. */
    var following by mutableStateOf<Track?>(null)
        private set

    /** Songs a listener suggested, by id (Listen along). */
    private val guests = HashSet<Long>()
    fun isGuest(id: Long) = id in guests
    fun enqueueGuest(n: Named) { val t = trackFor(n); guests += t.id; enqueue(t, next = false) }

    /** The player's index for each row of [upNext]. */
    private var upNextAt: List<Int> = emptyList()

    /** What is playing now, or null. */
    var playing by mutableStateOf<Track?>(null)
        private set

    var isPlayingState by mutableStateOf(false)
        private set
    val isPlaying: Boolean get() = controller?.isPlaying == true

    /** Where the radio goes when the library runs out, or null. */
    var streamer: Streamer?
        get() = station.streamer
        set(v) { station.streamer = v }

    /** Whether a track is known to have synced words, for the radio's bonus. */
    var hasLyrics: (Track) -> Boolean = { false }
        set(v) {
            field = v
            station.hasLyrics = { id -> station.trackOf(id)?.let(v) == true }
        }

    /** Whether the radio carries on when the queue runs out. */
    var autoplay: Boolean
        get() = station.autoplay
        set(v) { station.autoplay = v; if (v) controller?.let { station.fillUp() } }

    /** The radio and the play history, for the screens that rank from them. */
    val stationRef: Station get() = station

    /** Why the radio queued each track, by id. */
    val reasons: Map<Long, String> get() = station.reasons

    /** Whether a queued track was added by autoplay (or the library radio) rather than by hand. */
    fun isAuto(id: Long) = id in station.auto

    /** Bumped on every change the screens should redraw for. */
    var version by mutableIntStateOf(0)
        private set

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "queue-net").apply { isDaemon = true } }

    /** Re-read the queue off the controller, in the order it will play. */
    private fun sync() {
        val c = controller ?: return
        playing = c.currentMediaItem?.let { trackFrom(it) }
        val order = station.playOrder(c)
        val here = order.indexOf(c.currentMediaItemIndex)
        val after = if (here < 0) emptyList() else order.drop(here + 1)
        upNextAt = after
        // A track this process cannot name (a stream from before a restart)
        // keeps a row made from its own metadata rather than vanishing -- a
        // missing row would put every later row one place out.
        upNext = after.map { trackFrom(c.getMediaItemAt(it)) }
        shuffling = c.shuffleModeEnabled
        repeat = c.repeatMode
        following = when {
            repeat == Player.REPEAT_MODE_ONE -> null
            upNext.isNotEmpty() -> upNext.first()
            repeat == Player.REPEAT_MODE_ALL -> order.firstOrNull()?.let { trackFrom(c.getMediaItemAt(it)) }
            else -> null
        }
        isPlayingState = c.isPlaying
        version++
        Homes.look(playing, station)
        Homes.look(following, station)
    }

    private fun trackFrom(item: MediaItem): Track {
        val id = item.mediaId.toLongOrNull()
        id?.let { station.trackOf(it) }?.let { return it }
        val m = item.mediaMetadata
        return Track(id ?: -1L, item.localConfiguration?.uri?.toString().orEmpty(),
            m.title?.toString().orEmpty(), m.artist?.toString().orEmpty(),
            m.albumTitle?.toString().orEmpty(), -1L, 0.0, 0, 0)
    }

    /** Run [act] now if connected, else as soon as the connection is up. */
    private fun whenReady(act: (MediaController) -> Unit) {
        controller?.let { act(it); return }
        waiting.add(act)
        connect()
    }

    fun moveUpNext(from: Int, to: Int) = whenReady { c ->
        if (from == to || from !in upNextAt.indices || to !in upNextAt.indices) return@whenReady
        c.moveMediaItem(upNextAt[from], upNextAt[to])
        sync()
    }

    fun dropUpNext(at: Int) = whenReady { c ->
        if (at !in upNextAt.indices) return@whenReady
        val idx = upNextAt[at]
        val item = c.getMediaItemAt(idx)
        c.removeMediaItem(idx)
        sync()
        Undo.offer("Removed \u201c${item.mediaMetadata.title ?: "the song"}\u201d from the queue") {
            whenReady { cc -> cc.addMediaItem(minOf(idx, cc.mediaItemCount), item); sync() }
        }
    }

    /** Put a track next, ahead of whatever the radio suggested. */
    fun playNext(track: Track) = whenReady { c ->
        if (c.mediaItemCount == 0) { play(track); return@whenReady }
        station.handPicked(listOf(track.id))
        c.addMediaItem(c.currentMediaItemIndex + 1, itemOf(track))
        sync()
    }

    private fun itemOf(t: Track): MediaItem =
        if (t.id < 0) station.streamItem(t) else t.asMediaItem(station.library.artUri(t.albumId))

    // ---- the transport ---------------------------------------------------

    fun toggle() = whenReady { c -> if (c.isPlaying) c.pause() else { c.prepare(); c.play() } }
    fun setPlaying(on: Boolean) = whenReady { c -> if (on) { c.prepare(); c.play() } else c.pause() }

    private val sound = context.getSystemService(android.media.AudioManager::class.java)

    /**
     * How loud it plays, 0..1, as a paired device sees and sets it (Mild Connect): the phone's media
     * volume, the one its keys move, or the speaker's own while one plays. Not the player's: [Fader]
     * writes that four times a second, so a volume set there was gone at once.
     */
    var volume: Float
        get() = if (station.override != null) controller?.volume ?: 1f
                else sound.getStreamVolume(MUSIC).toFloat() / sound.getStreamMaxVolume(MUSIC).coerceAtLeast(1)
        set(v) {
            val to = v.coerceIn(0f, 1f)
            if (station.override != null) { controller?.volume = to; return }
            val step = Math.round(to * sound.getStreamMaxVolume(MUSIC))
            runCatching { sound.setStreamVolume(MUSIC, if (to > 0f) maxOf(1, step) else 0, 0) }
        }

    /**
     * A song another device sent (Mild Connect) as a track: the phone's own file
     * where it has one by that name, the device's file on this network where it
     * offered one, the YouTube recording where it named one, else looked up by name.
     */
    fun trackForRow(title: String, artist: String, album: String, length: Double, art: String,
                    yt: String, url: String): Track {
        // The phone's own file only when it credits the same people: by name alone the Ado single
        // stood in for every cut of the song.
        fun who(t: String, a: String) = Station.credits(a) + Station.featCredits(t)
        localNamed(title, artist)?.takeIf { who(it.title, it.artist) == who(title, artist) }?.let { return it }
        val uri = when {
            url.isNotEmpty() -> url
            yt.isNotEmpty() -> AutoSources.watchUrl(yt)
            else -> return trackFor(Named(title, artist, album, length, art))
        }
        return streamedTrack(key = uri, title = title, artist = artist, album = album, length = length, uri = uri)
            .also { if (art.isNotEmpty()) station.streamArt[it.id] = art; station.streamed[it.id] = it }
    }
    fun next() = whenReady { c -> c.seekToNextMediaItem() }
    fun previous() = whenReady { c -> c.seekToPrevious() }

    /** How fast it plays. The lyrics follow, because they follow the clock. */
    var rate: Float
        get() = controller?.playbackParameters?.speed ?: 1f
        set(value) { tune(value.coerceIn(0.25f, 3.0f), songKey) }

    /** The song's key, in semitones from its own: -6..6. Every new song starts at 0. */
    var songKey: Int
        get() = controller?.playbackParameters?.pitch?.let { Math.round(12 * Math.log(it.toDouble()) / Math.log(2.0)).toInt() } ?: 0
        set(value) = tune(rate, value.coerceIn(-KEY_MOST, KEY_MOST))

    private fun tune(speed: Float, key: Int) {
        controller?.playbackParameters = androidx.media3.common.PlaybackParameters(speed, Math.pow(2.0, key / 12.0).toFloat())
    }

    /**
     * The sleep timer (the desktop's `sleep_timer`): when it pauses, or 0;
     * [sleepEnd] for "at the end of this song". It PAUSES -- the queue should
     * still be there in the morning -- after fading out over the last
     * [SLEEP_FADE] seconds; at the end of a song it stops there with the next
     * one cued. Other players are paused by the caller.
     */
    var sleepAt by androidx.compose.runtime.mutableLongStateOf(0L)
        private set
    var sleepEnd by androidx.compose.runtime.mutableStateOf(false)
        private set
    private val SLEEP_FADE = 6_000L
    private val fading = object : Runnable {
        override fun run() {
            val left = sleepAt - System.currentTimeMillis()
            if (sleepAt == 0L) { lyrics.player.Volume.sleep = 1f; return }
            if (left <= 0) {
                // Another app playing: it is paused instead (the desktop's Play/Pause).
                if (controller?.isPlaying != true) onSleepOther?.invoke()
                controller?.pause()
                sleepAt = 0L
                main.postDelayed({ lyrics.player.Volume.sleep = 1f }, 400)
                return
            }
            lyrics.player.Volume.sleep = (left.toFloat() / SLEEP_FADE).coerceIn(0f, 1f)
            main.postDelayed(this, 50)
        }
    }

    /** Pauses whatever other player is followed, when the timer runs out. */
    var onSleepOther: (() -> Unit)? = null

    fun sleepIn(minutes: Int) {
        main.removeCallbacks(fading)
        lyrics.player.Volume.sleep = 1f
        sleepEnd = false; lyrics.player.Volume.noFade = false
        if (minutes <= 0) { sleepAt = 0L; return }
        sleepAt = System.currentTimeMillis() + minutes * 60_000L
        main.postDelayed(fading, (minutes * 60_000L - SLEEP_FADE).coerceAtLeast(0L))
    }

    /** Stop after this song, with the next one cued (`stop_after`); no crossfade into it. */
    fun sleepAtEnd() {
        sleepIn(0)
        sleepEnd = true
        lyrics.player.Volume.noFade = true
    }

    /** The song changed on its own: a stop-after-this-song is due. */
    private fun endedForSleep() {
        if (!sleepEnd) return
        sleepEnd = false
        lyrics.player.Volume.noFade = false
        controller?.pause()
    }

    fun skipTo(at: Int) = whenReady { c ->
        if (at !in upNextAt.indices) return@whenReady
        c.seekToDefaultPosition(upNextAt[at])
        sync()
    }

    // ---- connecting --------------------------------------------------------

    /** Bind to the service, once; [onReady] runs when it is (or would have been) up. */
    fun connect(onReady: () -> Unit = {}) {
        controller?.let { onReady(); return }
        val future = pending ?: MediaController.Builder(context,
            SessionToken(context, ComponentName(context, MildPlayer::class.java))).buildAsync()
            .also { pending = it }
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            if (c != null && controller == null) {
                controller = c
                c.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) = sync()
                    override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) endedForSleep()
                    }
                })
                sync()
                val todo = waiting.toList()
                waiting.clear()
                todo.forEach { it(c) }
            }
            if (c == null) pending = null
            onReady()
        }, MoreExecutors.directExecutor())
    }

    fun release() {
        controller?.release()
        controller = null
        pending = null
        waiting.clear()
        main.removeCallbacks(fading)
        net.shutdownNow()
    }

    val player: Player? get() = controller

    // ---- earlier queues (the desktop's, 2026-11-16) --------------------------

    /** A queue that was replaced: its songs, where it was, and when. */
    class Earlier(val ids: List<Long>, val at: Int, val posMs: Long, val title: String, val savedAt: Long)

    private val earlierFile = java.io.File(context.filesDir, "earlier-queues.json")
    var earlier by mutableStateOf(loadEarlier())
        private set

    private fun loadEarlier(): List<Earlier> = runCatching {
        val a = org.json.JSONArray(earlierFile.readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val ids = o.getJSONArray("ids").let { j -> (0 until j.length()).map { j.getLong(it) } }
            Earlier(ids, o.optInt("at"), o.optLong("pos"), o.optString("title"), o.optLong("when"))
        }
    }.getOrDefault(emptyList())

    private fun saveEarlier() = runCatching {
        val a = org.json.JSONArray()
        for (e in earlier) a.put(org.json.JSONObject().put("ids", org.json.JSONArray(e.ids)).put("at", e.at)
            .put("pos", e.posMs).put("title", e.title).put("when", e.savedAt))
        earlierFile.writeWhole(a.toString())
    }

    /**
     * The queue about to be replaced, kept if it had two songs or more: eight
     * kept, 300 songs each, with where it was. Only the phone's own songs come
     * back, so a queue is kept by their ids.
     */
    private fun keepEarlier(c: MediaController) {
        val n = c.mediaItemCount
        if (n < 2) return
        val ids = (0 until n).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull()?.takeIf { id -> id >= 0 } }
        if (ids.size < 2) return
        val here = c.currentMediaItem?.mediaId?.toLongOrNull()
        val at = ids.indexOf(here).coerceAtLeast(0)
        val from = (at - 150).coerceAtLeast(0)
        val kept = ids.subList(from, minOf(ids.size, from + 300))
        val first = station.trackOf(kept[(at - from).coerceIn(0, kept.size - 1)])
        val title = first?.let { if (it.album.isNotBlank()) it.album else it.title }.orEmpty()
        earlier = (listOf(Earlier(kept, at - from, c.currentPosition, title, System.currentTimeMillis())) +
                   earlier.filter { it.ids != kept }).take(8)
        saveEarlier()
    }

    /** Put an earlier queue back where it was. */
    fun restore(e: Earlier) {
        val list = e.ids.mapNotNull { station.trackOf(it) }
        if (list.isEmpty()) return
        whenReady { c ->
            keepEarlier(c)
            earlier = earlier.filter { it !== e }; saveEarlier()
            station.fresh(); station.radioOn = false; station.libraryRadio = false; station.seed = null
            c.shuffleModeEnabled = false
            c.setMediaItems(list.map { itemOf(it) }, e.at.coerceIn(0, list.size - 1), e.posMs)
            c.prepare(); c.play()
            sync()
        }
    }

    // ---- internet radio (radio.py) ------------------------------------------

    /** The station playing, while one is. */
    var onAir by mutableStateOf<RadioBrowser.Station?>(null)
        private set

    fun playRadio(s: RadioBrowser.Station) = whenReady { c ->
        keepEarlier(c)
        station.fresh(); station.radioOn = false; station.libraryRadio = false; station.seed = null
        val item = MediaItem.Builder().setMediaId("radio:" + s.uuid).setUri(s.url)
            .apply { if (s.hls) setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8) }
            .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(s.name).setStation(s.name)
                .setArtworkUri(s.art.takeIf { it.isNotEmpty() }?.let { android.net.Uri.parse(it) }).build())
            .build()
        c.shuffleModeEnabled = false
        c.setMediaItem(item)
        c.prepare(); c.play()
        onAir = s
        net.execute { RadioBrowser.clicked(s.uuid) }
        sync()
    }

    /**
     * A station's reading as the song it is playing: its stream's own title
     * ("Artist - Title") made the song, no length; the station's name while
     * it plays something that is not a song.
     */
    private fun radioReading(r: lyrics.clock.Reading): lyrics.clock.Reading {
        val s = onAir ?: return r
        val c = controller ?: return r
        if (c.currentMediaItem?.mediaId != "radio:" + s.uuid) { onAir = null; return r }
        val icy = c.mediaMetadata.title?.toString().orEmpty()
        val said = RadioBrowser.songOf(icy, s.name)
        // Named by its sound: the song, and its place in it, until the
        // station's own title says something else.
        val heard = Recognise.placed?.takeIf { it.tid == "radio:" + s.uuid &&
            (said == null || lyrics.clock.songKey(said.first, said.second) == it.songTid) &&
            System.currentTimeMillis() - it.began < 15 * 60_000L }
        if (heard != null) {
            val meta = r.meta.copy(title = heard.title, artist = heard.artist, album = s.name, length = 0.0, art = s.art)
            return r.copy(meta = meta, tid = heard.songTid, pos = heard.at(), at = System.nanoTime() / 1e9)
        }
        val (title, artist) = said ?: (s.name to "")
        val meta = r.meta.copy(title = title, artist = artist, album = s.name, length = 0.0, art = s.art)
        return r.copy(meta = meta, tid = if (artist.isEmpty()) "radio:" + s.uuid else lyrics.clock.songKey(title, artist))
    }

    // ---- starting things ---------------------------------------------------

    /**
     * Play one track, then let autoplay carry on from it as the desktop does:
     * songs like it from YouTube Music's, Spotify's and Deezer's radios, the
     * phone's own copy where it has one. [library] keeps to the phone's songs
     * instead (the library radio).
     */
    /**
     * Where a song picked here goes instead, while another device plays (Mild Connect): given
     * the songs from the one picked on, it returns true when it took them.
     */
    var elsewhere: ((List<Track>) -> Boolean)? = null

    fun play(track: Track, library: Boolean = false) {
        if (elsewhere?.invoke(listOf(track)) == true) return
        playHere(track, library)
    }

    private fun playHere(track: Track, library: Boolean) = whenReady { c ->
        keepEarlier(c)
        station.fresh()
        station.radioOn = true
        station.libraryRadio = library
        station.seed = if (library) null else track
        c.shuffleModeEnabled = false
        c.setMediaItem(itemOf(track))
        c.prepare(); c.play()
        sync()
    }

    /** Play a whole album from a track in it, in its own order. */
    fun playAlbum(track: Track) {
        val album = tracks.filter { it.albumId == track.albumId }.sortedBy { it.place }
        playList(album, album.indexOfFirst { it.id == track.id }.coerceAtLeast(0))
    }

    /** Everything by an artist, in album order. */
    fun playArtist(name: String) =
        playList(tracks.filter { it.artist == name }.sortedWith(compareBy({ it.album }, { it.place })))

    /** Why the last track would not play, or empty. */
    val lastError: String get() { @Suppress("UNUSED_EXPRESSION") version; return station.lastError }

    /** Whether a streamer is set, so a streaming radio can be offered. */
    val canStream: Boolean get() = station.streamer != null

    /**
     * A radio started from [seed], or from the best match for [query], and
     * kept going by autoplay's sources. Nothing on the phone is needed.
     */
    fun startStreamRadio(seed: Track? = null, query: String = "") {
        if (seed != null) { play(seed); return }
        val from = station.streamer ?: station.finder ?: return
        net.execute {
            val first = runCatching { from.search(query).firstOrNull() }.getOrNull()
            main.post { if (first != null) play(first) }
        }
    }

    /** Start the library radio: one track the listening suggests, then more from the phone's songs. */
    fun startRadio() {
        if (tracks.isEmpty()) { station.rescan { startRadio() }; return }
        val first = station.pick(station.plays.recent()) ?: return
        play(first, library = true)
    }

    /** Play [list] from [at] -- a list, which ends; the radio does not take over. [auto]: the ones in it another device's autoplay added. */
    fun playList(list: List<Track>, at: Int = 0, shuffle: Boolean = false, here: Boolean = false, auto: Set<Long> = emptySet()) {
        if (list.isEmpty()) return
        if (!here && elsewhere?.invoke(if (shuffle) list.shuffled() else list.drop(at.coerceIn(0, list.size - 1))) == true) return
        whenReady { c ->
            keepEarlier(c)
            station.fresh()
            station.radioOn = false
            station.libraryRadio = false
            station.seed = null
            station.auto.addAll(auto)
            // Shuffled by us, so the first song is a random one rather than
            // whatever happened to be first in the list.
            val items = if (shuffle) list.shuffled() else list
            c.shuffleModeEnabled = false
            c.setMediaItems(items.map { itemOf(it) }, if (shuffle) 0 else at.coerceIn(0, list.size - 1), 0L)
            c.prepare(); c.play()
            sync()
        }
    }

    /** Whether the order is shuffled; mirrored from the player (the notification can change it too). */
    var shuffling by mutableStateOf(false)
        private set

    fun toggleShuffle() = whenReady { c -> c.shuffleModeEnabled = !c.shuffleModeEnabled; sync() }

    /** Off, all, one. */
    var repeat by mutableStateOf(Player.REPEAT_MODE_OFF)
        private set

    fun cycleRepeat() = whenReady { c ->
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        sync()
    }

    private var liveMs = -1L

    /**
     * [r], this app's own reading, with the position taken from the player
     * itself and stamped now. Playing only once the position moves: just
     * after play is pressed the player says it is playing while its position
     * still stands at the pause, and carried forward from then the words led
     * the sound until a later reading pulled them back.
     */
    fun live(r: lyrics.clock.Reading): lyrics.clock.Reading {
        val (ms, on) = station.live() ?: return r
        val moving = on && ms != liveMs
        liveMs = ms
        return radioReading(r.copy(pos = ms / 1000.0, at = System.nanoTime() / 1e9, status = if (moving) "Playing" else "Paused",
                                   rate = rate.toDouble()))
    }

    fun position(): Double = (controller?.currentPosition ?: 0L) / 1000.0
    fun duration(): Double = (controller?.duration?.takeIf { it > 0 } ?: 0L) / 1000.0
    fun seekTo(sec: Double) { controller?.seekTo((sec * 1000).toLong()) }

    fun genres() = station.library.genres()
    fun playlists() = station.library.playlists()
    /** The library's file of a song by its name, or null. */
    fun fileOf(title: String, artist: String): Track? = station.fileOf(title, artist)
    fun byIds(ids: List<Long>) = ids.mapNotNull { station.trackOf(it) }
    /** A track's cover: the phone's album art, or the cover its stream came with. */
    fun artOf(track: Track): String? =
        if (track.id < 0) station.streamArt[track.id] else station.library.artUri(track.albumId)

    /**
     * Songs on YouTube Music for [query], with their covers, albums and
     * lengths -- asked of its own search, as autoplay asks it; the streamer's
     * search where that does not answer. Blocking.
     */
    fun searchOnline(query: String): List<Track> {
        val got = AutoSources.ytSearch(query)
        if (got.isNullOrEmpty()) return (station.streamer ?: station.finder)?.let { s ->
            runCatching { s.search(query) }.getOrDefault(emptyList())
        }.orEmpty()
        return got.map { c ->
            val uri = AutoSources.watchUrl(c.yt)
            val home = Homes.of(c.title, c.artist, c.album)
            val art = home?.second ?: c.art
            streamedTrack(key = uri, title = c.title, artist = c.artist, album = home?.first ?: c.album, length = c.length, uri = uri).also {
                if (art.isNotEmpty()) station.streamArt[it.id] = art
                station.streamed[it.id] = it
            }
        }
    }

    /** What looks a song up by name to play it here. */
    var finder: Streamer?
        get() = station.finder
        set(v) { station.finder = v }

    /** Whether Mild Lyrics' own player has something going (so a pick plays here, as the desktop's "Auto" does). */
    val active: Boolean get() = controller?.let { it.isPlaying || (it.mediaItemCount > 0 && it.playbackState != Player.STATE_IDLE && it.playbackState != Player.STATE_ENDED) } == true

    /** The library by title, made once for each reading of it: a playlist asks for every one of its songs. */
    private var byTitle: Pair<List<Track>, Map<String, List<Track>>>? = null

    /** A library track with the same title and artist, or null. */
    fun localNamed(title: String, artist: String): Track? {
        val all = tracks
        val index = byTitle?.takeIf { it.first === all }?.second
            ?: all.groupBy { it.title.trim().lowercase() }.also { byTitle = all to it }
        val named = index[title.trim().lowercase()] ?: return null
        val a = artist.trim().lowercase()
        return named.firstOrNull { it.artist.trim().lowercase() == a }
            ?: named.firstOrNull { a.isNotEmpty() && it.artist.lowercase().contains(a.substringBefore(",").trim()) }
    }

    /**
     * Play songs known by name -- a chart, a Spotify playlist -- here, in
     * order from [at]: the phone's own file where there is one, the stream
     * otherwise, each looked up only when it comes to play.
     */
    fun playNamed(list: List<Named>, at: Int = 0, shuffle: Boolean = false) {
        playList(list.map { trackFor(it) }, at, shuffle)
    }

    /** A song by name as something the queue can hold: the phone's file, else looked up when it plays. */
    fun trackFor(n: Named): Track {
        localNamed(n.title, n.artist)?.takeIf {
            Station.credits(it.artist) + Station.featCredits(it.title) == Station.credits(n.artist) + Station.featCredits(n.title)
        }?.let { return it }
        // The one upload it was added as, else whichever is found by its name.
        val uri = n.stream.ifEmpty { "${lyrics.player.Station.FIND}${n.title}\u0001${n.artist}" }
        val home = Homes.of(n.title, n.artist, n.album)
        val art = home?.second ?: n.art
        return lyrics.player.streamedTrack(key = uri, title = n.title, artist = n.artist, album = home?.first ?: n.album, length = n.length, uri = uri)
            .also { if (art.isNotEmpty()) station.streamArt[it.id] = art; station.streamed[it.id] = it }
    }

    /**
     * The desktop's "Add to queue": after what was queued by hand, ahead of
     * autoplay's picks -- or straight after this song with [next].
     */
    fun enqueue(track: Track, next: Boolean) = whenReady { c ->
        if (c.mediaItemCount == 0) { play(track); return@whenReady }
        station.handPicked(listOf(track.id))
        val order = station.playOrder(c)
        val here = order.indexOf(c.currentMediaItemIndex).coerceAtLeast(0)
        val after = if (next) c.currentMediaItemIndex
            else order.drop(here + 1).lastOrNull { !station.auto.contains(c.getMediaItemAt(it).mediaId.toLongOrNull()) }
                ?: c.currentMediaItemIndex
        c.addMediaItem(after + 1, itemOf(track))
        sync()
    }

    /** Several songs by name, after what was queued by hand. */
    fun enqueueAll(list: List<Named>) = whenReady { c ->
        val some = list.map { trackFor(it) }
        if (some.isEmpty()) return@whenReady
        if (c.mediaItemCount == 0) { playList(some); return@whenReady }
        station.handPicked(some.map { it.id })
        val order = station.playOrder(c)
        val here = order.indexOf(c.currentMediaItemIndex).coerceAtLeast(0)
        val after = order.drop(here + 1).lastOrNull { !station.auto.contains(c.getMediaItemAt(it).mediaId.toLongOrNull()) }
            ?: c.currentMediaItemIndex
        c.addMediaItems(after + 1, some.map { itemOf(it) })
        sync()
    }

    /** A song by name: what [playNamed] takes. */
    data class Named(val title: String, val artist: String, val album: String = "", val length: Double = 0.0, val art: String = "",
                     val stream: String = "")

    /** Keep a streamed song's names and cover, so its row and the queue show them. */
    fun know(track: Track, art: String) {
        if (art.isNotEmpty()) station.streamArt[track.id] = art
        station.streamed[track.id] = track
    }

    /** Play a streamed search result. Resolved when it plays, not now. */
    fun playStreamed(track: Track) = play(track)

    /** Every play kept, for the listening stats. */
    fun plays() = station.plays.all()
}
