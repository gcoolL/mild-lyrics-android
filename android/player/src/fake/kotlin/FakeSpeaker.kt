package lyrics.player

import java.io.InputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.ServerSocket
import java.net.Socket
import java.net.URI

/** A stand-in DLNA speaker for the tests: it fetches the song as a real one would, and "plays" it by the clock. */
class FakeSpeaker(private val host: String = "127.0.0.1", val name: String = "Stand-in & Co", announce: Boolean = false) {
    private val server = ServerSocket(0)
    val location = "http://$host:${server.localPort}/d/desc.xml"
    val did = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile var fetched = ByteArray(0)
    @Volatile var type = ""
    @Volatile var meta = ""
    @Volatile var volume = 30
    @Volatile var refuse = false
    /** Takes a song and never plays it. */
    @Volatile var dumb = false
    private var state = "NO_MEDIA_PRESENT"; private var pos = 0.0; private var at = 0.0; private var length = 0.0
    private var loadUntil = 0.0
    private var next = ""

    private fun now() = System.nanoTime() / 1e9
    @Synchronized fun place(): Double { if (state == "PLAYING") { val t = now(); if (t > loadUntil) { pos += t - maxOf(at, loadUntil); at = t; if (pos >= length) { pos = 0.0; state = "STOPPED" } } }; return pos }
    @Synchronized fun remote(s: String) { place(); state = s; at = now() }
    fun close() = server.close()

    init {
        Thread { while (!server.isClosed) { val c = runCatching { server.accept() }.getOrNull() ?: break; Thread { runCatching { serve(c) }; c.close() }.start() } }.apply { isDaemon = true; start() }
        if (announce) Thread {
            MulticastSocket(1900).use { s ->
                val n = java.net.NetworkInterface.getByInetAddress(InetAddress.getByName(host))
                s.joinGroup(InetSocketAddress("239.255.255.250", 1900), n)
                while (!server.isClosed) {
                    val p = DatagramPacket(ByteArray(2048), 2048); s.receive(p)
                    if ("M-SEARCH" !in String(p.data, 0, p.length)) continue
                    val b = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: $location\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n".toByteArray()
                    s.send(DatagramPacket(b, b.size, p.socketAddress))
                }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun line(i: InputStream): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }
    private fun tag(x: String, n: String) = Regex("<$n>(.*?)</$n>", RegexOption.DOT_MATCHES_ALL).find(x)?.groupValues?.get(1).orEmpty().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#x27;", "'").replace("&amp;", "&")

    private fun fetch(url: String) {
        val u = URI(url)
        Socket(u.host, u.port).use { s ->
            s.getOutputStream().write("GET ${u.rawPath} HTTP/1.1\r\nHost: ${u.host}\r\nRange: bytes=0-\r\n\r\n".toByteArray())
            val i = s.getInputStream(); val status = line(i); if (" 20" !in status) throw java.io.IOException(status)
            while (true) { val h = line(i); if (h.isEmpty()) break; if (h.startsWith("Content-Type:")) type = h.substringAfter(": ") }
            fetched = i.readBytes()
        }
    }

    private fun serve(c: Socket) {
        val i = c.getInputStream(); line(i); var n = 0; var act = ""
        while (true) { val h = line(i); if (h.isEmpty()) break
            if (h.startsWith("Content-Length:", true)) n = h.substringAfter(':').trim().toInt()
            if (h.startsWith("SOAPACTION", true)) act = h.substringAfter('#').trim('"') }
        val body = String(ByteArray(n).also { b -> var k = 0; while (k < n) k += i.read(b, k, n - k) })
        fun out(s: String, status: String = "200 OK") { val b = s.toByteArray(); c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${b.size}\r\n\r\n".toByteArray() + b) }
        if (act.isEmpty()) return out("""<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><friendlyName>${name.replace("&", "&amp;")}</friendlyName>
            <deviceList><device><friendlyName>part</friendlyName><serviceList>
            <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>../avt?x=1</controlURL></service></serviceList></device></deviceList></device></root>""")
        if (!act.startsWith("Get")) did.add(act + when (act) { "Seek" -> " " + tag(body, "Target"); "SetVolume" -> " " + tag(body, "DesiredVolume"); else -> "" })
        if (refuse) return out("<s:Fault><errorCode>714</errorCode><errorDescription>Illegal MIME</errorDescription></s:Fault>", "500 Internal Server Error")
        var say = ""
        when (act) {
            "SetAVTransportURI" -> { next = tag(body, "CurrentURI"); meta = tag(body, "CurrentURIMetaData"); synchronized(this) { state = "STOPPED"; pos = 0.0
                length = Regex("duration=\"([^\"]+)").find(meta)?.let { Dlna.seconds(it.groupValues[1]) } ?: 60.0 } }
            "Play" -> { if (state != "PAUSED_PLAYBACK") { fetch(next); loadUntil = now() + 0.4 }; synchronized(this) { if (!dumb) state = "PLAYING"; at = now() } }
            "Pause" -> remote("PAUSED_PLAYBACK")
            "Stop" -> remote("STOPPED")
            "Seek" -> synchronized(this) { place(); pos = Dlna.seconds(tag(body, "Target"))!!; at = now() }
            "SetVolume" -> volume = tag(body, "DesiredVolume").toInt()
            "GetVolume" -> say = "<CurrentVolume>$volume</CurrentVolume>"
            "GetTransportInfo" -> { place(); say = "<CurrentTransportState>${if (state == "PLAYING" && now() < loadUntil) "TRANSITIONING" else state}</CurrentTransportState>" }
            "GetPositionInfo" -> say = "<TrackDuration>${Dlna.clock(length)}</TrackDuration><RelTime>${Dlna.clock(place())}</RelTime>"
        }
        out("""<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${act}Response xmlns:u="x">$say</u:${act}Response></s:Body></s:Envelope>""")
    }
}
