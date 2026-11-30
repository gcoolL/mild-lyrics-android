package lyrics.connect

import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.Inflater

const val ROWS = 30
private const val TICK_MS = 250L
private const val KEEP_ALIVE = 25.0
private const val SEND_GAP = 0.4
private const val JUMP = 0.2
/** How far the place the others carry forward may stray from ours before it is sent again. */
private const val DRIFT = 0.08
private const val HAND_WAIT = 20.0
/** A hand-off neither answered nor followed by a state by then: played on here (`HAND_SURE`). */
private const val HAND_SURE = 15.0
/** The device that plays, silent this long (KEEP_ALIVE missed twice): gone (`STALE`). */
private const val STALE = 70.0
/** Playing here while the device said to play has been paused this long: ours (`IDLE_TAKE`). */
private const val IDLE_TAKE = 4.0

/** A song as it goes between devices (connect.py's song_row). */
data class Row(
    val title: String, val artist: String, val album: String = "", val length: Double = 0.0,
    val yt: String = "", val sp: String = "", val isrc: String = "", val art: String = "",
    /** A file only the sender has, served on the local network. */
    val url: String = "",
) {
    fun json() = buildJsonObject {
        put("t", title.take(120)); put("a", artist.take(120)); put("l", album.take(120))
        put("len", Math.round(length * 10) / 10.0)
        if (yt.isNotEmpty()) put("yt", yt)
        if (sp.isNotEmpty()) put("sp", sp)
        if (isrc.isNotEmpty()) put("isrc", isrc)
        if (art.startsWith("https://") && art.length <= 300) put("art", art)
        if (url.isNotEmpty()) put("url", url)
    }

    companion object {
        fun of(o: JsonObject) = Row(
            o.str("t").orEmpty().take(200), o.str("a").orEmpty().take(200), o.str("l").orEmpty().take(200),
            o.num("len") ?: 0.0, o.str("yt").orEmpty().take(20), o.str("sp").orEmpty().take(30),
            o.str("isrc").orEmpty().take(16), o.str("art").orEmpty().takeIf { it.startsWith("https://") }.orEmpty(),
            o.str("url").orEmpty().takeIf { it.startsWith("http://") }.orEmpty())
    }
}

/** What this device's own player is doing, pushed by the app from its main thread. */
data class Now(
    /** The song, when the own player is the one followed and has one; null otherwise. */
    val row: Row?,
    val key: String = "",
    val playing: Boolean = false,
    val pos: Double = 0.0,
    val length: Double = 0.0,
    val volume: Double? = null,
    val upNext: List<Row> = emptyList(),
    val queueKey: String = "",
    /** The lyrics this device shows for the song: a key that changes with them, and how to write them as TTML. */
    val lyricsKey: String = "",
    val ttml: (() -> String)? = null,
    val lyricsSource: String = "",
    /** The document's own fields besides its lines (source, writers, maker), which TTML does not carry. */
    val lyricsMeta: (() -> JsonObject)? = null,
    /** Our wall clock when [pos] was read: the state is sent later, from another thread. */
    val at: Double = wall(),
)

/** What the session asks of this device's player; the app runs each on its main thread. */
interface Hands {
    fun toggle()
    fun play(on: Boolean)
    fun next()
    fun previous()
    fun seek(to: Double)
    fun volume(v: Double)
    /** Row [i] of the queue that was last sent plays now. */
    fun jump(i: Int)
    fun playRows(rows: List<Row>, pos: Double, playing: Boolean)
    fun pause()
    fun toast(text: String)
}

data class Device(val d: String, val name: String, val kind: String, val here: Boolean,
                  val online: Boolean, val active: Boolean, val via: String = "")

/** The device that plays, as heard. [at] is our wall clock for [pos]. */
data class Playing(
    val d: String, val device: String, val key: String, val title: String, val artist: String,
    val album: String, val art: String, val length: Double, val pos: Double, val at: Double,
    val playing: Boolean, val volume: Double?, val queue: List<Row>, val queueKey: String,
    /** Its Spotify id, when the device knows one: the exact version, for lyrics asked for here. */
    val spotify: String = "",
) {
    fun position(now: Double = wall()) =
        (if (playing) pos + maxOf(0.0, now - at) else pos).let { if (length > 0) minOf(it, length) else it }
}

/** The key, this device's id and name, and the devices seen: kept by the app. */
interface Keep {
    var key: ByteArray?
    val me: String
    var name: String
    var on: Boolean
    var cloud: Boolean
    var known: Map<String, Pair<String, String>>     // id -> (name, kind)
}

/**
 * One player across the paired devices, as connect.py's Connect: the device
 * whose own player started last plays, the others show and steer it, and any
 * of them can move the playing to itself or another.
 */
class Session(
    private val keep: Keep,
    private val hands: Hands,
    private val http: OkHttpClient,
    private val kind: String = "phone",
    private val broadcasts: () -> List<InetAddress> = { listOf(InetAddress.getByName("255.255.255.255")) },
    private val serve: (Row) -> String? = { null },
    var base: String = WORKER,
    var port: Int = PORT,
    var hints: List<InetSocketAddress> = emptyList(),
) {
    // Work handed in after close() (a socket's last failure, a late reply) is
    // dropped: the default policy threw it on the caller's thread -- OkHttp's
    // dispatcher -- and that closed the app.
    private val loop: ScheduledExecutorService =
        java.util.concurrent.ScheduledThreadPoolExecutor(1, { r -> Thread(r, "connect").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())
    private var lan: Lan? = null
    private var cloud: Cloud? = null
    private var ticking: java.util.concurrent.ScheduledFuture<*>? = null
    private val devices = HashMap<String, MutableMap<String, Any>>()
    @Volatile var active = ""; private set

    /**
     * Not following the device that plays: this one stays paired and
     * connected (seen, and able to hand the playing over) but shows and
     * steers only its own players, and playing here does not stop the other.
     * Ends when the reader follows again, or moves the playing by hand.
     */
    @Volatile var detached = false; private set
    /** Told when [detached] changes, to keep it across restarts. */
    var onDetached: (Boolean) -> Unit = {}

    /** Stop following (true) or follow again (false) the device that plays. */
    fun detach(on: Boolean) = loop.execute { setDetached(on) }

    private fun setDetached(on: Boolean) {
        if (detached == on) return
        detached = on
        onDetached(on)
        // Following again: the playing device's next state is shown at once.
        if (!on) { wasPlaying = now.row != null && now.playing }
        changed()
    }

    /**
     * Follow the device that plays again, from a stand-alone stretch: this
     * phone's own song pauses (one player, as a stand-down), so it neither
     * plays under the other's nor claims the playing back once the other has
     * been paused [IDLE_TAKE].
     */
    fun follow() = loop.execute {
        if (!detached) return@execute
        setDetached(false)
        if (now.row != null && now.playing) { hands.pause(); wasPlaying = true }
    }

    /** This device's own player has a song (what a tap on another device would hand it). */
    val hasOwn get() = now.row != null

    /** At start, as last kept. */
    fun restoreDetached(on: Boolean) { detached = on }
    private var since = 0.0
    private var state: JsonObject? = null
    private var stateMono = 0.0
    private var queueRows: List<Row> = emptyList()
    private var queueKey = ""
    @Volatile var lyrics: Pair<String, String>? = null; private set   // (song key, TTML) from the playing device
    @Volatile var lyricsSource = ""; private set
    @Volatile var lyricsMeta: JsonObject = JsonObject(emptyMap()); private set
    @Volatile private var now = Now(null)
    private var wasPlaying = false
    private var activeSeen = ""
    private var idleAt = -1.0          // mono since the device that plays has said it is paused, or -1
    private var sent: JsonObject? = null
    private var sentAt = -1e9
    private var lkSent = ""
    private var qkSent = ""
    private var hand: Triple<Double, Boolean, Double>? = null    // (pos, playing, mono)
    private var handing: Triple<String, String, Double>? = null  // (device, hand id, mono) we handed to, unanswered
    private var activeHeard = 0.0                                 // mono of the active peer's last state
    private val seenCmd = LinkedHashSet<String>()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    @Volatile var version = 0; private set

    fun listen(l: () -> Unit) { listeners.add(l) }
    private fun changed() { version++; listeners.forEach { runCatching { it() } } }

    val me get() = keep.me
    val on get() = lan != null
    val paired get() = keep.key != null

    // ------------------------------------------------------------ the key
    fun code(): String? = keep.key?.let { Code.of(it) }

    fun newKey(): String {
        stop()
        keep.key = Code.fresh(); keep.known = emptyMap(); keep.on = true
        start()
        return code()!!
    }

    /**
     * Join the devices that hold [text]'s key. The devices paired here so far
     * are told to come along (`key`, sealed with the old key), so pairing a
     * new device joins everyone into one group instead of trading one for the
     * other.
     */
    fun useCode(text: String): Boolean {
        val k = Code.read(text) ?: return false
        val moving = keep.key?.contentEquals(k) == false
        stop(moveTo = if (moving) k else null)
        keep.key = k; keep.on = true
        start()
        return true
    }

    /** The others moved to a new key: follow them, off the loop (stop waits on it). */
    private fun moveTo(d: String, z: String) {
        val k = runCatching { z.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }.getOrNull() ?: return
        if (k.size != 32 || keep.key?.contentEquals(k) == true) return
        val who = nameOf(d)
        Thread {
            stop(keepOn = true)
            keep.key = k; keep.on = true
            start()
            hands.toast("Joined the devices $who was paired with")
        }.start()
    }

    /**
     * Drop a paired device that is not seen right now from the list (a phone
     * reinstalled under a new id leaves its old one behind). One that is still
     * around comes back the next time it is heard.
     */
    fun forgetDevice(d: String) = loop.execute {
        if (d == keep.me || (devices[d]?.get("via") as? String).orEmpty().isNotEmpty()) return@execute
        keep.known = keep.known - d
        devices.remove(d)
        changed()
    }

    fun forget() {
        stop()
        keep.key = null; keep.on = false; keep.known = emptyMap()
        changed()
    }

    // ------------------------------------------------------------ on and off
    fun start() = loop.execute { startNow() }

    private fun startNow() {
        val key = keep.key ?: return
        if (lan != null) return
        keep.on = true
        val s = Sealer(key)
        lan = runCatching {
            Lan(s, keep.me, keep.name, kind, loop, port, hints,
                got = { d, m -> heard(d, m, "lan") }, changed = { peersChanged() }, broadcasts = broadcasts)
        }.getOrNull()
        if (lan == null) { changed(); return }
        if (keep.cloud) cloud = Cloud(s, keep.me, loop, http, base,
            got = { d, m -> heard(d, m, "cloud") }, changed = { peersChanged() },
            ready = { loop.schedule({ helloCloud() }, 300, TimeUnit.MILLISECONDS) })
        ticking = loop.scheduleWithFixedDelay({ runCatching { tick() } }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS)
        changed()
    }

    /** Disconnect; the key stays, so starting again joins the same devices. */
    fun stop(keepOn: Boolean = false, moveTo: ByteArray? = null) {
        val f = java.util.concurrent.FutureTask {
            if (moveTo != null && (lan != null || cloud != null))
                broadcast(buildJsonObject { put("t", "key"); put("z", Sealer.hex(moveTo)) })
            if (lan != null || cloud != null) broadcast(buildJsonObject { put("t", "bye") })
            ticking?.cancel(false); ticking = null
            lan?.close(); cloud?.close()
            lan = null; cloud = null
            leaveRemote()
            devices.clear()
            if (active != keep.me) active = ""
            if (!keepOn) keep.on = false
            changed()
        }
        loop.execute(f)
        runCatching { f.get(3, TimeUnit.SECONDS) }
    }

    fun setCloud(on: Boolean) { keep.cloud = on; if (this.on) { stop(true); start() } }
    fun rename(name: String) { keep.name = name.trim().ifEmpty { keep.name }.take(40); if (on) { stop(true); start() } }

    fun close() { stop(keepOn = true); loop.shutdown() }

    // ------------------------------------------------------------ what the app reads
    fun said(): String = when {
        keep.key == null -> "not paired"
        lan == null -> "disconnected"
        else -> {
            val n = devices.values.count { (it["via"] as? String).orEmpty().isNotEmpty() }
            if (n > 0) "$n device${if (n != 1) "s" else ""}" +
                (if (active.isNotEmpty() && active != keep.me)
                    (if (detached) " · not following ${nameOf(active)}" else " · playing on ${nameOf(active)}") else "")
            else cloud?.why?.takeIf { it.isNotEmpty() }?.let { "looking on this network · $it" }
                ?: "looking for your devices…"
        }
    }

    fun nameOf(d: String): String = if (d == keep.me) keep.name else
        (devices[d]?.get("name") as? String)?.takeIf { it.isNotEmpty() } ?: keep.known[d]?.first ?: "another device"

    fun deviceList(): List<Device> {
        val out = mutableListOf(Device(keep.me, keep.name, kind, true, true, active == keep.me))
        for ((d, nk) in keep.known.entries.sortedBy { it.value.first }) {
            val live = devices[d]
            val via = (live?.get("via") as? String).orEmpty()
            out += Device(d, (live?.get("name") as? String)?.takeIf { it.isNotEmpty() } ?: nk.first.ifEmpty { "a device" },
                (live?.get("kind") as? String)?.takeIf { it.isNotEmpty() } ?: nk.second, false,
                via.isNotEmpty(), active == d, via)
        }
        return out
    }

    /** The other device that plays, while one does and is reachable. */
    fun playing(): Playing? {
        if (detached) return null
        val st = state ?: return null
        val a = active
        if (a.isEmpty() || a == keep.me || lan == null) return null
        if ((devices[a]?.get("via") as? String).isNullOrEmpty()) return null
        val off = st.num("_off") ?: 0.0
        return Playing(a, nameOf(a), st.str("k").orEmpty(), st.str("title").orEmpty(), st.str("artist").orEmpty(),
            st.str("album").orEmpty(), st.str("art").orEmpty(), st.num("len") ?: 0.0, st.num("pos") ?: 0.0,
            (st.num("at") ?: wall()) - off, st.bool("playing") == true, st.num("vol"), queueRows, queueKey,
            st.str("sp")?.takeIf { Regex("[A-Za-z0-9]{22}").matches(it) && !Regex("[0-9a-f]{22}").matches(it) }.orEmpty())
    }

    /** This device's own player, as it is now (from the app's poll, main thread). */
    fun update(n: Now) { now = n }

    // ------------------------------------------------------------ peers
    private fun peersChanged() {
        val l = lan
        val linked = l?.linked()?.toSet() ?: emptySet()
        l?.peers?.values?.filter { it.up }?.forEach { p ->
            if (devices[p.d]?.get("via") != "lan" && active == keep.me) { sent = null; lkSent = ""; qkSent = "" }
            saw(p.d, p.name, p.kind, "lan", p.offset)
        }
        for ((d, info) in devices) {
            if (info["via"] == "lan" && d !in linked) {
                val cloudSeen = cloud?.let { mono() - (it.heard[d] ?: -1e9) < 90 } == true
                info["via"] = if (cloudSeen) "cloud" else ""
                if (info["via"] == "" && d == active) activeGone(d)
            }
        }
        changed()
    }

    private fun saw(d: String, name: String, kind: String, via: String, off: Double?) {
        val info = devices.getOrPut(d) { HashMap() }
        if (via == "lan" || info["via"] != "lan") info["via"] = via
        if (name.isNotEmpty()) info["name"] = name
        if (kind.isNotEmpty()) info["kind"] = kind
        if (off != null && (via == "lan" || info["via"] == via)) info["off"] = off
        val k = keep.known[d]
        if (k == null || (name.isNotEmpty() && k.first != name)) {
            keep.known = keep.known + (d to ((name.ifEmpty { k?.first.orEmpty() }) to kind.ifEmpty { k?.second.orEmpty() }))
        }
    }

    private fun helloCloud() {
        cloud?.send(buildJsonObject { put("t", "hi"); put("n", keep.name); put("k", kind); put("w", wall()) })
    }

    private fun via(d: String): String {
        if (lan?.linked()?.contains(d) == true) return "lan"
        // Not on the network this moment (a Wi-Fi link drops now and then): every device of ours is in
        // the Worker's room too, so a message for it goes there rather than nowhere.
        return if (cloud?.up == true) "cloud" else ""
    }

    private fun send(d: String, o: JsonObject): Boolean {
        val m = JsonObject(o + mapOf("to" to JsonPrimitive(d), "w" to JsonPrimitive(wall())))
        return when (via(d)) {
            "lan" -> lan!!.send(d, m)
            "cloud" -> cloud!!.send(m)
            else -> false
        }
    }

    private fun broadcast(o: JsonObject) {
        val m = JsonObject(o + ("w" to JsonPrimitive(wall())))
        var far = false
        for (d in devices.keys.toList()) when (via(d)) {
            "lan" -> lan!!.send(d, m)
            "cloud" -> far = true
        }
        if (far) cloud?.send(m)
    }

    // ------------------------------------------------------------ hearing
    private fun heard(d: String, m0: JsonObject, via: String) {
        var m = m0
        val to = m.str("to")
        if (to != null && to != keep.me) return
        val t = m.str("t")
        var off = m.num("_off")
        if (via == "lan") off = lan?.peers?.get(d)?.offset
        when (t) {
            "hi" -> saw(d, m.str("n").orEmpty(), m.str("k").orEmpty(), via, off)
            "st" -> saw(d, m.str("n").orEmpty(), "", via, off)
            else -> saw(d, "", "", via, off)
        }
        when (t) {
            "hi" -> {
                if (via == "cloud" && m["re"] == null) cloud?.send(buildJsonObject {
                    put("t", "hi"); put("n", keep.name); put("k", kind); put("re", 1); put("w", wall()) })
                if (active == keep.me) { sent = null; lkSent = ""; qkSent = "" }
                changed()
            }
            "bye" -> {
                devices[d]?.let { if (it["via"] == via) it["via"] = "" }
                if (d == active) activeGone(d)
                changed()
            }
            "st" -> theirState(d, m)
            "lyr" -> if (d == active) {
                val k = m.str("k").orEmpty()
                lyrics = k to (m.str("z")?.let { unpack(it) } ?: "")
                lyricsSource = m.str("src").orEmpty()
                lyricsMeta = (m["meta"] as? JsonObject) ?: JsonObject(emptyMap())
                changed()
            }
            "que" -> if (d == active) {
                queueRows = (m["rows"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(Row::of) }?.take(ROWS) ?: emptyList()
                queueKey = m.str("k").orEmpty()
                changed()
            }
            "cmd" -> command(m)
            "hand" -> {
                m.str("n")?.let { n -> send(d, buildJsonObject { put("t", "got"); put("n", n) }) }   // at once
                handed(d, m)
            }
            "got" -> handing?.let { h ->
                if (h.first == d && h.second == m.str("n")) { handing = null; activeHeard = mono() }
            }
            "take" -> if (active == keep.me) handToNow(m.str("x") ?: d)
            "key" -> m.str("z")?.let { moveTo(d, it) }
        }
    }

    private fun theirState(d: String, m: JsonObject) {
        val since = m.num("since") ?: return
        val off = (devices[d]?.get("off") as? Double) ?: 0.0
        val sinceHere = since - off
        if (active == keep.me && sinceHere < this.since) { sent = null; return }
        if (active == keep.me) standDown()
        active = d
        activeHeard = mono()
        if (handing?.first == d) handing = null     // it plays: landed (an older build sends no "got")
        this.since = sinceHere
        val old = state
        state = JsonObject(m + ("_off" to JsonPrimitive(off)))
        stateMono = mono()
        if (old?.str("k") != m.str("k") && lyrics?.first != m.str("k")) lyrics = null
        changed()
    }

    private fun activeGone(d: String) {
        if (active == d) { active = ""; leaveRemote() }
    }

    private fun leaveRemote() { state = null; lyrics = null; queueRows = emptyList(); queueKey = "" }

    // ------------------------------------------------------------ the remote, from here
    /** PlayPause / next / previous / seek / volume / jump, sent to the device that plays. */
    fun command(c: String, x: Double? = null, k: String? = null) = loop.execute {
        val a = active
        if (a.isEmpty() || a == keep.me) return@execute
        send(a, buildJsonObject {
            put("t", "cmd"); put("c", c); put("n", Sealer.hex(Sealer.random(6)))
            if (x != null) put("x", x)
            if (k != null) put("k", k)
        })
        // Shown at once as a guess; the device's next state puts it right.
        val st = state
        if (st != null && c == "toggle") {
            val p = playing()
            if (p != null) state = JsonObject(st + mapOf("playing" to JsonPrimitive(!p.playing),
                "pos" to JsonPrimitive(p.position()), "at" to JsonPrimitive(wall() + (st.num("_off") ?: 0.0))))
            changed()
        } else if (st != null && c == "vol" && x != null) {
            state = JsonObject(st + mapOf("vol" to JsonPrimitive(x)))
            changed()
        } else if (st != null && c == "seek" && x != null) {
            state = JsonObject(st + mapOf("pos" to JsonPrimitive(x), "at" to JsonPrimitive(wall() + (st.num("_off") ?: 0.0))))
            changed()
        }
    }

    /** Play these on the device that plays (a song picked here while it plays there). */
    fun playThere(rows: List<Row>) = loop.execute {
        val a = active
        if (a.isEmpty() || a == keep.me) return@execute
        send(a, buildJsonObject {
            put("t", "cmd"); put("c", "rows"); put("n", Sealer.hex(Sealer.random(6)))
            put("rows", JsonArray(rows.take(ROWS + 1).map { withUrl(it).json() }))
        })
    }

    // ------------------------------------------------------------ playing here
    private fun tick() {
        val n = now
        hand?.let { handWait(n, it) }
        handing?.let { handCheck(it) }
        if (active.isNotEmpty() && active != keep.me && handing == null && mono() - activeHeard > STALE) {
            activeGone(active)
            changed()
        }
        val playingHere = n.row != null && n.playing
        if (active != activeSeen) { activeSeen = active; idleAt = -1.0 }
        if (active.isEmpty() || active == keep.me || state?.bool("playing") == true) idleAt = -1.0
        else if (idleAt < 0) idleAt = mono()
        if (playingHere && active != keep.me && !detached && (!wasPlaying || otherIdle())) claim()
        wasPlaying = playingHere
        if (active != keep.me) return
        if (devices.values.none { (it["via"] as? String).orEmpty().isNotEmpty() }) return
        val row = n.row ?: return
        val st = myState(n, row)
        val t = mono()
        val last = sent
        var change = last == null || listOf("k", "playing", "vol", "lk", "qk", "since", "title").any { st[it] != last[it] }
        if (!change && last != null) {
            val lp = last.num("pos")!!; val pos = st.num("pos")!!
            change = if (n.playing) kotlin.math.abs(lp + (st.num("at")!! - last.num("at")!!) - pos) > DRIFT
                     else kotlin.math.abs(pos - lp) > JUMP
        }
        // Again every KEEP_ALIVE on every route: the others let a silent player go after STALE.
        if ((change && t - sentAt >= SEND_GAP) || t - sentAt > KEEP_ALIVE) {
            broadcast(st)
            sent = st; sentAt = t
        }
        if (n.lyricsKey.isNotEmpty() && n.lyricsKey != lkSent) {
            lkSent = n.lyricsKey
            val ttml = runCatching { n.ttml?.invoke() }.getOrNull().orEmpty()
            val meta = runCatching { n.lyricsMeta?.invoke() }.getOrNull()
            broadcast(buildJsonObject {
                put("t", "lyr"); put("k", n.key); put("z", pack(ttml)); put("src", n.lyricsSource)
                if (meta != null) put("meta", meta)
            })
        }
        if (n.queueKey != qkSent) {
            qkSent = n.queueKey
            broadcast(buildJsonObject {
                put("t", "que"); put("k", n.queueKey)
                put("rows", JsonArray(n.upNext.take(ROWS).map { withUrl(it).json() }))
            })
        }
    }

    private fun withUrl(r: Row): Row =
        if (r.url.isEmpty() && r.isrc.isEmpty() && r.yt.isEmpty()) serve(r)?.let { r.copy(url = it) } ?: r else r

    private fun myState(n: Now, row: Row) = buildJsonObject {
        put("t", "st"); put("k", n.key); put("title", row.title); put("artist", row.artist); put("album", row.album)
        put("len", Math.round((if (n.length > 0) n.length else row.length) * 100) / 100.0)
        val w = wall()
        val pos = if (n.playing) n.pos + (w - n.at).coerceIn(0.0, 2.0) else n.pos
        put("pos", Math.round(pos * 1000) / 1000.0); put("at", Math.round(w * 1000) / 1000.0)
        put("playing", n.playing); put("since", Math.round(since * 1000) / 1000.0)
        put("n", keep.name)
        if (row.yt.isNotEmpty()) put("yt", row.yt)
        if (row.sp.isNotEmpty()) put("sp", row.sp)
        if (row.isrc.isNotEmpty()) put("isrc", row.isrc)
        if (row.art.startsWith("https://")) put("art", row.art)
        n.volume?.let { put("vol", Math.round(it * 1000) / 1000.0) }
        if (n.lyricsKey.isNotEmpty()) put("lk", n.lyricsKey)
        put("qk", n.queueKey)
    }

    /**
     * Nobody plays, or the device said to play has been paused a while (a
     * stand-down's pause lands within it) -- the desktop's `_other_idle`.
     * Without it a song that played on here through a missed claim was never
     * sent: each side waited for the other.
     */
    private fun otherIdle(): Boolean {
        if (active.isEmpty()) return true
        return state?.bool("playing") != true && idleAt >= 0 && mono() - idleAt > IDLE_TAKE
    }

    private fun claim() {
        if (active.isNotEmpty() && active != keep.me) leaveRemote()
        active = keep.me
        since = wall()
        sent = null; lkSent = ""; qkSent = ""
        changed()
    }

    private fun standDown() {
        if (now.row != null && now.playing) hands.pause()
        // As if still playing: the player's own reading says so until the pause lands, and a start
        // seen in that moment took the playing straight back. Only a new start here claims.
        wasPlaying = true
        sent = null
    }

    private fun command(m: JsonObject) {
        // Taken unless another device is known to play: after a restart this one may not know yet that
        // it plays, and the other's presses were dropped (skip and previous "did nothing").
        if (active.isNotEmpty() && active != keep.me) return
        val n = m.str("n") ?: return
        if (!seenCmd.add(n)) return
        if (seenCmd.size > 256) seenCmd.remove(seenCmd.first())
        val x = m.num("x")
        when (m.str("c")) {
            "toggle" -> hands.toggle()
            "play" -> hands.play(true)
            "pause" -> hands.play(false)
            "next" -> hands.next()
            "prev" -> hands.previous()
            "seek" -> x?.let { hands.seek(maxOf(0.0, it)) }
            "vol" -> x?.let { hands.volume(it.coerceIn(0.0, 1.0)) }
            "jump" -> if (x != null && m.str("k") == qkSent) hands.jump(x.toInt())
            "rows" -> (m["rows"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(Row::of) }
                ?.takeIf { it.isNotEmpty() }?.let { playRows(it, 0.0, true) }
        }
        sent = null
    }

    /** The song playing here, and what follows it, plays on device [d] from here. */
    fun handTo(d: String) = loop.execute { val own = detached; setDetached(false); handToNow(d, own) }

    /**
     * [own]: not following, so the song is this device's own (what its screen
     * shows), not the playing device's; that one stands down when [d] plays.
     */
    private fun handToNow(d: String, own: Boolean = false) {
        if (d == keep.me) return
        if (active.isNotEmpty() && active != keep.me && !(own && now.row != null)) {
            send(active, buildJsonObject { put("t", "take"); put("x", d) })
            return
        }
        val n = now
        val row = n.row ?: return
        val rows = listOf(withUrl(row)) + n.upNext.take(ROWS).map { withUrl(it) }
        val id = Sealer.hex(Sealer.random(6))
        val ok = send(d, buildJsonObject {
            put("t", "hand"); put("rows", JsonArray(rows.map { it.json() }))
            put("pos", Math.round(n.pos * 100) / 100.0); put("playing", true); put("n", id)
        })
        if (!ok) { hands.toast("Could not reach ${nameOf(d)}"); return }
        // Our own song went (not following): what the other device played is no longer shown.
        if (active.isNotEmpty() && active != keep.me && active != d) leaveRemote()
        handing = Triple(d, id, mono())
        activeHeard = mono()
        hands.pause()
        wasPlaying = true                 // (see standDown)
        active = d
        since = wall()
        changed()
    }

    /** A hand-off nobody answered (a link that died unnoticed): the song plays on here. */
    private fun handCheck(h: Triple<String, String, Double>) {
        if (active != h.first) { handing = null; return }
        if (mono() - h.third < HAND_SURE) return
        handing = null
        claim()
        hands.play(true)
        hands.toast("Could not reach ${nameOf(h.first)}: playing here")
    }

    /** Play here what the other device plays. */
    fun takeHere() = loop.execute {
        setDetached(false)
        val a = active
        if (a.isNotEmpty() && a != keep.me) send(a, buildJsonObject { put("t", "take"); put("x", keep.me) })
    }

    private fun handed(d: String, m: JsonObject) {
        val rows = (m["rows"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(Row::of) }?.take(ROWS + 1)
        if (rows.isNullOrEmpty()) return
        setDetached(false)
        playRows(rows, m.num("pos") ?: 0.0, m.bool("playing") != false)
        hands.toast("Playing here, from ${nameOf(d)}")
    }

    private fun playRows(rows: List<Row>, pos: Double, playing: Boolean) {
        if (active.isNotEmpty() && active != keep.me) leaveRemote()
        hands.playRows(rows, pos, playing)
        active = keep.me
        since = wall()
        sent = null; lkSent = ""; qkSent = ""
        // The app seeks once the song has started; this lets the start count as ours.
        wasPlaying = true
        hand = Triple(pos, playing, mono())
        changed()
    }

    private fun handWait(n: Now, h: Triple<Double, Boolean, Double>) {
        if (mono() - h.third > HAND_WAIT) { hand = null; return }
        if (n.row == null || !n.playing) return
        hand = null
        if (h.first > 1.0) hands.seek(h.first)
        if (!h.second) hands.pause()
    }

    companion object {
        fun pack(text: String): String {
            val d = Deflater(9)
            d.setInput(text.toByteArray())
            d.finish()
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            return Base64.getEncoder().encodeToString(out.toByteArray())
        }

        fun unpack(z: String): String = runCatching {
            val inf = Inflater()
            inf.setInput(Base64.getDecoder().decode(z))
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > 4 shl 20) break
            }
            inf.end()
            out.toString(Charsets.UTF_8)
        }.getOrDefault("")
    }
}
