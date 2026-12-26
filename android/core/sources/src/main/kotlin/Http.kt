package lyrics.sources

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * The one way out to the network, and the manners that go with it.
 *
 * Ported from `_get` and its neighbours in `aligner/lyric_sources.py`. The
 * behaviour is the part worth keeping exactly: a host that refuses is left
 * alone for as long as it asked ([Hush]) rather than asked again, a per-host
 * limit so a slow provider cannot occupy the whole walk, a longer patience for
 * the host that needs it, and a 404 that means "they do not have it" rather
 * than "they are down".
 */

const val UA = "mild-lyrics/1.0 (+personal lyrics viewer)"
const val TIMEOUT = 8.0

/** A header a provider sets to ask for the patient client (big downloads); never sent. */
const val PATIENT = "X-Mild-Patient"

/**
 * A header a provider sets to be told of a failure instead of having it filed against it: the reply's
 * status is then 0, with the reason under this name. Never sent.
 */
const val QUIET = "X-Mild-Quiet"

/** A 404 is an answer: they do not have this song. Nobody is blamed for it. */
val MISSED = setOf(404)

private const val HOST_CAP_DEFAULT = 4
private val HOST_CAP = mapOf("lyricsplus.prjktla.my.id" to 2)
private val HOST_PATIENCE = mapOf("lyricsplus.prjktla.my.id" to 20.0)

private fun hostOf(url: String): String =
    runCatching { URI(url).host ?: "" }.getOrDefault("")

internal fun patience(url: String): Double = HOST_PATIENCE[hostOf(url)] ?: TIMEOUT

/**
 * What a walk is: whether it is still wanted, and what went wrong in it.
 * A walk also carries a deadline, so a phone on a bad connection is told
 * "nothing" in twenty seconds rather than in minutes.
 *
 * The desktop keeps this in thread-local state because its providers run on a
 * pool. Here it is passed about instead -- the same information, visible in
 * the signatures, and a provider can be tested without a thread to hang it on.
 */
class Walk(
    private val alive: () -> Boolean = { true },
    val faults: MutableMap<String, String> = linkedMapOf(),
) {
    /**
     * Who the walk is asking at the moment, per thread: the sources are asked
     * at once, and a failure has to be filed under the one whose request it
     * was, not under whichever started last.
     */
    private val asking = ThreadLocal<String>()
    val who: String get() = asking.get() ?: ""

    /** When the walk as a whole gives up, in wall-clock ms; 0 for never. */
    @Volatile var deadline = 0L

    /** Whether this walk is for a song not on screen (fetch-ahead): Spicy keeps its reserve from it. */
    @Volatile var background = false

    /** Whether this walk is still wanted. True where nobody said. */
    fun walking(): Boolean {
        if (deadline > 0 && System.currentTimeMillis() > deadline) return false
        return try { alive() } catch (_: Throwable) { true }
    }

    /**
     * What a source did when it answered nothing WITHOUT failing -- "no
     * Spotify match" -- shown beside it, but never counted as a fault, so a
     * true miss can still be kept as one.
     */
    val notes: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()

    /**
     * The faults as they stand, copied under the same lock [blame] takes: a
     * source cut off when the walk settles still files its failure from its
     * own thread, and copying the map unlocked while it did threw
     * ConcurrentModificationException out of the whole walk.
     */
    @Synchronized
    fun faultsNow(): Map<String, String> = LinkedHashMap(faults)

    /** File one failure against whoever is being asked; the FIRST is kept. */
    @Synchronized
    fun blame(why: String, whom: String = "") {
        val name = who.ifEmpty { whom }
        if (name.isNotEmpty()) faults.putIfAbsent(name, why)
    }

    /** Sources not waited for, a better answer being in: whatever their cut-off requests say is no fault. */
    val cut: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Seconds each source took to answer, for the debug overlay and the report (the desktop's TRACE.asked). */
    val took: MutableMap<String, Double> = java.util.concurrent.ConcurrentHashMap()

    /** [fn], with whatever it does to the network filed under [name]. */
    fun <T> asks(name: String, fn: () -> T): T {
        val was = asking.get()
        asking.set(name)
        val t0 = System.nanoTime()
        try {
            return fn()
        } finally {
            if (was == null) {
                asking.remove()
                took[name] = (System.nanoTime() - t0) / 1e9
            } else asking.set(was)
        }
    }
}

/** A whole reply: status, body and the headers a caller may need to read. */
class Reply(val status: Int, val body: ByteArray?, val headers: Map<String, String>) {
    fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
}

/** A way out to the network, so a provider can be tested without one. */
interface Http {
    fun get(url: String, accept: String = "*/*",
            headers: Map<String, String> = emptyMap()): ByteArray?

    /**
     * The full reply, for the one provider that has to read a refusal (Spicy
     * Lyrics says WHY, and how long to wait). Where a test double only knows
     * [get], a body is a 200 and nothing is a 404.
     */
    fun fetch(url: String, headers: Map<String, String> = emptyMap()): Reply? =
        get(url, "application/json", headers)?.let { Reply(200, it, emptyMap()) } ?: Reply(404, null, emptyMap())

    /**
     * A POST and its full reply, whatever the status -- the Spicy Lyrics
     * relay is asked this way. Null when it could not be made at all; a test
     * double that does not know it cannot reach the relay.
     */
    fun post(url: String, body: ByteArray, type: String = "application/json",
             headers: Map<String, String> = emptyMap()): Reply? = null

    /** File a failure against whoever the walk is asking, for one no single request shows. */
    fun blame(why: String) {}

    /** Whether the walk this asks for is still wanted. */
    val wanted: Boolean get() = true
}

/** One short line for what a request did instead of answering. */
internal fun why(e: Throwable, limit: Double): String = when (e) {
    is SocketTimeoutException -> "timed out after ${fmt(limit)}s"
    else -> (e.message ?: e::class.simpleName ?: "failed").trim()
}

private fun fmt(v: Double) = if (v == v.toLong().toDouble()) "${v.toLong()}" else "$v"

/**
 * Hosts that asked to be left alone, and until when -- the desktop's
 * `_host_hush`. A 429 or 503 with Retry-After (or RateLimit-Reset) quiets that
 * host for every source that uses it, for as long as it asked (30 s where it
 * did not say, an hour at most). Asking again through a refusal is how a
 * client earns a ban; LRCLIB hands them out.
 */
object Hush {
    private val until = ConcurrentHashMap<String, Long>()

    fun left(host: String): Double {
        val at = until[host] ?: return 0.0
        val now = System.currentTimeMillis()
        if (at <= now) { until.remove(host); return 0.0 }
        return (at - now) / 1000.0
    }

    fun quiet(host: String, secs: Double) {
        val s = secs.coerceIn(1.0, 3600.0)
        until[host] = System.currentTimeMillis() + (s * 1000).toLong()
    }

    /** Seconds a refusal asked for: Retry-After, else RateLimit-Reset, else [fallback]. */
    fun asked(header: (String) -> String?, fallback: Double = 30.0): Double {
        for (name in listOf("Retry-After", "RateLimit-Reset")) {
            val v = header(name)?.trim()?.toDoubleOrNull()
            if (v != null && v > 0) return minOf(v, 3600.0)
        }
        return fallback
    }
}

/**
 * The shared network: one client (so connections and TLS sessions are reused
 * from one walk to the next) and one set of per-host gates (so the per-host
 * limit holds across walks, not only within one).
 */
object Net {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT.toLong(), TimeUnit.SECONDS)
        .readTimeout(TIMEOUT.toLong(), TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    /** For the slow, large downloads (Apple's script bundle): no total limit. */
    val patient: OkHttpClient = client.newBuilder()
        .readTimeout(16, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    private val gates = ConcurrentHashMap<String, Semaphore>()

    fun gate(url: String): Semaphore {
        val host = hostOf(url)
        return gates.computeIfAbsent(host) { Semaphore(HOST_CAP[host] ?: HOST_CAP_DEFAULT) }
    }
}

class OkHttp(private val walk: Walk, client: OkHttpClient? = null) : Http {

    private val client = client ?: Net.client

    private fun clientFor(url: String, headers: Map<String, String>): OkHttpClient {
        if (PATIENT in headers) return Net.patient
        val wait = patience(url)
        if (wait == TIMEOUT) return client
        return client.newBuilder()
            .readTimeout(wait.toLong(), TimeUnit.SECONDS)
            .writeTimeout(wait.toLong(), TimeUnit.SECONDS)
            .build()
    }

    override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
        val r = exchange(url, accept, headers) ?: return null
        if (r.status == 200) return r.body
        if (r.status !in MISSED) walk.blame("HTTP ${r.status}")
        return null
    }

    override fun fetch(url: String, headers: Map<String, String>): Reply? =
        exchange(url, "application/json", headers)

    override fun post(url: String, body: ByteArray, type: String, headers: Map<String, String>): Reply? =
        exchange(url, headers["Accept"] ?: "application/json", headers, body to type)

    override fun blame(why: String) = walk.blame(why)
    override val wanted: Boolean get() = walk.walking()

    /** One request, gated and hushed. Null when it could not be made at all. */
    private fun exchange(url: String, accept: String, headers: Map<String, String>,
                         send: Pair<ByteArray, String>? = null): Reply? {
        if (!walk.walking()) return null
        val host = hostOf(url)
        fun failed(why: String): Reply? {
            if (QUIET in headers) return Reply(0, null, mapOf(QUIET to why))
            walk.blame(why)
            return null
        }
        Hush.left(host).takeIf { it > 0 }?.let { return failed("$host asked to wait; ${it.toInt()}s left") }
        val g = Net.gate(url)
        g.acquire()
        try {
            if (!walk.walking()) return null
            // Checked again once through the gate: a sibling request may have
            // been refused while this one waited its turn.
            Hush.left(host).takeIf { it > 0 }?.let { return failed("$host asked to wait; ${it.toInt()}s left") }
            val req = Request.Builder().url(url)
                .header("User-Agent", UA)
                .header("Accept", accept)
                .apply { headers.forEach { (k, v) -> if (k != PATIENT && k != QUIET) header(k, v) } }
                .apply {
                    if (send != null) post(send.first.toRequestBody(send.second.toMediaTypeOrNull()))
                }
                .build()
            return clientFor(url, headers).newCall(req).execute().use { r ->
                if (r.code == 429 || r.code == 503) Hush.quiet(host, Hush.asked({ r.header(it) }))
                val body = if (r.code == 200 || r.code >= 400) runCatching { r.body?.bytes() }.getOrNull() else null
                Reply(r.code, body, r.headers.toMultimap().mapValues { it.value.firstOrNull().orEmpty() })
            }
        } catch (e: Throwable) {
            // Cut off because the walk was dropped: nobody's fault.
            if (QUIET in headers && !walk.walking()) return null
            return failed(why(e, patience(url)))
        } finally {
            g.release()
        }
    }
}

/** A query string, dropping everything empty -- as `_qs` does. */
fun qs(vararg pairs: Pair<String, Any?>): String = pairs.mapNotNull { (k, v) ->
    val s = when (v) {
        null -> null
        is Number -> if (v.toDouble() == 0.0) null else v.toString()
        else -> v.toString().ifEmpty { null }
    }
    s?.let {
        java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(it, "UTF-8")
    }
}.joinToString("&")
