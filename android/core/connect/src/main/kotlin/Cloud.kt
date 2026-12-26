package lyrics.connect

import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

const val WORKER = "https://raspy-snowflake-c23c.gcoolltm.workers.dev"
private const val CLOUD_MAX = 48 * 1024
private const val BUDGET = 50
private const val FRESH_MS = 30_000.0
private val BACK_OFF = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000)
/** The link gave up (started before the Wi-Fi was up, say): tried again this much later. */
private const val AGAIN_MS = 5 * 60_000L
/** A link up this long starts the back-off over when it drops: one that greets and drops at once does not. */
internal const val STEADY = 60.0
/** Asleep this long (s), the link is made again rather than asked: the network was cut off meanwhile. */
private const val SLEPT = 30.0
/** A link asked on waking answers within this (s), or it is made again. */
private const val WAKE_WAIT = 2.5
/** A link that has not greeted by then (s) never will: the network went while it was being made. */
private const val GREET_WAIT = 20.0

/**
 * The Worker's Connect room, as connect.py's Cloud: every peer's message goes
 * to every other; used for the peers the local network does not reach. A
 * message carries the room's time (`rt`) and the sender's wall clock (`w`),
 * so a receiver knows how fresh it is and what the sender's times mean here.
 */
class Cloud(
    private val seal: Sealer,
    private val me: String,
    private val loop: ScheduledExecutorService,
    private val http: OkHttpClient,
    base: String = WORKER,
    private val got: (String, JsonObject) -> Unit,
    private val changed: () -> Unit,
    private val ready: () -> Unit,
    private val backOff: LongArray = BACK_OFF,
    private val againMs: Long = AGAIN_MS,
    /** Seconds this device has slept since it started ([mono] stands still then). */
    private val asleep: () -> Double = { 0.0 },
) {
    private val url = base.trimEnd('/').replaceFirst("http", "ws") + "/connect/${seal.room}?d=$me"
    @Volatile var up = false; private set
    @Volatile var why = ""; private set
    @Volatile var offset = 0.0; private set      // the room's clock minus ours, seconds
    private var ws: WebSocket? = null
    private var closed = false
    private var tries = 0
    private var everUp = false
    private var upAt = 0.0
    private var openedAt = 0.0
    private var openedSlept = 0.0
    private var wordAt = 0.0            // mono of the last word on this link
    private var wordSlept = 0.0         // ...and [asleep] then
    private var later: java.util.concurrent.ScheduledFuture<*>? = null
    private val asked = ArrayDeque<Double>()
    private val trips = ArrayDeque<Pair<Double, Double>>()
    private val seen = LinkedHashSet<String>()
    private val out = ArrayDeque<Double>()
    val heard = HashMap<String, Double>()

    init { loop.execute { open() } }

    fun close() = loop.execute {
        closed = true
        later?.cancel(false)
        ws?.close(1000, "bye")
        ws = null
        up = false
    }

    private fun open() {
        if (closed) return
        later?.cancel(false)
        val req = Request.Builder().url(url).build()
        val mine = arrayOfNulls<WebSocket>(1)
        mine[0] = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) = loop.execute { if (ws === webSocket) { word(); text(text) } }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val b = bytes.toByteArray()
                loop.execute { if (ws === webSocket) { word(); blob(b) } }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = loop.execute {
                if (ws === webSocket) dropped(response?.let { "${it.code} ${it.message}" } ?: (t.message ?: "no answer"), response?.code)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = loop.execute {
                if (ws === webSocket) dropped(reason.ifEmpty { "closed" }, if (code == 4029) 4029 else null)
            }
        })
        ws = mine[0]
        openedAt = mono(); openedSlept = asleep(); wordSlept = openedSlept
        val w = ws
        loop.schedule({ if (!closed && ws === w && !up) { w?.cancel(); dropped("no answer", null) } },
                      (GREET_WAIT * 1000).toLong(), TimeUnit.MILLISECONDS)
    }

    private fun word() { wordAt = mono(); wordSlept = asleep() }

    private fun again() {
        val old = ws
        ws = null; up = false; tries = 0
        old?.cancel()
        open()
    }

    /**
     * The phone woke, or ([moved]) came onto another network. A wait between tries runs on a clock that
     * stands still in sleep, so it could have minutes to go: tried now. A link that looks up may have
     * been cut off long ago, which its own pings find out only after most of a minute. On the loop.
     */
    fun wake(moved: Boolean = false) {
        if (closed) return
        val w = ws
        when {
            w == null -> again()
            !up -> if (mono() - openedAt > WAKE_WAIT || asleep() - openedSlept > 1) again()
            moved || asleep() - wordSlept > SLEPT -> again()
            else -> {
                val at = mono()
                timeRoom()
                loop.schedule({ if (!closed && ws === w && wordAt < at) again() }, (WAKE_WAIT * 1000).toLong(), TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun dropped(reason: String, code: Int?) {
        ws = null
        if (up && mono() - upAt > STEADY) tries = 0
        up = false
        why = when (code) {
            404 -> "the server has no Connect yet"
            4029 -> "the server closed it for sending too much"
            else -> reason
        }
        changed()
        if (closed) return
        val wait = if (code == 4029 || code == 404 || (!everUp && tries >= 3)) againMs.also { tries = 0 }
                   else backOff[minOf(tries, backOff.size - 1)].also { tries++ }
        later?.cancel(false)
        later = loop.schedule({ if (!closed && ws == null) open() }, wait, TimeUnit.MILLISECONDS)
    }

    private fun text(t: String) {
        val m = runCatching { Json.parseToJsonElement(t) as? JsonObject }.getOrNull() ?: return
        when (m.str("t")) {
            "you" -> {
                val now = m.num("now") ?: return
                up = true; everUp = true; upAt = mono(); why = ""
                offset = now / 1000 - wall()
                asked.clear(); trips.clear()
                for (i in 0 until 3) loop.schedule({ timeRoom() }, 400L * i, TimeUnit.MILLISECONDS)
                m.num("n")?.let { }
                changed()
                ready()
            }
            "now" -> {
                val now = m.num("now") ?: return
                val sent = asked.removeFirstOrNull() ?: return
                val back = wall()
                trips.addLast((back - sent) to (now / 1000 - (sent + back) / 2))
                while (trips.size > 8) trips.removeFirst()
                offset = trips.minBy { it.first }.second
            }
            "n" -> changed()
        }
    }

    private fun timeRoom() {
        val w = ws ?: return
        if (!up) return
        asked.addLast(wall())
        w.send("t")
    }

    /** Sent sealed to everyone in the room; the receivers pick out what is theirs by `to`. */
    fun send(o: JsonObject): Boolean {
        val w = ws ?: return false
        if (!up) return false
        val now = mono()
        while (out.isNotEmpty() && now - out.first() > 60) out.removeFirst()
        val t = o.str("t")
        if (out.size >= BUDGET && t !in setOf("hand", "take", "cmd")) return false
        // One plain byte first: 1, a state the room keeps for whoever joins next; 0, passed on once.
        val blob = byteArrayOf(if (t == "st") 1 else 0) + seal.seal(jsonBytes(JsonObject(o + mapOf(
            "d" to JsonPrimitive(me), "rt" to JsonPrimitive(Math.round((wall() + offset) * 1000))))))
        if (blob.size > CLOUD_MAX) return false
        if (!w.send(blob.toByteString())) return false
        out.addLast(now)
        return true
    }

    private fun blob(raw: ByteArray) {
        if (raw.size < 33) return
        val b = raw.copyOfRange(1, raw.size)        // the room's keep-or-pass byte
        val nonce = Sealer.hex(b.copyOfRange(0, 16))
        if (nonce in seen) return
        val m = parse(seal.unseal(b)) ?: return
        val d = m.str("d")?.take(16) ?: return
        if (d == me) return
        val rt = m.num("rt")
        if (rt == null || kotlin.math.abs((wall() + offset) * 1000 - rt) > FRESH_MS) {
            if (m.str("t") != "st") return       // a kept state handed to a joiner may be old: still the state
        }
        seen.add(nonce)
        if (seen.size > 256) seen.remove(seen.first())
        heard[d] = mono()
        val w = m.num("w")
        val withOff = if (w != null && rt != null)
            JsonObject(m + ("_off" to JsonPrimitive(w - (rt / 1000 - offset)))) else m
        got(d, withOff)
    }
}
