package lyrics.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import lyrics.player.EarPrint
import org.json.JSONObject
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Recognise by sound -- the desktop's `recognise.py`: a song a player gives
 * no usable name for (a radio station between titles, a browser tab), named
 * from what the microphone hears by Shazam's lookup ([EarPrint] makes of it
 * what is sent).
 */
object Recognise {
    private const val SR = EarPrint.SR
    const val ASK_GAP = 30.0
    const val HAND_GAP = 8.0
    const val REST = 900.0
    /**
     * How far a match may be stretched in time or pitch and still be taken. It was 0.001, and right
     * answers for songs under somebody talking came back at 0.0011 and 0.0012, thrown away.
     */
    const val MAX_SKEW = 1.5e-3
    /** Up to here a match is only a maybe: taken once a second question names the same song. */
    const val MAYBE_SKEW = 3e-3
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

    /** An answer: the song, where in it the sample began, and how far the match was stretched. */
    class Answer(val title: String, val artist: String, val offset: Double, val skew: Double, val art: String, val album: String)

    /** One question: its answer or null, and why not ("" for a plain no match). */
    fun ask(sig: ByteArray, samples: Int): Pair<Answer?, String> {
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
            android.util.Log.i("MildRecognise", "Shazam was not reached: $e")
            null to "Couldn't reach Shazam"
        }
    }

    private fun read(got: JSONObject): Answer? {
        val track = got.optJSONObject("track") ?: return null
        val m = got.optJSONArray("matches")?.optJSONObject(0) ?: return null
        val skew = max(Math.abs(m.optDouble("timeskew", 0.0)), Math.abs(m.optDouble("frequencyskew", 0.0)))
        val title = track.optString("title").trim(); val artist = track.optString("subtitle").trim()
        if (title.isEmpty() || artist.isEmpty() || skew > MAYBE_SKEW) return null
        val art = track.optJSONObject("images")?.optString("coverarthq")?.ifEmpty { null }
            ?: track.optJSONObject("images")?.optString("coverart").orEmpty()
        val album = track.optJSONArray("sections")?.optJSONObject(0)?.optJSONArray("metadata")?.let { md ->
            (0 until md.length()).map { md.getJSONObject(it) }.firstOrNull { it.optString("title") == "Album" }?.optString("text")
        }.orEmpty()
        return Answer(title, artist, m.optDouble("offset", 0.0), skew, art, album)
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

    /** Where the sound comes from: the phone's microphone ([phoneMic]), or what a test plays into it. */
    interface Mic {
        /** Up to [n] samples at [SR] into [buf], as they come in; how many, or 0 and less at the end. */
        fun read(buf: ShortArray, n: Int): Int
        fun close()
    }
    internal var openMic: () -> Mic? = ::phoneMic

    @SuppressLint("MissingPermission")
    private fun phoneMic(): Mic? {
        val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        fun open(src: Int) = runCatching {
            AudioRecord(src, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, SR * 2))
        }.getOrNull()?.let { if (it.state == AudioRecord.STATE_INITIALIZED) it else { it.release(); null } }
        val rec = open(source) ?: open(MediaRecorder.AudioSource.MIC) ?: return null
        plain(rec.audioSessionId)
        rec.startRecording()
        return object : Mic {
            override fun read(buf: ShortArray, n: Int) = rec.read(buf, 0, n)
            override fun close() { runCatching { rec.stop() }; rec.release() }
        }
    }

    /**
     * What a phone does to its microphone for calls, off for this recording: to its noise
     * suppressor a song behind somebody talking is noise.
     */
    private fun plain(session: Int) {
        runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.run { enabled = false } }
        runCatching { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session)?.run { enabled = false } }
        runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.run { enabled = false } }
    }

    /**
     * When to ask while listening, and about what: seconds heard, and how many of the newest of them.
     * Early, then with ten seconds; asked for by hand, once more about the next ten, where whoever is
     * talking may have paused. Never about more than ten: Shazam answers nothing at all to twenty.
     */
    private val ASK_AT = listOf(4.0 to 4.0, 10.0 to 10.0)
    private val HAND_AT = ASK_AT + (20.0 to 10.0)
    /** The longest a question by hand listens, seconds. */
    val HAND_FOR = HAND_AT.last().first

    /**
     * When the last questions were asked. A fourth within some 40 seconds is refused, and refused for a
     * while, so three a minute is the most; one every 45 seconds was never refused.
     */
    private val asked = java.util.ArrayDeque<Long>()
    private const val FEW = 3
    private const val WITHIN = 60_000L

    /** Whether a question at [now] would leave no room for the ones due at [later]. */
    private fun crowds(now: Long, later: List<Long>): Boolean {
        val all = asked.toMutableList().also { it.add(now) }
        for (p in later) { if (all.count { p - it <= WITHIN } >= FEW) return true; all.add(p) }
        return false
    }

    /** How long until one more question is within what Shazam takes, ms. */
    private fun soon(now: Long): Long {
        while (asked.isNotEmpty() && now - asked.first() > WITHIN) asked.removeFirst()
        return if (asked.size < FEW) 0L else WITHIN - (now - asked.first()) + 1
    }

    /** Seconds until Shazam takes questions again after "too many" (0 when it does). */
    fun restingFor(): Double = max(0.0, (restUntil - System.currentTimeMillis()) / 1000.0)

    /**
     * Listen and ask, as often as [ASK_AT] (by hand [HAND_AT]) says, until
     * Shazam names it or all of that has been heard; null with why not. [gap]: how soon
     * after the last question another may be asked; [hand] (asked for by the
     * reader): a rest after "too many" is not kept.
     */
    @SuppressLint("MissingPermission")
    fun recognise(hand: Boolean, tid: String, gap: Double = if (hand) HAND_GAP else ASK_GAP): Pair<Named?, String> {
        if (!Sends.sound) return null to "Listening isn't switched on"
        val now = System.currentTimeMillis()
        if (busy) return null to "Already listening"
        if ((now - askedAt) / 1000.0 < gap) return null to "Asked a moment ago"
        if (!hand && now < restUntil) return null to "Shazam is busy, try again later"
        busy = true
        askedAt = now
        var mic: Mic? = null
        try {
            mic = openMic() ?: return null to "The microphone heard nothing"
            val plan = if (hand) HAND_AT else ASK_AT
            val want = (SR * plan.last().first).toInt()
            val pcm = FloatArray(want)
            val buf = ShortArray(2048)
            var got = 0
            val began = System.currentTimeMillis()
            // Recorded on its own thread, so asking (a second or two on the
            // network) does not stop the listening.
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val heard = java.util.concurrent.atomic.AtomicInteger(0)
            val m = mic
            val t = Thread {
                while (!stop.get() && got < want) {
                    val r = m.read(buf, min(buf.size, want - got))
                    if (r <= 0) break
                    for (i in 0 until r) pcm[got + i] = buf[i] / 32768f
                    got += r
                    heard.set(got)
                }
            }.apply { isDaemon = true; start() }
            var why = "Shazam doesn't know this one"
            var loud = false
            var maybe: Named? = null
            try {
                for ((k, step) in plan.withIndex()) {
                    val (at, secs) = step
                    val need = (SR * at).toInt()
                    while (heard.get() < need && t.isAlive) Thread.sleep(50)
                    val n = heard.get()
                    if (n < SR * 2) break
                    val from = max(0, n - (SR * secs).toInt())
                    var sum = 0.0
                    for (i in from until n) sum += pcm[i] * pcm[i]
                    if (sqrt(sum / (n - from)) >= 0.0003) loud = true else continue
                    // Too many just now: the question is left out, but the last one asked for by hand waits its turn.
                    val at0 = System.currentTimeMillis()
                    val rest = soon(at0)
                    // Nor does the early one, with the least to go on, take a better one's place.
                    if (k == 0 && crowds(at0, plan.drop(1).map { at0 + ((it.first - at) * 1000).toLong() })) continue
                    if (rest > 0) {
                        if (!hand || k < plan.lastIndex) continue
                        if (rest > 1500) Pills.say("Waiting for Shazam\u2026", rest / 1000.0 + 3)
                        Thread.sleep(rest)
                    }
                    val (sig, samples) = EarPrint.signature(EarPrint.even(pcm.copyOfRange(from, n))) ?: continue
                    askedAt = System.currentTimeMillis()
                    asked.addLast(askedAt)
                    val (ans, w) = ask(sig, samples)
                    if (w.endsWith(" 429")) {
                        restUntil = System.currentTimeMillis() + (REST * 1000).toLong()
                        return null to "Shazam is busy, try again later"
                    }
                    if (ans != null) {
                        val got = Named(ans.title, ans.artist, ans.offset, began + from * 1000L / SR, tid, ans.art, ans.album)
                        if (ans.skew <= MAX_SKEW || maybe?.songTid == got.songTid) return got to ""
                        maybe = got
                    }
                    if (w.isNotEmpty()) why = w
                    if (!t.isAlive && n < want) break
                }
            } finally { stop.set(true); t.join(500) }
            return null to if (!loud) "Nothing to hear" else why
        } finally {
            mic?.close()
            busy = false
        }
    }
}
