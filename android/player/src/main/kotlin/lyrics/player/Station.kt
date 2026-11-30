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

    /**
     * The player's own position, in ms, and whether it is playing -- read on
     * the main thread, where the player lives. Exact where the media
     * session's copy is not: that one is stamped the moment play is pressed,
     * before the sound starts, and carried on from there it ran the words
     * ahead by the audio's start-up time.
     */
    fun live(): Pair<Long, Boolean>? = (override ?: player)?.let { it.currentPosition.coerceAtLeast(0L) to it.isPlaying }

    /** The player the session hands out instead, while casting; the clock reads it. */
    @Volatile var override: Player? = null

    /** Read the library again (on start, and when a screen asks). */
    fun rescan(then: () -> Unit = {}) {
        scanning.execute {
            val raw = runCatching { library.tracks() }.getOrDefault(emptyList())
            val got = identify.overlay(raw)
            tracks = got
            byId = got.associateBy { it.id }
            main.post { version++; then() }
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
            // Paused, the queue was saved as it stopped (onIsPlayingChanged)
            // and nothing moves: rewriting it every five seconds, all night,
            // and waking every second to look, only cost battery.
            if (p.isPlaying && System.currentTimeMillis() - savedAt > 5000) saveNow()
            main.postDelayed(this, if (p.isPlaying) 1000 else 5000)
        }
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
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> finished(natural = true, neutral = false)
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> {
                    val order = playOrder(p)
                    val back = order.indexOf(p.currentMediaItemIndex).let { it >= 0 && it < order.indexOf(curIdx) }
                    finished(natural = false, neutral = false, back = back)
                }
                else -> finished(natural = false, neutral = true)
            }
            curId = -1L
            note(p)
            fillUp()
            measure(trackOf(curId))
            warmNext(p)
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
            // A streamed link the host stopped honouring: forget it and ask
            // again, once.
            if (id < 0 && retried.add(id)) {
                ((streamer ?: finder) as? CachedStreamer)?.forget(id)
                p.prepare()
                p.play()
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
                p.play()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) { failedInRow = 0; main.removeCallbacks(poll); main.post(poll) }
            if (!isPlaying) saveNow()
            if (isPlaying && lastError.isNotEmpty()) { lastError = ""; version++ }
        }
    }
    private val retried = java.util.Collections.synchronizedSet(HashSet<Long>())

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
            ahead.execute { if (runCatching { resolveStream(id) }.getOrNull() == null) warmed.remove(id) }
        }
    }

    fun attach(p: Player) {
        player = p
        p.addListener(listener)
        main.removeCallbacks(poll)
        main.post(poll)
        rescan()
        if (p.mediaItemCount == 0) restore(p)
    }

    fun detach() {
        player?.removeListener(listener)
        main.removeCallbacks(poll)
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
    /** Liked songs as [Autoplay.songKey]s. */
    @Volatile var liked: () -> Set<String> = { emptySet() }
    /** Most-played artists, normalised, weighted 0..1. */
    @Volatile var favourites: () -> Map<String, Double> = { emptyMap() }
    /** Spotify's radio for a song when logged in there, or null. Blocking. */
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

    private fun autoFill(p: Player) {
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
        val heardSongs = recent.take(300).map { (t, a) -> Autoplay.songKey(t, a) }.toSet() - likedKeys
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
                val used = { c: Autoplay.Cand ->
                    Autoplay.keys(c).any { it in heardTitles } || Autoplay.songKey(c.title, c.artist) in heardSongs
                }
                fun pass(from: List<Track>, tally: Map<String, IntArray>): List<Autoplay.Cand> {
                    val lists = mutableMapOf<String, Int>()
                    val cands = runCatching { candidates(from, tally, spotify, used, lists) }.getOrDefault(emptyList())
                    if (lists.values.any { it >= 0 }) answered = true
                    val got = Autoplay.pick(cands, want, anchor.artist, heardTitles, heardSongs, emptySet(), likedKeys, fav,
                                            skipped, queued = queuedPer, lastQueued = lastQueued)
                    // The desktop's `autoplay-fill` note: which lists answered and what came of it.
                    android.util.Log.i("MildLyrics", "autoplay-fill anchor=${anchor.artist} - ${anchor.title} " +
                        "seeds=${from.size} lists=$lists cands=${cands.size} want=$want queued=${queuedAuto.size} " +
                        "got=${got.size} by=${got.groupingBy { Autoplay.artistOf(it.artist) }.eachCount()}")
                    return got
                }
                var got = pass(seeds, tally)
                // Nothing new from the anchor's lists (heard through, or skipped
                // out): carry on from what is playing rather than stop. Skips
                // still count, so a list skipped out stays out.
                if (got.isEmpty() && wide.isNotEmpty()) got = pass(wide, tally)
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
                c.src.startsWith("yt:") -> " · YouTube Music radio"
                c.src.startsWith("sp:") -> " · Spotify radio"
                c.src.startsWith("dz-top:") -> " · a related artist"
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
     * Candidate songs, best first, as the desktop's `auto_candidates`:
     * YouTube Music's song radio for each seed, Spotify's when it answers,
     * Deezer's artist radio for the first, fused by rank; related artists'
     * top songs only when those are too few. Skips of a list's songs past
     * those heard through halve its weight and leave it out at SRC_OUT; the
     * left-out lists come back as spares only when the rest cannot fill a run,
     * so skipping never ends it. Blocking: the network thread.
     */
    private fun candidates(seeds: List<Track>, tally: Map<String, IntArray>,
                           spotify: ((String, String) -> List<Autoplay.Cand>?)?,
                           drop: (Autoplay.Cand) -> Boolean,
                           said: MutableMap<String, Int> = mutableMapOf()): List<Autoplay.Cand> {
        val lists = mutableListOf<List<Autoplay.Cand>>()
        val weights = mutableListOf<Double>()
        val names = mutableListOf<String>()
        val spare = mutableListOf<Triple<List<Autoplay.Cand>, Double, String>>()   // left out at SRC_OUT
        fun add(got: List<Autoplay.Cand>?, w0: Double, name: String, hop: Int = 1): Int? {
            val net = Autoplay.srcNet(tally, name)
            said[name] = got?.size ?: -1
            if (got.isNullOrEmpty()) return null
            if (net >= Autoplay.SRC_OUT) {
                spare.add(Triple(got.map { it.copy(hop = hop) }, w0 * Math.pow(Autoplay.SRC_HALF, net.toDouble()), name))
                return null
            }
            lists.add(got.map { it.copy(hop = hop) })
            weights.add(w0 * Math.pow(Autoplay.SRC_HALF, net.toDouble()))
            names.add(name)
            return lists.size - 1
        }
        var own: Int? = null
        for ((n, t) in seeds.take(3).withIndex()) {
            val w = if (n == 0) 1.0 else 0.5            // the anchor leads; songs heard since widen it
            val hop = if (n == 0) 1 else 2
            val vid = vidOf(t).ifEmpty { AutoSources.ytSongOf(t.title, t.artist).orEmpty() }
            if (vid.isNotEmpty()) {
                val at = add(AutoSources.ytRadio(vid), w, "yt:$vid", hop)
                if (n == 0) own = at
            }
            if (spotify != null && n < 2)
                add(runCatching { spotify(t.title, t.artist) }.getOrNull(), w, "sp:" + Autoplay.songKey(t.title, t.artist), hop)
        }
        val first = seeds.firstOrNull() ?: return emptyList()
        val dz = AutoSources.dzArtist(first.artist) ?: 0L
        if (dz > 0) {
            val r = AutoSources.dzRadio(dz)
            add(r, 0.5, "dz:$dz")
            val o = own
            if (o != null && r != null && Autoplay.stray(lists[o], r)) weights[o] = minOf(weights[o], Autoplay.STRAY_W)
            if (Autoplay.fuse(lists, weights, names, drop).size < Autoplay.AHEAD) {
                for (ra in AutoSources.dzRelated(dz).orEmpty().take(6))
                    add(AutoSources.dzTop(ra)?.take(4), 0.25, "dz-top:$ra")
            }
        }
        val out = Autoplay.fuse(lists, weights, names, drop)
        if (spare.isEmpty() || out.size >= Autoplay.AHEAD) return out
        // every list soured: their songs not yet played carry on after the live ones (desktop 2026-11-29)
        for ((l, w, n) in spare) { lists.add(l); weights.add(w); names.add(n); said["$n (spare)"] = l.size }
        return Autoplay.fuse(lists, weights, names, drop)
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

    /**
     * A streamed track as a queue entry: a `stream:` placeholder, resolved to
     * a real link by the data source at the moment it is read.
     */
    fun streamItem(t: Track): MediaItem {
        streamed[t.id] = t
        return t.asMediaItem(streamArt[t.id]).buildUpon().setUri("stream:${t.id}").build()
    }

    /**
     * The real link for a `stream:` placeholder, or null. Blocking; the
     * loader's thread. A `find:` track -- one known by name -- is looked up
     * first, at the moment it is about to play, so a fifty-song chart queued
     * here costs one search per song actually heard.
     */
    fun resolveStream(id: Long): String? {
        val t = streamed[id] ?: return null.also { android.util.Log.w("MildStream", "no track for stream:$id") }
        // A paired device's own file, served from it on this network (Mild Connect).
        if (t.uri.startsWith("http://")) return t.uri
        val via = streamer ?: finder ?: return null
        val real = if (!t.uri.startsWith(FIND)) t else {
            val (title, artist) = t.uri.removePrefix(FIND).split('\u0001').let { it[0] to it.getOrElse(1) { "" } }
            // Kept beside the entry, not written over its name: a saved queue
            // keeps "find:" and is looked up afresh, so a wrong pick is not
            // carried from one session into the next.
            val uri = found[id] ?: (sameSong(title, artist, t.length, via)?.uri ?: return null).also { found[id] = it }
            t.copy(uri = uri)
        }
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

        /** The uri of a track known by name only: `find:<title>\u0001<artist>`. */
        const val FIND = "find:"

        @Volatile private var one: Station? = null

        /** The one station in this process; the service and the screens share it. */
        fun get(context: Context): Station =
            one ?: synchronized(this) { one ?: Station(context.applicationContext).also { one = it } }
    }
}

/** A title as compared for "the same song": letters and digits, the bracketed part dropped. */
internal fun titleKey(s: String) = s.replace(Regex("[(\\[].*?[)\\]]"), "").lowercase().filter { it.isLetterOrDigit() }
