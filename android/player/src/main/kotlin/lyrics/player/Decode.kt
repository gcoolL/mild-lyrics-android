package lyrics.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.sqrt

/**
 * Audio out of a file as mono floats, a block at a time. `MediaCodec`, the
 * one decoder on the phone that reads everything the phone can play, and one
 * shared loop for the radio's measuring and the editor's waveform.
 *
 * [sink] is handed (samples, count, sampleRate) per decoded block and answers
 * false to stop early. Returns the sample rate, or 0 when nothing decoded.
 */
fun decodeMono(context: Context, uri: Uri, from: Double = 0.0, secs: Double = Double.MAX_VALUE,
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
    val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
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
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                continue
            }
            val buf = codec.getOutputBuffer(oi)
            var more = true
            if (buf != null && info.size > 0) {
                val shorts: ShortBuffer = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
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

/** Blocks per second in an [envelope] -- the desktop's `waveform.py` rate. */
const val ENVELOPE_HZ = 100

/**
 * The whole track as RMS per 10 ms block, peak-normalised to 0..1 -- what the
 * editor's waveform draws. Blocking; call it off the main thread.
 */
fun envelope(context: Context, uri: Uri): FloatArray {
    val out = ArrayList<Float>(30_000)
    var acc = 0.0
    var count = 0
    var per = 0
    decodeMono(context, uri) { buf, n, rate ->
        if (per == 0) per = (rate / ENVELOPE_HZ).coerceAtLeast(1)
        for (i in 0 until n) {
            acc += buf[i] * buf[i]
            if (++count == per) {
                out.add(sqrt(acc / per).toFloat())
                acc = 0.0; count = 0
            }
        }
        true
    }
    val peak = out.maxOrNull()?.takeIf { it > 0f } ?: return FloatArray(out.size)
    return FloatArray(out.size) { out[it] / peak }
}

/**
 * A streamed song's audio, downloaded once into [into] for the editor to read
 * -- the desktop's "Fetch audio". Read through the same chunked source the
 * player streams with, so a host that throttles one long read is read the
 * way it allows. Blocking; true when the file is whole.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun fetchAudio(context: Context, url: String, into: java.io.File): Boolean {
    if (into.isFile && into.length() > 0) return true
    into.parentFile?.mkdirs()
    val part = java.io.File(into.path + ".part")
    val src = Chunked(androidx.media3.datasource.DefaultDataSource.Factory(context).createDataSource())
    return runCatching {
        src.open(androidx.media3.datasource.DataSpec(Uri.parse(url)))
        part.outputStream().buffered(1 shl 16).use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = src.read(buf, 0, buf.size)
                if (n == androidx.media3.common.C.RESULT_END_OF_INPUT) break
                if (n > 0) out.write(buf, 0, n)
            }
        }
        part.renameTo(into)
    }.also { runCatching { src.close() } }.getOrElse { part.delete(); false }
}
