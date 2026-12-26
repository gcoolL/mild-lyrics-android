package lyrics.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.PlaybackParams
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos

/**
 * One word of the song heard by itself, through an output of its own: the song stays where it is.
 * The desktop's `editor/wordplay.py`.
 */
class WordSound {
    /** Told, on some thread, why a word could not be heard. */
    var failed: (String) -> Unit = {}

    private class Voice(val from: Double, val to: Double, val rate: Float) {
        @Volatile var stopping = false
        @Volatile var track: AudioTrack? = null
        /** Frames of the sound before the word itself begins. */
        var lead = 0
    }

    @Volatile private var voice: Voice? = null

    /** The word from [from] to [to] of [song], at the song's own speed; another call, or [stop], cuts it off. */
    fun play(song: SongSound, from: Double, to: Double, rate: Float = 1f) {
        stop()
        val v = Voice(from, to, rate)
        voice = v
        thread(name = "one-word") {
            val said = runCatching { sound(song, v) }.exceptionOrNull()
            v.track?.let { t -> v.track = null; runCatching { t.pause(); t.flush() }; t.release() }
            if (voice === v) voice = null
            if (said != null && !v.stopping) failed("Could not read that word from the audio")
        }
    }

    fun stop() { voice?.stopping = true; voice = null }

    /** Song seconds into the word heard now, or null before it is heard and once it is over. */
    fun place(): Double? {
        val v = voice ?: return null
        val t = v.track ?: return null
        val at = AudioTimestamp()
        val frames = runCatching {
            if (t.getTimestamp(at) && at.framePosition > 0) at.framePosition + (System.nanoTime() - at.nanoTime) / 1e9 * t.sampleRate * v.rate
            else return null
        }.getOrNull() ?: return null
        return ((frames - v.lead) / t.sampleRate).takeIf { it >= 0 && it <= v.to - v.from }
    }

    private fun sound(song: SongSound, v: Voice) {
        // The margins as heard, whatever the speed.
        val before = minOf(v.from, BEFORE * v.rate)
        val pcm = cut(song, v.from, v.to, before, AFTER * v.rate) ?: error("nothing there")
        if (v.stopping) return
        val lead = (LEAD * song.rate).toInt()
        v.lead = lead + (before * song.rate).toInt()
        val all = ShortArray(2 * (lead + pcm.size / 2 + (TAIL * song.rate).toInt()))
        pcm.copyInto(all, 2 * lead)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(song.rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(all.size * 2).build()
        v.track = t
        t.write(all, 0, all.size)
        // Cut first and slowed after: slowed inside the song, the words either side would smear into it.
        if (v.rate != 1f) t.playbackParams = PlaybackParams().setSpeed(v.rate).setPitch(1f)
        t.play()
        val ends = System.nanoTime() + ((all.size / 2.0 / song.rate / v.rate + 1.0) * 1e9).toLong()
        while (!v.stopping && System.nanoTime() < ends && t.playbackHeadPosition < all.size / 2) Thread.sleep(8)
    }

    companion object {
        /** Heard before the word, faded in over: cut at its edge it sounded clipped. */
        private const val BEFORE = 0.04
        private const val AFTER = 0.06
        private const val EDGE = 0.002
        private const val LEAD = 0.04
        private const val TAIL = 0.15

        /** [song] from [from] to [to] as left and right in turn, whole, faded in over the [before] s ahead of it and out over the [after] behind. */
        fun cut(song: SongSound, from: Double, to: Double, before: Double = 0.0, after: Double = 0.0): ShortArray? {
            val a = Math.round(maxOf(0.0, from - before) * song.rate)
            val pcm = song.read(a, (Math.round((to + after) * song.rate) - a).toInt())
            val n = pcm.size / 2
            if (n == 0) return null
            fun fade(over: Double, at: (Int) -> Int) {
                val k = minOf((maxOf(EDGE, over) * song.rate).toInt(), n / 2)
                for (i in 0 until k) {
                    val g = 0.5 - 0.5 * cos(PI * (i + 0.5) / k)
                    val f = 2 * at(i)
                    pcm[f] = (pcm[f] * g).toInt().toShort(); pcm[f + 1] = (pcm[f + 1] * g).toInt().toShort()
                }
            }
            fade(before) { it }
            fade(n / song.rate.toDouble() - before - (to - from)) { n - 1 - it }
            return pcm
        }
    }
}

/**
 * A song's sound as samples in a file, 16-bit stereo. Cut out of the compressed file itself, a word came
 * out up to 21 ms off: a decoder begun mid-song says where it is only roughly, and not the same in any two formats.
 */
class SongSound(val file: File, val rate: Int) {
    fun read(at: Long, frames: Int): ShortArray = RandomAccessFile(file, "r").use { f ->
        val n = minOf(frames.toLong(), f.length() / 4 - at).toInt().coerceAtLeast(0)
        val b = ByteArray(n * 4)
        f.seek(at * 4)
        f.readFully(b)
        ShortArray(n * 2).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }
}
