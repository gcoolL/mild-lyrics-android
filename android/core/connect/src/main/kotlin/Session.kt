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
/**
 * A song handed to a device must be heard PLAYING there by then, or it plays on here again
 * (`LAND_SURE`). Its "got" says the message came, not that the song started: a player that
 * could not start it left the song playing nowhere.
 */
private const val LAND_SURE = 10.0
/** The device a song was handed to, lost while it played it: this long to come back before the song plays on here. */
private const val LOST_GRACE = 5.0
/** Stopped longer than this (asleep, or frozen by the system): the others have let this device go (their PEER_GONE). */
private const val SLEPT = 12.0
/** Awake again: how long the links get to come back before the device followed counts as gone. */
private const val WAKE_HOLD = 6.0

/** A song as it goes between devices (connect.py's song_row). */
data class Row(
    val title: String, val artist: String, val album: String = "", val length: Double = 0.0,
    val yt: String = "", val sp: String = "", val isrc: String = "", val art: String = "",
    /** A file only the sender has, served on the local network. */
    val url: String = "",
    /** Added by the sender's autoplay, not chosen by hand: it stays autoplay's where it goes. */
    val auto: Boolean = false,
) {
    fun json() = buildJsonObject {
        put("t", title.take(120)); put("a", artist.take(120)); put("l", album.take(120))
        put("len", Math.round(length * 10) / 10.0)
        if (yt.isNotEmpty()) put("yt", yt)
        if (sp.isNotEmpty()) put("sp", sp)
        if (isrc.isNotEmpty()) put("isrc", isrc)
        if (art.startsWith("https://") && art.length <= 300) put("art", art)
        if (url.isNotEmpty()) put("url", url)
        if (auto) put("au", 1)
    }

    companion object {
        fun of(o: JsonObject) = Row(
            o.str("t").orEmpty().take(200), o.str("a").orEmpty().take(200), o.str("l").orEmpty().take(200),
            o.num("len") ?: 0.0, o.str("yt").orEmpty().take(20), o.str("sp").orEmpty().take(30),
            o.str("isrc").orEmpty().take(16), o.str("art").orEmpty().takeIf { it.startsWith("https://") }.orEmpty(),
            o.str("url").orEmpty().takeIf { it.startsWith("http://") }.orEmpty(), (o.num("au") ?: 0.0) != 0.0)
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
    /** The cover of a file only this device has, served on the local network: "cov" in the state. [Row.art] is
     *  https only, and goes on to services outside the network. */
    val cover: String = "",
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
    /** Its link is still looked for there ("ld"), and its id may change once that is found. */
    val loading: Boolean = false,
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
    /**
     * The keys this device held before, newest first: a paired device still on one
     * of them (it was off when the group moved) is handed the new key. Cleared by a
     * new code or forgetting, which leave the others behind on purpose.
     */
    var old: List<ByteArray>
        get() = emptyList()
        set(@Suppress("UNUSED_PARAMETER") v) {}
}

/**
 * The id kept ([had]), or a new one where the settings came from another device ([was], where the id was
 * made; [here], this one; "" where unknown): Android's backup carries them to a new phone, and two
 * devices under one id had the others switching between their songs (2026-12-24, a copy of the PC app).
 */
fun ownId(had: String?, was: String, here: String): String =
    had?.takeIf { it.isNotEmpty() && (was.isEmpty() || here.isEmpty() || was == here) } ?: Sealer.hex(Sealer.random(8))

/** How many earlier keys are kept for bringing a device along. */
private const val OLD_KEYS = 4
/** How long one device is left alone after being handed the key (or tried). */
private const val HAND_KEY_AGAIN = 600.0
/** How long a handover link waits for the other device before giving up. */
private const val HAND_KEY_WAIT = 20.0
/** How long an address heard under another code stays in [Session.otherDevices]. */
private const val OTHER_FOR = 20.0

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
    /** Seconds this device has slept since it started: [mono] stands still then, the others' clocks do not. */
    private val asleep: () -> Double = { 0.0 },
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

    /**
     * Told the track offsets a paired PC keeps (its `offsets`: key -> seconds,
     * keyed `spotifyId`, `spotifyId@origin` or `...#upload`), whole each time:
     * one it dropped is gone from the next. Sent on joining and on each change.
     */
    var onOffsets: (d: String, offsets: Map<String, Double>) -> Unit = { _, _ -> }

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
        hands.pause(); wasPlaying = true
    }

    /** Mono of a song sent or handed from here: the screen follows it there. */
    @Volatile private var sentByHand = -1e9
    /** Whether a song was sent or handed to the playing device from here just now ([Following]'s HAND_FOLLOW). */
    val sentLately get() = mono() - sentByHand < Following.HAND_FOLLOW

    /** This device's own player has a song (what a tap on another device would hand it). */
    val hasOwn get() = now.row != null

    /** At start, as last kept. */
    fun restoreDetached(on: Boolean) { detached = on }
    private var since = 0.0
    internal var state: JsonObject? = null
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
    private var landing: Pair<String, Double>? = null             // (device, mono) handed to, not yet heard playing
    private var origin = ""                                       // the device playing what this one handed it
    private var lost: Lost? = null                                // that device, lost while it played
    private class Lost(val d: String, val rows: List<Row>, val pos: Double, val at: Double)
    private val seenCmd = LinkedHashSet<String>()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    @Volatile var version = 0; private set

    /** Where Mild Connect says what it did: links up and down and why, keys handed over (the app's log). */
    @Volatile var log: (String) -> Unit = {}

    fun listen(l: () -> Unit) { listeners.add(l) }
    private fun changed() { version++; listeners.forEach { runCatching { it() } } }

    val me get() = keep.me
    val on get() = lan != null
    val paired get() = keep.key != null

    // ------------------------------------------------------------ the key
    fun code(): String? = keep.key?.let { Code.of(it) }

    fun newKey(): String {
        stop()
        keep.key = Code.fresh(); keep.known = emptyMap(); keep.on = true; keep.old = emptyList()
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
        if (moving) keepOld(keep.key, k)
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
            keepOld(keep.key, k)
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
        keep.key = null; keep.on = false; keep.known = emptyMap(); keep.old = emptyList()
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
                got = { d, m -> heard(d, m, "lan") }, changed = { peersChanged() }, broadcasts = broadcasts,
                other = { data, from, fromPort -> otherBeacon(data, from, fromPort) }, said = { log(it) }, asleep = asleep,
                // It may never have noticed that the old link was gone: told everything again.
                linkedAnew = { if (active == keep.me) { sent = null; lkSent = ""; qkSent = "" } })
        }.getOrNull()
        if (lan == null) { changed(); return }
        cloudUp()
        ticking = loop.scheduleWithFixedDelay({ runCatching { tick() } }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS)
        changed()
    }

    /** Whether the server the cloud way runs through may be reached: the app's to ask about. */
    @Volatile var mayCloud: () -> Boolean = { true }

    private fun cloudUp() {
        val key = keep.key ?: return
        if (!keep.cloud || !mayCloud() || cloud != null) return
        val s = Sealer(key)
        cloud = Cloud(s, keep.me, loop, http, base,
            got = { d, m -> heard(d, m, "cloud") }, changed = { peersChanged() },
            ready = { loop.schedule({ helloCloud() }, 300, TimeUnit.MILLISECONDS) }, asleep = asleep)
    }

    // ------------------------------------------------------------ asleep, and awake again
    private fun real() = mono() + asleep()
    private var ranAt = 0.0             // [real] when the loop last ran
    private var missed = false          // something may have been said that did not arrive here
    private var held = ""               // the device followed, whose link went while this slept...
    private var heldUntil = 0.0         // ...shown as it was till then, while the link is made again

    /** Whether this was stopped since the loop last ran, and what follows from it. On the loop, before anything acts on a time. */
    private fun sleptCheck() {
        val t = real()
        val gap = if (ranAt == 0.0) 0.0 else t - ranAt
        ranAt = t
        if (gap <= SLEPT) return
        missed = true
        // A song handed on, or lost with its device, before that is not picked up here now: the phone,
        // taken up in the morning, began to play by itself.
        handing = null; landing = null; lost = null; origin = ""
        holdOn()
    }

    private fun holdOn() {
        if (active.isEmpty() || active == keep.me) return
        held = active; heldUntil = mono() + WAKE_HOLD
        activeHeard = mono()
    }

    /** The links had their time: a device followed that has not said a word since is gone, linked or not. */
    private fun heldCheck() {
        val d = held
        held = ""
        if (active == d && activeHeard <= heldUntil - WAKE_HOLD && lan?.linked()?.contains(d) != true) activeGone(d)
        peersChanged()
    }

    /**
     * The phone woke, the app came to the front, or ([moved]) it is on another network: the links are
     * checked and made again now, and the device that plays says what it plays as it does to any that
     * joins. Left to their own timers, which stand still in sleep, that took from ten seconds on the
     * same Wi-Fi to minutes over the internet, with the song from before still shown.
     */
    fun wake(why: String, moved: Boolean = false) = loop.execute {
        val l = lan ?: return@execute
        sleptCheck()
        log("awake: $why" + if (moved) ", another network" else if (missed) ", links lost since" else "")
        if (missed || moved) holdOn()
        l.wake()
        cloudUp()
        cloud?.wake(moved)
        // Made again, it greets by itself. Still up, the others are asked for what they said meanwhile:
        // a LAN link of ours may have looked up to them all along.
        if (missed && cloud?.up == true) helloCloud()
        missed = false
    }

    /** [mayCloud] says something else now: the way over the internet opens or closes, the local network stays. */
    fun serverMoved() = loop.execute {
        if (lan == null) return@execute
        if (mayCloud()) cloudUp() else { cloud?.close(); cloud = null }
        changed()
    }

    // ------------------------------------------------------------ devices on another key
    /** [was] goes to the front of the earlier keys, as the device moves to [now]. */
    private fun keepOld(was: ByteArray?, now: ByteArray) {
        if (was == null || was.contentEquals(now)) return
        keep.old = (listOf(was) + keep.old.filter { !it.contentEquals(was) && !it.contentEquals(now) }).take(OLD_KEYS)
    }

    private val otherSeen = java.util.concurrent.ConcurrentHashMap<String, Double>()   // address -> mono
    private val handedKey = HashMap<String, Double>()                                  // device -> mono, on the loop
    private var ownAt = -1e9
    private var own: Set<String> = emptySet()

    /**
     * How many devices on this network are beaconing Mild Connect under a code that is not
     * this device's and none it held before: a device paired elsewhere since.
     * Shown in Devices, so "they don't see each other" says why.
     */
    fun otherDevices(): Int {
        val now = mono()
        return otherSeen.count { now - it.value < OTHER_FOR }
    }

    private fun ownAddresses(): Set<String> {
        if (mono() - ownAt > 60) {
            ownAt = mono()
            own = runCatching {
                java.net.NetworkInterface.getNetworkInterfaces().toList()
                    .flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress }.toSet()
            }.getOrDefault(emptySet())
        }
        return own
    }

    /**
     * A beacon under another key, on the loop. Under one this device held before,
     * from a device paired here: it was away when the group moved, so it is handed
     * the key now. Under any other: counted in [otherDevices].
     */
    private fun otherBeacon(data: ByteArray, from: InetAddress, fromPort: Int) {
        val tag = data.copyOfRange(4, 12)
        for (k in keep.old) {
            val s = Sealer(k)
            if (!s.derive("lan", 8).contentEquals(tag)) continue
            val m = parse(s.unseal(data.copyOfRange(12, data.size))) ?: return
            val d = m.str("d")?.take(16) ?: return
            if (d == keep.me) return                       // our own handover link
            if (d in keep.known) handKey(s, d, from, fromPort)
            else log("a device is on an old code of ours, but not a device paired here: left alone")
            return
        }
        val host = from.hostAddress ?: return
        // Not this device's own (a second copy of the app, a link of ours): unless told where its
        // peers are (the tests, all on this machine).
        if (hints.isEmpty() && host in ownAddresses()) return
        val fresh = !otherSeen.containsKey(host) || mono() - otherSeen[host]!! >= OTHER_FOR
        if (!otherSeen.containsKey(host)) log("a device beacons under another code")
        otherSeen[host] = mono()
        if (fresh) changed()
    }

    /**
     * Bring [d] along to this device's key: a link of its own under the old key
     * [s], beaconing only at [from], which hands over the key (sealed with the old
     * one, as `key` always is) and closes. The other side does what it does for any
     * `key`, so a device on an older build follows too.
     */
    private fun handKey(s: Sealer, d: String, from: InetAddress, fromPort: Int) {
        val now = mono()
        if (now - (handedKey[d] ?: -1e9) < HAND_KEY_AGAIN) return
        val key = keep.key ?: return
        handedKey[d] = now
        log("handing the key to ${nameOf(d)}, still on an old one")
        var link: Lan? = null
        var sent = false
        link = runCatching {
            Lan(s, keep.me, keep.name, kind, loop, 0, listOf(InetSocketAddress(from, if (fromPort > 0) fromPort else PORT)),
                got = { _, _ -> }, broadcasts = { emptyList() },
                changed = {
                    val l = link
                    if (l != null && !sent && d in l.linked()) {
                        sent = l.send(d, buildJsonObject { put("t", "key"); put("z", Sealer.hex(key)) })
                        loop.schedule({ l.close() }, 1500, TimeUnit.MILLISECONDS)
                    }
                })
        }.getOrNull() ?: return
        loop.schedule({ if (!sent) link?.close() }, (HAND_KEY_WAIT * 1000).toLong(), TimeUnit.MILLISECONDS)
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
        return playingOf(a, st)
    }

    /** What device [a] said of its song, as the rest of the app reads it. */
    internal fun playingOf(a: String, st: JsonObject): Playing {
        val off = st.num("_off") ?: 0.0
        return Playing(a, nameOf(a), st.str("k").orEmpty(), st.str("title").orEmpty(), st.str("artist").orEmpty(),
            st.str("album").orEmpty(), st.str("art").orEmpty(), st.num("len") ?: 0.0, st.num("pos") ?: 0.0,
            (st.num("at") ?: wall()) - off, st.bool("playing") == true, st.num("vol"), queueRows, queueKey,
            st.str("sp")?.takeIf { Regex("[A-Za-z0-9]{22}").matches(it) && !Regex("[0-9a-f]{22}").matches(it) }.orEmpty(),
            loading = (st.num("ld") ?: 0.0) != 0.0)
    }

    /** This device's own player, as it is now (from the app's poll, main thread). */
    fun update(n: Now) {
        val turned = n.playing != now.playing
        now = n
        // Said at once: a line clicked on the other device pauses this one while it loads, and the words
        // there stand still until they hear that it plays again.
        if (turned) loop.execute { runCatching { tick() } }
    }

    // ------------------------------------------------------------ peers
    private fun peersChanged() {
        sleptCheck()
        val l = lan
        val linked = l?.linked()?.toSet() ?: emptySet()
        l?.peers?.values?.filter { it.up }?.forEach { p ->
            if (devices[p.d]?.get("via") != "lan" && active == keep.me) { sent = null; lkSent = ""; qkSent = "" }
            saw(p.d, p.name, p.kind, "lan", p.offset)
        }
        for ((d, info) in devices) {
            if (info["via"] == "lan" && d !in linked) {
                missed = true
                if (d == held) continue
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
            "offs" -> m.str("z")?.let { z -> offsetsOf(z)?.let { onOffsets(d, it) } }
        }
    }

    private fun theirState(d: String, m: JsonObject) {
        val since = m.num("since") ?: return
        val off = (devices[d]?.get("off") as? Double) ?: 0.0
        val sinceHere = since - off
        if (active == keep.me && sinceHere < this.since) { sent = null; return }
        if (active == keep.me) standDown()
        // Another device plays from now: this one's own player goes quiet even when it seems quiet
        // already. One paused under another app's sound (a video took the audio focus) still means
        // to play, and started again the moment the focus came back: a new start here, which took
        // the playing over from the device being followed. One that sounds now claims on the tick.
        else if (active != d && !detached && !(now.row != null && now.playing)) hands.pause()
        active = d
        activeHeard = mono()
        if (handing?.first == d) handing = null     // it plays: landed (an older build sends no "got")
        if (landing?.first == d && m.bool("playing") == true) landing = null
        if (d != origin) origin = ""
        if (lost?.d == d) lost = null
        this.since = sinceHere
        val old = state
        state = JsonObject(m + ("_off" to JsonPrimitive(off)))
        stateMono = mono()
        if (old?.str("k") != m.str("k") && lyrics?.first != m.str("k")) lyrics = null
        changed()
    }

    private fun activeGone(d: String) {
        if (active != d) return
        // Lost while it played a song handed from here: kept, to play on here if it does not come back.
        val st = state
        if (d == origin && st != null && st.bool("playing") == true) {
            val row = Row(st.str("title").orEmpty(), st.str("artist").orEmpty(), st.str("album").orEmpty(),
                st.num("len") ?: 0.0, yt = st.str("yt").orEmpty(), sp = st.str("sp").orEmpty(),
                isrc = st.str("isrc").orEmpty(), art = st.str("art").orEmpty())
            val pos = playing()?.position() ?: (st.num("pos") ?: 0.0)
            if (row.title.isNotEmpty()) lost = Lost(d, listOf(row) + queueRows, pos, mono())
        }
        active = ""; held = ""
        leaveRemote()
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
        if (st != null && c in setOf("toggle", "play", "pause")) {
            val p = playing()
            if (p != null) state = JsonObject(st + mapOf("playing" to JsonPrimitive(if (c == "toggle") !p.playing else c == "play"),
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
        sentByHand = mono()
        send(a, buildJsonObject {
            put("t", "cmd"); put("c", "rows"); put("n", Sealer.hex(Sealer.random(6)))
            put("rows", JsonArray(rows.take(ROWS + 1).map { withUrl(it).json() }))
        })
    }

    // ------------------------------------------------------------ playing here
    private fun tick() {
        sleptCheck()
        if (held.isNotEmpty() && mono() > heldUntil) heldCheck()
        val n = now
        hand?.let { handWait(n, it) }
        handing?.let { handCheck(it) }
        landing?.let { landCheck(it) }
        lost?.let { lostCheck(it) }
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
        var change = last == null || listOf("k", "playing", "vol", "lk", "qk", "since", "title", "cov").any { st[it] != last[it] }
        if (!change && last != null) {
            val lp = last.num("pos")!!; val pos = st.num("pos")!!
            change = if (n.playing) kotlin.math.abs(lp + (st.num("at")!! - last.num("at")!!) - pos) > DRIFT
                     else kotlin.math.abs(pos - lp) > JUMP
        }
        // Again every KEEP_ALIVE on every route: the others let a silent player go after STALE.
        val turned = last != null && st["playing"] != last["playing"]
        if ((change && (turned || t - sentAt >= SEND_GAP)) || t - sentAt > KEEP_ALIVE) {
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
        else if (n.cover.startsWith("http://")) put("cov", n.cover)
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
        landing = null; origin = ""; lost = null
        active = keep.me
        since = wall()
        sent = null; lkSent = ""; qkSent = ""
        changed()
    }

    private fun standDown() {
        // Always: a player that seems paused may only be held quiet, and starts again (see theirState).
        hands.pause()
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
            // Known here at once too: the answer below went out with the volume before it, and the other device's
            // slider went back until the next one.
            "vol" -> x?.coerceIn(0.0, 1.0)?.let { v -> hands.volume(v); now = now.copy(volume = v) }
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
        landing = d to mono()
        origin = d
        lost = null
        activeHeard = mono()
        sentByHand = mono()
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

    /** A hand-off answered, but the song never heard playing there: it plays on here. */
    private fun landCheck(l: Pair<String, Double>) {
        if (active != l.first && active.isNotEmpty()) { landing = null; return }   // someone else plays: not ours to mind
        if (mono() - l.second < LAND_SURE) return
        val name = nameOf(l.first)
        handing = null
        claim()
        hands.play(true)
        hands.toast("Nothing played on $name: playing here")
    }

    /** The device playing a song handed from here, gone and not back: the song plays on here, from where it got to. */
    private fun lostCheck(l: Lost) {
        if (active.isNotEmpty()) { lost = null; return }       // it came back, or another device plays
        val gone = mono() - l.at
        if (gone < LOST_GRACE) return
        val name = nameOf(l.d)
        lost = null
        playRows(l.rows, l.pos + gone, true)
        hands.toast("Lost $name: playing here")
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
        landing = null; origin = ""; lost = null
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

        /** An `offs` message's track offsets (key -> seconds), or null where it does not read. */
        fun offsetsOf(z: String): Map<String, Double>? {
            val o = runCatching { Json.parseToJsonElement(unpack(z)) as? JsonObject }.getOrNull() ?: return null
            return o.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.let { k to it } }.toMap()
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
