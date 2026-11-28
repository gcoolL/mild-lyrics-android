package lyrics.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Recognise by sound -- the desktop's `recognise.py`: a song a player gives
 * no usable name for (a radio station between titles, a browser tab), named
 * from ten seconds of what the microphone hears by Shazam's lookup. The
 * signature is SongRec's format, built here: 2048-sample Hann frames every
 * 128 samples at 16 kHz, peaks in four bands from 250 Hz to 5.5 kHz.
 */
object Recognise {
    const val SR = 16000
    const val TAKE = 10.0
    const val ASK_GAP = 30.0
    const val HAND_GAP = 8.0
    const val REST = 900.0
    const val MAX_SKEW = 1e-3
    private const val FRAME = 2048
    private const val STEP = 128
    private const val BINS = 1025
    private const val RING = 256
    private val BANDS = doubleArrayOf(250.0, 520.0, 1450.0, 3500.0, 5500.0)
    private val NEAR = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
    private val OTHER = intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)
    private const val URL = "https://amp.shazam.com/discovery/v5/en-US/GB/iphone/-/tag/%s/%s?sync=true&webv3=true" +
        "&sampling=true&connected=&shazamapiversion=v3&sharehub=true&hubv5minorversion=v5.1&hidelb=true&video=v3"

    /** A song named by its sound: who, and where in it the sample began (song seconds at [began], wall clock). */
    data class Named(val title: String, val artist: String, val offset: Double, val began: Long, val tid: String,
                     val art: String = "", val album: String = "") {
        /** The song's own key, as a reading of it has. */
        val songTid: String get() = lyrics.clock.songKey(title, artist)
        /** Where in the song it is now. */
        fun at(): Double = offset + (System.currentTimeMillis() - began) / 1000.0
    }

    /** The last song named, for the reading it was asked for (a station keeps its place by it). */
    var placed by mutableStateOf<Named?>(null)

    /**
     * A song heard around the phone with nothing playing on it -- "Shazam":
     * followed as if it were playing, its place from where Shazam heard it,
     * until something plays here or [AROUND_FOR] runs out.
     */
    var around by mutableStateOf<Named?>(null)
    const val AROUND_FOR = 8 * 60_000L

    /**
     * Keep listening: once a song heard around the phone ends, the next one
     * is listened for and followed in its turn, until this is turned off or
     * something plays here.
     */
    var continuous by mutableStateOf(false)

    /** Bumped by a screen that wants to listen (Search's button); the lyrics screen does the asking. */
    var wanted by androidx.compose.runtime.mutableIntStateOf(0)

    /** [r] as it stands, or the song heard around the phone while nothing here plays. */
    fun orAround(r: lyrics.clock.Reading?): lyrics.clock.Reading? {
        val a = around ?: return r
        if (r != null && r.status == "Playing") { around = null; continuous = false; return r }
        if (!continuous && System.currentTimeMillis() - a.began > AROUND_FOR) { around = null; return r }
        return lyrics.clock.Reading(tid = a.songTid, status = "Playing", pos = a.at(), at = System.nanoTime() / 1e9,
            who = "heard", meta = lyrics.clock.Meta(title = a.title, artist = a.artist, album = a.album, art = a.art))
    }

    @Volatile var busy = false
    private var askedAt = 0L
    private var restUntil = 0L

    // ---- the signature ---------------------------------------------------

    /** In-place radix-2 FFT of (re, im), length a power of two. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci; val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** {band: [(frame, magnitude, bin*64)]} for mono samples at [SR] in -1..1. */
    fun peaks(x: FloatArray): Map<Int, List<IntArray>> {
        val pcm = DoubleArray(x.size) { (x[it] * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort().toDouble() }
        val n = pcm.size / STEP
        if (n < 50) return emptyMap()
        val pad = DoubleArray(FRAME - STEP + n * STEP)
        System.arraycopy(pcm, 0, pad, FRAME - STEP, n * STEP)
        // numpy.hanning(FRAME + 2)[1:-1]
        val win = DoubleArray(FRAME) { 0.5 - 0.5 * cos(2 * PI * (it + 1) / (FRAME + 1)) }
        val ring = Array(RING) { DoubleArray(BINS) }
        val spread = Array(RING) { DoubleArray(BINS) }
        val out = HashMap<Int, MutableList<IntArray>>()
        val re = DoubleArray(FRAME); val im = DoubleArray(FRAME)
        for (k in 0 until n) {
            for (i in 0 until FRAME) { re[i] = pad[k * STEP + i] * win[i]; im[i] = 0.0 }
            fft(re, im)
            val mag = ring[k % RING]
            for (i in 0 until BINS) mag[i] = max((re[i] * re[i] + im[i] * im[i]) / (1 shl 17), 1e-10)
            val s = mag.copyOf()
            for (i in 0 until 1023) s[i] = max(max(mag[i], mag[i + 1]), mag[i + 2])
            var top = s
            for (back in intArrayOf(1, 3, 6)) {
                val row = spread[Math.floorMod(k - back, RING)]
                for (i in 0 until BINS) if (top[i] > row[i]) row[i] = top[i]
                top = row
            }
            System.arraycopy(s, 0, spread[k % RING], 0, BINS)
            val done = k + 1
            if (done < 46) continue
            val f46 = ring[Math.floorMod(done - 46, RING)]
            val s49 = spread[Math.floorMod(done - 49, RING)]
            for (b in 10 until 1015) {
                val v = f46[b]
                if (v < 1.0 / 64 || v < s49[b - 1]) continue
                var around = 0.0
                for (o in NEAR) around = max(around, s49[b + o])
                if (v <= around) continue
                var rest = 0.0
                for (o in OTHER) rest = max(rest, spread[Math.floorMod(done + o, RING)][b - 1])
                if (v <= max(rest, around)) continue
                val m = ln(max(1.0 / 64, f46[b])) * 1477.3 + 6144
                val lo = ln(max(1.0 / 64, f46[b - 1])) * 1477.3 + 6144
                val hi = ln(max(1.0 / 64, f46[b + 1])) * 1477.3 + 6144
                val bend = m * 2 - lo - hi
                if (bend <= 0) continue
                val at = b * 64 + (hi - lo) * 32 / bend
                val hz = at * (SR / 2.0 / 1024 / 64)
                if (hz < BANDS[0] || hz > BANDS[4]) continue
                val band = if (hz < BANDS[1]) 0 else if (hz < BANDS[2]) 1 else if (hz < BANDS[3]) 2 else 3
                out.getOrPut(band) { mutableListOf() }.add(intArrayOf(done - 46, m.toInt(), at.toInt()))
            }
        }
        return out
    }

    /** The peaks as the signature file Shazam's lookup reads. */
    fun pack(found: Map<Int, List<IntArray>>, samples: Int): ByteArray {
        fun le(cap: Int) = ByteBuffer.allocate(cap).order(ByteOrder.LITTLE_ENDIAN)
        val body = ByteArrayOutputStream()
        for (band in found.keys.sorted()) {
            val buf = ByteArrayOutputStream()
            var last = 0
            for ((frame, mag, at) in found.getValue(band).map { Triple(it[0], it[1], it[2]) }) {
                if (frame - last >= 255) {
                    buf.write(0xff); buf.write(le(4).putInt(frame).array())
                    last = frame
                }
                buf.write(le(5).put((frame - last).toByte()).putShort((mag and 0xFFFF).toShort()).putShort((at and 0xFFFF).toShort()).array())
                last = frame
            }
            val bytes = buf.toByteArray()
            body.write(le(8).putInt(0x60030040 + band).putInt(bytes.size).array())
            body.write(bytes)
            body.write(ByteArray(Math.floorMod(-bytes.size, 4)))
        }
        val b = body.toByteArray()
        val size = b.size + 8
        val rest = ByteArrayOutputStream()
        rest.write(le(40).putInt(size).putInt(0x94119C00.toInt()).putInt(0).putInt(0).putInt(0).putInt(3 shl 27)
                   .putInt(0).putInt(0).putInt((samples + SR * 0.24).toInt()).putInt((15 shl 19) + 0x40000).array())
        rest.write(le(8).putInt(0x40000000).putInt(size).array())
        rest.write(b)
        val r = rest.toByteArray()
        val crc = CRC32().apply { update(r) }.value
        return le(8).putInt(0xCAFE2580.toInt()).putInt(crc.toInt()).array() + r
    }

    /** (signature, samples it covers), or null with too little in it. */
    fun signature(x: FloatArray): Pair<ByteArray, Int>? {
        val found = peaks(x)
        if (found.values.sumOf { it.size } < 20) return null
        val n = x.size / STEP * STEP
        return pack(found, n) to n
    }

    /** One question: (title, artist, offset) or null, and why not ("" for a plain no match). */
    fun ask(sig: ByteArray, samples: Int): Pair<Triple<String, String, Double>?, String> {
        val body = JSONObject().put("timezone", "Europe/London").put("context", JSONObject()).put("geolocation", JSONObject())
            .put("signature", JSONObject().put("uri", "data:audio/vnd.shazam.sig;base64," +
                android.util.Base64.encodeToString(sig, android.util.Base64.NO_WRAP)).put("samplems", (samples * 1000L / SR)))
            .put("timestamp", System.currentTimeMillis()).toString().toByteArray()
        return try {
            val c = java.net.URL(URL.format(UUID.randomUUID().toString().uppercase(), UUID.randomUUID().toString().uppercase()))
                .openConnection() as java.net.HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 8000; c.readTimeout = 8000
            for ((k, v) in listOf("X-Shazam-Platform" to "IPHONE", "X-Shazam-AppVersion" to "14.1.0", "Accept" to "*/*",
                                  "Accept-Language" to "en-US", "Accept-Encoding" to "gzip", "Content-Type" to "application/json",
                                  "User-Agent" to "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)"))
                c.setRequestProperty(k, v)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (code !in 200..299) return null to "Shazam answered $code"
            val raw = (if (c.contentEncoding == "gzip") GZIPInputStream(c.inputStream) else c.inputStream).use { it.readBytes() }
            read(JSONObject(raw.decodeToString())) to ""
        } catch (e: Exception) {
            null to "Shazam was not reached (${e.javaClass.simpleName})"
        }
    }

    /** The cover and album of the last answer, beside [read]'s three. */
    @Volatile private var lastArt = ""
    @Volatile private var lastAlbum = ""

    private fun read(got: JSONObject): Triple<String, String, Double>? {
        val track = got.optJSONObject("track") ?: return null
        val m = got.optJSONArray("matches")?.optJSONObject(0) ?: return null
        val skew = max(Math.abs(m.optDouble("timeskew", 0.0)), Math.abs(m.optDouble("frequencyskew", 0.0)))
        val title = track.optString("title").trim(); val artist = track.optString("subtitle").trim()
        if (title.isEmpty() || artist.isEmpty() || skew > MAX_SKEW) return null
        lastArt = track.optJSONObject("images")?.optString("coverarthq")?.ifEmpty { null }
            ?: track.optJSONObject("images")?.optString("coverart").orEmpty()
        lastAlbum = track.optJSONArray("sections")?.optJSONObject(0)?.optJSONArray("metadata")?.let { md ->
            (0 until md.length()).map { md.getJSONObject(it) }.firstOrNull { it.optString("title") == "Album" }?.optString("text")
        }.orEmpty()
        return Triple(title, artist, m.optDouble("offset", 0.0))
    }

    // ---- listening -------------------------------------------------------

    /**
     * The microphone as music wants it: unprocessed where the phone has such
     * a source, else the voice-recognition one -- both without the automatic
     * gain and noise suppression of the plain microphone, which pump and
     * hollow out a song playing across the room. Set once by [prepare].
     */
    private var source = MediaRecorder.AudioSource.VOICE_RECOGNITION

    fun prepare(ctx: android.content.Context) {
        val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        if (am.getProperty(android.media.AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true")
            source = MediaRecorder.AudioSource.UNPROCESSED
    }

    /**
     * When to ask while listening, in seconds heard: once early, once with
     * more to go on. Twice, not four times: every question counts towards
     * Shazam's limit, and four a listen used it up within minutes.
     */
    private val ASK_AT = doubleArrayOf(4.0, 10.0)

    /** Seconds until Shazam takes questions again after "too many" (0 when it does). */
    fun restingFor(): Double = max(0.0, (restUntil - System.currentTimeMillis()) / 1000.0)

    /**
     * [x] brought up to a steady loudness: the peaks the signature keeps have
     * a floor, so a song heard quietly across a room left too few of them.
     * Only ever louder, at most 40 times.
     */
    private fun level(x: FloatArray, n: Int): FloatArray {
        var sum = 0.0
        for (i in 0 until n) sum += x[i] * x[i]
        val rms = sqrt(sum / max(1, n))
        val gain = if (rms <= 0) 1.0 else (0.12 / rms).coerceIn(1.0, 40.0)
        return FloatArray(n) { (x[it] * gain).toFloat().coerceIn(-1f, 1f) }
    }

    /**
     * Listen and ask, as often as [ASK_AT] says, until Shazam names it or
     * ten seconds have been heard; null with why not. [gap]: how soon
     * after the last question another may be asked; [hand] (asked for by the
     * reader): a rest after "too many" is not kept.
     */
    @SuppressLint("MissingPermission")
    fun recognise(hand: Boolean, tid: String, gap: Double = if (hand) HAND_GAP else ASK_GAP): Pair<Named?, String> {
        val now = System.currentTimeMillis()
        if (busy) return null to "Already listening"
        if ((now - askedAt) / 1000.0 < gap) return null to "Asked a moment ago"
        if (!hand && now < restUntil) return null to "Shazam is taking no more questions for now"
        busy = true
        askedAt = now
        var rec: AudioRecord? = null
        try {
            val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null to "The microphone heard nothing"
            rec = runCatching { AudioRecord(source, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, SR * 2)) }
                .getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                ?: AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, SR * 2))
            if (rec.state != AudioRecord.STATE_INITIALIZED) return null to "The microphone heard nothing"
            val want = (SR * ASK_AT.last()).toInt()
            val pcm = FloatArray(want)
            val buf = ShortArray(2048)
            var got = 0
            val began = System.currentTimeMillis()
            rec.startRecording()
            // Recorded on its own thread, so asking (a second or two on the
            // network) does not stop the listening.
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val heard = java.util.concurrent.atomic.AtomicInteger(0)
            val r0 = rec
            val t = Thread {
                while (!stop.get() && got < want) {
                    val r = r0.read(buf, 0, min(buf.size, want - got))
                    if (r <= 0) break
                    for (i in 0 until r) pcm[got + i] = buf[i] / 32768f
                    got += r
                    heard.set(got)
                }
            }.apply { isDaemon = true; start() }
            var why = "Shazam does not know this one"
            var loud = false
            try {
                for (at in ASK_AT) {
                    val need = (SR * at).toInt()
                    while (heard.get() < need && t.isAlive) Thread.sleep(50)
                    val n = heard.get()
                    if (n < SR * 2) break
                    var sum = 0.0
                    for (i in 0 until n) sum += pcm[i] * pcm[i]
                    if (sqrt(sum / n) >= 0.0003) loud = true else continue
                    val (sig, samples) = signature(level(pcm, n)) ?: continue
                    askedAt = System.currentTimeMillis()
                    val (ans, w) = ask(sig, samples)
                    if (w.endsWith(" 429")) {
                        restUntil = System.currentTimeMillis() + (REST * 1000).toLong()
                        return null to "Shazam is taking no more questions for now"
                    }
                    if (ans != null) return Named(ans.first, ans.second, ans.third, began, tid, lastArt, lastAlbum) to ""
                    if (w.isNotEmpty()) why = w
                    if (!t.isAlive) break
                }
            } finally { stop.set(true); t.join(500) }
            return null to if (!loud) "Nothing to hear" else why
        } finally {
            rec?.let { runCatching { it.stop() }; it.release() }
            busy = false
        }
    }
}
