package lyrics.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The songs this app plays, counted for the play history and Last.fm while its screen is away.
 *
 * The lyrics screen counts on its own frames, which stop behind another app or with the screen off:
 * a song heard that way was in neither. Other apps' songs go to Last.fm from here only where the
 * reader turned that on ([LastFm.others]), and never into the history. Main thread only.
 */
object Counting {
    const val EVERY_MS = 2000L
    /** Readings without a sound before this stops; the player says so when it plays again. */
    private const val QUIET = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** Whether any of the players that sound now ([playing], by package) is one to count. */
    internal fun worth(playing: Collection<String>, own: String, others: Boolean) = playing.any { others || it == own }

    /** A player changed, or the screen went away. */
    fun look(ctx: Context) {
        if (job?.isActive == true || Follow.get(ctx).visible) return
        val app = ctx.applicationContext
        job = scope.launch {
            val follow = Follow.get(app)
            val fm = LastFm.get(app)
            // What counts as a song, as the lyrics screen has it: it may not have been opened since the start.
            val set = lyrics.viewer.Settings(app)
            follow.nowPlaying.anyPlayer = set.anyPlayer
            follow.nowPlaying.songMax = set.songMax.toDouble()
            var quiet = 0
            while (!follow.visible && quiet < QUIET) {
                val asked = withContext(Dispatchers.IO) { runCatching { follow.nowPlaying.read() }.getOrNull() }
                val mine = asked?.takeIf { it.who == app.packageName }?.let { own ->
                    runCatching { follow.choose?.invoke(own) }.getOrNull()?.takeIf { it.who == own.who && it.source != "connect" } ?: own }
                if (follow.visible) break
                val any = mine ?: asked?.takeIf { fm.takesOthers }
                fm.observe(any)
                Heard.get(app).observe(mine)
                quiet = if (any?.status == "Playing") 0 else quiet + 1
                delay(EVERY_MS)
            }
        }
    }
}
