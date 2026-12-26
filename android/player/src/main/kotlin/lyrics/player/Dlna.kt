package lyrics.player

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** A song as a speaker is given it: where to fetch it, and what to show. */
class Served(val url: String, val mime: String, val title: String, val artist: String, val art: String, val length: Double)

/**
 * A DLNA/UPnP media renderer, which a Sonos is too: the desktop's `cast.py`, with nothing but sockets
 * (Android refuses plain http to its own). Every call blocks, and throws where the device does not answer.
 */
class Dlna private constructor(val name: String, val host: String, private val avt: String, private val rc: String) {
    /** playing, paused, loading or stopped; the place in whole seconds, null where it does not say; 0 is an unknown length. */
    class At(val state: String, val pos: Double?, val length: Double)
    /** The device answered, and would not. */
    class Refused(why: String) : IOException(why)

    fun load(s: Served) {
        val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${esc(s.title)}</dc:title>" +
            "<upnp:artist>${esc(s.artist)}</upnp:artist><dc:creator>${esc(s.artist)}</dc:creator>" +
            (if (s.art.startsWith("http")) "<upnp:albumArtURI>${esc(s.art)}</upnp:albumArtURI>" else "") +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:${esc(s.mime)}:*\"" +
            (if (s.length > 0) " duration=\"${clock(s.length)}\"" else "") + ">${esc(s.url)}</res></item></DIDL-Lite>"
        soap(avt, AVT, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to s.url, "CurrentURIMetaData" to didl)
        play()
    }

    fun play() { soap(avt, AVT, "Play", "InstanceID" to 0, "Speed" to 1) }
    fun pause() { soap(avt, AVT, "Pause", "InstanceID" to 0) }
    fun stop() { soap(avt, AVT, "Stop", "InstanceID" to 0) }
    fun seek(secs: Double) { soap(avt, AVT, "Seek", "InstanceID" to 0, "Unit" to "REL_TIME", "Target" to clock(secs)) }
    fun volume(v: Float) {
        if (rc.isNotEmpty()) soap(rc, RC, "SetVolume", "InstanceID" to 0, "Channel" to "Master", "DesiredVolume" to (v.coerceIn(0f, 1f) * 100).roundToInt())
    }
    fun volume(): Float? = if (rc.isEmpty()) null else
        tag(soap(rc, RC, "GetVolume", "InstanceID" to 0, "Channel" to "Master"), "CurrentVolume").toIntOrNull()?.let { (it / 100f).coerceIn(0f, 1f) }

    fun at(): At {
        val state = when (tag(soap(avt, AVT, "GetTransportInfo", "InstanceID" to 0), "CurrentTransportState")) {
            "PLAYING" -> "playing"; "PAUSED_PLAYBACK" -> "paused"; "STOPPED", "NO_MEDIA_PRESENT" -> "stopped"; else -> "loading"
        }
        val p = soap(avt, AVT, "GetPositionInfo", "InstanceID" to 0)
        return At(state, seconds(tag(p, "RelTime")), seconds(tag(p, "TrackDuration")) ?: 0.0)
    }

    private fun soap(url: String, service: String, action: String, vararg args: Pair<String, Any>): String =
        http(url, "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:$action xmlns:u=\"$service\">" +
            args.joinToString("") { (k, v) -> "<$k>${esc(v.toString())}</$k>" } + "</u:$action></s:Body></s:Envelope>",
            "Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPACTION: \"$service#$action\"\r\n")

    companion object {
        private const val RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
        private const val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val RC = "urn:schemas-upnp-org:service:RenderingControl:1"
        private const val TIMEOUT = 4000
        private const val MOST = 1 shl 20       // an answer longer than this is no speaker's

        /** What is at [location], a description's address; throws where it is no renderer. */
        fun open(location: String): Dlna {
            val x = http(location)
            val base = tag(x, "URLBase").ifEmpty { location }
            fun control(type: String) = Regex("<(?:\\w+:)?service>(.*?)</(?:\\w+:)?service>", RegexOption.DOT_MATCHES_ALL).findAll(x)
                .firstOrNull { tag(it.value, "serviceType").startsWith(type.dropLast(1)) }
                ?.let { URI(base).resolve(tag(it.value, "controlURL")).toString() }.orEmpty()
            val avt = control(AVT)
            if (avt.isEmpty()) throw IOException("not a renderer")
            val host = URI(location).host
            return Dlna(tag(x, "friendlyName").ifEmpty { host }, host, avt, control(RC))
        }

        /** Asks the local network for renderers and gives each one that answers to [found]. Blocks for [ms]. */
        fun search(ms: Long = 4000, found: (Dlna) -> Unit) {
            val ask = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $RENDERER\r\n\r\n").toByteArray()
            val seen = HashSet<String>(); val hosts = HashSet<String>()
            MulticastSocket(0).use { s ->
                s.soTimeout = 300
                val until = System.nanoTime() + ms * 1_000_000
                var asked = 0
                while (System.nanoTime() < until) {
                    // Asked twice: a datagram may be lost.
                    if (asked < 2 && System.nanoTime() > until - ms * 1_000_000 + asked * 700_000_000L) {
                        asked++
                        for (n in networks()) runCatching {
                            s.networkInterface = n
                            s.send(DatagramPacket(ask, ask.size, InetAddress.getByName("239.255.255.250"), 1900))
                        }
                    }
                    val p = DatagramPacket(ByteArray(4096), 4096)
                    try { s.receive(p) } catch (e: SocketTimeoutException) { continue }
                    val at = Regex("(?im)^location:\\s*(\\S+)").find(String(p.data, 0, p.length, Charsets.ISO_8859_1))?.groupValues?.get(1) ?: continue
                    if (!seen.add(at)) continue
                    // One device may answer for several of its parts.
                    runCatching { open(at) }.getOrNull()?.takeIf { hosts.add(it.host + it.name) }?.let(found)
                }
            }
        }

        private fun networks() = NetworkInterface.getNetworkInterfaces().toList().filter { n ->
            n.isUp && !n.isLoopback && n.supportsMulticast() && n.inetAddresses.toList().any { it is Inet4Address && it.isSiteLocalAddress } }

        /** This phone's address on the network [host] is on; no packet is sent. */
        fun mine(host: String): String? = runCatching { DatagramSocket().use { it.connect(InetSocketAddress(host, 9)); it.localAddress.hostAddress } }.getOrNull()

        fun clock(secs: Double): String = secs.toInt().coerceAtLeast(0).let { "%d:%02d:%02d".format(java.util.Locale.ROOT, it / 3600, it / 60 % 60, it % 60) }

        fun seconds(text: String): Double? = Regex("(\\d+):(\\d\\d):(\\d\\d(?:\\.\\d+)?)").matchEntire(text.trim())
            ?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toDouble() }

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#x27;")
        private fun plain(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#x27;", "'").replace("&#39;", "'").replace("&amp;", "&")
        private fun tag(xml: String, name: String) = Regex("<(?:\\w+:)?$name(?:\\s[^>]*)?>([^<]*)</").find(xml)?.groupValues?.get(1)?.let { plain(it).trim() }.orEmpty()

        /** Only on the local network: a literal private address, which is all a renderer's description may send us to. */
        private fun http(url: String, body: String? = null, head: String = ""): String {
            val u = URI(url)
            val ip = u.host.orEmpty().takeIf { Regex("[0-9.]+").matches(it) }?.let { InetAddress.getByName(it) }
            if (u.scheme != "http" || ip == null || !(ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isLoopbackAddress)) throw IOException("not on this network")
            val port = if (u.port > 0) u.port else 80
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), TIMEOUT)
                s.soTimeout = TIMEOUT
                val b = body?.toByteArray()
                val path = u.rawPath.orEmpty().ifEmpty { "/" } + (u.rawQuery?.let { "?$it" } ?: "")
                s.getOutputStream().apply {
                    write(("${if (b == null) "GET" else "POST"} $path HTTP/1.1\r\nHost: ${u.host}:$port\r\n$head" +
                        (if (b == null) "" else "Content-Length: ${b.size}\r\n") + "Connection: close\r\n\r\n").toByteArray() + (b ?: ByteArray(0)))
                    flush()
                }
                val inp = BufferedInputStream(s.getInputStream())
                val status = line(inp).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("no answer")
                var size = -1; var chunked = false
                while (true) {
                    val h = line(inp).ifEmpty { null } ?: break
                    if (h.startsWith("Content-Length:", true)) size = h.substringAfter(':').trim().toIntOrNull() ?: -1
                    if (h.startsWith("Transfer-Encoding:", true) && "chunked" in h.lowercase()) chunked = true
                }
                val out = ByteArrayOutputStream()
                fun take(n: Int) { val buf = ByteArray(8192); var left = n
                    while (left != 0) { val k = inp.read(buf, 0, if (left < 0) buf.size else minOf(left, buf.size)); if (k < 0) break
                        out.write(buf, 0, k); if (left > 0) left -= k; if (out.size() > MOST) throw IOException("too long") } }
                if (chunked) while (true) { val n = line(inp).substringBefore(';').trim().toIntOrNull(16) ?: break; if (n <= 0) break; take(n); line(inp) }
                else take(size)
                val text = out.toString("UTF-8")
                if (status !in 200..299) throw Refused("$status ${tag(text, "errorCode")} ${tag(text, "errorDescription")}".trim())
                return text
            }
        }

        private fun line(inp: InputStream): String {
            val sb = StringBuilder()
            while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()); if (sb.length > 8192) throw IOException("too long") }
            return sb.toString()
        }
    }
}

/**
 * One song at a time on a [Dlna], as a player sees it: the desktop's `CastPlayer`. The device is asked on a
 * thread of its own, every [POLL_MS]; everything else, and what it calls, is on whatever [post] runs on.
 */
class Speaker(val dev: Dlna, private val post: (() -> Unit) -> Unit, private val now: () -> Double = { System.nanoTime() / 1e9 }) {
    var changed: () -> Unit = {}
    /** The song came to its end. */
    var ended: () -> Unit = {}
    /** It cannot be played, or the device is gone: why. */
    var broke: (String) -> Unit = {}

    var playing = false; private set
    /** The song is not sounding yet. */
    var loading = false; private set
    var length = 0.0; private set
    var volume: Float? = null; private set
    private var pos = 0.0
    private var at = now()
    private var lead: Double? = null            // the most (reported - elapsed) seen: a whole second hides where in it we are
    private var song: (() -> Served?)? = null   // not given to the device yet
    private var sent = false
    private var loadedAt = 0.0
    private var seekAt = -9.0
    private var toldAt = -9.0                   // our own play or pause: what the device says just after may be from before it
    private var fails = 0
    private var gen = 0
    @Volatile private var closed = false
    private val work: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mild-speaker").apply { isDaemon = true } }

    init {
        ask("volume") { val v = dev.volume(); post { volume = v; changed() } }
        work.scheduleWithFixedDelay(::poll, POLL_MS, POLL_MS, TimeUnit.MILLISECONDS)
    }

    private fun ask(what: String, f: () -> Unit) {
        val of = gen
        work.execute { if (!closed) try { f() } catch (e: Exception) { post { if (!closed && (gen == of) && what != "volume") broke(said(e)) } } }
    }

    private class NoSound : IOException()
    private fun said(e: Throwable) = when (e) {
        is NoSound -> "no sound for this song"
        is Dlna.Refused -> "it cannot play this (${e.message})"
        else -> "no answer"
    }

    /** Another song, from [from] seconds. Paused, it is given to the device only once it is to play. */
    fun load(song: () -> Served?, from: Double, length: Double, play: Boolean) {
        gen++
        this.song = song; sent = false
        pos = from; at = now(); lead = null; this.length = length
        playing = play; loading = true
        if (play) send() else { loading = false; if (gen > 1) ask("stop") { runCatching { dev.stop() } } }
        changed()
    }

    private fun send() {
        val of = gen; val from = pos; val it = song ?: return
        sent = true; loading = true; loadedAt = now()
        ask("load") {
            val s = it() ?: throw NoSound()
            if (of != gen) return@ask
            dev.load(s)
            post { if (of == gen) loadedAt = now() }
            if (from > 1) {
                // A device seeks only once it plays the new link.
                val until = System.nanoTime() + 6_000_000_000
                while (of == gen && !closed && System.nanoTime() < until && dev.at().state != "playing") Thread.sleep(200)
                if (of == gen) { dev.seek(from); post { if (of == gen) moved(from) } }
            }
            post { if (of == gen && !playing) ask("pause") { dev.pause() } }
        }
    }

    private fun moved(to: Double) { pos = to; at = now(); lead = null; seekAt = at }

    fun play() {
        if (playing) return
        playing = true; at = now(); toldAt = at
        if (sent) ask("play") { dev.play() } else send()
        changed()
    }

    fun pause() {
        if (!playing) return
        pos = position(); at = now(); lead = null
        playing = false; toldAt = at
        // While it loads, the load itself pauses it at the end.
        if (sent && !loading) ask("pause") { dev.pause() }
        changed()
    }

    fun seek(to: Double) {
        moved(to)
        if (sent) ask("seek") { dev.seek(to) }
        changed()
    }

    fun volume(v: Float) { volume = v; val want = v; ask("volume") { if (volume == want) dev.volume(want) } }

    fun position(): Double {
        val p = pos + if (playing && !loading) now() - at else 0.0
        return (if (length > 0) minOf(p, length) else p).coerceAtLeast(0.0)
    }

    /** Lets go of the device, stopped. */
    fun close() {
        closed = true; gen++
        work.execute { runCatching { dev.stop() } }
        work.shutdown()
    }

    private fun poll() {
        if (closed || !sent) return
        val of = gen; val t = now()
        val got = runCatching { dev.at() }
        val mid = (t + now()) / 2
        post { if (of == gen && !closed) got.fold({ fails = 0; took(it, mid) }, { if (++fails >= 12) broke(said(it)) }) }
    }

    private fun took(got: Dlna.At, t: Double) {
        if (got.length > 0) length = got.length
        val fresh = t - loadedAt < 6            // the last song's "stopped" is not this one's end
        if (got.pos != null && t - seekAt > 1 && (got.state == "playing" || got.state == "paused")) {
            if (got.state == "paused") { if (!playing) { if (got.pos > pos || pos - got.pos > 1) pos = got.pos; at = t } }
            else {
                // The true place is within the second above what is reported, so the largest lead since the last seek is the closest.
                val l = got.pos - t; val had = lead
                if (had == null || l > had || had - l > 1.5) lead = l
                pos = lead!! + t + 0.5 * POLL_MS / 1000; at = t
            }
        }
        when (got.state) {
            "playing" -> { if (loading) { loading = false; at = t }; if (!playing && !fresh && t - toldAt > 1.5) playing = true }
            "paused" -> if (playing && !fresh && t - seekAt > 1 && t - toldAt > 1.5) { pos = position(); at = t; playing = false }
            // Given the song and never heard: some say nothing about one they cannot play.
            "stopped" -> if (loading) { if (playing && t - loadedAt > 10) broke("it did not start this song") }
            else if (!fresh && playing) {
                val here = position()
                // Stopped part-way, from its own remote: a pause here, not the song's end.
                if (length > 0 && here < length - 4) { pos = here; at = t; playing = false; sent = false }
                else { if (length > 0) pos = length; at = t; sent = false; ended(); return }
            }
        }
        if (abs(t - at) < 1) changed()
    }

    companion object { const val POLL_MS = 250L }
}
