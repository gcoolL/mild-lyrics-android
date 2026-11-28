package lyrics.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors

/**
 * How long the sound takes from a player to the output it comes out of -- the
 * desktop's `out_delay.py`, measured the way a phone can.
 *
 * The desktop reads PipeWire's latency for its own stream, because Qt counts
 * only its own buffer. On a phone the built-in player needs none of that:
 * ExoPlayer takes the route's latency off its position itself. What has no
 * such correction is another app's session: its position is its decoder's,
 * and the phone cannot know whether that app took the speaker or the
 * Bluetooth delay off. So here "auto" measures the route and the viewer
 * takes it off OTHER players' readings, where the sound comes out of this
 * phone ([lyrics.clock.Reading.outHere]); never off a remote session (Spotify
 * Connect, a cast), Mild Connect, or a song heard through the microphone.
 *
 * The measurement is ExoPlayer's own: AudioTrack's hidden `getLatency()` (the
 * mixer, the HAL and, on A2DP, the Bluetooth link) minus the track's own
 * buffer, which a real player keeps full and counts already. Read on a
 * thread, at most every [REFRESH] seconds while asked and again whenever the
 * route changes; [delay] never waits.
 */
object OutDelay {
    val MODES = listOf("auto", "off")
    @Volatile var mode = "auto"

    private const val REFRESH = 30.0
    /** Past this a reading is a fault, not a delay (the desktop's MOST). */
    private const val MOST = 0.5
    private const val TAG = "OutDelay"

    @Volatile private var sec = 0.0
    @Volatile private var ok = false
    @Volatile private var at = -1e9
    @Volatile private var busy = false
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "out-delay").apply { isDaemon = true } }

    /** Seconds of output delay now; 0 when off or unmeasured. */
    fun delay(): Double {
        if (mode == "off") return 0.0
        val now = SystemClock.elapsedRealtime() / 1000.0
        if (now - at > REFRESH && !busy) refresh()
        return if (ok) sec else 0.0
    }

    /** The route changed: the next reading is for the new one. */
    fun invalidate() { at = -1e9; refresh() }

    private fun refresh() {
        if (busy) return
        busy = true
        worker.execute {
            val got = runCatching { measure() }.onFailure { Log.w(TAG, "could not measure: $it") }.getOrNull()
            if (got != null) { sec = got; ok = true }
            at = SystemClock.elapsedRealtime() / 1000.0
            busy = false
        }
    }

    /** What auto has measured, for the setting's value. */
    fun said(): String = when {
        mode == "off" -> "off"
        !ok -> "auto"
        else -> "auto · ${Math.round(sec * 1000)} ms"
    }

    /** The current media route's latency past a track's own buffer, or null. */
    fun measure(): Double? {
        val rate = 48000
        val fmt = AudioFormat.Builder().setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(fmt).setBufferSizeInBytes(min)
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            val ms = AudioTrack::class.java.getMethod("getLatency").invoke(track) as Int
            val bufferSec = track.bufferSizeInFrames.toDouble() / rate
            val out = ms / 1000.0 - bufferSec
            Log.i(TAG, "latency ${ms} ms, buffer ${Math.round(bufferSec * 1000)} ms -> ${Math.round(out * 1000)} ms")
            return out.takeIf { it in 0.0..MOST }
        } finally {
            track.release()
        }
    }
}
