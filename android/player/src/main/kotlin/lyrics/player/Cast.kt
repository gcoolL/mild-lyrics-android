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
    private val songs = ConcurrentHashMap<String, Uri>()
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

    /** A link a device on the same network can fetch [uri] from, or null off a network. */
    fun linkFor(uri: Uri): String? {
        val ip = lanIp() ?: return null
        start()
        val token = java.util.UUID.randomUUID().toString().replace("-", "")
        songs[token] = uri
        return "http://$ip:$port/s/$token"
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
        val token = parts.getOrNull(1)?.removePrefix("/s/").orEmpty()
        val out = c.getOutputStream()
        val uri = songs[token]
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

    private fun lanIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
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
            "stream" -> uri.schemeSpecificPart.toLongOrNull()?.let { station.resolveStream(it) }
            "http", "https" -> uri.toString()
            else -> null
        } ?: return null
        return item.buildUpon().setUri(url).setMimeType(mimeOf(uri, url)).build()
    }

    private fun toCast() {
        val p = cast ?: return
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
            val p = cast ?: return
            val have = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.toSet()
            val fresh = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it) }.filter { it.mediaId !in have }
            if (fresh.isEmpty()) return
            io.execute {
                val got = fresh.mapNotNull { forCast(it) }
                main.post { if (cast === p && got.isNotEmpty()) p.addMediaItems(got) }
            }
        }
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
