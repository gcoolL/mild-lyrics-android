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
    val lyrics = Lyrics(context)

    /** The last reading and answer the lyrics screen settled on. */
    @Volatile var reading: Reading? = null; private set
    @Volatile var held: Lyrics.Held? = null; private set
    /** When the lyrics screen last moved them (elapsedRealtime ms); 0 for never. */
    @Volatile var drivenAt = 0L; private set
    /** Whether the app's own screen is in front. */
    @Volatile var visible = false

    fun publish(r: Reading?, h: Lyrics.Held?) {
        reading = r; held = h; drivenAt = SystemClock.elapsedRealtime()
    }

    /** True while the lyrics screen is following; the mini player follows by itself otherwise. */
    fun driven() = visible && SystemClock.elapsedRealtime() - drivenAt < 1500

    /** The mini player's own step, while nobody else is following. */
    fun step(r: Reading?, h: Lyrics.Held?) { reading = r; held = h }

    private val users = HashSet<String>()
    private var driver: kotlinx.coroutines.Job? = null
    private val app = context.applicationContext

    /**
     * Whether an overlay ([who]: the mini player, the strip) needs following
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
            if (!driven()) {
                val got = runCatching { Recognise.orAround(nowPlaying.read()) }.getOrNull()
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
            }
            delay(250)
        }
    }

    companion object {
        @Volatile private var one: Follow? = null
        fun get(context: Context): Follow =
            one ?: synchronized(this) { one ?: Follow(context.applicationContext).also { one = it } }
    }
}
