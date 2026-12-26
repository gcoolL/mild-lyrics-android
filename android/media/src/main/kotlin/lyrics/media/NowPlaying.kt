package lyrics.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import lyrics.clock.Meta
import lyrics.clock.Reading
import lyrics.clock.songFromVideo
import lyrics.clock.songKey

/**
 * What is playing on this phone, in the shape the clock already reads.
 *
 * The desktop has a transport per platform -- MPRIS on the bus, SMTC on
 * Windows, MediaRemote on macOS -- each answering the same five questions.
 * This is the Android one, and it maps almost one for one: `getActiveSessions`
 * for the list, a `MediaController` for a reading, `packageName` for who, and
 * a table for which player to prefer.
 */

/** How far back a position stamp can be and still be worth carrying forward. */
private const val CARRY = 10.0

/** A YouTube video id: 11 characters of base64url. */
private val YT_ID = Regex("^[A-Za-z0-9_-]{11}$")

/** The YouTube apps, whose sessions are videos (the lyrics can go on a video's clock). */
val YT_APPS = setOf("com.google.android.youtube", "app.revanced.android.youtube", "app.rvx.android.youtube",
                    "org.schabi.newpipe", "com.github.libretube")

/** A real Spotify id is 22 characters of base62. */
private val SPOTIFY_ID = Regex("^[A-Za-z0-9]{22}$")

/**
 * Which player to follow when several are holding a session.
 *
 * Low wins. Spotify first because it is the one with a real track id to give;
 * the browsers last of the named ones because a browser is as likely to be
 * playing something that is not music at all.
 */
private val RANK = mapOf(
    "com.spotify.music" to 0,
    "com.google.android.apps.youtube.music" to 1,
    "com.apple.android.music" to 2,
    "deezer.android.app" to 2,
    "com.soundcloud.android" to 2,
    "com.aspiro.tidal" to 2,
    "com.maxmpz.audioplayer" to 3,
    "com.mildlyrics" to 4,
    "org.mozilla.firefox" to 5,
    "com.android.chrome" to 5,
)
private const val RANK_UNKNOWN = 6

/**
 * The players whose metadata is already an artist and a title.
 *
 * An allow-list, not a deny-list of browsers, because that is the shape the
 * desktop uses: MPRIS unpacks every title but Spotify's, SMTC every title but
 * its own app's, and the macOS transport every title but its own and Apple
 * Music's. Everything else is a page heading until proven otherwise -- and
 * "everything else" is where the browsers live without having to be listed,
 * which matters because there are more of them than anyone can enumerate.
 */
private val TRUSTED = setOf(
    "com.spotify.music",
    "com.apple.android.music",
    // Not this app's own player: what it plays includes YouTube uploads
    // streamed under their video titles -- "(Official Video)" and all -- and
    // local files named "Artist - Title". The desktop trusts Spotify alone.
)

/**
 * The artist as the player meant it. Spotify writes what it is playing FROM
 * after the artist -- "The Weeknd • Recommended for you", "• Liked Songs" --
 * and every lookup then searched for an artist by that name.
 */
internal fun ownArtist(pkg: String?, artist: String): String =
    if (pkg == "com.spotify.music") artist.substringBefore(" \u2022 ").trim() else artist

/** One player holding a session, as the picker shows it. */
data class Player(
    val pkg: String,
    val title: String,
    val artist: String,
    val playing: Boolean,
)

/** The end of the platform tag of the session that stands in for another device (lyrics.app.ConnectControls.ID). */
private const val CONNECT_SESSION = "mild-connect"

class NowPlaying(private val context: Context) {

    private val listener = ComponentName(context, MildNotificationListener::class.java)

    private val prefs = context.getSharedPreferences("mild-player", Context.MODE_PRIVATE)

    /**
     * The player to follow, whatever the ranking would say, while it plays
     * or nothing else does.
     *
     * The ranking is a sensible default and a bad rule to be stuck with: it
     * puts Spotify first because Spotify is the one with a real track id to
     * give, so a phone with Spotify merely paused in the background follows
     * that rather than the app actually playing. Empty means "use the order".
     */
    var pinned: String
        get() = prefs.getString("pinned", "") ?: ""
        set(value) { prefs.edit().putString("pinned", value).apply() }

    private val manager: MediaSessionManager? =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

    /**
     * Whether the person has granted notification access.
     *
     * Without it `getActiveSessions` throws SecurityException rather than
     * returning nothing, so this is asked first rather than caught.
     */
    fun allowed(): Boolean {
        val flat = Settings.Secure.getString(
            context.contentResolver, "enabled_notification_listeners") ?: return false
        return flat.split(":").any {
            runCatching { ComponentName.unflattenFromString(it) }.getOrNull() == listener
        }
    }

    /** Where to send someone to grant it. */
    fun grantIntent() = android.content.Intent(
        Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    /**
     * Every player the system knows about, best first.
     *
     * A pinned package sorts to the front and nothing else moves, so a pin
     * that is no longer holding a session costs nothing and the order simply
     * falls back to the ranking.
     */
    fun sessions(): List<MediaController> {
        val mgr = manager ?: return emptyList()
        if (!allowed()) return emptyList()
        // Not the app's stand-in for another device (lyrics.app.ConnectControls): that song is read
        // from Connect itself, and following its session here read it a second time, as this phone's.
        val found = (runCatching { mgr.getActiveSessions(listener) }.getOrNull() ?: return emptyList())
            .filterNot { it.packageName == context.packageName && it.tag?.endsWith(CONNECT_SESSION) == true }
        val want = pinned
        // One playing before one paused, then by rank: a paused Mild Lyrics (ranked above the YouTube
        // apps) kept the words off a song playing in YouTube.
        // A pin holds only while its player plays or nothing else does: a pinned Mild Lyrics left paused
        // kept the words off a song playing in YouTube.
        val othersPlay = found.any { it.packageName != want && playing(it) }
        // Nothing playing: the one that played last, not the best-ranked. A pause put a paused
        // Spotify (ranked first) in front of the player just paused, and the words jumped to it.
        found.filter { playing(it) }
            .minWithOrNull(compareBy({ if (it.packageName == want) 0 else 1 }, { rankOf(it.packageName) }))
            ?.packageName?.let { lastPlayed = it }
        val last = lastPlayed
        return found.sortedWith(compareBy(
            { if (want.isNotEmpty() && it.packageName == want && (playing(it) || !othersPlay)) 0 else 1 },
            { if (playing(it)) 0 else 1 },
            { if (it.packageName == last) 0 else 1 },
            { rankOf(it.packageName) }))
    }

    /** The players holding a session now, for the picker. */
    fun players(): List<Player> = sessions().mapNotNull { c ->
        val md = c.metadata ?: return@mapNotNull null
        val title = md.text(MediaMetadata.METADATA_KEY_TITLE)
        if (title.isBlank()) return@mapNotNull null
        Player(c.packageName ?: "", title,
               ownArtist(c.packageName, md.text(MediaMetadata.METADATA_KEY_ARTIST)
                   .ifBlank { md.text(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) }),
               playing(c))
    }

    /**
     * Ask the player being followed to seek.
     *
     * Only the session the reader is actually watching, and only where it says
     * it will take the command -- a session that has not advertised ACTION_SEEK
     * may simply ignore it, and pretending otherwise leaves the words sitting
     * where the tap put them while the song carries on where it was.
     */
    fun seek(seconds: Double): Boolean {
        steer?.takeIf { it.active() }?.let { return it.seek(seconds) }
        val c = aimed() ?: return false
        if (!seeks(c)) return false
        return runCatching {
            c.transportControls.seekTo((seconds * 1000).toLong().coerceAtLeast(0L))
            true
        }.getOrDefault(false)
    }

    /** Whether a seek would move the song: for the seek bar, which otherwise slides for nothing. */
    fun canSeek(): Boolean {
        steer?.takeIf { it.active() }?.let { return true }
        return aimed()?.let { seeks(it) } ?: false
    }

    /**
     * Whether this session will really seek. Spotify Free lists ACTION_SEEK_TO all the same, then
     * on the phone ignores it: the words went to the tapped line and the song stayed where it was.
     * It can't be asked for the plan, but Free is the one that lists no "previous" (see [transport]),
     * and where Spotify won't go back it won't seek either.
     */
    private fun seeks(c: MediaController): Boolean {
        val can = c.playbackState?.actions ?: 0L
        if (can and PlaybackState.ACTION_SEEK_TO == 0L) return false
        if (c.packageName == "com.spotify.music" && can and PlaybackState.ACTION_SKIP_TO_PREVIOUS == 0L) return false
        return true
    }

    /**
     * The cover the session is carrying, where it carries one directly.
     *
     * A media session may hand over a Bitmap rather than a URI -- most local
     * players do, because the art is inside the file -- and that one is
     * already decoded and already the right recording, so it beats going and
     * fetching a URL that may be for something else.
     */
    fun coverOf(): android.graphics.Bitmap? {
        // The session the words follow: the first one listed may be a video
        // or a paused podcast, whose picture is not this song's.
        val c = followed() ?: return null
        val md = c.metadata ?: return null
        return md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
    }

    /** Whether the player being followed will take a play/pause. */
    fun toggle(): Boolean {
        steer?.takeIf { it.active() }?.let { return it.toggle() }
        val c = aimed() ?: return false
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        return runCatching {
            if (playing) c.transportControls.pause() else c.transportControls.play()
            true
        }.getOrDefault(false)
    }

    /** Play or pause, whichever it does now. */
    fun setPlaying(on: Boolean): Boolean {
        steer?.takeIf { it.active() }?.let { return it.play(on) }
        val c = aimed() ?: return false
        return runCatching { if (on) c.transportControls.play() else c.transportControls.pause() }.isSuccess
    }

    /** The next track, in whatever is playing. */
    fun next(): Boolean = steer?.takeIf { it.active() }?.next()
        ?: transport(PlaybackState.ACTION_SKIP_TO_NEXT) { it.skipToNext() }

    /** The previous track (or the start of this one), in whatever is playing. */
    fun previous(): Boolean = steer?.takeIf { it.active() }?.previous()
        ?: transport(PlaybackState.ACTION_SKIP_TO_PREVIOUS) { it.skipToPrevious() }

    /**
     * A skip, sent only where the followed player says it takes one. Spotify Free lists no
     * "previous", and sent one anyway it put its position at 0 and left it there while the
     * song played on -- the words sat at the start of the song.
     */
    private fun transport(action: Long, go: (MediaController.TransportControls) -> Unit): Boolean {
        val c = aimed() ?: return false
        if ((c.playbackState?.actions ?: 0L) and action == 0L) return false
        return runCatching { go(c.transportControls); true }.getOrDefault(false)
    }

    /**
     * A player on another device the words follow (Mild Connect): while it is
     * [Steer.active], play/pause, skips and seeks go to it instead of to a
     * session on this phone.
     */
    interface Steer {
        fun active(): Boolean
        fun toggle(): Boolean
        fun play(on: Boolean): Boolean
        fun next(): Boolean
        fun previous(): Boolean
        fun seek(to: Double): Boolean
    }

    @Volatile var steer: Steer? = null

    /** The package last seen playing (the first such, as sorted), which a pause keeps followed. */
    @Volatile private var lastPlayed = ""

    /**
     * The session the words are following -- the same one [read] answers
     * from. A seek or a pause sent to the first session that merely HAS
     * metadata went to a podcast app sitting ahead of the music in the list.
     */
    private fun followed(): MediaController? =
        sessions().firstOrNull { runCatching { readOne(it) { System.nanoTime() / 1e9 } != null }.getOrDefault(false) }

    /** Whose song is on screen ([Reading.who]), or null for none. */
    @Volatile var shown: String? = null

    /**
     * The session the buttons reach: the one whose song is on screen, and no other. Looked up afresh, a skip
     * went to a Spotify playing on the computer while the screen still showed something else. None for a song
     * heard around the phone, or one on another device ([steer]).
     */
    private fun aimed(): MediaController? {
        val who = shown ?: return followed()
        return sessions().firstOrNull { it.packageName == who && runCatching { readOne(it) { System.nanoTime() / 1e9 } != null }.getOrDefault(false) }
    }

    /** The followed session's token, for a controller that can do more than the transport (shuffle, repeat). */
    fun followedToken(): android.media.session.MediaSession.Token? = runCatching { aimed()?.sessionToken }.getOrNull()

    /** What to call a package on screen. */
    fun labelOf(pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun rankOf(pkg: String?) = RANK[pkg] ?: RANK_UNKNOWN

    /** This app's own player counts while it loads, too: at each skip a playing Spotify was followed for a moment, and took the next press. */
    private fun playing(c: MediaController) = c.playbackState?.state.let {
        it == PlaybackState.STATE_PLAYING || (it == PlaybackState.STATE_BUFFERING && c.packageName == context.packageName)
    }

    /**
     * The best session going, as a reading -- or null when nothing is playing.
     *
     * A session that is merely present is not a song: a browser keeps one
     * alive for a page that has finished, and a music app keeps one after the
     * queue ends. Something with a title is wanted, not something with a
     * session.
     */
    fun read(now: () -> Double = { System.nanoTime() / 1e9 }): Reading? {
        for (c in sessions()) {
            val got = readOne(c, now)
            if (got != null) return got
        }
        return null
    }

    /**
     * Whether anything holding a session counts as a song.
     *
     * The desktop's `any_player`. Off, a session has to look like music --
     * which is what keeps a lecture, a podcast episode or a YouTube video from
     * being handed to nine lyric providers.
     */
    var anyPlayer: Boolean = false

    /** The longest a song may be, in minutes. The desktop's `song_max`. */
    var songMax: Double = lyrics.clock.SONG_MAX

    private fun readOne(c: MediaController, now: () -> Double): Reading? {
        val md = c.metadata ?: return null
        val ps = c.playbackState ?: return null

        val rawTitle = md.text(MediaMetadata.METADATA_KEY_TITLE)
        if (rawTitle.isBlank()) return null
        val rawArtist = ownArtist(c.packageName, md.text(MediaMetadata.METADATA_KEY_ARTIST)
            .ifBlank { md.text(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) })

        // The same cleaning the desktop does, so a browser tab playing YouTube
        // Music becomes an artist and a title rather than a page heading --
        // and only where the desktop does it. A music app's metadata is
        // already an artist and a title, and unpacking it again is a chance to
        // be wrong for nothing: "Artist - Title" is a page heading in Firefox
        // and a song called "Shiawase - VIP" in Spotify.
        val (title, artist) =
            if ((c.packageName ?: "") in TRUSTED) rawTitle to rawArtist
            else songFromVideo(rawTitle, rawArtist)

        val state = ps.state
        // Buffering is "Playing" for other apps, whose sessions say so for a
        // moment at every track change. Mild Lyrics' own player buffers for
        // real after a seek into a stream, its position standing still: the
        // words wait with it rather than running on and jumping back.
        val own = c.packageName == context.packageName
        val status = when (state) {
            PlaybackState.STATE_PLAYING -> "Playing"
            PlaybackState.STATE_BUFFERING -> if (own) "Paused" else "Playing"
            else -> "Paused"
        }

        // Measured on API 34: the framework already advances the position for
        // a playing session and moves lastPositionUpdateTime along with it, so
        // what comes back is current and the age below is normally near zero.
        // Set 65.000s and read 402ms later, it reports 65.402 stamped now.
        //
        // The stamping is kept anyway, because that is the framework being
        // helpful rather than a guarantee: a session whose state is stale --
        // an app that stopped updating, an older platform, a speed of zero --
        // reports an old position with an old stamp, and carrying THAT forward
        // as though it were fresh would run the words permanently ahead. The
        // reading is stamped when its position was true, and the clock does
        // the arithmetic exactly once either way.
        val stampMs = ps.lastPositionUpdateTime
        val ageSec = if (stampMs > 0)
            (SystemClock.elapsedRealtime() - stampMs) / 1000.0 else 0.0
        val at = if (ageSec in 0.0..CARRY) now() - ageSec else now()

        val durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val id = md.text(MediaMetadata.METADATA_KEY_MEDIA_ID)
            .substringAfterLast(':')                  // "spotify:track:<id>"
        val tid = if (SPOTIFY_ID.matches(id) && c.packageName == "com.spotify.music")
            id else songKey(title, artist)

        val meta = Meta(
            title = title,
            artist = artist,
            album = md.text(MediaMetadata.METADATA_KEY_ALBUM),
            art = md.text(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                .ifBlank { md.text(MediaMetadata.METADATA_KEY_ART_URI) },
            length = if (durationMs > 0) durationMs / 1000.0 else 0.0,
            url = "",
            heading = rawTitle,
            channel = rawArtist,
            video = id.takeIf { YT_ID.matches(it) && (c.packageName ?: "") in YT_APPS }.orEmpty(),
        )
        // Is this music at all? The desktop asks before it hands a session to
        // nine lyric providers, and this did not ask -- so a lecture, a
        // podcast or a YouTube video was walked for lyrics like anything else.
        if (!anyPlayer &&
            !lyrics.clock.looksLikeASong(meta, c.packageName ?: "", songMax))
            return null

        return Reading(
            tid = tid,
            status = status,
            pos = ps.position / 1000.0,
            at = at,
            // Zero while paused on some players, which is not a speed.
            rate = ps.playbackSpeed.toDouble().takeIf { it > 0 } ?: 1.0,
            volume = c.playbackInfo?.let {
                if (it.maxVolume > 0) it.currentVolume.toDouble() / it.maxVolume else null
            },
            who = c.packageName ?: "",
            // Android does not say what resolution its clock has; the transport
            // could learn it by watching, as the desktop's _tick does, but an
            // honest zero is better than a guess.
            grain = 0.0,
            kind = "",
            // Mild Lyrics' own player: its position is the decoder's, exact on
            // resume and after a seek, so the clock takes it as it stands.
            source = if (c.packageName == context.packageName) "local" else "",
            meta = meta,
            outHere = !own && c.playbackInfo?.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE,
        )
    }

    private fun MediaMetadata.text(key: String): String =
        (getString(key) ?: "").trim()
}
