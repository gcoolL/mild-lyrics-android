package lyrics.player

import lyrics.document.writeWhole
import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File

/**
 * Measuring a track, once, and remembering the answer.
 *
 * The decode is `MediaCodec` -- the same substitution the plan makes for the
 * editor's waveform, and for the same reason: it is the only decoder on the
 * phone that reads everything the phone can play, and it costs no dependency.
 *
 * Only a slice out of the middle is decoded. A whole track would be four
 * minutes of work to answer two numbers, and the middle of a song is where its
 * tempo and its level are most representative -- an intro is quiet by design
 * and a fade is quiet by definition.
 */

/** How much audio is measured, in seconds. */
private const val SLICE = 30.0

/** Where in a track the slice is taken from. */
private const val SLICE_AT = 0.35

class Analysis(context: Context) {

    private val app = context.applicationContext
    private val file = File(app.cacheDir, "feel.json")

    /** trackId -> what was measured. Loaded once, written when it grows. */
    private val known = HashMap<Long, Feel>()
    private var loaded = false
    private var dirty = false

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            if (!file.exists()) return@runCatching
            val root = JSONObject(file.readText())
            for (key in root.keys()) {
                val o = root.getJSONObject(key)
                if (o.optDouble("tempo", 0.0) <= 0) continue
                known[key.toLong()] = Feel(
                    tempo = o.optDouble("tempo", 0.0),
                    loudness = o.optDouble("loudness", -90.0),
                    sure = o.optDouble("sure", 0.0))
            }
        }
    }

    /** What is already known, without decoding anything. */
    @Synchronized
    fun cached(trackId: Long): Feel? { load(); return known[trackId] }

    /** Everything measured so far, for handing to the radio. */
    @Synchronized
    fun all(): Map<Long, Feel> { load(); return HashMap(known) }

    /**
     * Measure [track] unless it has been measured. Blocking; not the main thread.
     *
     * A track that cannot be decoded is filed with a zero tempo rather than
     * left absent, so a DRM'd or broken file is not decoded again every time
     * the radio thinks about it.
     */
    /**
     * The decode runs OUTSIDE the lock: it takes seconds, and the radio reads
     * [cached] on the player's thread for every candidate. Holding the lock
     * through a decode stalled every track change behind it.
     *
     * A track that cannot be decoded is filed as a zero tempo so it is not
     * decoded again on every pass -- but only for this session: a decode that
     * failed because the codec was busy deserves another go tomorrow.
     */
    fun measure(track: Track): Feel? {
        synchronized(this) {
            load()
            known[track.id]?.let { return it }
            if (track.id in failedNow) return null
        }
        val got = runCatching { decode(Uri.parse(track.uri), track.length) }.getOrNull()
        synchronized(this) {
            if (got == null || got.tempo <= 0) {
                failedNow.add(track.id)
                return null
            }
            known[track.id] = got
            dirty = true
        }
        return got
    }

    /** Tracks that would not decode this session. */
    private val failedNow = HashSet<Long>()

    /** Write the measurements back out. Cheap; the file is a few kilobytes. */
    @Synchronized
    fun save() {
        if (!dirty) return
        runCatching {
            val root = JSONObject()
            for ((id, f) in known) root.put(id.toString(), JSONObject()
                .put("tempo", f.tempo).put("loudness", f.loudness).put("sure", f.sure))
            file.writeWhole(root.toString())
            dirty = false
        }
    }

    /** A slice of mono float samples out of the middle, measured. */
    private fun decode(uri: Uri, length: Double): Feel {
        val from = if (length > SLICE * 1.5) (length - SLICE) * SLICE_AT else 0.0
        var out = FloatArray(0)
        var have = 0
        val rate = decodeMono(app, uri, from, SLICE) { buf, n, r ->
            if (out.isEmpty()) out = FloatArray((SLICE * r).toInt())
            val take = minOf(n, out.size - have)
            System.arraycopy(buf, 0, out, have, take)
            have += take
            have < out.size
        }
        if (rate == 0 || have < rate) return Feel(0.0, -90.0, 0.0)
        return feelOf(if (have == out.size) out else out.copyOf(have), rate)
    }
}
