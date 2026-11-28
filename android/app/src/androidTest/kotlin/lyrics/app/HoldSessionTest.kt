package lyrics.app

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Publishes a session and holds it, so the app can be looked at while it reads.
 *
 * Not an assertion -- a stand-in for a music app on a machine that has none.
 * Run it, then screenshot the app: the header should name the song and the
 * position should be moving.
 */
@RunWith(AndroidJUnit4::class)
class HoldSessionTest {

    /**
     * An instrumentation argument, or the default.
     *
     * The song itself has NO default. A stand-in that quietly falls back to
     * one particular record teaches the app's whole test path to be about that
     * record: it ends up in screenshots, in bug reports and in every
     * "does it fetch?" check, whether or not anybody chose it.
     */
    private fun arg(name: String, fallback: String): String =
        InstrumentationRegistry.getArguments().getString(name) ?: fallback

    private fun need(name: String): String =
        InstrumentationRegistry.getArguments().getString(name)
            ?: throw IllegalArgumentException(
                "this holds up a song of your choosing: pass -e $name")

    @Test fun holdASongForAWhile() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val session = MediaSession(ctx, "mild-hold")
        session.isActive = true
        session.setMetadata(MediaMetadata.Builder()
            // Clean metadata, because this session is published under our
            // own package and our own player is one of the TRUSTED ones -- so
            // its title is not unpacked, and a video-shaped one here would be
            // testing a path this session can never take. The unpacking itself
            // is covered by the song_from_video golden on the JVM.
            // Which song, so a run can hold up a Japanese one and a Latin one
            // without editing this file: `-e title ... -e artist ...`.
            .putString(MediaMetadata.METADATA_KEY_TITLE, need("title"))
            .putString(MediaMetadata.METADATA_KEY_ARTIST, need("artist"))
            .putString(MediaMetadata.METADATA_KEY_ALBUM, arg("album", ""))
            // A cover, when asked for: the header, the blurred wall, the mesh
            // and the sung colour all come out of the artwork, so a session
            // without one exercises none of them.
            .also { b -> if (arg("art", "") == "1")
                b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, madeUpCover()) }
            .putLong(MediaMetadata.METADATA_KEY_DURATION,
                     (arg("length", "240").toDoubleOrNull() ?: 240.0).toLong() * 1000)
            .build())
        session.setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING,
                      ((arg("pos", "41").toDoubleOrNull() ?: 41.0) * 1000).toLong(), 1.0f,
                      SystemClock.elapsedRealtime())
            .build())

        hold()
        session.isActive = false
        session.release()
    }

    /**
     * How long to hold, in seconds.
     *
     * An argument because a run of `am instrument` restarts the app's process,
     * so a loop of short holds takes the window down with it every time --
     * which is not a way to look at the app while a session is up. One long
     * hold instead: `-e hold 300`.
     */
    /**
     * A cover that is nobody's record: four colour fields and a band.
     *
     * Enough for the palette to lift two hues out of it, which is what the
     * fill colour and the mesh are made of.
     */
    private fun madeUpCover(): android.graphics.Bitmap {
        val n = 600
        val bmp = android.graphics.Bitmap.createBitmap(
            n, n, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint()
        p.color = 0xFF1B2A6B.toInt(); c.drawRect(0f, 0f, n.toFloat(), n.toFloat(), p)
        p.color = 0xFFE0417A.toInt(); c.drawCircle(n * 0.34f, n * 0.38f, n * 0.28f, p)
        p.color = 0xFF34D1C4.toInt(); c.drawCircle(n * 0.72f, n * 0.66f, n * 0.22f, p)
        p.color = 0xFFF2C14E.toInt()
        c.drawRect(0f, n * 0.82f, n.toFloat(), n * 0.9f, p)
        return bmp
    }

    private fun hold() {
        val said = InstrumentationRegistry.getArguments().getString("hold")
        Thread.sleep(((said?.toDoubleOrNull() ?: 20.0) * 1000).toLong())
    }

    /**
     * The same, for a track whose title the US storefront will not answer to.
     *
     * Apple files YOASOBI's アイドル as "Idol", so the catalogue search matched
     * nothing, no ISRC came back, and BiniLyrics -- which files by ISRC -- was
     * never asked. This is the track that showed it.
     */
    @Test fun holdAJapaneseSongForAWhile() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val session = MediaSession(ctx, "mild-hold-jp")
        session.isActive = true
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "アイドル")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "YOASOBI")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "THE BOOK 3")
            // A cover, when asked for: the header, the blurred wall, the mesh
            // and the sung colour all come out of the artwork, so a session
            // without one exercises none of them.
            .also { b -> if (arg("art", "") == "1")
                b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, madeUpCover()) }
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 211_733)
            .build())
        session.setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 30_000, 1.0f,
                      SystemClock.elapsedRealtime())
            .build())

        hold()
        session.isActive = false
        session.release()
    }
}
