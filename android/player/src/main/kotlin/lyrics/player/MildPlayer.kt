package lyrics.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The built-in player.
 *
 * A `MediaSessionService` rather than a bare `ExoPlayer`, for a reason beyond
 * the lock screen: the viewer reads whatever is playing through
 * `MediaSessionManager`, so publishing a session is also how OUR player is
 * detected by OUR viewer. One code path in the viewer for every player, ours
 * included -- which is why `com.mildlyrics` is in the reader's TRUSTED list
 * and why the session held by the test harness is read exactly like Spotify's.
 *
 * The audio focus and becoming-noisy handling are ExoPlayer's own; asking for
 * them is one call each and writing them again would be two more things to get
 * wrong about a phone call arriving mid-song.
 *
 * A `MediaLibraryService`, so the library can be BROWSED from outside the app
 * too -- Android Auto, a watch, "play my music" from the Assistant all ask a
 * player for a tree, and a session alone has none to give. The tree is the
 * browse screens' own shelves once more, as `MediaItem`s.
 */
@UnstableApi
class MildPlayer : MediaLibraryService() {

    companion object {
        /** What reads a song's bytes: a paired device's own file over the local network first (LanHttp), then the rest. */
        fun reads(context: android.content.Context): androidx.media3.datasource.DataSource.Factory =
            Chunked.Factory(LanHttp.Factory(net ?: androidx.media3.datasource.DefaultDataSource.Factory(context.applicationContext)))

        /** What stands in for the internet in a test. */
        internal var net: androidx.media3.datasource.DataSource.Factory? = null

        /** The main player's audio session, for the visualiser; 0 before the service starts. */
        @Volatile var audioSession = 0
            private set

        private val LIKE = androidx.media3.session.SessionCommand("mild.like", android.os.Bundle.EMPTY)
        private val SHUFFLE = androidx.media3.session.SessionCommand("mild.shuffle", android.os.Bundle.EMPTY)
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Like and shuffle beside the transport, in the notification and on the
     * lock screen (Android shows two such buttons next to previous / next).
     */
    private fun layout(): List<androidx.media3.session.CommandButton> {
        val p = session?.player
        val md = p?.currentMediaItem?.mediaMetadata
        val title = md?.title?.toString().orEmpty()
        val liked = title.isNotEmpty() && Hearts.source?.has(title, md?.artist?.toString().orEmpty()) == true
        val shuffled = p?.shuffleModeEnabled == true
        return listOf(
            androidx.media3.session.CommandButton.Builder(
                if (liked) androidx.media3.session.CommandButton.ICON_HEART_FILLED
                else androidx.media3.session.CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(if (liked) "Remove from Liked songs" else "Like")
                .setSessionCommand(LIKE)
                .setEnabled(title.isNotEmpty() && Hearts.source != null)
                .build(),
            androidx.media3.session.CommandButton.Builder(
                if (shuffled) androidx.media3.session.CommandButton.ICON_SHUFFLE_ON
                else androidx.media3.session.CommandButton.ICON_SHUFFLE_OFF)
                .setDisplayName("Shuffle " + if (shuffled) "on" else "off")
                .setSessionCommand(SHUFFLE)
                .build())
    }

    private fun relayout() { session?.setCustomLayout(layout()) }

    private var session: MediaLibrarySession? = null
    private val station by lazy { Station.get(this) }
    private val library get() = station.library
    /** Scanned off the main thread by the station; empty for the first moment. */
    private val tracks get() = station.tracks
    private fun byId(id: Long) = station.trackOf(id)

    override fun onCreate() {
        super.onCreate()
        val fx = Fx.get(this)
        val player = build()
        station.attach(player)
        fun songNow() {
            val t = player.currentMediaItem?.mediaId?.toLongOrNull()?.let(::byId)
            val md = player.currentMediaItem?.mediaMetadata
            fx.playing(t?.title ?: md?.title?.toString().orEmpty(), t?.artist ?: md?.artist?.toString().orEmpty(),
                       t?.let { station.genreOf(it.id) }.orEmpty())
        }
        station.onGenres = ::songNow
        // The visualiser listens to this session's own sound (VizFeed).
        audioSession = player.audioSessionId
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) { audioSession = audioSessionId }
            // The heart is the playing song's; the shuffle button shows the mode.
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = relayout()
            // A song in another key is that song's alone: the next one starts in its own.
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                songNow()
                val p = player.playbackParameters
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && p.pitch != 1f)
                    player.playbackParameters = androidx.media3.common.PlaybackParameters(p.speed)
            }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = relayout()
        })
        fader = Fader(this, player, station::soundOf) { build(forTail = true) }.also { it.start() }
        // Gapless is the default and is left alone: a record that runs one
        // track into the next is the case a lyrics app most wants right.
        session = MediaLibrarySession.Builder(this, player, Tree())
            .setSessionActivity(openApp())
            .build()
        Hearts.onChange = { main.post { relayout() } }
        relayout()
        caster = Caster(this, player, { session }, station).also { it.start() }
    }

    private var fader: Fader? = null
    private var caster: Caster? = null

    /**
     * The player, and (for a crossfade) the short-lived second one that
     * carries the end of the song finishing: the same sources, no audio focus
     * of its own (the session's player holds it).
     */
    private fun build(forTail: Boolean = false): ExoPlayer {
        val sound = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(FxProcessor { FxSound.hrir(this@MildPlayer) }))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
        }
        return ExoPlayer.Builder(this, sound)
            .setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .build(),
                /* handleAudioFocus = */ !forTail)
            // A streamed track is queued as `stream:<id>` and turned into a
            // real link only when it is read: the hosts sign their links and
            // one taken three songs early has expired by the time it plays.
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                SongSource.Factory(station.heard.over(Refusals.Factory(reads(this), station::refused).also { station.upstream = it })) { id ->
                    station.source(id) ?: throw if (station.offline) NoSource("you're offline, and it is not on this phone", offline = true)
                                                else NoSource("could not find a stream for this track", offline = false)
                }).setLoadErrorHandlingPolicy(Patience()))
            // While a song loads with the screen off nothing else keeps the phone awake: it slept, and
            // the music stopped there until the screen came on.
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
            // Playing again after a seek once half a second is in, not the
            // default 2.5 s (5 s after a stall); and the last half minute kept,
            // so seeking back a little needs no fetch at all.
            .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 500, 1_000)
                .setBackBuffer(30_000, true)
                .build())
            .build()
    }

    /** The browse tree: shelves of albums, artists, genres and playlists, then their songs. */
    private inner class Tree : MediaLibrarySession.Callback {
        /**
         * The system's own view of this session (notification, lock screen,
         * other apps) gets everything but the playlist. Publishing the queue
         * there rebuilt every entry -- artwork fetched for each -- on the main
         * thread at each autoplay top-up: 300 ms of frozen lyrics, right as a
         * song began. The app's screens read the queue through their own
         * controller, which keeps it.
         */
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val b = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                    .buildUpon().add(LIKE).add(SHUFFLE).build())
                .setCustomLayout(layout())
            if (session.isMediaNotificationController(controller))
                b.setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(androidx.media3.common.Player.COMMAND_GET_TIMELINE).build())
            return b.build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                     command: androidx.media3.session.SessionCommand,
                                     args: android.os.Bundle): ListenableFuture<androidx.media3.session.SessionResult> {
            val p = session.player
            when (command.customAction) {
                LIKE.customAction -> {
                    val md = p.currentMediaItem?.mediaMetadata
                    val title = md?.title?.toString().orEmpty()
                    if (title.isNotEmpty()) Hearts.source?.toggle(title, md?.artist?.toString().orEmpty(), md?.albumTitle?.toString().orEmpty())
                }
                SHUFFLE.customAction -> p.shuffleModeEnabled = !p.shuffleModeEnabled
                else -> return super.onCustomCommand(session, controller, command, args)
            }
            relayout()
            return Futures.immediateFuture(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(s: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                      params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "Mild Lyrics"), params))

        override fun onGetItem(s: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                               mediaId: String): ListenableFuture<LibraryResult<MediaItem>> {
            val item = mediaId.toLongOrNull()?.let { byId(it) }?.let { it.asMediaItem(library.artUri(it.albumId)) }
            return Futures.immediateFuture(
                if (item != null) LibraryResult.ofItem(item, null)
                else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
        }

        override fun onGetChildren(s: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                   parentId: String, page: Int, pageSize: Int,
                                   params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val all = children(parentId)
            val from = (page * pageSize).coerceAtMost(all.size)
            val to = (from + pageSize).coerceAtMost(all.size)
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params))
        }

        override fun onSearch(s: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                              query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            lastSearch = query to search(query)
            s.notifySearchResultChanged(browser, query, lastSearch.second.size, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(s: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                       query: String, page: Int, pageSize: Int,
                                       params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val all = lastSearch.takeIf { it.first == query }?.second ?: search(query)
            val from = (page * pageSize).coerceAtMost(all.size)
            return Futures.immediateFuture(LibraryResult.ofItemList(
                ImmutableList.copyOf(all.subList(from, (from + pageSize).coerceAtMost(all.size))), params))
        }

        /**
         * A controller outside the app (Auto, the Assistant) hands back items
         * by id only; the uri is filled in here, from the store.
         */
        override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo,
                                     items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(items.mapNotNull { item ->
                if (item.localConfiguration != null) item
                else item.mediaId.toLongOrNull()?.let { byId(it) }?.let { t -> t.asMediaItem(library.artUri(t.albumId)) }
                    // An id nobody knows is dropped: an item with no uri fails at prepare.
                    ?: search(item.requestMetadata.searchQuery ?: "").firstOrNull()
            }.toMutableList())
    }

    private var lastSearch: Pair<String, List<MediaItem>> = "" to emptyList()

    private fun children(id: String): List<MediaItem> {
        fun songs(list: List<Track>) = list.map { it.asMediaItem(library.artUri(it.albumId)) }
        return when {
            id == ROOT -> listOf(folder("albums", "Albums"), folder("artists", "Artists"),
                                 folder("genres", "Genres"), folder("playlists", "Playlists"),
                                 folder("songs", "All songs"))
            id == "songs" -> songs(tracks)
            id == "albums" -> albumsOf(tracks).map { folder("album:${it.id}", it.title, it.artist,
                                                          library.artUri(it.id)) }
            id == "artists" -> artistsOf(tracks).map { folder("artist:${it.first}", it.first) }
            id == "genres" -> library.genres().map { folder("genre:${it.id}", it.name) }
            id == "playlists" -> library.playlists().map { folder("playlist:${it.id}", it.name) }
            id.startsWith("album:") -> songs(tracks.filter { it.albumId.toString() == id.substringAfter(':') }
                                               .sortedBy { it.place })
            id.startsWith("artist:") -> songs(songsBy(tracks, id.substringAfter(':')))
            id.startsWith("genre:") -> library.genres().firstOrNull { it.id.toString() == id.substringAfter(':') }
                ?.let { g -> songs(g.trackIds.mapNotNull { byId(it) }) }.orEmpty()
            id.startsWith("playlist:") -> library.playlists().firstOrNull { it.id.toString() == id.substringAfter(':') }
                ?.let { p -> songs(p.trackIds.mapNotNull { byId(it) }) }.orEmpty()
            else -> emptyList()
        }
    }

    private fun search(query: String): List<MediaItem> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return tracks.filter { t -> words.all { w -> listOf(t.title, t.artist, t.album).any { it.lowercase().contains(w) } } }
            .take(50).map { it.asMediaItem(library.artUri(it.albumId)) }
    }

    private fun folder(id: String, title: String, subtitle: String? = null, art: String? = null) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle)
                .setArtworkUri(art?.let { android.net.Uri.parse(it) })
                .setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()).build()

    private fun openApp(): PendingIntent {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent()
        return PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun onGetSession(info: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // A player swiped away while paused should stop rather than sit in the
        // notification shade; one still playing is left alone, because the
        // listener plainly meant it to keep going.
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            player?.pause()
            stopSelf()
        }
    }

    override fun onDestroy() {
        Hearts.onChange = null
        fader?.stop(); fader = null
        caster?.stop(); caster = null
        station.detach()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}

private const val ROOT = "root"

/** One library track as something Media3 can be handed. */
@UnstableApi
fun Track.asMediaItem(artUri: String? = null): MediaItem =
    MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(artUri?.let { android.net.Uri.parse(it) })
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build())
        .build()
