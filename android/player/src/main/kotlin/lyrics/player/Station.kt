package lyrics.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The radio's side of the player, living with the player rather than with a
 * screen.
 *
 * It used to live in the Activity, so the moment the screen went away nothing
 * recorded what was heard and nothing topped the queue up -- the radio stopped
 * three songs after the phone was locked. Here it listens to the ExoPlayer
 * itself, inside the service, for as long as there is anything playing.
 *
 * What it does:
 *  * files each play under the track that ENDED, with how much of it was
 *    heard (it used to file it under the one that had just started, at
 *    position zero, which taught the radio almost nothing true);
 *  * keeps a few tracks ahead while a radio is on -- and only then: an album
 *    played to its end is an album, not the start of a radio;
 *  * measures tracks slowly in the background for the "sounds like" term;
 *  * resolves streamed tracks at the moment they play, since the hosts sign
 *    their links and a link taken three songs early has expired by then.
 */
@UnstableApi
class Station private constructor(private val context: Context) {

    val library = Library(context)
    val radio = Radio()
    val plays = Plays(context)
    val analysis = Analysis(context)

    /** Every song on the phone. Scanned off the main thread; empty until then. */
    @Volatile var tracks: List<Track> = emptyList()
        private set
    private val identify by lazy { Identify(context) }
    @Volatile private var byId: Map<Long, Track> = emptyMap()

    /** Tracks that came from a stream, so the queue can still name them. */
    val streamed = ConcurrentHashMap<Long, Track>()

    /** Why the radio queued each track, by id. */
    val reasons = ConcurrentHashMap<Long, String>()

    /** Bumped whenever [reasons] or the queue changes, for a screen to notice. */
    @Volatile var version = 0
        private set

    /** Whether the queue keeps itself going. On for "play this" and "start radio"; off for a list. */
    @Volatile var radioOn = false

    /** Whether a list that runs out is carried on by the radio -- the reader's "Autoplay". */
    @Volatile var autoplay = true

    /**
     * The library radio ("Start radio"): next tracks are picked from the
     * phone's own songs by [Radio]. Otherwise the queue is carried on by
     * autoplay, from the catalogue, as on the desktop.
     */
    @Volatile var libraryRadio = false

    /** The last thing that stopped a track playing, for the screen to say; empty when fine. */
    @Volatile var lastError = ""

    /** The track a radio was started from: the radio stays near it for a while. */
    @Volatile var seed: Track? = null

    /** Whether a track is known to have synced words -- set by the app while it is alive. */
    @Volatile var hasLyrics: (Long) -> Boolean = { false }

    /** Where the radio goes when the library runs out, or null. */
    @Volatile var streamer: Streamer? = null

    /**
     * What finds and plays a song known only by name (a chart's, a Spotify
     * playlist's) when it plays here: set whether or not the radio may stream.
     */
    @Volatile var finder: Streamer? = null

    /** The recording each song known by name was found as, by track id. */
    private val found = ConcurrentHashMap<Long, String>()

    /** The link (or the file) each streamed song was last read from, by track id: it says what the sound is. */
    private val links = ConcurrentHashMap<Long, String>()
    fun linkOf(id: Long): String? = links[id]

    /** Covers for streamed tracks that came with one, by track id. */
    val streamArt = ConcurrentHashMap<Long, String>()

    private val main = Handler(Looper.getMainLooper())
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "radio-net").apply { isDaemon = true } }
    private val measuring = Executors.newSingleThreadExecutor { r ->
        Thread(r, "feel").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val scanning = Executors.newSingleThreadExecutor { r -> Thread(r, "library").apply { isDaemon = true } }
    private var trickled = false
    private var player: Player? = null

    fun trackOf(id: Long): Track? = byId[id] ?: streamed[id]

    // ------------------------------------------------------------ on this phone

    private val settings = context.getSharedPreferences("mild-settings", Context.MODE_PRIVATE)
    val heard = HeardStore.get(context)

    /** Offline mode (`home_offline`): songs on this phone only, and nothing asked of the network for them. */
    val offline: Boolean get() = Net.offline(settings.getString("home_offline", "auto") ?: "auto")

    /** How many coming songs are fetched whole while there is Wi-Fi (`home_ahead`). */
    private val aheadN: Int get() = runCatching { settings.getInt("home_ahead", AHEAD) }.getOrDefault(AHEAD).coerceIn(0, AHEAD_MAX)

    /**
     * The file a streamed song plays from instead, online too: the same names, the same cut (a
     * live or remix title on one side only is another), and a length within 3 s.
     */
    fun fileFor(t: Track): Track? {
        if (t.id >= 0) return t
        val f = fileOf(t.title, t.artist) ?: return null
        if (t.length > 0 && f.length > 0 && Math.abs(t.length - f.length) > 3) return null
        return f.takeIf { sameCut(t.title, f.title) }
    }

    /** The kept copy a streamed song plays from, or null: one upload's own, else the one of its name. */
    fun keptFor(t: Track): HeardSong? =
        if (t.uri.startsWith(FIND)) found[t.id]?.let { heard.of(HeardStore.idOf(it)) } ?: heard.named(t.title, t.artist, t.length)
        else heard.of(HeardStore.idOf(t.uri)) ?: heard.named(t.title, t.artist, t.length)

    /** Whether a song plays with no connection: its file, a kept copy, or a paired device's on this network. */
    fun ready(t: Track): Boolean =
        t.id >= 0 || t.uri.startsWith("http://") || fileFor(t) != null || keptFor(t) != null

    /** A kept song as one to play. */
    fun trackOf(s: HeardSong): Track {
        val t = streamedTrack(key = s.uri, title = s.title, artist = s.artist, album = s.album, length = s.length, uri = s.uri)
        streamed.putIfAbsent(t.id, t)
        if (s.art.isNotEmpty()) streamArt.putIfAbsent(t.id, s.art)
        return t
    }

    /** The songs kept once heard that are not also a file here, the last played first. */
    fun keptSongs(): List<Track> = heard.all().map(::trackOf).filter { fileFor(it) == null }

    /** Everything that plays without a connection: the files, then the kept songs. */
    fun allHere(): List<Track> = tracks + keptSongs()

    /** Which way the queue last moved: over a song that cannot play, it goes on that way. */
    private var goingBack = false

    /** Offline, the queue's song that cannot play now gives way to the next one that can. */
    private fun stepOver() {
        val p = player ?: return
        if (!offline || override != null) return
        val here = p.currentMediaItemIndex
        // An entry with no number is a radio station's: not one to step over.
        fun plays(i: Int): Boolean = p.getMediaItemAt(i).mediaId.toLongOrNull() == null || ready(trackAt(p, i))
        if (p.mediaItemCount == 0 || plays(here)) return
        val order = playOrder(p)
        val at = order.indexOf(here)
        val next = (if (goingBack) order.take(at.coerceAtLeast(0)).lastOrNull(::plays) else null) ?: order.drop(at + 1).firstOrNull(::plays)
        if (next == null) {
            if (radioOn || autoplay) { resume = true; fillUp() }
            lastError = "You're offline, and nothing else in the queue is on this phone"
            version++
            return
        }
        val play = p.playWhenReady
        p.seekToDefaultPosition(next)
        p.prepare()
        p.playWhenReady = play
    }

    /** The connection came or went. A song still to come over it gives way to the next one here. */
    private val onNet: (Boolean) -> Unit = { up ->
        main.post {
            version++
            if (!up && player?.playbackState.let { it == Player.STATE_BUFFERING || it == Player.STATE_IDLE }) stepOver()
            if (up) {
                failedInRow = 0
                // Stopped by the connection going (onPlayerError), still meant to play: on it goes.
                player?.takeIf { it.playbackState == Player.STATE_IDLE && it.playWhenReady && Trouble.of(it.playerError) == Trouble.NET }?.prepare()
                fillUp()
            }
        }
    }

    /** Each of the phone's songs' genre, read with the library; empty until then. */
    @Volatile private var genres: Map<Long, String> = emptyMap()
    fun genreOf(id: Long): String = genres[id].orEmpty()
    /** Told, on the main thread, once the genres are read. */
    @Volatile var onGenres: (() -> Unit)? = null

    /**
     * The player's own position, in ms, and whether it is playing -- read on
     * the main thread, where the player lives. Exact where the media
     * session's copy is not: that one is stamped the moment play is pressed,
     * before the sound starts, and carried on from there it ran the words
     * ahead by the audio's start-up time.
     */
    fun live(): Pair<Long, Boolean>? = (override ?: player)?.let { it.currentPosition.coerceAtLeast(0L) to it.isPlaying }

    /** The library's file of a song by its name, for the lyrics that come with it. */
    fun fileOf(title: String, artist: String): Track? {
        val key = lyrics.clock.songKey(title, artist)
        val by = byKey?.takeIf { it.first === tracks }?.second ?: tracks.associateBy { t ->
            val (name, who) = lyrics.clock.songFromVideo(t.title, t.artist)
            lyrics.clock.songKey(name, who)
        }.also { byKey = tracks to it }
        return by[key]
    }
    @Volatile private var byKey: Pair<List<Track>, Map<String, Track>>? = null

    /** The player the session hands out instead, while casting; the clock reads it. */
    @Volatile var override: Player? = null

    /** A file's details were changed by hand. */
    fun edited(id: Long) = identify.byHand(id)

    /** Read the library again (on start, and when a screen asks). */
    fun rescan(then: () -> Unit = {}) {
        scanning.execute {
            val raw = runCatching { library.tracks() }.getOrDefault(emptyList())
            val got = identify.overlay(raw)
            tracks = got
            byId = got.associateBy { it.id }
            main.post { version++; then() }
            genres = runCatching { library.genres() }.getOrDefault(emptyList())
                .flatMap { g -> g.trackIds.map { it to g.name } }.toMap()
            main.post { onGenres?.invoke() }
            // Identify songs: the files whose tags do not name them, asked about
            // once each, and the list read again when some were named.
            if (identify.on() && raw.any { identify.unsure(it) }) {
                val named = runCatching { identify.run(raw) }.getOrDefault(0)
                if (named > 0) {
                    val again = identify.overlay(raw)
                    tracks = again; byId = again.associateBy { it.id }
                    main.post { version++ }
                }
            }
        }
    }

    // ------------------------------------------------------------ hearing

    /** What is playing: id, where it has got to, how long it is, and when it began. */
    private var curId = -1L
    private var curPos = 0L
    private var curDur = 0L
    private var curSince = 0L
    private var curIdx = -1

    private val poll = object : Runnable {
        override fun run() {
            val p = player ?: return
            note(p)
            passStuck(p)
            // Paused, the queue was saved as it stopped (onIsPlayingChanged)
            // and nothing moves: rewriting it every five seconds, all night,
            // and waking every second to look, only cost battery.
            if (p.isPlaying && System.currentTimeMillis() - savedAt > 5000) saveNow()
            main.postDelayed(this, if (p.isPlaying) 1000 else 5000)
        }
    }

    /**
     * The song is over and the next one never loaded: ExoPlayer keeps such a failure to itself until
     * the song is reached, and goes on "playing" the finished one in silence for good. Going there
     * shows it, and [listener] then asks again or steps over it.
     */
    private fun passStuck(p: Player) {
        if (!p.isPlaying || !ranOut(p.currentPosition, p.duration, p.totalBufferedDuration)) return
        if (p.repeatMode == Player.REPEAT_MODE_ONE) p.seekTo(0L)
        else if (p.hasNextMediaItem()) p.seekToNextMediaItem()
    }

    private fun note(p: Player) {
        val id = p.currentMediaItem?.mediaId?.toLongOrNull() ?: -1L
        if (id != curId) {
            curId = id; curPos = 0L; curSince = System.currentTimeMillis()
        }
        curPos = p.currentPosition.coerceAtLeast(0L)
        curIdx = p.currentMediaItemIndex
        p.duration.takeIf { it > 0 && it != C.TIME_UNSET }?.let { curDur = it }
    }

    /** File the track that just ended; [back] when Previous left it. */
    private fun finished(natural: Boolean, neutral: Boolean, back: Boolean = false) {
        val id = curId
        if (id == -1L) return
        val through = when {
            natural -> 1.0
            curDur > 0 -> (curPos.toDouble() / curDur).coerceIn(0.0, 1.0)
            else -> 0.0
        }
        val heard = System.currentTimeMillis() - curSince
        // Replaced before ten seconds of it were heard, by a new list: that
        // says nothing about the track, so it is not filed at all.
        if (neutral && heard < 10_000 && through < 0.5) return
        autoEnded(id, skipped = !natural && !neutral && through < 0.85, back = back)
        val now = System.currentTimeMillis() / 1000.0
        val last = plays.last()
        // A song played after a long silence did not "follow" the last one.
        val after = if (last != null && now - last.at < 30 * 60) last.trackId else -1L
        plays.add(Play(
            trackId = id, at = now, through = through,
            skipped = !natural && !neutral && through < 0.85,
            after = after,
        ))
    }

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            // Where the old track was when a hand moved it on: the one moment
            // that is knowable, before the position belongs to the next track.
            if (old.mediaItemIndex != new.mediaItemIndex && old.mediaItem?.mediaId?.toLongOrNull() == curId)
                curPos = old.positionMs
        }

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            val p = player ?: return
            // A crossfade moves on with a seek; the song it carried out was
            // heard to its end, not skipped.
            val faded = Volume.fadedOut != null && Volume.fadedOut == curId.toString()
            if (faded) Volume.fadedOut = null
            when {
                faded || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> { goingBack = false; finished(natural = true, neutral = false) }
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> {
                    val order = playOrder(p)
                    val back = order.indexOf(p.currentMediaItemIndex).let { it >= 0 && it < order.indexOf(curIdx) }
                    goingBack = back
                    finished(natural = false, neutral = false, back = back)
                }
                else -> { goingBack = false; finished(natural = false, neutral = true) }
            }
            if (curId < 0) keepHeard(curId, System.currentTimeMillis() - curSince)
            curId = -1L
            note(p)
            if (offline) main.post(::stepOver)
            fillUp()
            measure(trackOf(curId))
            warmNext(p)
            main.removeCallbacks(fetchAhead); main.postDelayed(fetchAhead, AHEAD_AFTER)
            trickle()
            version++
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) { fillUp(); player?.let { warmNext(it) } }
            version++
        }

        override fun onPlaybackStateChanged(state: Int) {
            // The queue ran out before autoplay's songs landed: they play when they do.
            if (state == Player.STATE_ENDED && (radioOn || autoplay)) { resume = true; fillUp() }
        }

        override fun onPlayerError(error: PlaybackException) {
            val p = player ?: return
            val id = p.currentMediaItem?.mediaId?.toLongOrNull() ?: return
            if (offline && id < 0 && trackOf(id)?.let { !ready(it) } != false) { main.post(::stepOver); return }
            val what = Trouble.of(error)
            android.util.Log.i("MildStream", "stopped at ${p.currentPosition / 1000} s, $what: ${error.cause ?: error}")
            // Begun again where it stopped ([Patience] has asked for other links by then). Only that:
            // whether it plays is the listener's, and a paused song started by itself here.
            if (id < 0 && again.ask(id, p.currentPosition, android.os.SystemClock.elapsedRealtime())) {
                // Nor a kept copy the player cannot read.
                if (what == Trouble.BROKEN && generateSequence<Throwable>(error) { it.cause }.none { it is OtherFile } &&
                    links[id]?.startsWith("https://kept.") == true) trackOf(id)?.let(::keptFor)?.let { heard.drop(it.id) }
                p.prepare()
                return
            }
            again.forget()
            // Paused: pressing play asks again.
            if (!p.playWhenReady) return
            // No connection is not a bad song, and the next one needs it too.
            if (id < 0 && what == Trouble.NET) {
                lastError = "No connection. It goes on when there is one."
                version++
                return
            }
            // Otherwise say so, and move on rather than sitting silent on a
            // track that will not play -- which looked like "the radio does
            // nothing" with the title on screen and no sound.
            val title = p.currentMediaItem?.mediaMetadata?.title ?: "this track"
            lastError = "Could not play $title: ${error.cause?.message ?: error.errorCodeName}"
            version++
            // Three in a row is the host refusing (YouTube's rate limit), not three bad songs: going
            // on only asks again for every song in the queue, which is what keeps the limit on.
            val now = System.currentTimeMillis()
            failedInRow = if (now - failedAt < 60_000) failedInRow + 1 else 1
            failedAt = now
            if (failedInRow >= 3) {
                failedInRow = 0
                lastError = "YouTube isn't answering right now. Paused here: play again in a minute."
                version++
                return
            }
            if (p.hasNextMediaItem()) {
                p.seekToNextMediaItem()
                p.prepare()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) { failedInRow = 0; main.removeCallbacks(poll); main.post(poll) }
            if (!isPlaying) saveNow()
            if (isPlaying && lastError.isNotEmpty()) { lastError = ""; version++ }
        }
    }
    private val again = Again()

    /** A link its host would not honour, wherever it was read: nobody is handed it again. */
    fun refused(link: String) {
        for (s in setOf(streamer, finder)) (s as? CachedStreamer)?.refused(link)
    }

    private val ahead = Executors.newSingleThreadExecutor { r -> Thread(r, "stream-ahead").apply { isDaemon = true } }
    private val warmed: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private var failedInRow = 0
    private var failedAt = 0L

    /**
     * Find the link for the streamed song coming next while this one plays,
     * so the player can pre-load it and the change is seamless -- finding it
     * at the moment it is opened cost seconds of silence between songs.
     */
    private fun warmNext(p: Player) {
        val order = playOrder(p)
        val here = order.indexOf(p.currentMediaItemIndex)
        if (here < 0) return
        for (i in order.subList(here, minOf(order.size, here + 2))) {
            val id = p.getMediaItemAt(i).mediaId.toLongOrNull() ?: continue
            if (id >= 0 || streamed[id] == null || !warmed.add(id)) continue
            if (offline) { warmed.remove(id); continue }
            ahead.execute { if (runCatching { source(id) }.getOrNull() == null) warmed.remove(id) }
        }
    }

    /** What reads a link: set by the player, for what is fetched beside it. */
    @Volatile var upstream: androidx.media3.datasource.DataSource.Factory? = null

    private val keeping = Executors.newSingleThreadExecutor { r -> Thread(r, "heard-store").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    /**
     * A streamed song was left after [ms] of it: past [HEARD_AFTER] what the player had not read yet
     * is fetched, so it is kept whole. On a connection paid for by its size only a song heard halfway.
     */
    private fun keepHeard(id: Long, ms: Long) {
        val key = keys[id] ?: return
        val long = trackOf(id)?.length ?: 0.0
        val enough = ms >= HEARD_AFTER && (!Net.metered || long > 0 && ms / 1000.0 >= long / 2)
        val url = links[id].orEmpty()
        val up = upstream
        keeping.execute {
            if (enough && up != null && url.startsWith("https://") && !offline) heard.finish(key, url, up) else heard.look(key)
        }
    }

    /** The coming songs saved whole, so they start from the phone (`home_ahead`): on Wi-Fi only. */
    private val fetchAhead = Runnable {
        val p = player ?: return@Runnable
        val n = aheadN
        if (n == 0 || !heard.on || offline || Net.metered || !p.isPlaying || override != null) return@Runnable
        val order = playOrder(p)
        val here = order.indexOf(p.currentMediaItemIndex)
        if (here < 0) return@Runnable
        val now = p.currentMediaItem?.mediaId
        for (i in order.drop(here + 1).take(n)) {
            val id = p.getMediaItemAt(i).mediaId.toLongOrNull() ?: continue
            if (id >= 0 || streamed[id] == null) continue
            keeping.execute {
                val up = upstream ?: return@execute
                if (offline || Net.metered || runCatching { player?.currentMediaItem?.mediaId }.getOrNull().let { it != null && it != now }) return@execute
                val s = runCatching { source(id) }.getOrNull() ?: return@execute
                if (s.key == null || !s.uri.startsWith("https://")) return@execute
                Thread.sleep(AHEAD_WAIT)            // a link just made can be refused for its first seconds
                heard.finish(s.key, s.uri, up) { !Net.metered && !offline }
            }
        }
    }

    fun attach(p: Player) {
        player = p
        p.addListener(listener)
        main.removeCallbacks(poll)
        main.post(poll)
        Net.watch(context)
        Net.onChange.add(onNet)
        rescan()
        if (p.mediaItemCount == 0) restore(p)
    }

    fun detach() {
        player?.removeListener(listener)
        Net.onChange.remove(onNet)
        main.removeCallbacks(poll)
        main.removeCallbacks(fetchAhead)
        player?.let { note(it); finished(natural = false, neutral = true) }
        saveNow()
        player = null
        analysis.save()
    }

    // ------------------------------------------------------------ the radio

    /** The next track by the library radio, with its reason kept for the queue row. */
    fun pick(soon: List<Long>): Track? {
        if (tracks.isEmpty()) return null
        val next = radio.nextUp(tracks, plays.all(), soon, hasLyrics, analysis::cached, seed) ?: return null
        radio.lastPick?.takeIf { it.track.id == next.id }?.why()
            ?.takeIf { it.isNotEmpty() }?.let { reasons[next.id] = it }
        return next
    }

    /**
     * Keep the queue going: the library radio's picks while one is on ("Start
     * radio"), else autoplay's, as the desktop keeps them -- about
     * [Autoplay.AHEAD] songs like the one chosen, queued after the list. Not
     * under repeat: a repeated list that keeps growing never repeats.
     */
    /**
     * Where [p]'s queue has got to: its own place, or -- while casting, with
     * the phone's player waiting -- the place of the song the speaker plays.
     */
    private fun hereIn(p: Player): Int {
        val o = override ?: return p.currentMediaItemIndex
        val id = o.currentMediaItem?.mediaId ?: return p.currentMediaItemIndex
        return (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).mediaId == id } ?: p.currentMediaItemIndex
    }

    fun fillUp() {
        val p = player ?: return
        if (p.repeatMode != Player.REPEAT_MODE_OFF || p.mediaItemCount == 0) return
        if (radioOn && libraryRadio && tracks.isNotEmpty()) { libraryFill(p); return }
        if (!(radioOn || autoplay)) return
        autoFill(p)
    }

    /** Three tracks ahead from the phone's own songs; past the library, autoplay's sources (when allowed). */
    private fun libraryFill(p: Player) {
        val order = playOrder(p)
        val here = order.indexOf(hereIn(p)).coerceAtLeast(0)
        val left = order.size - here - 1
        if (left >= 3) return
        // Newest first: what is queued, then what is playing, then what was
        // heard. Updated as each pick is made, so one fill never picks the
        // same track twice.
        val soon = mutableListOf<Long>()
        for (i in order.drop(here + 1).reversed()) p.getMediaItemAt(i).mediaId.toLongOrNull()?.let { soon.add(it) }
        p.currentMediaItem?.mediaId?.toLongOrNull()?.let { soon.add(it) }
        soon.addAll(plays.recent())
        var added = 0
        repeat(3 - left) {
            val next = pick(soon) ?: run { if (streamer != null) autoFill(p); return@repeat }
            p.addMediaItem(next.asMediaItem(library.artUri(next.albumId)))
            auto.add(next.id)
            soon.add(0, next.id)
            added++
        }
        if (added > 0) version++
    }

    /** The player's indices in the order they will PLAY -- which is not index order under shuffle. */
    fun playOrder(p: Player): List<Int> {
        val t = p.currentTimeline
        if (t.isEmpty) return emptyList()
        val out = mutableListOf<Int>()
        var i = t.getFirstWindowIndex(p.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && out.size <= t.windowCount) {
            out.add(i)
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
        }
        return out
    }

    // ------------------------------------------------------------ autoplay

    /** Seconds before an empty fill is tried again, by how many came back empty in a row. */
    private val REFILL_S = longArrayOf(10, 30, 60, 120, 300)

    /** Queue entries autoplay (or the library radio) added, by id: the rest were chosen by hand. */
    val auto: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val autoHop = ConcurrentHashMap<Long, Int>()
    private val autoSrc = ConcurrentHashMap<Long, String>()
    /** Autoplay songs listened through: they seed the next top-up too. */
    private val autoHeard = HashSet<Long>()
    private val autoCounted = HashSet<Long>()
    private var autoAnchor = Long.MIN_VALUE
    private var skippedArtists = HashMap<String, Int>()
    private var autoSkips = 0
    private var srcTally = HashMap<String, IntArray>()
    private var rebuild = false
    private var resume = false
    private var filling = false
    private var fillAgain = false
    private var generation = 0

    /** Songs heard lately, newest first, as (title, artist): every player's where the app knows them. */
    @Volatile var heardRecent: () -> List<Pair<String, String>> = {
        plays.recent().take(300).mapNotNull { trackOf(it)?.let { t -> t.title to t.artist } }
    }
    /** Every song's plays as far back as they are kept ([Autoplay.history]). Read off the main thread. */
    @Volatile var heardPast: () -> Map<String, Autoplay.Past> = {
        Autoplay.history(plays.all().mapNotNull { x -> trackOf(x.trackId)?.let { Triple(it.title, it.artist, x.at) } })
    }
    /** Liked songs as [Autoplay.songKey]s. */
    @Volatile var liked: () -> Set<String> = { emptySet() }
    /** Most-played artists, normalised, weighted 0..1. */
    @Volatile var favourites: () -> Map<String, Double> = { emptyMap() }
    /** Spotify's radio for a song when logged in there, or null. Blocking. */
    /** Songs the listener keeps skipping, as [Autoplay.songKey] has them: left out where that is asked for. */
    @Volatile var leftOut: () -> Set<String> = { emptySet() }
    /** Whether a song is known to have no word-by-word lyrics, where ones with are preferred. */
    @Volatile var plain: (title: String, artist: String) -> Boolean = { _, _ -> false }
    @Volatile var spotifyRadio: ((title: String, artist: String) -> List<Autoplay.Cand>?)? = null

    /** A new queue was started by hand: what autoplay knew about the old one goes. */
    fun fresh() {
        generation++
        auto.clear(); autoHop.clear(); autoSrc.clear(); reasons.clear()
        autoHeard.clear(); autoCounted.clear()
        rebuild = false; resume = false; fillAgain = false
        emptyFills = 0; main.removeCallbacks(refill)
        lastError = ""
    }

    /** Tracks queued by hand: never autoplay's to drop or replace, even if it had queued them before. */
    fun handPicked(ids: Collection<Long>) {
        auto.removeAll(ids.toSet()); ids.forEach { reasons.remove(it) }
    }

    private fun idAt(p: Player, i: Int) = p.getMediaItemAt(i).mediaId.toLongOrNull() ?: 0L

    private fun trackAt(p: Player, i: Int): Track {
        val item = p.getMediaItemAt(i)
        val id = item.mediaId.toLongOrNull() ?: 0L
        trackOf(id)?.let { return it }
        val m = item.mediaMetadata
        return Track(id, item.localConfiguration?.uri?.toString().orEmpty(), m.title?.toString().orEmpty(),
                     m.artist?.toString().orEmpty(), m.albumTitle?.toString().orEmpty(), -1L, 0.0, 0, 0)
    }

    /** A track's YouTube id where it is a YouTube stream, else "". */
    private fun vidOf(t: Track) = if (t.uri.contains("youtu")) AutoSources.vidOf(t.uri) else ""

    /**
     * Autoplay with no connection: songs here by the same artist, then of the same genre, then the
     * ones played most -- the desktop's `autoplay_offline`.
     */
    private fun autoHere(p: Player) {
        rebuild = false
        val order = playOrder(p)
        val here = order.indexOf(hereIn(p)).coerceAtLeast(0)
        val need = Autoplay.AHEAD - (order.size - here - 1)
        if (need <= 0) return
        val anchorAt = order.take(here + 1).lastOrNull { idAt(p, it) !in auto } ?: order.firstOrNull() ?: return
        val anchor = trackAt(p, anchorAt)
        val seen = HashSet<String>()
        for (i in order) trackAt(p, i).let { seen.addAll(Autoplay.keys(it.title, vidOf(it))) }
        val times = plays.all().filter { !it.skipped }.groupingBy { it.trackId }.eachCount()
        val picks = pickHere(anchor, allHere(), genreOf(fileFor(anchor)?.id ?: 0L), ::genreOf, { times[it.id] ?: 0 }, seen, need)
        if (picks.isEmpty()) return
        p.addMediaItems(picks.map { t ->
            auto.add(t.id)
            reasons[t.id] = "On this phone"
            if (t.id >= 0) t.asMediaItem(library.artUri(t.albumId)) else streamItem(t)
        })
        version++
        if (resume || p.playbackState == Player.STATE_ENDED) {
            resume = false
            main.post { if (p.hasNextMediaItem()) { p.seekToNextMediaItem(); p.prepare(); p.play() } }
        }
    }

    private fun autoFill(p: Player) {
        if (offline) { autoHere(p); return }
        val order = playOrder(p)
        val here = order.indexOf(hereIn(p)).coerceAtLeast(0)
        val after = order.drop(here + 1)
        val hand = after.filter { idAt(p, it) !in auto }
        val urgent = resume || p.playbackState == Player.STATE_ENDED
        val ahead = if (rebuild) hand.size else after.size
        if (!urgent && ahead >= Autoplay.TOP_UP_BELOW) return
        if (hand.size >= Autoplay.TOP_UP_BELOW) return
        if (filling) { fillAgain = true; return }

        // The anchor: the last song chosen by hand at or before the one playing.
        val upTo = order.take(here + 1)
        val anchorAt = upTo.lastOrNull { idAt(p, it) !in auto } ?: upTo.firstOrNull() ?: return
        val anchor = trackAt(p, anchorAt)
        if (anchor.id != autoAnchor) {              // a new song chosen: its skips start over
            autoAnchor = anchor.id
            skippedArtists = HashMap(); autoSkips = 0; autoCounted.clear(); srcTally = HashMap()
        }
        // ...and up to two of autoplay's songs since, listened through and
        // from the anchor's own lists, so the run never wanders off it.
        val near = upTo.drop(upTo.indexOf(anchorAt) + 1).map { idAt(p, it) }.filter {
            it in autoHeard && (autoHop[it] ?: (Autoplay.SEED_HOPS + 1)) <= Autoplay.SEED_HOPS &&
                Autoplay.srcNet(srcTally, autoSrc[it] ?: "") < Autoplay.SRC_SOUR
        }.reversed().take(2).mapNotNull { trackOf(it) }
        val seeds = listOf(anchor) + near
        // The second pass, when the anchor's own lists have nothing left that
        // is not heard: what is playing and autoplay's songs heard lately,
        // however far from the anchor they came.
        val playingNow = trackAt(p, order.getOrElse(here) { anchorAt })
        val wide = (listOf(playingNow) + upTo.drop(upTo.indexOf(anchorAt) + 1).map { idAt(p, it) }
            .filter { it in autoHeard }.reversed().take(2).mapNotNull { trackOf(it) })
            .distinctBy { it.id }.filter { it.id != anchor.id }

        // Liked songs are what you want to hear again: only this queue and
        // the last few plays keep them out.
        val likedKeys = runCatching { liked() }.getOrDefault(emptySet())
        val recent = runCatching { heardRecent() }.getOrDefault(emptyList())
        val heardTitles = HashSet<String>()
        for (i in order) trackAt(p, i).let { heardTitles.addAll(Autoplay.keys(it.title, vidOf(it))) }
        recent.take(80).forEachIndexed { i, (t, a) ->
            if (i < Autoplay.LIKED_REST || Autoplay.songKey(t, a) !in likedKeys) heardTitles.addAll(Autoplay.keys(t))
        }
        // Songs played lately rest by days ([Autoplay.resting], below). Too few others: those not among
        // the last plays come back.
        val late = recent.take(Autoplay.REST_PLAYS).map { (t, a) -> Autoplay.songKey(t, a) }.toSet() - likedKeys
        val fav = runCatching { favourites() }.getOrDefault(emptyMap())
        val skipped = HashMap(skippedArtists)
        val tally = srcTally.mapValues { it.value.clone() }
        val want = (Autoplay.AHEAD - ahead).coerceAtLeast(1)
        // What autoplay already has queued, by artist: the caps hold across top-ups.
        val queuedAuto = after.filter { idAt(p, it) in auto && !rebuild }.map { Autoplay.artistOf(trackAt(p, it).artist) }
        val queuedPer = queuedAuto.groupingBy { it }.eachCount()
        val lastQueued = queuedAuto.lastOrNull().orEmpty()
        val gen = generation
        val spotify = spotifyRadio

        filling = true
        val job = Runnable {
            var made: List<Pair<Autoplay.Cand, Track>> = emptyList()
            var answered = false
            try {
                val banned = runCatching { leftOut() }.getOrDefault(emptySet())
                val past = runCatching { heardPast() }.getOrDefault(emptyMap())
                val resting = Autoplay.resting(past, likedKeys, System.currentTimeMillis() / 1000.0)
                // Asked once a fill, however many passes it takes.
                val told = HashMap<String, List<Autoplay.Cand>?>()
                val spotifyOnce = spotify?.let { ask -> { t: String, a: String ->
                    val k = "$t\u0001$a"
                    if (k !in told) told[k] = ask(t, a)
                    told[k]
                } }
                /** [got] so far, and as many more as are wanted, by songs not in [out]. */
                fun pass(from: List<Track>, tally: Map<String, IntArray>, out: Set<String>, so: List<Autoplay.Cand> = emptyList()): List<Autoplay.Cand> {
                    val titles = if (so.isEmpty()) heardTitles else heardTitles + so.flatMap { Autoplay.keys(it) }
                    val used = { c: Autoplay.Cand ->
                        Autoplay.keys(c).any { it in titles } || Autoplay.songKey(c.title, c.artist) in out
                    }
                    val lists = AutoLists(from.map { AutoLists.Seed(it.title, it.artist, it.album, vidOf(it)) }, tally, spotifyOnce, used)
                    val cands = runCatching { lists.gather() }
                        .onFailure { android.util.Log.w("MildLyrics", "autoplay's lists failed", it) }.getOrDefault(emptyList())
                    if (lists.said.values.any { it >= 0 }) answered = true
                    val per = HashMap(queuedPer)
                    for (c in so) per.merge(Autoplay.artistOf(c.artist), 1, Int::plus)
                    val got = Autoplay.pick(cands, want - so.size, anchor.artist, titles, out, banned, likedKeys, fav,
                                            skipped, queued = per, lastQueued = so.lastOrNull()?.let { Autoplay.artistOf(it.artist) } ?: lastQueued,
                                            theme = lists.theme?.name.orEmpty(),
                                            scripts = Autoplay.alphabets(anchor.title, anchor.artist), backed = true,
                                            plain = { plain(it.title, it.artist) }, past = past)
                    // The desktop's `autoplay-fill` note: which lists answered and what came of it.
                    android.util.Log.i("MildLyrics", "autoplay-fill anchor=${anchor.artist} - ${anchor.title} " +
                        "seeds=${from.size} lists=${lists.said} theme=${lists.theme} junk=${lists.junk} cands=${cands.size} want=${want - so.size}${if (out === late) " played before" else ""} queued=${queuedAuto.size} " +
                        "got=${got.size} by=${got.groupingBy { Autoplay.artistOf(it.artist) }.eachCount()}")
                    return so + got
                }
                /** Songs that have rested first; too few of them, some played before come back, last. */
                fun run(from: List<Track>): List<Autoplay.Cand> {
                    val fresh = pass(from, tally, resting)
                    return if (fresh.size < want && !late.containsAll(resting)) pass(from, tally, late, fresh) else fresh
                }
                var got = run(seeds)
                // Nothing new from the anchor's lists (heard through, or skipped
                // out): carry on from what is playing rather than stop. Skips
                // still count, so a list skipped out stays out.
                if (got.isEmpty() && wide.isNotEmpty()) got = run(wide)
                made = got.map { it to queued(it) }
            } catch (t: Exception) {
                android.util.Log.w("MildLyrics", "autoplay-fill failed", t)
            } finally {
                // Always: a fill that never says it is done would leave
                // `filling` set, and autoplay would never ask again.
                main.post {
                    filling = false
                    val pl = player
                    if (pl != null && gen == generation && anchor.id == autoAnchor) placeFill(pl, made, anchor, answered)
                    if (fillAgain || gen != generation) { fillAgain = false; fillUp() }
                }
            }
        }
        try { net.execute(job) } catch (t: java.util.concurrent.RejectedExecutionException) { filling = false }
    }

    /** Fills in a row that brought nothing: each waits longer before asking again. */
    private var emptyFills = 0
    private val refill = Runnable { fillUp() }

    /** Autoplay's picks into the queue: after what was queued by hand, or in place of the old run on a rebuild. */
    private fun placeFill(p: Player, made: List<Pair<Autoplay.Cand, Track>>, anchor: Track, answered: Boolean) {
        val ended = p.playbackState == Player.STATE_ENDED
        main.removeCallbacks(refill)
        if (made.isEmpty()) {
            rebuild = false
            // Asked again, later (the desktop's `when_online`): a source that
            // did not answer this time, or a song that started since, brings
            // songs where this fill had none. Until then an ended queue stays
            // ready to resume when they land.
            val wait = REFILL_S[minOf(emptyFills, REFILL_S.size - 1)]
            emptyFills++
            main.postDelayed(refill, wait * 1000L)
            val order = playOrder(p)
            if (order.indexOf(p.currentMediaItemIndex) == order.size - 1) {
                lastError = if (answered) "Autoplay found no songs like ${anchor.title.ifBlank { "this one" }}"
                            else "Autoplay could not reach its song sources: trying again"
                version++
            }
            return
        }
        emptyFills = 0
        if (rebuild) {
            rebuild = false
            val order = playOrder(p)
            val here = order.indexOf(p.currentMediaItemIndex)
            order.drop(here + 1).filter { idAt(p, it) in auto }.sortedDescending().forEach { p.removeMediaItem(it) }
        }
        val items = made.map { (c, t) ->
            auto.add(t.id)
            autoHop[t.id] = c.hop
            autoSrc[t.id] = c.src
            reasons[t.id] = "Like ${anchor.title}" + when {
                c.src.startsWith("theme:") -> " · " + c.src.removePrefix("theme:")
                c.src.startsWith("yt:") || c.src.startsWith("hood:") -> " · YouTube Music radio"
                c.src.startsWith("sp:") -> " · Spotify radio"
                c.src.startsWith("dz-top:") || c.src.startsWith("yt-top:") -> " · a related artist"
                c.src.startsWith("dz:") -> " · ${anchor.artist.substringBefore(",")} radio"
                else -> ""
            }
            if (t.id >= 0) t.asMediaItem(library.artUri(t.albumId)) else streamItem(t)
        }
        p.addMediaItems(items)
        version++
        if (resume || ended) {
            resume = false
            if (p.playbackState == Player.STATE_ENDED && p.hasNextMediaItem()) {
                p.seekToNextMediaItem(); p.prepare(); p.play()
            }
        }
    }

    /**
     * A pick as a queue entry, routed as the desktop plays by name: the
     * phone's own file where there is one, else the YouTube Music song the
     * radio named, else looked up by name when it comes to play.
     */
    private fun queued(c: Autoplay.Cand): Track {
        val key = Autoplay.songKey(c.title, c.artist)
        tracks.firstOrNull { Autoplay.songKey(it.title, it.artist) == key }?.let { return it }
        val uri = if (c.yt.isNotEmpty()) AutoSources.watchUrl(c.yt) else "$FIND${c.title}\u0001${c.artist}"
        val t = streamedTrack(key = uri, title = c.title, artist = c.artist, album = c.album, length = c.length, uri = uri)
        if (c.art.isNotEmpty()) streamArt[t.id] = c.art
        streamed[t.id] = t
        return t
    }

    /**
     * An autoplay song ended: a skip counts against its artist and drops the
     * artist's other queued picks; two skips in a row make the rest again
     * from the anchor. Going back with Previous is not a skip.
     */
    private fun autoEnded(id: Long, skipped: Boolean, back: Boolean) {
        if (back || id !in auto) return
        val p = player ?: return
        val src = autoSrc[id] ?: ""
        if (!skipped) {
            autoSkips = 0
            if (autoHeard.add(id) && src.isNotEmpty()) srcTally.getOrPut(src) { IntArray(2) }[1]++
            return
        }
        if (!autoCounted.add(id)) return            // skipped again after going back: counted already
        if (src.isNotEmpty()) srcTally.getOrPut(src) { IntArray(2) }[0]++
        val who = Autoplay.artistOf(trackOf(id)?.artist.orEmpty())
        skippedArtists[who] = (skippedArtists[who] ?: 0) + 1
        autoSkips++
        val order = playOrder(p)
        val after = order.drop(order.indexOf(p.currentMediaItemIndex) + 1)
        if (autoSkips >= 2) {
            autoSkips = 0
            if (after.count { idAt(p, it) !in auto } < Autoplay.TOP_UP_BELOW) {
                // made again, but held until its replacement lands
                rebuild = true
                return
            }
        }
        after.filter { idAt(p, it) in auto && Autoplay.artistOf(trackOf(idAt(p, it))?.artist.orEmpty()) == who }
            .sortedDescending().forEach { p.removeMediaItem(it) }
    }

    /** A streamed song's album and cover put right, in the queue too; what plays goes on (the same address). Main thread. */
    fun rehome(id: Long, album: String, art: String) {
        val t = streamed[id] ?: return
        if (t.album == album && streamArt[id] == art) return
        streamed[id] = t.copy(album = album)
        streamArt[id] = art
        val p = player ?: return
        for (i in 0 until p.mediaItemCount) {
            val item = p.getMediaItemAt(i)
            if (item.mediaId != id.toString()) continue
            p.replaceMediaItem(i, item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .setAlbumTitle(album).setArtworkUri(android.net.Uri.parse(art)).setArtworkData(null, null).build()).build())
        }
        version++
    }

    /**
     * A streamed track as a queue entry: a `stream:` placeholder, resolved to
     * a real link by the data source at the moment it is read.
     */
    fun streamItem(t: Track): MediaItem {
        streamed[t.id] = t
        return t.asMediaItem(streamArt[t.id]).buildUpon().setUri("stream:${t.id}").build()
    }

    /** Where a `stream:` song is read from, and the key its bytes are kept under, if they are. */
    class Source(val uri: String, val key: String? = null)

    /** The store's key of each streamed song read this session, by track id. */
    private val keys = ConcurrentHashMap<Long, String>()

    private fun said(id: Long, link: String) { if (links.size > 200) links.clear(); links[id] = link }

    /**
     * Where the song behind a `stream:` placeholder is read from, or null: a file of its name here,
     * the copy kept when it was heard before, else its link. Blocking; the loader's thread.
     */
    fun source(id: Long): Source? {
        val t = streamed[id] ?: return null.also { android.util.Log.w("MildStream", "no track for stream:$id") }
        // A paired device's own file, served from it on this network (Mild Connect).
        if (t.uri.startsWith("http://")) return Source(t.uri)
        fileFor(t)?.let { said(id, it.uri); return Source(it.uri) }
        fun here(s: HeardSong): Source {
            heard.touch(s)
            said(id, s.link.ifEmpty { "https://kept.here/" })
            keys[id] = s.key
            return Source(HeardStore.HERE + s.id, s.key)
        }
        if (offline) return keptFor(t)?.let(::here)
        val real = upload(t) ?: return keptFor(t)?.let(::here)
        heard.of(HeardStore.idOf(real.uri))?.let { return here(it) }
        val url = linkFor(real) ?: return keptFor(t)?.let(::here)
        said(id, url)
        val key = heard.begin(t, real.uri, url, streamArt[id].orEmpty())
        if (key != null) keys[id] = key else keys.remove(id)
        return Source(url, key)
    }

    /**
     * [t] with the address of the upload it plays from, or null. A `find:` track -- one known by
     * name -- is looked up at the moment it is about to play, so a fifty-song chart queued here
     * costs one search per song actually heard. Blocking.
     */
    fun upload(t: Track): Track? {
        if (!t.uri.startsWith(FIND)) return t
        val via = streamer ?: finder ?: return null
        val (title, artist) = t.uri.removePrefix(FIND).split('\u0001').let { it[0] to it.getOrElse(1) { "" } }
        // Kept beside the entry, not written over its name: a saved queue
        // keeps "find:" and is looked up afresh, so a wrong pick is not
        // carried from one session into the next.
        val uri = found[t.id] ?: (sameSong(title, artist, t.length, via)?.uri ?: return null).also { found[t.id] = it }
        return t.copy(uri = uri)
    }

    /** A link another device can open for a queued song (casting), or null: a file's own address where it is one. Blocking. */
    fun castLink(id: Long, plain: Boolean = false): String? {
        val t = streamed[id] ?: return null
        if (t.uri.startsWith("http://")) return t.uri
        if (plain) return fileFor(t)?.uri ?: upload(t)?.let { u -> runCatching { (streamer ?: finder)?.plain(u) }.getOrNull() }?.also { said(id, it) }
        return fileFor(t)?.uri ?: upload(t)?.let(::linkFor)?.also { said(id, it) }
    }

    /**
     * A song's sound written into [to], from the kept copy of its upload or its link; the upload's
     * address. [on] hears how many bytes have come of how many (0 where nobody says). Blocking; throws.
     */
    fun copySong(t: Track, to: java.io.File, on: (Long, Long) -> Unit = { _, _ -> }): String {
        val real = if (t.uri.startsWith("http://")) t else upload(t) ?: throw java.io.IOException("no copy of it was found")
        val kept = heard.of(HeardStore.idOf(real.uri))
        val uri = kept?.let { HeardStore.HERE + it.id } ?: if (real.uri.startsWith("http://")) real.uri
            else linkFor(real) ?: throw java.io.IOException("YouTube gave no sound for it")
        val from = heard.over(upstream ?: MildPlayer.reads(context), write = false).createDataSource()
        try {
            val size = from.open(androidx.media3.datasource.DataSpec.Builder().setUri(uri).setKey(kept?.key).build())
            var got = 0L
            java.io.FileOutputStream(to).use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = from.read(buf, 0, buf.size)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    got += n
                    on(got, size.coerceAtLeast(0))
                }
            }
            if (size > 0 && got < size) throw java.io.IOException("the stream ended early: $got of $size bytes")
            if (got < 32 * 1024) throw java.io.IOException("the stream came back nearly empty")
        } finally { runCatching { from.close() } }
        return real.uri
    }

    /** The sound a queued song plays from here, for measuring its ends: its file, else its kept copy once that is whole. */
    fun soundOf(mediaId: String, uri: android.net.Uri?): Edges.Sound? {
        if (uri?.scheme == "content" || uri?.scheme == "file") return Edges.Sound(uri.toString(), uri)
        val t = streamed[mediaId.toLongOrNull() ?: return null] ?: return null
        fileFor(t)?.let { return Edges.Sound(it.uri, android.net.Uri.parse(it.uri)) }
        val key = (keys[t.id] ?: keptFor(t)?.key)?.takeIf(heard::has) ?: return null
        return Edges.Sound(HeardStore.HERE + key) { to -> heard.copy(key, to) }
    }

    /** The real link of an upload, or null. Blocking. */
    fun linkFor(real: Track): String? {
        val via = streamer ?: finder ?: return null
        return runCatching { via.resolve(real) }
            .onFailure { android.util.Log.w("MildStream", "resolve failed for ${real.uri}: $it") }
            .getOrNull().also { if (it == null) android.util.Log.w("MildStream", "no stream for ${real.title} (${real.uri})") }
    }

    // --------------------------------------------------------- resuming

    private val kept by lazy { context.getSharedPreferences("mild-resume", Context.MODE_PRIVATE) }
    private var savedAt = 0L

    /**
     * What is playing, where it has got to, and what is queued after it --
     * so closing the app (or the system ending the player) does not lose the
     * place. Kept every few seconds and whenever it pauses or stops.
     */
    fun saveNow() {
        val p = player ?: return
        savedAt = System.currentTimeMillis()
        if (p.mediaItemCount == 0) return
        val order = playOrder(p)
        val here = order.indexOf(p.currentMediaItemIndex)
        if (here < 0) return
        val rows = org.json.JSONArray()
        for (i in order.subList(here, minOf(order.size, here + 60))) {
            val t = trackAt(p, i)
            if (t.uri.isEmpty()) continue
            rows.put(org.json.JSONObject().put("id", t.id).put("uri", t.uri).put("title", t.title)
                .put("artist", t.artist).put("album", t.album).put("albumId", t.albumId).put("length", t.length)
                .put("art", streamArt[t.id].orEmpty()).put("auto", t.id in auto))
        }
        kept.edit().putString("queue", rows.toString())
            .putLong("pos", p.currentPosition.coerceAtLeast(0L))
            .putBoolean("radio", radioOn).putBoolean("library", libraryRadio).apply()
    }

    /** The place [saveNow] kept, queued again and paused there. */
    private fun restore(p: Player) {
        val rows = runCatching { org.json.JSONArray(kept.getString("queue", null) ?: return) }.getOrNull() ?: return
        val items = mutableListOf<MediaItem>()
        for (n in 0 until rows.length()) {
            val o = rows.optJSONObject(n) ?: continue
            val t = Track(o.optLong("id"), o.optString("uri"), o.optString("title"), o.optString("artist"),
                          o.optString("album"), o.optLong("albumId", -1L), o.optDouble("length", 0.0), 0, 0)
            if (t.uri.isEmpty()) continue
            if (t.id < 0) o.optString("art").takeIf { it.isNotEmpty() }?.let { streamArt[t.id] = it }
            if (o.optBoolean("auto")) auto.add(t.id)
            items.add(if (t.id >= 0) t.asMediaItem(library.artUri(t.albumId)) else streamItem(t))
        }
        if (items.isEmpty()) return
        radioOn = kept.getBoolean("radio", false)
        libraryRadio = kept.getBoolean("library", false)
        p.setMediaItems(items, 0, kept.getLong("pos", 0L))
        p.playWhenReady = false
        p.prepare()
    }

    /**
     * The recording of a song known by name, as the desktop's resolver picks
     * it: by this artist, the same title, never another cut (instrumental,
     * karaoke, live, sped up...) unless that is what was asked for, never
     * somebody else's recording (a tribute, "in the style of") -- and of
     * those, the nearest in length. Length alone chose a karaoke
     * instrumental one second nearer than the real song.
     */
    private fun sameSong(title: String, artist: String, length: Double, via: Streamer): Track? {
        fun search(q: String) = AutoSources.ytSearch(q)?.map { c ->
            val uri = AutoSources.watchUrl(c.yt)
            streamedTrack(key = uri, title = c.title, artist = c.artist, album = c.album, length = c.length, uri = uri)
        }.orEmpty()
        val first = "$title ${artist.substringBefore(",")}".trim()
        var hits = search(first).ifEmpty { runCatching { via.search("$title $artist".trim()) }.getOrDefault(emptyList()) }
        if (hits.isEmpty()) return null
        val wantT = Autoplay.titleOf(title)
        val wantA = Autoplay.artistOf(artist)
        val askedCut = OTHER_CUT.containsMatchIn(title)
        // Who is credited, in the artists and in a title's "(feat. X)" -- the desktop's release_of:
        // YouTube Music names guests in the title, one single per guest ("Take Me to the Beach
        // (feat. Ado)"), so without this every version is "the same song" and the nearest length won.
        val ours = credits(artist) + featCredits(title)
        val asked = ours - wantA
        fun theirsAll(h: Track) = credits(h.artist) + featCredits(h.title)
        fun extra(h: Track) = (theirsAll(h) - ours).isNotEmpty()            // a guest nobody asked for
        fun missing(h: Track) = (ours - theirsAll(h) - wantA).isNotEmpty()  // a guest asked for, not there
        fun theirs(h: Track): Boolean {
            if (wantA.isEmpty()) return true
            val by = Autoplay.norm(h.artist)
            return Autoplay.artistOf(h.artist) == wantA || wantA in credits(h.artist) || (by.isNotEmpty() && by in Autoplay.norm(artist))
        }
        fun fits(hs: List<Track>) = hs.take(10).filter { h ->
            (askedCut || !OTHER_CUT.containsMatchIn(h.title)) && !NOT_THEIRS.containsMatchIn(h.artist + " " + h.album) && theirs(h)
        }
        var fit = fits(hits)
        // The guest's single was past the first page: once more, naming them.
        if (asked.isNotEmpty() && fit.none { !missing(it) && Autoplay.titleOf(it.title) == wantT }) {
            val more = search("$first ${asked.sorted().joinToString(" ")}")
            if (more.isNotEmpty()) { hits = hits + more.filter { m -> hits.none { it.uri == m.uri } }; fit = fits(hits) }
        }
        fun gap(h: Track) = if (length > 0 && h.length > 0) kotlin.math.abs(h.length - length) else 0.0
        return fit.sortedWith(compareBy({ Autoplay.titleOf(it.title) != wantT }, { extra(it) }, { missing(it) }, { gap(it) })).firstOrNull()
            ?: hits.firstOrNull { (askedCut || !OTHER_CUT.containsMatchIn(it.title)) && !NOT_THEIRS.containsMatchIn(it.artist + " " + it.album) }
            ?: hits.first()
    }

    // --------------------------------------------------------- measuring

    private fun measure(track: Track?) {
        if (track == null || track.id < 0 || analysis.cached(track.id) != null) return
        measuring.execute { analysis.measure(track); analysis.save() }
    }

    /** Work through the rest of the library, slowly, once per session. */
    private fun trickle() {
        if (trickled) return
        trickled = true
        measuring.execute {
            var done = 0
            for (t in tracks) {
                if (analysis.cached(t.id) != null) continue
                analysis.measure(t)
                if (++done % 20 == 0) analysis.save()
                runCatching { Thread.sleep(250) }
            }
            analysis.save()
        }
    }

    companion object {
        /** Another cut of a song, said in its title -- the desktop's `OTHER_CUT`. */
        private val OTHER_CUT = Regex("\\b(live|acoustic|remix|instrumental|karaoke|demo|slowed|sped up|reverb|" +
            "version|edit|mix|cover|nightcore|8d|a[\\s-]?capp?ella)\\b", RegexOption.IGNORE_CASE)
        /** Somebody else's recording of it, said in the artist or the album -- `NOT_THEIRS`. */
        private val NOT_THEIRS = Regex("\\b(tribute|karaoke|in the style of|originally performed|made famous|" +
            "cover(?:s|ed)?|lullaby|lullabies|piano versions?|string quartet|8[- ]?bit)\\b", RegexOption.IGNORE_CASE)

        /** The names credited: the desktop's `_credits` (split on , & feat ft with x and). */
        private val SPLIT = Regex(",|&|\\bfeat\\.?|\\bft\\.?|\\bwith\\b|\\bx\\b|\\band\\b", RegexOption.IGNORE_CASE)
        fun credits(artists: String): Set<String> =
            artists.split(SPLIT).map { Autoplay.norm(it) }.filter { it.isNotEmpty() }.toSet()

        /** A title's "(feat. X)" names -- `_feat_credits`, with the desktop's FEATURING. */
        private val FEATURING = Regex("[(\\[]\\s*(?:feat|ft|featuring|with)\\b\\.?\\s*([^)\\]]+)[)\\]]" +
            "|\\s(?:feat|ft|featuring)\\b\\.?\\s+(.+)$", RegexOption.IGNORE_CASE)
        fun featCredits(title: String): Set<String> = FEATURING.findAll(title).flatMap { m ->
            credits(m.groupValues[1].ifEmpty { m.groupValues[2] })
        }.toSet()

        /** Heard this long, a streamed song is kept whole, ms. */
        const val HEARD_AFTER = 20_000L
        /** Songs fetched ahead where the setting was never touched, and at most. */
        const val AHEAD = 2
        const val AHEAD_MAX = 5
        /** Into a song before the ones after it are fetched, and after a link is made before it is read, ms. */
        private const val AHEAD_AFTER = 8_000L
        private const val AHEAD_WAIT = 3_000L

        /** Past a song's end by this much with nothing after it loaded: it is not going to move on, ms. */
        private const val OVER = 2_000L
        fun ranOut(at: Long, length: Long, loaded: Long): Boolean =
            length != C.TIME_UNSET && length > 0 && loaded <= 0 && at > length + OVER

        /** The uri of a track known by name only: `find:<title>\u0001<artist>`. */
        const val FIND = "find:"

        @Volatile private var one: Station? = null

        /** The one station in this process; the service and the screens share it. */
        fun get(context: Context): Station =
            one ?: synchronized(this) { one ?: Station(context.applicationContext).also { one = it } }
    }
}

/** At most this many of the same artist's songs before others, offline. */
private const val SAME_ARTIST = 5

/** Autoplay's picks from what is [here]: the desktop's `autoplay_offline`, for a song and its [genre]. */
internal fun pickHere(anchor: Track, here: List<Track>, genre: String, genreOf: (Long) -> String, times: (Track) -> Int,
                      seen: MutableSet<String>, need: Int, rnd: kotlin.random.Random = kotlin.random.Random): List<Track> {
    val by = Autoplay.artistOf(anchor.artist)
    val first = mutableListOf<Track>(); val near = mutableListOf<Track>(); val rest = mutableListOf<Track>()
    for (t in here) {
        if (t.artist.isBlank() || t.artist == "<unknown>" || Autoplay.keys(t.title).any { it in seen }) continue
        (if (Autoplay.artistOf(t.artist) == by) first else if (genre.isNotEmpty() && genreOf(t.id) == genre) near else rest).add(t)
    }
    first.shuffle(rnd); near.shuffle(rnd); rest.shuffle(rnd)
    rest.sortByDescending(times)
    val out = mutableListOf<Track>()
    for (t in first.take(SAME_ARTIST) + near + rest + first.drop(SAME_ARTIST)) {
        if (out.size >= need) break
        val keys = Autoplay.keys(t.title)
        if (keys.any { it in seen }) continue
        seen.addAll(keys)
        out.add(t)
    }
    return out
}

/** A title as compared for "the same song": letters and digits, the bracketed part dropped. */
internal fun titleKey(s: String) = s.replace(Regex("[(\\[].*?[)\\]]"), "").lowercase().filter { it.isLetterOrDigit() }
