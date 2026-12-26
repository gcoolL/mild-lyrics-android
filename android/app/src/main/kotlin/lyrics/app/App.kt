package lyrics.app

import android.app.Application
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Catches what the activity's own try/catch cannot.
 *
 * A crash inside `onCreate` is guarded where it happens. A crash anywhere else
 * -- on a background thread, during a later frame, while the activity is being
 * built -- closes the app with nothing on screen, and reading the reason wants
 * a cable and logcat. So the trace goes to a file here, and the next launch
 * shows it.
 *
 * The file lives in `filesDir`, which is private to the app and cleared when
 * it is uninstalled. It is deleted as soon as it has been read once, so a
 * fixed problem does not keep being reported.
 */
class App : Application() {

    override fun onCreate() {
        super.onCreate()
        Sends.start(this)
        lyrics.document.japaneseReader = lyrics.syllables.DictionaryReader
        // The overlays watch the players from the listener the system keeps bound.
        lyrics.media.MildNotificationListener.onConnected = { ctx, me -> Floating.watch(ctx, me) }
        // Not only once it is bound: Android does not always bind it again after the app was stopped.
        android.os.Handler(mainLooper).post { Floating.watch(this) }
        // The player's notification hearts songs in the same Likes the screens show.
        val likes = Likes.get(this)
        lyrics.player.Hearts.source = object : lyrics.player.Hearts.Source {
            override fun has(title: String, artist: String) = likes.has(title, artist)
            override fun toggle(title: String, artist: String, album: String) {
                android.os.Handler(mainLooper).post { likes.toggle(title, artist, album) }
            }
        }
        val was = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            try {
                Log.e("MildLyrics", "died on ${thread.name}", t)
                trouble(this).writeText(buildString {
                    append("Mild Lyrics stopped, on thread \"").append(thread.name).append("\".\n\n")
                    append(StringWriter().also { t.printStackTrace(PrintWriter(it)) })
                })
            } catch (_: Throwable) {
                // Nothing useful is possible here; fall through to the real
                // handler so the crash is not swallowed as well as unreported.
            }
            was?.uncaughtException(thread, t)
        }
        runCatching { SweepWorker.schedule(this) }
    }

    /** Covers are the one thing held in memory that can simply be read again. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Thumbs.trim(level)
    }

    companion object {
        fun trouble(app: android.content.Context) = File(app.filesDir, "last-crash.txt")
    }
}
