package lyrics.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.sqrt

/**
 * Audio out of a file as mono floats, a block at a time. `MediaCodec`, the
 * one decoder on the phone that reads everything the phone can play, and one
 * shared loop for the radio's measuring and the editor's waveform.
 *
 * [sink] is handed (samples, count, sampleRate) per decoded block and answers
 * false to stop early; [raw], where given, each block as it was decoded and its channels first. Returns the sample rate, or 0 when nothing decoded.
 */
fun decodeMono(context: Context, uri: Uri, from: Double = 0.0, secs: Double = Double.MAX_VALUE, raw: ((ShortBuffer, Int) -> Unit)? = null,
               sink: (FloatArray, Int, Int) -> Boolean): Int {
    val ex = MediaExtractor()
    ex.setDataSource(context, uri, null)
    var track = -1
    var format: MediaFormat? = null
    for (i in 0 until ex.trackCount) {
        val f = ex.getTrackFormat(i)
        if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
            track = i; format = f; break
        }
    }
    val fmt = format ?: run { ex.release(); return 0 }
    ex.selectTrack(track)
    var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
    if (from > 0) ex.seekTo((from * 1_000_000).toLong(), MediaExtractor.SEEK_TO_CLOSEST_SYNC)

    val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
    codec.configure(fmt, null, null, 0)
    codec.start()
    val want = if (secs == Double.MAX_VALUE) Long.MAX_VALUE else (secs * rate).toLong()
    var have = 0L
    val info = MediaCodec.BufferInfo()
    var fed = false
    var block = FloatArray(8192)
    try {
        while (have < want) {
            if (!fed) {
                val ini = codec.dequeueInputBuffer(20_000)
                if (ini >= 0) {
                    val buf = codec.getInputBuffer(ini)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(ini, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        codec.queueInputBuffer(ini, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 20_000)
            if (oi < 0) {
                // What comes out, which is not always what the file said (HE-AAC says half the rate).
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) codec.outputFormat.let {
                    rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                continue
            }
            val buf = codec.getOutputBuffer(oi)
            var more = true
            if (buf != null && info.size > 0) {
                val shorts: ShortBuffer = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                raw?.invoke(shorts, channels)
                val frames = shorts.limit() / channels
                if (block.size < frames) block = FloatArray(frames)
                var n = 0
                var i = 0
                // Channels averaged rather than one taken: a beat panned to
                // one side would otherwise be measured where it is not.
                while (i + channels <= shorts.limit() && have < want) {
                    var sum = 0f
                    for (c in 0 until channels) sum += shorts.get(i + c) / 32768f
                    block[n++] = sum / channels
                    have++
                    i += channels
                }
                if (n > 0) more = sink(block, n, rate)
            }
            codec.releaseOutputBuffer(oi, false)
            if (!more || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    } finally {
        runCatching { codec.stop() }
        codec.release()
        ex.release()
    }
    return if (have > 0) rate else 0
}

/** Blocks per second in an [Heard.envelope] -- the desktop's `waveform.py` rate. */
const val ENVELOPE_HZ = 100

/** What the editor has of a song's audio. */
class Heard(
    /** RMS per 10 ms block, peak-normalised to 0..1: what the strip draws. */
    val envelope: FloatArray,
    val beats: Beats.Grid,
    /** Its samples, to cut a word from; null where there was no room for them. */
    val sound: SongSound?,
)

/** The whole track's loudness as [Heard.envelope] has it. Blocking; call it off the main thread. */
fun envelope(context: Context, uri: Uri): FloatArray = Loud().also { l -> decodeMono(context, uri) { buf, n, rate -> l.add(buf, n, rate); true } }.done()

private class Loud {
    private val out = ArrayList<Float>(30_000)
    private var acc = 0.0
    private var count = 0
    private var per = 0
    fun add(buf: FloatArray, n: Int, rate: Int) {
        if (per == 0) per = (rate / ENVELOPE_HZ).coerceAtLeast(1)
        for (i in 0 until n) {
            acc += buf[i] * buf[i]
            if (++count == per) {
                out.add(sqrt(acc / per).toFloat())
                acc = 0.0; count = 0
            }
        }
    }
    fun done(): FloatArray { val peak = out.maxOrNull()?.takeIf { it > 0f } ?: 1f; return FloatArray(out.size) { out[it] / peak } }
}

/** The whole track in one decode, its samples kept in [keep]. Blocking; call it off the main thread. */
fun hear(context: Context, uri: Uri, keep: File): Heard {
    val loud = Loud()
    val ear = Beats.Ear()
    var kept = runCatching { keep.outputStream().buffered(1 shl 17) }.getOrNull()
    var bytes = ByteArray(0)
    val rate = decodeMono(context, uri, raw = { pcm, channels ->
        val n = pcm.limit() / channels
        if (bytes.size < n * 4) bytes = ByteArray(n * 4)
        for (i in 0 until n) for (c in 0..1) {
            val v = pcm.get(i * channels + minOf(c, channels - 1)).toInt()
            bytes[4 * i + 2 * c] = v.toByte(); bytes[4 * i + 2 * c + 1] = (v shr 8).toByte()
        }
        if (runCatching { kept?.write(bytes, 0, n * 4) }.isFailure) { runCatching { kept?.close() }; kept = null }
    }) { buf, n, rate ->
        loud.add(buf, n, rate)
        ear.add(buf, n, rate)
        true
    }
    val whole = kept != null && rate > 0 && runCatching { kept!!.close() }.isSuccess
    if (!whole) keep.delete()
    return Heard(loud.done(), ear.found(), if (whole) SongSound(keep, rate) else null)
}
