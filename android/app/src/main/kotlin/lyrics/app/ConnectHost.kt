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
        override val me: String = prefs.getString("me", null)
            ?: lyrics.connect.Sealer.hex(lyrics.connect.Sealer.random(8)).also { prefs.edit().putString("me", it).apply() }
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
    }

    private val files by lazy { LanServer(context) }
    private val served = HashMap<String, String>()          // song name -> its link, while this runs
    private var localByName: Map<String, Uri> = emptyMap()   // the queue's own files, by name (for serving)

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
            queue.playList(tracks, 0, false, here = true)
        }
    }

    private val http = lyrics.sources.Net.client.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS).build()

    val session = Session(keep, hands, http, "phone", broadcasts = ::broadcasts, serve = ::serve)

    private var lock: android.net.wifi.WifiManager.MulticastLock? = null

    companion object {
        /** One press of a volume key: twenty steps from silent to full. */
        const val VOLUME_STEP = 0.05

        /** The one the activity made, for the screens that are not handed it (Settings). */
        var current by androidx.compose.runtime.mutableStateOf<ConnectHost?>(null)

        /** A pairing link the app was opened with, waiting for a yes. */
        var offered by androidx.compose.runtime.mutableStateOf<String?>(null)
    }

    init {
        current = this
        session.restoreDetached(prefs.getBoolean("detached", false))
        session.onDetached = { on -> prefs.edit().putBoolean("detached", on).apply() }
        session.listen { main.post { version++ } }
        nowPlaying.steer = object : NowPlaying.Steer {
            override fun active() = session.playing() != null
            override fun toggle(): Boolean { session.command("toggle"); return true }
            override fun next(): Boolean { session.command("next"); return true }
            override fun previous(): Boolean { session.command("prev"); return true }
            override fun seek(to: Double): Boolean { session.command("seek", to); return true }
        }
        if (keep.on && keep.key != null) start()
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
        val p = session.playing() ?: return false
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

    fun close() {
        if (current === this) current = null
        queue.elsewhere = null
        nowPlaying.steer = null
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
            playing = reading?.status == "Playing" && queue.isPlaying, pos = queue.position(), length = queue.duration(),
            volume = queue.volume.toDouble(), upNext = next.map(::rowOf),
            queueKey = "${queue.version}:${next.size}:${next.firstOrNull()?.id}",
            lyricsKey = if (doc != null) "${held.tid}:${System.identityHashCode(doc)}" else "",
            ttml = doc?.let { d -> { lyrics.document.render(lyrics.document.toBody(d), "ttml", background = true) } },
            lyricsSource = held?.from.orEmpty(),
            lyricsMeta = held?.body?.let { b -> {
                kotlinx.serialization.json.JsonObject(lyrics.document.payload(b).filter { (k, v) ->
                    k != "Content" && k != "Lines" && v.toString().length <= 4000 })
            } },
        ))
    }

    /** The other device that plays, as a reading the screen follows; null when none does. */
    /** The id the screen knows the other device's song by: its Spotify id where it sent one (the very version). */
    private fun tidOf(p: Playing) = p.spotify.ifEmpty { songKey(p.title, p.artist) }

    fun reading(): Reading? {
        val p = session.playing() ?: return null
        return Reading(
            tid = tidOf(p), status = if (p.playing) "Playing" else "Paused",
            pos = p.position(), at = System.nanoTime() / 1e9, volume = p.volume,
            who = "Mild Lyrics on ${p.device}", source = "connect",
            meta = Meta(title = p.title, artist = p.artist, album = p.album, art = p.art, length = p.length),
        )
    }

    fun playing(): Playing? = session.playing()

    /** The playing device's lyrics for [tid], once, into [lyrics] (they win over a fetch here). */
    private var pushedKey = ""
    fun pushLyrics(tid: String?, lyrics: Lyrics, fold: Boolean) {
        val p = session.playing() ?: return
        val got = session.lyrics ?: return
        // Only lyrics sent for the song the device says it plays, filed under that song: never under
        // whatever the screen followed a moment ago.
        if (tid == null || got.first != p.key || got.second.isEmpty() || tid != tidOf(p)) return
        val meta = session.lyricsMeta
        val k = "$tid:${got.first}:${got.second.length}:${got.second.hashCode()}:${meta.hashCode()}"
        if (k == pushedKey) return
        pushedKey = k
        lyrics.push(tid, got.second, session.lyricsSource.ifEmpty { "Mild Lyrics on ${p.device}" }, fold, meta)
    }
}
