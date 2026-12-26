package lyrics.app

import android.content.Context
import android.os.SystemClock
import lyrics.clock.Clock
import lyrics.clock.Reading
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import lyrics.media.NowPlaying
import lyrics.viewer.Settings

/**
 * What is playing and its words, one copy for the whole process.
 *
 * The lyrics screen follows the player on its own frames, which stop the
 * moment it leaves the screen. The floating mini player has to go on
 * following over other apps, so the three things following is made of -- the
 * session reader, the clock and the lyric fetcher -- are kept here and shared:
 * whichever is on screen drives them, and neither asks a song's sources twice.
 */
class Follow private constructor(context: Context) {
    val nowPlaying = NowPlaying(context)
    val clock = Clock()
    val lyrics = Lyrics(context).also { l ->
        // The overlays can start with no screen: a source switched off is not asked then either.
        val set = Settings(context)
        applySyncs(set)
        l.order = sourcesFrom(set)
        l.warm()
    }

    /** The last reading and answer the lyrics screen settled on. */
    @Volatile var reading: Reading? = null; private set
    @Volatile var held: Lyrics.Held? = null; private set
    /** When the lyrics screen last moved them (elapsedRealtime ms); 0 for never. */
    @Volatile var drivenAt = 0L; private set
    /** Whether the app's own screen is in front. */
    @Volatile var visible = false

    fun publish(r: Reading?, h: Lyrics.Held?) {
        reading = r; held = h; nowPlaying.shown = r?.who; drivenAt = SystemClock.elapsedRealtime()
    }

    /** True while the lyrics screen is following; the mini player follows by itself otherwise. */
    fun driven() = visible && SystemClock.elapsedRealtime() - drivenAt < 1500

    /**
     * How the lyrics screen picks the song from what the players said (its own player asked
     * directly, a paired device that plays); set while that screen lives, used here when it is away.
     */
    @Volatile var choose: ((Reading?) -> Reading?)? = null

    /** Mild Connect, told what this phone's own player does while the lyrics screen is away: whether that player
     *  has a song (null: none) and sounds, and where a step's answer goes. */
    @Volatile var sounding: (() -> Boolean?)? = null
    @Volatile var told: ((Reading?, Lyrics.Held?) -> Unit)? = null

    /** Whether the words are looked at anywhere: the app's own screen, or an overlay. */
    val watched get() = visible || users.any { it != CONNECT }

    /** The mini player's own step, while nobody else is following. */
    fun step(r: Reading?, h: Lyrics.Held?) { reading = r; held = h; nowPlaying.shown = r?.who }

    private val users = HashSet<String>()
    private var driver: kotlinx.coroutines.Job? = null
    private val app = context.applicationContext

    /**
     * Whether an overlay ([who]: the mini player, the strip) or [CONNECT] needs following
     * while the lyrics screen is away. Main thread only; one loop for all.
     */
    fun need(who: String, on: Boolean) {
        if (on) users.add(who) else users.remove(who)
        if (users.isNotEmpty() && driver == null) driver = drive()
        else if (users.isEmpty()) { driver?.cancel(); driver = null }
    }

    /**
     * Following while the lyrics screen is away: the same steps its loop takes,
     * four times a second -- the reading, the clock, the answer, a fetch when due.
     */
    private fun drive() = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main).launch {
        val set = Settings(app)
        while (isActive) {
            // For a paired device alone: only this phone's own song, and seldom while that is paused.
            val alone = users.size == 1 && CONNECT in users
            val own = sounding?.invoke()
            if (!driven() && !(alone && own == null)) {
                val got = runCatching { (choose ?: { Recognise.orAround(it) })(nowPlaying.read()) }.getOrNull()
                if (got != null) {
                    clock.apply(got, wantVol = true, pinPause = false)
                    step(got, lyrics.forTrack(got))
                    if (got.tid?.startsWith("radio:") != true && lyrics.pushedFor(got.tid) == null && lyrics.due(got.tid)) {
                        launch {
                            runCatching { lyrics.fetchFor(got, set.geniusToken, set.foldAdlibs) }
                            step(got, lyrics.forTrack(got))
                        }
                    }
                } else step(null, null)
                if (own != null) runCatching { told?.invoke(got, held) }
            }
            delay(if (alone && own != true) 1000 else 250)
        }
    }

    companion object {
        /** [need]'s name for Mild Connect. */
        const val CONNECT = "connect"

        @Volatile private var one: Follow? = null
        fun get(context: Context): Follow =
            one ?: synchronized(this) { one ?: Follow(context.applicationContext).also { one = it } }
    }
}
