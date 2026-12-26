package lyrics.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The real player service against a YouTube that refuses links, as it does: about one new link in five is
 * dead from the start, and one that worked can stop in the middle of a song. No song may start, stop or be
 * skipped by that.
 *     ANDROID_SERIAL=emulator-5554 ./gradlew :player:connectedDebugAndroidTest
 */
@UnstableApi
class RefusedTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = ins.targetContext

    /** The service outlives a test, and goes on reading from what it was built with: one host for all of them. */
    private companion object {
        const val RATE = 96_000
        const val SECS = 8
        /** 8 s of a tone, two channels: 3 MB, so three of [Chunked]'s ranges. */
        val sound = ByteBuffer.allocate(44 + SECS * RATE * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            val n = SECS * RATE
            put("RIFF".toByteArray()).putInt(36 + n * 4).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
                .putInt(RATE).putInt(RATE * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(n * 4)
            for (i in 0 until n) { val v = (3000 * sin(2 * PI * 330 * i / RATE)).toInt().toShort(); putShort(v); putShort(v) }
        }.array()
        /** What the host does with a read of link n (1 is the first made for its song) from byte `at`: throws, or says how many bytes come. */
        @Volatile var host: (song: String, n: Int, at: Long, want: Long) -> Long = { _, _, _, want -> want }
        val made = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val refuse = IllegalStateException("403")
    }

    private val tube = object : Streamer {
        override val name = "test"
        override fun search(query: String) = emptyList<Track>()
        override fun resolve(track: Track): String {
            val n = made.merge(track.title, 1, Int::plus)
            return "https://test.googlevideo.com/v?song=${track.title}&n=$n&itag=251&clen=${sound.size}&dur=8.0"
        }
    }

    private val net = DataSource.Factory {
        object : BaseDataSource(true) {
            private var spec: DataSpec? = null
            private var at = 0; private var left = 0
            override fun open(dataSpec: DataSpec): Long {
                val u = dataSpec.uri
                val most = sound.size - dataSpec.position
                val want = if (dataSpec.length < 0) most else minOf(most, dataSpec.length)
                val n = try { host(u.getQueryParameter("song")!!, u.getQueryParameter("n")!!.toInt(), dataSpec.position, want) }
                catch (e: IllegalStateException) {
                    throw HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), dataSpec, ByteArray(0))
                }
                spec = dataSpec; at = dataSpec.position.toInt(); left = n.toInt()
                return n
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left == 0) return -1
                val k = minOf(len, left)
                System.arraycopy(sound, at, b, off, k); at += k; left -= k
                return k
            }
            override fun getUri(): Uri? = spec?.uri
            override fun close() {}
        }
    }

    private lateinit var c: MediaController
    private val station get() = Station.get(ctx)

    @BeforeTest fun start() {
        ctx.getSharedPreferences("mild-settings", Context.MODE_PRIVATE).edit().clear().putString("home_keep", "off").putString("home_offline", "off").commit()
        ctx.getSharedPreferences("mild-resume", Context.MODE_PRIVATE).edit().clear().commit()
        MildPlayer.net = net
        station.autoplay = false; station.radioOn = false
        station.streamer = CachedStreamer(tube)
        c = MediaController.Builder(ctx, SessionToken(ctx, ComponentName(ctx, MildPlayer::class.java)))
            .setApplicationLooper(Looper.getMainLooper()).buildAsync().get(10, TimeUnit.SECONDS)
    }

    @AfterTest fun stop() { ins.runOnMainSync { c.stop(); c.clearMediaItems(); c.release() }; MildPlayer.net = null }

    private fun <T> main(f: () -> T): T { var r: T? = null; ins.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }

    private fun queue(vararg names: String, speed: Float = 2f, play: Boolean = true) = main {
        c.setMediaItems(names.map { n ->
            val page = "https://www.youtube.com/watch?v=" + n.padEnd(11, '_')
            station.streamItem(streamedTrack(key = page, title = n, artist = "Test", album = "", length = SECS.toDouble(), uri = page))
        })
        c.playbackParameters = PlaybackParameters(speed)
        c.playWhenReady = play              // as the last test left it, otherwise
        c.prepare()
    }

    private fun now() = main {
        "${c.currentMediaItem?.mediaMetadata?.title} " + when (c.playbackState) {
            Player.STATE_ENDED -> "ended"
            Player.STATE_IDLE -> "stopped at ${c.currentPosition / 1000} s: ${station.lastError}"
            Player.STATE_BUFFERING -> "loading at ${c.currentPosition / 1000} s"
            else -> (if (c.isPlaying) "playing" else "paused") + " at ${c.currentPosition / 1000} s"
        }
    }

    /** Every song reached and how far each was heard, until the queue is over or [secs] pass. */
    private fun heard(secs: Int): String {
        val far = LinkedHashMap<String, Long>()
        val until = SystemClock.elapsedRealtime() + secs * 1000L
        while (SystemClock.elapsedRealtime() < until) {
            val over = main {
                c.currentMediaItem?.mediaMetadata?.title?.toString()?.let { if (c.isPlaying) far[it] = maxOf(far[it] ?: 0L, c.currentPosition) }
                c.playbackState == Player.STATE_ENDED
            }
            if (over) break
            Thread.sleep(50)
        }
        return far.entries.joinToString { (k, v) -> if (v > SECS * 1000 - 700) "$k whole" else "$k to ${v / 1000} s" } + "; " + now()
    }

    /** Opened again with a paused song whose link is refused: it stays paused, ready to go on. */
    @Test fun pausedStaysPaused() {
        host = { _, n, _, want -> if (n == 1) throw refuse else want }
        queue("paused", play = false)
        val seen = LinkedHashSet<String>()
        repeat(60) { seen += now(); Thread.sleep(100) }
        assertEquals("paused paused at 0 s", seen.last(), "went through $seen")
        assertTrue(seen.none { "playing" in it }, "started by itself: $seen")
    }

    /** A dead first link, and later the second one refused half way: the same song goes on. */
    @Test fun refusedAgainHalfWay() {
        host = { s, n, at, want -> if (s == "twice" && (n == 1 || n == 2 && at > 1_000_000)) throw refuse else want }
        queue("twice", "after")
        assertEquals("twice whole, after whole; after ended", heard(20))
    }

    /** Paused for long, its link dead since, nothing queued after it: play goes on with it. */
    @Test fun goesOnAfterALongPause() {
        var idle = false
        host = { _, n, at, want -> if (n == 1 || n == 2 && (idle || at > 1_000_000)) throw refuse else want }
        queue("idle")
        Thread.sleep(1200)
        main { c.pause() }; idle = true
        Thread.sleep(1500)
        main { c.prepare(); c.play() }
        assertEquals("idle whole; idle ended", heard(15))
    }

    /** No connection for longer than what is loaded lasts: it waits, and goes on where it was. */
    @Test fun waitsForTheConnection() {
        val from = SystemClock.elapsedRealtime()
        host = { _, _, at, want -> if (at > 1_000_000 && SystemClock.elapsedRealtime() - from < 9_000) throw IOException("no connection") else want }
        queue("waits", "next")
        assertEquals("waits whole, next whole; next ended", heard(25))
    }

    /** A range that stops early is not the end of the song. */
    @Test fun cutShortIsNotTheEnd() {
        var cut = false
        host = { _, _, at, want -> if (at > 1_000_000 && !cut) { cut = true; want / 3 } else want }
        queue("short", "next")
        assertEquals("short whole, next whole; next ended", heard(15))
    }
}
