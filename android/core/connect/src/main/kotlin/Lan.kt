package lyrics.connect

import kotlinx.serialization.json.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

const val PORT = 45261              // the beacons' UDP port, the same on every device (connect.py)
private val MAGIC = "MLC1".toByteArray()
private const val BEACON_MS = 3000L
private const val PING_MS = 4000L
private const val PEER_GONE = 12.0
private const val FRESH = 30.0
/** A caller that has not said who it is by then (s) is let go: any host on the network can call. */
private const val HI_WAIT = 10.0
/** A link pinged on waking answers within this (s), or it is let go and made again. */
private const val WAKE_WAIT = 2.5
/** Callers waiting to say so, at most. */
internal const val STRANGERS = 16
private const val FRAME_MAX = 1 shl 20

fun wall(): Double = System.currentTimeMillis() / 1000.0
fun mono(): Double = System.nanoTime() / 1e9

internal fun jsonBytes(o: JsonObject) = o.toString().toByteArray()
internal fun parse(b: ByteArray?): JsonObject? =
    b?.let { runCatching { Json.parseToJsonElement(it.decodeToString()) as? JsonObject }.getOrNull() }

internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
internal fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

/**
 * The local network, as connect.py's Lan: a sealed beacon on UDP every few
 * seconds, one TCP link per peer (the lower id dials), and frames of
 * `length | seal(json)`. After both hellos every frame names the other
 * side's challenge and counts up, so one recorded on another link, or
 * played again, is dropped.
 *
 * Everything runs on [loop]; the sockets' own threads only read and post.
 */
class Lan(
    private val seal: Sealer,
    val me: String,
    var name: String,
    private val kind: String,
    private val loop: ScheduledExecutorService,
    private val port: Int = PORT,
    private val hints: List<InetSocketAddress> = emptyList(),
    private val got: (String, JsonObject) -> Unit,
    private val changed: () -> Unit,
    /** Where beacons go besides the hints: the network's broadcast address(es). */
    private val broadcasts: () -> List<InetAddress> = { listOf(InetAddress.getByName("255.255.255.255")) },
    /** A Mild Connect beacon under another key (whole datagram, sender, its port), on the loop. */
    private val other: (ByteArray, InetAddress, Int) -> Unit = { _, _, _ -> },
    /** Where a link coming up or going down is told, with why (the app's log). */
    private val said: (String) -> Unit = {},
    private val hiWait: Double = HI_WAIT,
    /** Seconds this device has slept since it started: [mono] stands still then, the other side's clock does not. */
    private val asleep: () -> Double = { 0.0 },
    /** A new link to this device is up, one that took an older one's place included: what went down that one is lost. */
    private val linkedAnew: (String) -> Unit = {},
) {
    /**
     * What goes out on one link, one frame after the other: the other side drops a frame that comes after
     * a later one. Each written by a thread of its own, two sent together could change places, and the
     * song came without its words, or a tapped line's jump never got there.
     */
    class Out(val to: DataOutputStream) {
        internal val waiting = ArrayDeque<ByteArray>()
        internal var busy = false
    }

    class Peer(val d: String) {
        var name = ""
        var kind = ""
        var addr: InetAddress? = null
        var tcp = 0
        var sock: Socket? = null
        var out: Out? = null
        var mine = Sealer.hex(Sealer.random(8))
        var theirs = ""
        var seqOut = 0L
        var seqIn = 0L
        var up = false
        var heard = 0.0                      // by [real]
        var wired = 0.0                      // ...since when it has this socket
        var dialled = -1e9
        val trips = ArrayDeque<Pair<Double, Double>>()
        @Volatile var offset = 0.0           // its wall clock minus ours
    }

    /** Time that runs on while the phone sleeps. */
    private fun real() = mono() + asleep()

    private val tag = seal.derive("lan", 8)
    val peers = ConcurrentHashMap<String, Peer>()
    private val server = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(0)) }
    internal val callAt: Int get() = server.localPort
    /** Callers yet to say who they are, since when. */
    internal val strangers = ConcurrentHashMap<Peer, Double>()
    private var udp: DatagramSocket? = null
    @Volatile private var closed = false
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "connect-lan").apply { isDaemon = true } }
    val udpOk: Boolean

    init {
        udpOk = runCatching {
            udp = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(this@Lan.port))
            }
        }.isSuccess
        io.execute { listenUdp() }
        io.execute { accept() }
        loop.scheduleWithFixedDelay({ beacon(null) }, 0, BEACON_MS, TimeUnit.MILLISECONDS)
        loop.scheduleWithFixedDelay({ pings() }, PING_MS, PING_MS, TimeUnit.MILLISECONDS)
    }

    fun close() {
        closed = true
        // What was just said (a goodbye, the key to move to) goes out first.
        val end = mono() + 0.3
        while (mono() < end && peers.values.any { p -> p.up && p.out?.let { synchronized(it) { it.busy } } == true }) Thread.sleep(2)
        peers.values.forEach { drop(it, quiet = true) }
        peers.clear()
        strangers.keys.forEach { drop(it, quiet = true) }
        runCatching { udp?.close() }
        runCatching { server.close() }
        io.shutdownNow()
    }

    fun linked(): List<String> = peers.values.filter { it.up }.map { it.d }

    // ------------------------------------------------------------ beacons
    private fun beaconBytes(): ByteArray = MAGIC + tag + seal.seal(jsonBytes(buildJsonObject {
        put("d", me); put("p", server.localPort); put("n", name); put("k", kind); put("w", wall())
    }))

    fun beacon(to: InetSocketAddress?) {
        if (closed) return
        val s = udp ?: return
        val data = beaconBytes()
        val targets = if (to != null) listOf(to) else
            runCatching { broadcasts() }.getOrDefault(emptyList()).map { InetSocketAddress(it, PORT) } + hints +
                peers.values.filter { !it.up && it.addr != null }.map { InetSocketAddress(it.addr, PORT) }
        for (t in targets) io.execute { runCatching { s.send(DatagramPacket(data, data.size, t)) } }
    }

    private fun listenUdp() {
        val s = udp ?: return
        val buf = ByteArray(2048)
        while (!closed) {
            val pk = DatagramPacket(buf, buf.size)
            if (runCatching { s.receive(pk) }.isFailure) { if (closed) return else continue }
            val data = pk.data.copyOfRange(pk.offset, pk.offset + pk.length)
            val from = pk.address
            val fromPort = pk.port
            loop.execute { heardBeacon(data, from, fromPort) }
        }
    }

    private fun heardBeacon(data: ByteArray, from: InetAddress, fromPort: Int) {
        if (data.size < 12 || !data.copyOfRange(0, 4).contentEquals(MAGIC)) return
        if (!data.copyOfRange(4, 12).contentEquals(tag)) { runCatching { other(data, from, fromPort) }; return }
        val m = parse(seal.unseal(data.copyOfRange(12, data.size))) ?: return
        val d = m.str("d")?.take(16) ?: return
        if (d == me) return
        val w = m.num("w") ?: return
        if (kotlin.math.abs(wall() - w) > FRESH + 3600) return
        var p = peers[d]
        val new = p == null
        if (p == null) { p = Peer(d); peers[d] = p }
        p.name = m.str("n")?.take(40) ?: p.name
        p.kind = m.str("k")?.take(8) ?: p.kind
        p.addr = from
        p.tcp = m.num("p")?.toInt() ?: 0
        // A beacon is not the link: refreshing `heard` from it kept a dead link "up" (connect.py's note).
        if (new) {
            beacon(InetSocketAddress(from, if (fromPort > 0) fromPort else PORT))
            changed()
        }
        maybeDial(p)
    }

    private fun maybeDial(p: Peer) {
        if (p.sock != null || p.tcp == 0 || me > p.d || p.addr == null) return
        if (mono() - p.dialled < 2.0) return
        p.dialled = mono()
        val addr = InetSocketAddress(p.addr, p.tcp)
        io.execute {
            val s = Socket()
            val ok = runCatching { s.tcpNoDelay = true; s.connect(addr, 4000) }.isSuccess
            loop.execute {
                if (!ok || closed || p.sock != null) { runCatching { s.close() }; return@execute }
                wire(p, s)
                hello(p)
                io.execute { readLoop(p, s) }
            }
        }
    }

    private fun accept() {
        while (!closed) {
            val s = runCatching { server.accept() }.getOrNull() ?: if (closed) return else continue
            runCatching { s.tcpNoDelay = true }
            // Whose it is comes in its hello; until then it is nobody's.
            val holder = Peer("")
            loop.execute {
                if (closed || strangers.size >= STRANGERS) { runCatching { s.close() }; return@execute }
                strangers[holder] = mono()
                wire(holder, s)
                hello(holder)
                io.execute { readLoop(holder, s) }
            }
        }
    }

    private fun wire(p: Peer, s: Socket) {
        p.sock = s
        p.out = Out(DataOutputStream(s.getOutputStream()))
        p.up = false; p.theirs = ""; p.seqIn = 0; p.seqOut = 0
        p.wired = real()
        p.mine = Sealer.hex(Sealer.random(8))
    }

    private fun hello(p: Peer) = frame(p, buildJsonObject {
        put("t", "hi"); put("d", me); put("n", name); put("k", kind); put("ch", p.mine); put("v", 1)
    })

    private fun frame(p: Peer, o: JsonObject) {
        val out = p.out ?: return
        val blob = seal.seal(jsonBytes(o))
        val s = p.sock
        synchronized(out) {
            out.waiting.addLast(blob)
            if (out.busy) return
            out.busy = true
        }
        io.execute {
            while (true) {
                val next = synchronized(out) { out.waiting.removeFirstOrNull().also { if (it == null) out.busy = false } } ?: break
                val e = runCatching { out.to.writeInt(next.size); out.to.write(next); out.to.flush() }.exceptionOrNull() ?: continue
                // Left busy: nothing more goes out on a link that failed.
                loop.execute { if (p.sock === s) drop(p, why = "could not send (${e.message ?: e::class.simpleName})") }
                break
            }
        }
    }

    private fun readLoop(start: Peer, s: Socket) {
        val input = runCatching { DataInputStream(s.getInputStream().buffered()) }.getOrNull() ?: return
        var p = start
        while (!closed) {
            var failed: Throwable? = null
            val blob = runCatching {
                val n = input.readInt()
                if (n !in 0..FRAME_MAX) error("too big")
                ByteArray(n).also { input.readFully(it) }
            }.onFailure { failed = it }.getOrNull()
            if (blob == null) {
                val was = p
                val why = when (val e = failed) {
                    is java.io.EOFException -> "closed by the other side"
                    null -> "closed"
                    else -> "read failed (${e.message ?: e::class.simpleName})"
                }
                loop.execute { if (was.sock === s) drop(was, why = why) }
                return
            }
            val m = parse(seal.unseal(blob))
            if (m == null) {
                val was = p
                loop.execute { if (was.sock === s) drop(was, why = "not one of ours") else runCatching { s.close() } }
                return
            }
            val f = java.util.concurrent.FutureTask { take(p, s, m) }
            loop.execute(f)
            p = runCatching { f.get() }.getOrNull() ?: return
        }
    }

    /** One frame, on the loop. Returns whose link this is now (an incoming one learns it from its hello). */
    private fun take(start: Peer, s: Socket, m: JsonObject): Peer? {
        var p = start
        if (p.sock !== s) return null
        if (m.str("t") == "hi") {
            val d = m.str("d")?.take(16)
            val ch = m.str("ch")
            if (d.isNullOrEmpty() || d == me || ch == null) { runCatching { s.close() }; return null }
            if (p.d.isEmpty()) {
                strangers.remove(p)
                val real = peers.getOrPut(d) { Peer(d) }
                real.sock?.takeIf { it !== s }?.let { old -> real.sock = null; runCatching { old.close() } }
                real.sock = s; real.out = p.out; real.mine = p.mine
                real.seqIn = 0; real.seqOut = 0
                real.theirs = ""; real.wired = p.wired
                if (real.addr == null) real.addr = s.inetAddress
                p = real
            }
            val anew = p.theirs.isEmpty()
            p.theirs = ch.take(32)
            p.name = m.str("n")?.take(40) ?: p.name
            p.kind = m.str("k")?.take(8) ?: p.kind
            val was = p.up
            p.up = true; p.heard = real()
            if (!was) { runCatching { said("link up: ${p.name.ifEmpty { p.d }}") }; changed(); ping(p) }
            if (anew) linkedAnew(p.d)
            return p
        }
        val seq = m.num("s")?.toLong() ?: return p
        if (!p.up || m.str("re") != p.mine || seq <= p.seqIn) return p
        p.seqIn = seq
        p.heard = real()
        when (m.str("t")) {
            "ping" -> send(p.d, buildJsonObject { put("t", "pong"); m["w"]?.let { put("w", it) }; put("x", wall()) })
            "pong" -> {
                val sent = m.num("w"); val x = m.num("x"); val back = wall()
                if (sent != null && x != null && back - sent in 0.0..5.0) {
                    p.trips.addLast((back - sent) to (x - (sent + back) / 2))
                    while (p.trips.size > 8) p.trips.removeFirst()
                    p.offset = p.trips.minBy { it.first }.second
                }
            }
            else -> got(p.d, m)
        }
        return p
    }

    fun send(d: String, o: JsonObject): Boolean {
        val p = peers[d] ?: return false
        if (!p.up) return false
        p.seqOut++
        frame(p, JsonObject(o + mapOf("re" to JsonPrimitive(p.theirs), "s" to JsonPrimitive(p.seqOut))))
        return true
    }

    private fun ping(p: Peer) { send(p.d, buildJsonObject { put("t", "ping"); put("w", wall()) }) }

    private fun pings() {
        if (closed) return
        for ((p, since) in strangers) if (mono() - since > hiWait) drop(p)
        for (p in peers.values.toList()) {
            when {
                // Dialled, and it never said who it is either.
                p.sock != null && !p.up && mono() - p.dialled > hiWait + 4 -> drop(p)
                p.up && real() - p.heard > PEER_GONE -> drop(p, why = "silent ${PEER_GONE.toInt()} s")
                p.up -> ping(p)
                p.sock == null -> maybeDial(p)
            }
        }
    }

    /**
     * The phone woke, or came onto another network. A link the other side has let go of meanwhile (it
     * waits [PEER_GONE] for a word) still looks up from here, and nothing said so for as long as this
     * side's own wait: it is let go now. One that may be alive is asked, and given [WAKE_WAIT] to answer.
     * Those without one are called at once, not when the next beacon is due. On the loop.
     */
    fun wake() {
        if (closed) return
        for (p in peers.values.toList()) {
            p.dialled = -1e9
            val s = p.sock
            when {
                s == null -> {}
                p.up && real() - p.heard > PEER_GONE -> drop(p, why = "asleep since")
                !p.up -> if (real() - p.wired > WAKE_WAIT) drop(p)
                else -> {
                    val asked = real()
                    ping(p)
                    loop.schedule({
                        if (!closed && p.sock === s && p.heard < asked) {
                            drop(p, why = "no answer on waking")
                            maybeDial(p); beacon(null)
                        }
                    }, (WAKE_WAIT * 1000).toLong(), TimeUnit.MILLISECONDS)
                }
            }
            maybeDial(p)
        }
        // More than one: the Wi-Fi drops what is sent in its first moments.
        for (ms in longArrayOf(0, 400, 1200)) loop.schedule({ beacon(null) }, ms, TimeUnit.MILLISECONDS)
    }

    private fun drop(p: Peer, quiet: Boolean = false, why: String = "") {
        val s = p.sock
        strangers.remove(p)
        p.sock = null; p.out = null
        val was = p.up
        if (was && !quiet) runCatching { said("link down: ${p.name.ifEmpty { p.d }}: $why") }
        p.up = false
        p.trips.clear()
        runCatching { s?.close() }
        if (was && !quiet) changed()
    }
}
