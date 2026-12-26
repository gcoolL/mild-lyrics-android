package lyrics.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** What Cast needs to start: Google's own media receiver, no app of ours on the TV. */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder().setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID).build()
    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/**
 * The phone's own songs, served on the local network for a Cast device to
 * fetch: a speaker cannot read `content://`. One port, a random token per
 * song, byte ranges answered so the receiver can seek.
 */
class LanServer(private val ctx: Context) {
    private class Song(val uri: Uri, val mime: String) { @Volatile var size = -1L }
    private val songs = ConcurrentHashMap<String, Song>()
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "mild-lan").apply { isDaemon = true } }

    val port: Int get() = server?.localPort ?: 0

    fun start() {
        if (server != null) return
        val s = ServerSocket(0)
        server = s
        pool.execute {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                pool.execute { runCatching { serve(c) }; runCatching { c.close() } }
            }
        }
    }

    fun stop() { runCatching { server?.close() }; server = null; songs.clear() }

    /**
     * A link a device on the same network can fetch [uri] from, or null off a network. With [toward], a device's
     * address, any uri the player can read is passed on, a stream's too: many speakers know no https.
     */
    fun linkFor(uri: Uri, toward: String? = null, mime: String = ""): String? {
        val ip = (if (toward != null) Dlna.mine(toward) else null) ?: lanIp() ?: return null
        start()
        val token = java.util.UUID.randomUUID().toString().replace("-", "")
        songs[token] = Song(uri, mime)
        return "http://$ip:$port/s/$token${EXT[mime].orEmpty()}"
    }

    /** What [linkFor] was given a type for: read as the player reads it, whatever it is. */
    private fun pass(c: Socket, song: Song, range: String?, head: Boolean) {
        val out = c.getOutputStream()
        fun open(from: Long, n: Long): Pair<androidx.media3.datasource.DataSource, Long> {
            val d = MildPlayer.reads(ctx).createDataSource()
            return d to d.open(androidx.media3.datasource.DataSpec.Builder().setUri(song.uri).setPosition(from).setLength(n).build())
        }
        if (song.size < 0) open(0, androidx.media3.common.C.LENGTH_UNSET.toLong()).let { (d, n) -> d.close(); song.size = n }
        val size = song.size
        val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }?.takeIf { size > 0 }
        var from = 0L; var to = size - 1
        m?.destructured?.let { (a, b) ->
            if (a.isNotEmpty()) { from = a.toLong(); if (b.isNotEmpty()) to = minOf(b.toLong(), size - 1) } else if (b.isNotEmpty()) from = (size - b.toLong()).coerceAtLeast(0)
        }
        if (size > 0 && from >= size) { out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
        out.write(("HTTP/1.1 ${if (m != null) "206 Partial Content" else "200 OK"}\r\nContent-Type: ${song.mime}\r\nAccept-Ranges: bytes\r\n" +
            (if (size > 0) "Content-Length: ${to - from + 1}\r\n" else "") + (if (m != null) "Content-Range: bytes $from-$to/$size\r\n" else "") + "Connection: close\r\n\r\n").toByteArray())
        if (head) return
        val (d, _) = open(from, if (size > 0) to - from + 1 else androidx.media3.common.C.LENGTH_UNSET.toLong())
        try { val buf = ByteArray(64 * 1024); while (true) { val k = d.read(buf, 0, buf.size); if (k < 0) break; out.write(buf, 0, k) } } finally { d.close() }
        out.flush()
    }

    private fun serve(c: Socket) {
        val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val first = input.readLine() ?: return
        var range: String? = null
        while (true) {
            val h = input.readLine() ?: break
            if (h.isEmpty()) break
            if (h.startsWith("Range:", true)) range = h.substringAfter(':').trim()
        }
        val parts = first.split(' ')
        val head = parts.getOrNull(0) == "HEAD"
        val token = parts.getOrNull(1)?.removePrefix("/s/").orEmpty().substringBefore('.')
        val out = c.getOutputStream()
        val song = songs[token]
        if (song != null && song.mime.isNotEmpty()) return pass(c, song, range, head)
        val uri = song?.uri
        if (uri == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
        val cr = ctx.contentResolver
        val size = runCatching { cr.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        val type = cr.getType(uri) ?: "audio/mpeg"
        var from = 0L; var to = size - 1
        val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
        if (m != null && size > 0) {
            val (a, b) = m.destructured
            if (a.isNotEmpty()) from = a.toLong()
            if (b.isNotEmpty()) to = minOf(b.toLong(), size - 1)
            if (a.isEmpty() && b.isNotEmpty()) { from = size - b.toLong(); to = size - 1 }
        }
        val len = if (size > 0) to - from + 1 else -1L
        val status = if (m != null && size > 0) "206 Partial Content" else "200 OK"
        val sb = StringBuilder("HTTP/1.1 $status\r\nContent-Type: $type\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n")
        if (len >= 0) sb.append("Content-Length: $len\r\n")
        if (m != null && size > 0) sb.append("Content-Range: bytes $from-$to/$size\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray())
        if (head) return
        cr.openInputStream(uri)?.use { src ->
            var skip = from
            while (skip > 0) { val k = src.skip(skip); if (k <= 0) break; skip -= k }
            val buf = ByteArray(64 * 1024)
            var left = if (len >= 0) len else Long.MAX_VALUE
            while (left > 0) {
                val k = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (k <= 0) break
                out.write(buf, 0, k); left -= k
            }
        }
        out.flush()
    }

    private companion object {
        /** Some speakers go by the name's ending. */
        val EXT = mapOf("audio/mp4" to ".m4a", "audio/mpeg" to ".mp3", "audio/flac" to ".flac", "audio/ogg" to ".ogg", "audio/wav" to ".wav",
                        "audio/x-wav" to ".wav", "audio/aac" to ".aac", "audio/webm" to ".webm", "image/jpeg" to ".jpg")
    }

    private fun lanIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}

/** The DLNA speakers and TVs on this network, for the screen that picks one. */
object LanSpeakers {
    internal var caster: Caster? = null
    /** The one playing. */
    var now: Dlna? = null
        internal set
    /** Looks for them; blocks for a few seconds. */
    fun search(found: (Dlna) -> Unit) = Dlna.search(found = found)
    /** On the main thread. */
    @OptIn(UnstableApi::class)
    fun play(on: Dlna) { caster?.toSpeaker(on) ?: PlayerNews.say("Play a song first") }
    @OptIn(UnstableApi::class)
    fun stop() { caster?.offSpeaker(play = true) }
}

/**
 * Casting: while a Cast session is up, the session's player is a CastPlayer
 * carrying the same queue from the same place, and the phone's own player
 * waits paused; when it ends, the phone takes the queue back where the
 * speaker had got to. The lyrics follow whichever is playing, because they
 * follow the session.
 */
@OptIn(UnstableApi::class)
class Caster(private val ctx: Context, private val exo: ExoPlayer, private val session: () -> MediaSession?,
             private val station: Station) {
    private var cast: CastPlayer? = null
    private val lan = LanServer(ctx)
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "mild-cast").apply { isDaemon = true } }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun start() {
        LanSpeakers.caster = this
        val cc = runCatching { CastContext.getSharedInstance(ctx) }.getOrNull() ?: return
        val p = CastPlayer(cc)
        cast = p
        p.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() = toCast()
            override fun onCastSessionUnavailable() = toPhone()
        })
        if (p.isCastSessionAvailable) toCast()
    }

    fun stop() {
        if (LanSpeakers.caster === this) LanSpeakers.caster = null
        speaker?.let { it.release(); speaker = null; locks(false) }
        LanSpeakers.now = null
        cast?.setSessionAvailabilityListener(null)
        cast?.release(); cast = null
        lan.stop()
    }

    private fun mimeOf(uri: Uri, url: String): String = when {
        uri.scheme == "content" -> ctx.contentResolver.getType(uri) ?: "audio/mpeg"
        url.contains("mime=") -> Uri.parse(url).getQueryParameter("mime") ?: "audio/mp4"
        url.contains(".m3u8") -> "application/x-mpegURL"
        else -> "audio/mpeg"
    }

    /** An item the receiver can fetch, or null for one it cannot reach. Blocking (a stream is resolved). */
    private fun forCast(item: MediaItem): MediaItem? {
        val uri = item.localConfiguration?.uri ?: return null
        val url = when (uri.scheme) {
            "content", "file" -> lan.linkFor(uri)
            "stream" -> uri.schemeSpecificPart.toLongOrNull()?.let { station.castLink(it) }?.let {
                if (it.startsWith("content:") || it.startsWith("file:")) lan.linkFor(Uri.parse(it)) else it }
            "http", "https" -> uri.toString()
            else -> null
        } ?: return null
        return item.buildUpon().setUri(url).setMimeType(mimeOf(uri, url)).build()
    }

    private fun toCast() {
        val p = cast ?: return
        if (speaker != null) offSpeaker(play = true)
        val n = exo.mediaItemCount
        if (n == 0) return
        val items = (0 until n).map { exo.getMediaItemAt(it) }
        val at = exo.currentMediaItemIndex
        val pos = exo.currentPosition
        val playing = exo.isPlaying
        exo.pause()
        io.execute {
            // The song playing first, so the speaker starts at once; the rest after it.
            val got = items.mapIndexed { i, it -> i to forCast(it) }.filter { it.second != null }
            main.post {
                val list = got.map { it.second!! }
                val start = got.indexOfFirst { it.first == at }.coerceAtLeast(0)
                if (list.isEmpty()) { PlayerNews.say("Nothing here can be cast"); return@post }
                p.setMediaItems(list, start, pos)
                p.playWhenReady = playing
                p.prepare()
                session()?.player = p
                station.override = p
                p.addListener(follow)
                exo.addListener(more)
                PlayerNews.say("Playing on the speaker")
            }
        }
    }

    /** The speaker moved on: autoplay tops the queue up from where it is. */
    private val follow = object : Player.Listener {
        override fun onMediaItemTransition(item: MediaItem?, reason: Int) { station.fillUp() }
    }

    /** Songs autoplay (or anything else) added to the phone's queue go to the speaker too. */
    private val more = object : Player.Listener {
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
            val p: Player = speaker ?: cast ?: return
            val have = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.toSet()
            val fresh = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it) }.filter { it.mediaId !in have }
            if (fresh.isEmpty()) return
            if (p === speaker) { p.addMediaItems(fresh); return }
            io.execute {
                val got = fresh.mapNotNull { forCast(it) }
                main.post { if (cast === p && got.isNotEmpty()) p.addMediaItems(got) }
            }
        }
    }

    // ---------------------------------------------------------------- a DLNA speaker

    private var speaker: DlnaPlayer? = null
    private var awake: android.os.PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    /** The phone serves the song and asks after it, with its screen off too. */
    private fun locks(on: Boolean) {
        runCatching { awake?.release() }; runCatching { wifi?.release() }
        awake = null; wifi = null
        if (!on) return
        runCatching { awake = ctx.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mild:speaker").apply { acquire(6 * 3600_000L) } }
        @Suppress("DEPRECATION")
        runCatching { wifi = ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "mild:speaker").apply { acquire() } }
    }

    private fun lengthOf(item: MediaItem): Double = item.mediaId.toLongOrNull()?.let { station.trackOf(it) }?.length ?: 0.0

    /** An item as a speaker can fetch it, always from the phone. Blocking. */
    private fun forSpeaker(dev: Dlna, item: MediaItem): Served? {
        val uri = item.localConfiguration?.uri ?: return null
        val from = when (uri.scheme) {
            "content", "file", "http", "https" -> uri
            "stream" -> uri.schemeSpecificPart.toLongOrNull()?.let { station.castLink(it, plain = true) }?.let(Uri::parse)
            else -> null
        } ?: return null
        val mime = mimeOf(from, from.toString()).substringBefore(';')
        val m = item.mediaMetadata
        val art = m.artworkUri?.let { if (it.scheme?.startsWith("http") == true) it.toString() else lan.linkFor(it, dev.host, "image/jpeg") }.orEmpty()
        return Served(lan.linkFor(from, dev.host, mime) ?: return null, mime, m.title?.toString().orEmpty(), m.artist?.toString().orEmpty(), art, lengthOf(item))
    }

    /** The queue on [dev], from where it is; with nothing queued, it waits there for a song. */
    fun toSpeaker(dev: Dlna) {
        val was = station.override ?: exo
        val playing = was.playWhenReady && was.playbackState != Player.STATE_ENDED
        if (speaker != null) offSpeaker(play = false)
        if (station.override != null) runCatching { CastContext.getSharedInstance(ctx).sessionManager.endCurrentSession(true) }
        if (station.override != null) toPhone()
        val order = station.playOrder(exo)
        if (order.isEmpty()) { PlayerNews.say("Play a song first"); return }
        val p = DlnaPlayer(dev, { forSpeaker(dev, it) }, ::lengthOf, { exo.pauseAtEndOfMediaItems }) { why ->
            PlayerNews.say("Back on the phone: $why"); offSpeaker(play = false)
        }
        val at = order.indexOf(exo.currentMediaItemIndex).coerceAtLeast(0)
        // The phone's clock runs on past a song's end while the next one is still on its way.
        val pos = exo.currentPosition.let { if (exo.duration > 0) it.coerceAtMost(maxOf(0L, exo.duration - 1000)) else it }
        exo.pause()
        p.repeatMode = exo.repeatMode
        p.playWhenReady = playing
        // The order it plays in, shuffled or not: the speaker's queue is a plain one.
        p.setMediaItems(order.map { exo.getMediaItemAt(it) }, at, pos)
        speaker = p; LanSpeakers.now = dev
        locks(true)
        session()?.player = p
        station.override = p
        p.addListener(follow)
        exo.addListener(more)
        PlayerNews.say("Playing on ${dev.name}")
    }

    /** Back on the phone, where the speaker had got to, with what was queued there meanwhile. */
    fun offSpeaker(play: Boolean) {
        val p = speaker ?: return
        val on = play && p.playWhenReady
        p.removeListener(follow); exo.removeListener(more)
        val pos = p.currentPosition
        val id = p.currentMediaItem?.mediaId
        val have = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId }.toMutableList()
        for (i in 0 until p.mediaItemCount) {
            val it = p.getMediaItemAt(i)
            if (it.mediaId in have) continue
            val after = if (i == 0) 0 else have.indexOf(p.getMediaItemAt(i - 1).mediaId) + 1
            exo.addMediaItem(after, it); have.add(after, it.mediaId)
        }
        exo.repeatMode = p.repeatMode
        session()?.player = exo
        station.override = null
        have.indexOf(id).takeIf { it >= 0 }?.let { exo.seekTo(it, pos) }
        speaker = null; LanSpeakers.now = null
        p.release(); locks(false)
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        if (on) exo.play()
    }

    private fun toPhone() {
        val p = cast ?: return
        p.removeListener(follow)
        exo.removeListener(more)
        val pos = p.currentPosition
        val id = p.currentMediaItem?.mediaId
        session()?.player = exo
        station.override = null
        val idx = (0 until exo.mediaItemCount).firstOrNull { exo.getMediaItemAt(it).mediaId == id }
        if (idx != null) exo.seekTo(idx, pos)
        PlayerNews.say("Back on the phone")
    }
}
