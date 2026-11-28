package lyrics.app

import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.content.ContextCompat
import lyrics.player.MildPlayer
import lyrics.player.decodeMono
import lyrics.viewer.Beat
import lyrics.viewer.LiveAnalyser
import lyrics.viewer.SongAnalysis
import lyrics.viewer.VIZ_SR
import lyrics.viewer.analyseSong
import java.util.concurrent.Executors

/**
 * Where the visualiser's readings come from -- the desktop's `live_audio.py`
 * and `own_analysis`, with Android's means:
 *
 *  - a file the built-in player plays is decoded and analysed WHOLE
 *    (`audio_analysis.song`): beats judged against both sides, the tempo by
 *    autocorrelation, sections for the palette to turn on. Up to three songs'
 *    analyses are kept. Until it lands, the player's own sound is heard live.
 *  - a stream in the built-in player: its own audio session, heard live.
 *  - another app's song coming out of this phone: the output mix, heard live
 *    (`Visualizer` on session 0, the phone's equivalent of the desktop's mixer
 *    monitor). Android asks for the microphone permission for this, though
 *    nothing is recorded from the microphone and nothing is kept.
 *
 * It runs only while asked ([steer] with want = true): the visualiser on, the
 * battery allowing it, the song playing and the lyrics on screen.
 */
class VizFeed(context: Context) {
    private val app = context.applicationContext
    val beat = Beat()
    /** Why nothing is heard, for the debug overlay and the report; empty when all is well. */
    @Volatile var why = ""; private set

    private val thread = HandlerThread("viz-tap").apply { start() }
    private val tap = Handler(thread.looper)
    private val decoder = Executors.newSingleThreadExecutor { Thread(it, "viz-song").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    private var vis: Visualizer? = null
    private var visSession = -1
    private var analyser: LiveAnalyser? = null
    @Volatile private var position: () -> Double? = { null }

    private val kept = object : LinkedHashMap<String, SongAnalysis>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongAnalysis>) = size > 3
    }
    @Volatile private var decoding = ""
    private var key = ""

    /**
     * Called a few times a second. [song] is the track's key, [ownUri] the
     * built-in player's source when it is the one playing, [remote] true where
     * the sound is not on this phone. [pos] gives the song's position now, or
     * null while it does not move.
     */
    fun steer(want: Boolean, song: String, ownUri: String?, remote: Boolean, pos: () -> Double?) {
        position = pos
        if (song != key) {
            key = song
            val have = ownUri?.let { synchronized(kept) { kept[it] } }
            if (have != null) beat.load(have, song) else beat.clear(song)
            tap.post { analyser?.reset() }
        }
        if (!want || song.isEmpty() || remote) { stopTap(); return }
        if (ownUri != null) {
            val whole = synchronized(kept) { kept[ownUri] }
            if (whole != null) {
                if (beat.live || beat.key != song) beat.load(whole, song)
                stopTap(); why = ""; return
            }
            if (isFile(ownUri)) decodeWhole(ownUri, song)
            startTap(MildPlayer.audioSession.takeIf { it > 0 } ?: return)
        } else startTap(0)
    }

    fun stop() = stopTap()

    private fun isFile(uri: String) = uri.startsWith("content:") || uri.startsWith("file:") || uri.startsWith("/")

    private fun decodeWhole(uri: String, song: String) {
        if (decoding == uri) return
        decoding = uri
        decoder.execute {
            val t0 = System.nanoTime()
            val got = runCatching {
                var buf = FloatArray(VIZ_SR * 240)
                var n = 0
                var frac = 0.0
                var last = 0f
                decodeMono(app, Uri.parse(if (uri.startsWith("/")) "file://$uri" else uri)) { block, count, rate ->
                    // Linear resampling to 22050 Hz as it arrives: the whole song
                    // at the file's own rate would be twice the memory.
                    val step = rate.toDouble() / VIZ_SR
                    var p = frac
                    while (p < count) {
                        val a = p.toInt()
                        val prev = if (a == 0) last else block[a - 1]
                        val f = (p - a).toFloat()
                        val v = prev + (block[a] - prev) * f
                        if (n == buf.size) buf = buf.copyOf(buf.size + VIZ_SR * 60)
                        buf[n++] = v
                        p += step
                    }
                    frac = p - count
                    last = block[count - 1]
                    decoding == uri
                }
                if (decoding != uri) null else analyseSong(buf.copyOf(n), VIZ_SR) { decoding == uri }
            }.onFailure { Log.w("VizFeed", "could not analyse $uri: $it") }.getOrNull()
            if (got != null) {
                Log.i("VizFeed", "analysed in ${(System.nanoTime() - t0) / 1_000_000} ms: ${got.beats.size} beats, ${got.tempo} bpm")
                synchronized(kept) { kept[uri] = got }
                if (key == song) beat.load(got, song)
            }
            if (decoding == uri) decoding = ""
        }
    }

    private fun startTap(session: Int) {
        if (session == 0 && ContextCompat.checkSelfPermission(app, android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            why = "other players need the microphone permission"
            stopTap(); return
        }
        tap.post {
            if (vis != null && visSession == session) return@post
            releaseNow()
            try {
                val v = Visualizer(session)
                val range = Visualizer.getCaptureSizeRange()
                val size = 1024.coerceIn(range[0], range[1])
                v.captureSize = size
                runCatching { v.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED }
                val rate = Visualizer.getMaxCaptureRate()
                val sr = v.samplingRate / 1000
                val a = LiveAnalyser(size, sr, rate / 1000.0)
                analyser = a
                val frame = FloatArray(size)
                v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(vz: Visualizer, wave: ByteArray, samplingRate: Int) {
                        val t = position() ?: return
                        val count = minOf(wave.size, frame.size)
                        for (i in 0 until count) frame[i] = ((wave[i].toInt() and 0xFF) - 128) / 128f
                        val rows = a.frame(frame, t)
                        if (rows.isNotEmpty() && (beat.live || !beat.hasSegs())) beat.extend(rows, a.tempo)
                    }
                    override fun onFftDataCapture(vz: Visualizer, fft: ByteArray, samplingRate: Int) {}
                }, rate, true, false)
                v.enabled = true
                vis = v; visSession = session; why = ""
            } catch (e: Throwable) {
                why = "this phone would not let the sound be heard (${e.javaClass.simpleName})"
                Log.w("VizFeed", "Visualizer($session): $e")
                releaseNow()
            }
        }
    }

    private fun stopTap() { tap.post { releaseNow() } }

    private fun releaseNow() {
        vis?.let { runCatching { it.enabled = false }; runCatching { it.release() } }
        vis = null; visSession = -1
    }
}
