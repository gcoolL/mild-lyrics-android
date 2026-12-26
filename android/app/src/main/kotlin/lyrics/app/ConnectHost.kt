package lyrics.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import lyrics.clock.Meta
import lyrics.clock.Reading
import lyrics.clock.songKey
import lyrics.connect.Hands
import lyrics.connect.Keep
import lyrics.connect.Now
import lyrics.connect.Playing
import lyrics.connect.Row
import lyrics.connect.Session
import lyrics.media.NowPlaying
import lyrics.player.LanServer
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

/**
 * Mild Connect on the phone: the paired key kept, the session (core:connect)
 * fastened to the built-in player, and what the screens read from it.
 * The session's own thread never touches the player: every ask goes to the
 * main thread, and the player's state comes to it from the poll ([observe]).
 */
@UnstableApi
class ConnectHost(private val context: Context, private val queue: Queue, private val nowPlaying: NowPlaying) {
    private val prefs = context.getSharedPreferences("mild-connect", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    /** Bumped whenever the devices, the playing device or its lyrics change, for the screens. */
    var version by mutableIntStateOf(0)
        private set

    private val keep = object : Keep {
        override var key: ByteArray?
            get() = prefs.getString("key", null)?.let { lyrics.connect.Code.read(it) }
            set(v) { prefs.edit().putString("key", v?.let { lyrics.connect.Code.of(it) }).apply() }
        override val me: String = run {
            // Android's id for this app on this phone: another one means these settings came from another phone.
            val here = runCatching { android.provider.Settings.Secure.getString(context.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID) }.getOrNull().orEmpty()
            val was = prefs.getString("here", null).orEmpty()
            val had = prefs.getString("me", null)
            lyrics.connect.ownId(had, was, here).also {
                if (it != had || (here.isNotEmpty() && was != here)) prefs.edit().putString("me", it).apply {
                    if (here.isNotEmpty()) putString("here", here)
                    if (had != null && it != had) remove("name")      // named after this phone, not the one before
                }.apply()
            }
        }
        override var name: String
            get() = prefs.getString("name", null) ?: android.os.Build.MODEL.take(40)
            set(v) { prefs.edit().putString("name", v).apply() }
        override var on: Boolean
            get() = prefs.getBoolean("on", false)
            set(v) { prefs.edit().putBoolean("on", v).apply() }
        override var cloud: Boolean
            get() = prefs.getBoolean("cloud", true)
            set(v) { prefs.edit().putBoolean("cloud", v).apply() }
        override var known: Map<String, Pair<String, String>>
            get() = runCatching {
                val o = org.json.JSONObject(prefs.getString("known", "{}")!!)
                o.keys().asSequence().associateWith { k ->
                    val e = o.getJSONObject(k); e.optString("name") to e.optString("kind") }
            }.getOrDefault(emptyMap())
            set(v) {
                val o = org.json.JSONObject()
                v.forEach { (k, nk) -> o.put(k, org.json.JSONObject().put("name", nk.first).put("kind", nk.second)) }
                prefs.edit().putString("known", o.toString()).apply()
            }
        override var old: List<ByteArray>
            get() = prefs.getString("old", "").orEmpty().split(' ').mapNotNull { lyrics.connect.Code.read(it) }
            set(v) { prefs.edit().putString("old", v.joinToString(" ") { lyrics.connect.Code.of(it) }).apply() }
    }

    private val files by lazy { LanServer(context) }
    private val served = HashMap<String, String>()          // song name -> its link, while this runs
    private var localByName: Map<String, Uri> = emptyMap()   // the queue's own files, by name (for serving)
    private val covers = java.util.concurrent.ConcurrentHashMap<String, String>()   // a file's cover -> its link; "" while looked for, or without one

    private val hands = object : Hands {
        private fun ui(f: () -> Unit) { main.post { runCatching(f) } }
        override fun toggle() = ui { queue.toggle() }
        override fun play(on: Boolean) = ui { queue.setPlaying(on) }
        override fun next() = ui { queue.next() }
        override fun previous() = ui { queue.previous() }
        override fun seek(to: Double) = ui { queue.seekTo(to) }
        override fun volume(v: Double) = ui { queue.volume = v.toFloat() }
        override fun jump(i: Int) = ui { queue.skipTo(i) }
        // Always: a stalled player (session "Playing", isPlaying false) skipped the pause and kept playing.
        override fun pause() = ui { queue.setPlaying(false) }
        override fun toast(text: String) = ui { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
        override fun playRows(rows: List<Row>, pos: Double, playing: Boolean) = ui {
            val tracks = rows.map { queue.trackForRow(it.title, it.artist, it.album, it.length, it.art, it.yt, it.url) }
            // What the other device's autoplay had queued is autoplay's here too; the song playing is what it follows.
            val auto = rows.zip(tracks).drop(1).filter { it.first.auto }.map { it.second.id }.toSet()
            queue.playList(tracks, 0, false, here = true, auto = auto)
        }
    }

    private val http = lyrics.sources.Net.client.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS).build()

    val session = Session(keep, hands, http, "phone", broadcasts = ::broadcasts, serve = ::serve,
        asleep = { (android.os.SystemClock.elapsedRealtime() - android.os.SystemClock.uptimeMillis()) / 1000.0 })

    private var lock: android.net.wifi.WifiManager.MulticastLock? = null

    companion object {
        /** One press of a volume key: twenty steps from silent to full. */
        const val VOLUME_STEP = 0.05

        /** The one the activity made, for the screens that are not handed it (Settings). */
        var current by androidx.compose.runtime.mutableStateOf<ConnectHost?>(null)

        /** A pairing link the app was opened with, waiting for a yes. */
        var offered by androidx.compose.runtime.mutableStateOf<String?>(null)
    }

    // Above `init`, which registers them: further down they were still null there.
    private val screen = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) = session.wake("screen on")
    }
    private var network: android.net.Network? = null
    private val networks = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: android.net.Network) {
            val moved = network != null && network != n
            network = n
            covers.clear()                    // the links name this phone's address, another one from here
            session.wake("network", moved)
        }
    }

    init {
        current = this
        session.mayCloud = { Sends.server }
        session.restoreDetached(prefs.getBoolean("detached", false))
        session.onDetached = { on -> prefs.edit().putBoolean("detached", on).apply() }
        // The PC's track offsets, so a song tuned there is in time here too.
        session.onOffsets = { d, offs -> Offsets.fromPc(context, d, offs) }
        // The phone's media controls show the device that plays, and press its buttons.
        ConnectControls.player.source = { session.playing() }
        ConnectControls.player.send = { c, x -> session.command(c, x) }
        session.listen { main.post { version++; showControls() } }
        session.log = { android.util.Log.i("MildConnect", it) }
        nowPlaying.steer = object : NowPlaying.Steer {
            override fun active() = playing() != null
            override fun toggle(): Boolean { session.command("toggle"); return true }
            override fun play(on: Boolean): Boolean { session.command(if (on) "play" else "pause"); return true }
            override fun next(): Boolean { session.command("next"); return true }
            override fun previous(): Boolean { session.command("prev"); return true }
            override fun seek(to: Double): Boolean { session.command("seek", to); return true }
        }
        if (keep.on && keep.key != null) start()
        watchWaking()
        // A song picked here while another device plays changes the song there, as Spotify Connect does.
        queue.elsewhere = { tracks ->
            val p = session.playing()
            if (p == null) false else {
                fun rowOf(x: lyrics.player.Track) = Row(x.title, x.artist, x.album, x.length,
                    yt = if (x.uri.contains("youtu")) lyrics.player.AutoSources.vidOf(x.uri) else "",
                    art = queue.artOf(x)?.takeIf { it.startsWith("https://") }.orEmpty())
                val picked = tracks.take(lyrics.connect.ROWS + 1)
                localByName = localByName + picked.filter { it.id >= 0 }
                    .associate { "${it.title}\u0001${it.artist}" to Uri.parse(it.uri) }
                session.playThere(picked.map(::rowOf))
                Toast.makeText(context, "Playing on ${p.device}", Toast.LENGTH_SHORT).show()
                true
            }
        }
    }

    /** The other device's song in the phone's media controls while one plays; gone when none does. Main thread. */
    private fun showControls() {
        ConnectControls.hold(context, session.playing() != null)
        ConnectControls.player.changed()
        toldAway(session.on && session.deviceList().any { it.online && !it.here })
    }

    /** What this phone plays is told while its screen is off or another app is in front, too: the lyrics screen's loop
     *  runs on its frames, which stop then, and a paired device kept the song, place and volume from before. */
    private fun toldAway(on: Boolean) {
        val follow = Follow.get(context)
        follow.sounding = if (on) ({ if (queue.playing == null) null else queue.isPlaying }) else null
        follow.told = if (on) ::observe else null
        follow.need(Follow.CONNECT, on)
    }

    // ------------------------------------------------------------ the volume keys
    /** The volume last sent, and when: presses in a row step from it, not from a state still on its way back. */
    private var sentVol = -1.0
    private var sentAt = 0L

    /** The device and level the volume keys last set, for the pill that shows it; [volumeSeq] bumps on each press. */
    var volumeShown by androidx.compose.runtime.mutableStateOf<Pair<String, Float>?>(null)
        private set
    var volumeSeq by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /**
     * A volume key while another device plays: that device's volume moves, as
     * Spotify Connect does, not the phone's. False when there is no such
     * device or it has not said its volume, so the phone's own keys work.
     */
    fun nudgeVolume(up: Boolean): Boolean {
        val p = playing() ?: return false
        val now = android.os.SystemClock.uptimeMillis()
        val base = if (sentVol >= 0 && now - sentAt < 2500) sentVol else p.volume ?: return false
        val v = (Math.round((base + if (up) VOLUME_STEP else -VOLUME_STEP) * 100) / 100.0).coerceIn(0.0, 1.0)
        sentVol = v; sentAt = now
        session.command("vol", v)
        volumeShown = p.device to v.toFloat()
        volumeSeq++
        return true
    }

    // ------------------------------------------------------------ on, off, pairing
    val paired get() = session.paired
    val on get() = session.on

    fun start() {
        holdLock(true)
        session.start()
    }

    fun stop() {
        session.stop()
        holdLock(false)
    }

    fun useCode(text: String): Boolean = session.useCode(text).also { if (it) holdLock(true) }
    fun newKey(): String = session.newKey().also { holdLock(true) }
    fun forget() { session.forget(); holdLock(false); main.post { version++ } }
    fun code() = session.code()

    /** Whether [link] carries the key this phone already has. */
    fun holds(link: String): Boolean {
        val k = lyrics.connect.Code.read(link) ?: return false
        return keep.key?.contentEquals(k) == true
    }
    fun rename(name: String) = session.rename(name)
    fun setCloud(on: Boolean) = session.setCloud(on)
    val cloud get() = keep.cloud
    val name get() = keep.name

    // ------------------------------------------------------------ asleep, and awake again
    /** The app is on the screen again. */
    fun opened() = session.wake("opened")

    /** With the screen the lock screen's controls are seen, before the app is; the Wi-Fi is often back only a while after it. */
    private fun watchWaking() {
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(context, screen,
                android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            context.getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networks)
        }.onFailure { android.util.Log.w("MildConnect", "waking is not watched", it) }
    }

    fun close() {
        if (current === this) current = null
        runCatching { context.unregisterReceiver(screen) }
        runCatching { context.getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(networks) }
        queue.elsewhere = null
        nowPlaying.steer = null
        toldAway(false)
        session.close()
        holdLock(false)
        runCatching { files.stop() }
    }

    /** The Wi-Fi drops broadcasts it thinks nobody wants unless this is held. */
    private fun holdLock(on: Boolean) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        if (on && lock == null) {
            lock = runCatching { wifi?.createMulticastLock("mild-connect")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        } else if (!on) {
            runCatching { lock?.release() }
            lock = null
        }
    }

    /** Every network this phone is on, as broadcast addresses, and the all-ones one. */
    private fun broadcasts(): List<InetAddress> {
        val out = mutableListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (a in nif.interfaceAddresses) if (a.address is Inet4Address) a.broadcast?.let { out += it }
            }
        }
        return out.distinct()
    }

    /** A song only this phone has, served on the network for the device it is handed to. */
    private fun serve(r: Row): String? {
        val k = "${r.title}\u0001${r.artist}"
        served[k]?.let { return it }
        val uri = localByName[k] ?: return null
        return files.linkFor(uri)?.also { served[k] = it }
    }

    /** The link to the cover at [art], for a file of this phone's own; "" till it is there, and for one without. */
    private fun coverLink(art: String?): String {
        if (art == null || !art.startsWith("content://")) return ""
        covers.putIfAbsent(art, "")?.let { return it }
        Thread({
            runCatching {
                val uri = Uri.parse(art)
                // Every album has an address, with a picture or without.
                if (context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true)
                    files.linkFor(uri, mime = "image/jpeg")?.let { covers.replace(art, "", it) }
            }
        }, "mild-cover").apply { isDaemon = true }.start()
        return ""
    }

    // ------------------------------------------------------------ the poll (main thread)
    /**
     * What the built-in player is doing, for the session; [held] is what the screen shows
     * for it. Cheap: called four times a second.
     */
    fun observe(reading: Reading?, held: Lyrics.Held?) {
        val t = queue.playing
        val ours = reading?.who == context.packageName
        if (t == null || !ours || !session.on) { session.update(Now(null)); return }
        fun rowOf(x: lyrics.player.Track) = Row(x.title, x.artist, x.album, x.length,
            yt = if (x.uri.contains("youtu")) lyrics.player.AutoSources.vidOf(x.uri) else "",
            art = queue.artOf(x)?.takeIf { it.startsWith("https://") }.orEmpty())
        val next = queue.upNext.take(lyrics.connect.ROWS)
        localByName = (listOf(t) + next).filter { it.id >= 0 }
            .associate { "${it.title}\u0001${it.artist}" to Uri.parse(it.uri) }
        val doc = held?.doc?.takeIf { held.tid == reading?.tid }
        // The song as the screen has it (its id, its name): the lyrics on screen are for that one.
        val row = rowOf(t).let { r ->
            val m = reading!!.meta
            r.copy(title = m.title.ifEmpty { r.title }, artist = m.artist.ifEmpty { r.artist },
                   album = m.album.ifEmpty { r.album },
                   // A Spotify id only for a song with no recording of its own to name it: for a stream it is
                   // a match by name, which can be another cut (the Ado single for the solo).
                   sp = if (r.yt.isNotEmpty()) "" else
                       reading.tid?.takeIf { Regex("[A-Za-z0-9]{22}").matches(it) && it.any { c -> c.isUpperCase() } }.orEmpty())
        }
        session.update(Now(
            row = row, key = reading!!.tid ?: songKey(t.title, t.artist),
            // Only a player that moves: one stalled under a "Playing" session claimed the playing back.
            playing = reading.status == "Playing" && queue.isPlaying,
            // The place the screen has, the player's own (Station.live): the session's copy runs ahead of
            // the sound by its start-up after every seek.
            pos = reading.pos + if (reading.status == "Playing") (System.nanoTime() / 1e9 - reading.at).coerceIn(0.0, 1.0) else 0.0,
            length = queue.duration(),
            volume = queue.volume.toDouble(), upNext = next.map { rowOf(it).copy(auto = queue.isAuto(it.id)) },
            queueKey = "${queue.version}:${next.size}:${next.firstOrNull()?.id}",
            cover = coverLink(queue.artOf(t)),
            lyricsKey = if (doc != null) "${held.tid}:${System.identityHashCode(doc)}" else "",
            ttml = doc?.let { d -> { lyrics.document.render(lyrics.document.toBody(d), "ttml", background = true) } },
            lyricsSource = held?.from.orEmpty(),
            lyricsMeta = held?.body?.let { b -> {
                val own = lyrics.document.payload(b).filter { (k, v) ->
                    k != "Content" && k != "Lines" && v.toString().length <= 4000 }
                // The other end keeps Spicy Lyrics' terms too (no saving, no export), as the desktop's doc_meta says.
                kotlinx.serialization.json.JsonObject(
                    if (lyrics.sources.spicyMade(b)) own + ("_spicy" to kotlinx.serialization.json.JsonPrimitive(true)) else own)
            } },
        ))
    }

    /** The id the screen knows the other device's song by: its Spotify id where it sent one (the very version). */
    private fun tidOf(p: Playing) = p.spotify.ifEmpty { songKey(p.title, p.artist) }

    /** None while its link is still looked for there: the name and cover show at once, the lyrics load once, under the final id. */
    private fun shownTid(p: Playing) = if (p.loading) null else tidOf(p)

    /** The same, for a song of its queue. */
    fun tidOf(r: Row) = r.sp.ifEmpty { songKey(r.title, r.artist) }

    private val rules = lyrics.connect.Following()
    @Volatile private var following = false

    /** The other device's song, where that is what the screen should follow rather than [here], this phone's own players. */
    fun reading(here: Reading?): Reading? {
        val p = session.playing()
        following = rules.follows(p, here = here != null, playing = here?.status == "Playing",
                                  picked = nowPlaying.pinned.takeIf { it.isNotEmpty() && it == here?.who }.orEmpty(), sent = session.sentLately)
        if (p == null || !following) return null
        return Reading(
            tid = shownTid(p), status = if (p.playing) "Playing" else "Paused",
            pos = p.position(), at = System.nanoTime() / 1e9, volume = p.volume,
            who = "Mild Lyrics on ${p.device}", source = "connect",
            meta = Meta(title = p.title, artist = p.artist, album = p.album, art = p.art, length = p.length),
        )
    }

    /** The device that plays, while the screen follows it: its queue is shown, and the buttons and volume keys are its. */
    fun playing(): Playing? = session.playing()?.takeIf { following }

    /** The playing device's lyrics for [tid], once, into [lyrics] (they win over a fetch here). */
    private var pushedKey = ""
    fun pushLyrics(tid: String?, lyrics: Lyrics, fold: Boolean) {
        val p = playing() ?: return
        val got = session.lyrics ?: return
        // Only lyrics sent for the song the device says it plays, filed under that song: never under
        // whatever the screen followed a moment ago.
        if (tid == null || got.first != p.key || got.second.isEmpty() || tid != shownTid(p)) return
        val meta = session.lyricsMeta
        val k = "$tid:${got.first}:${got.second.length}:${got.second.hashCode()}:${meta.hashCode()}"
        if (k == pushedKey) return
        pushedKey = k
        lyrics.push(tid, got.second, session.lyricsSource.ifEmpty { "Mild Lyrics on ${p.device}" }, fold, meta)
    }
}
