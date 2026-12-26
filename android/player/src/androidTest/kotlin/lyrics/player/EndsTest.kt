package lyrics.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The player says a song is over, with the sound section on and off: alone, and as the last of two. */
class EndsTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext

    /** A tone of [secs] as a WAV file. */
    private fun tone(name: String, secs: Double, rate: Int, channels: Int): Uri {
        val n = (secs * rate).toInt()
        val b = ByteBuffer.allocate(44 + n * 2 * channels).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2 * channels).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1)
            .putShort(channels.toShort()).putInt(rate).putInt(rate * 2 * channels).putShort((2 * channels).toShort()).putShort(16)
            .put("data".toByteArray()).putInt(n * 2 * channels)
        for (i in 0 until n) repeat(channels) { b.putShort((3000 * sin(2 * PI * 330 * i / rate)).toInt().toShort()) }
        return Uri.fromFile(File(ctx.cacheDir, name).also { it.writeBytes(b.array()) })
    }

    private fun player(): ExoPlayer = ExoPlayer.Builder(ctx, object : DefaultRenderersFactory(ctx) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(FxProcessor { null })).build()
    }).build()

    /** Where the player stands [ms] after it was told to play [songs]. */
    private fun after(songs: List<Uri>, ms: Long, change: (ExoPlayer) -> Unit = {}): String {
        lateinit var p: ExoPlayer
        ins.runOnMainSync { p = player(); p.setMediaItems(songs.map(MediaItem::fromUri)); p.prepare(); p.play() }
        Thread.sleep(700)
        ins.runOnMainSync { change(p) }
        Thread.sleep(ms - 700)
        var said = ""
        ins.runOnMainSync {
            said = "${if (p.playbackState == Player.STATE_ENDED) "ended" else "state ${p.playbackState} at ${p.currentPosition} of ${p.duration}"}, song ${p.currentMediaItemIndex}"
            p.release()
        }
        return said
    }

    @AfterTest fun off() = FxSound.set(FxState(), "off")

    @Test fun ends() {
        val a = tone("a.wav", 1.5, 44100, 2)
        val b = tone("b.wav", 1.5, 48000, 1)
        val states = listOf("off" to FxState(), "on" to FxState(on = true, bands = List(10) { 3.0 }, comp = 0.5))
        val wrong = ArrayList<String>()
        for ((name, s) in states) {
            FxSound.set(s, "off")
            fun check(what: String, want: String, got: String) { if (got != want) wrong += "$name, $what: $got" }
            check("one song", "ended, song 0", after(listOf(a), 4000))
            check("two songs", "ended, song 1", after(listOf(a, b), 5500))
            check("turned the other way half way", "ended, song 0", after(listOf(b), 4000) {
                FxSound.set(if (s.on) FxState() else states[1].second, "off")
            })
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Files with padding to trim (pushed to /data/local/tmp/words, as [WordSoundTest]'s): that step ends first, and says so again and again. */
    @Test fun endsAfterTrimming() {
        val padded = listOf("song.vbr.mp3", "song.m4a").map { File("/data/local/tmp/words", it) }.filter { it.canRead() }
        val a = tone("a.wav", 1.5, 44100, 2)
        val wrong = ArrayList<String>()
        for (s in listOf(FxState(), FxState(on = true, bands = List(10) { 3.0 }))) for (f in padded) {
            FxSound.set(s, "off")
            fun late(p: ExoPlayer) = p.seekTo(p.duration - 1000)
            fun check(what: String, want: String, got: String) { if (got != want) wrong += "${f.name}, on ${s.on}, $what: $got" }
            check("alone", "ended, song 0", after(listOf(Uri.fromFile(f)), 3500, ::late))
            check("another format next", "ended, song 1", after(listOf(Uri.fromFile(f), a), 5500, ::late))
        }
        assertEquals("", wrong.joinToString("\n"))
    }
}
