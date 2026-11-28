package lyrics.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A paired device's own file, read over the local network (Mild Connect).
 *
 * The computer serves a song only it has at `http://<its LAN address>:<port>/…`,
 * and Android refuses plain http to the system's HTTP stacks, so every such
 * song failed to open and the player skipped on. This reads those, and only
 * those -- a literal private IPv4 address -- over a plain socket, with a byte
 * range so seeking works; everything else goes to [upstream] as before.
 */
@UnstableApi
class LanHttp(private val upstream: DataSource) : DataSource {
    class Factory(private val up: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = LanHttp(up.createDataSource())
    }

    private var mine = false
    private var sock: Socket? = null
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var left = 0L                       // bytes still to read; -1: until the server closes

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        if (!isLan(dataSpec.uri)) { mine = false; return upstream.open(dataSpec) }
        mine = true
        uri = dataSpec.uri
        val host = dataSpec.uri.host!!
        val port = if (dataSpec.uri.port > 0) dataSpec.uri.port else 80
        val s = Socket()
        sock = s
        s.connect(InetSocketAddress(host, port), 5000)
        s.soTimeout = 15000
        val end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) (dataSpec.position + dataSpec.length - 1).toString() else ""
        val path = (dataSpec.uri.encodedPath ?: "/") + (dataSpec.uri.encodedQuery?.let { "?$it" } ?: "")
        s.getOutputStream().apply {
            write(("GET $path HTTP/1.1\r\nHost: $host:$port\r\nRange: bytes=${dataSpec.position}-$end\r\n" +
                   "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
            flush()
        }
        val inp = BufferedInputStream(s.getInputStream(), 64 * 1024)
        input = inp
        val status = line(inp).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("no answer from the other device")
        var length = -1L
        while (true) {
            val h = line(inp)
            if (h.isEmpty()) break
            if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toLongOrNull() ?: -1L
        }
        when (status) {
            206 -> {}
            200 -> {                                // no range answered: skip to the place asked for
                var skip = dataSpec.position
                while (skip > 0) { val n = inp.skip(skip); if (n <= 0) throw IOException("the file ended early"); skip -= n }
                if (length >= 0) length -= dataSpec.position
            }
            else -> throw IOException("the other device answered $status")
        }
        left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else length
        return if (left >= 0) left else C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!mine) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val want = if (left > 0) minOf(length.toLong(), left).toInt() else length
        val n = input!!.read(buffer, offset, want)
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (left > 0) left -= n
        return n
    }

    override fun getUri(): Uri? = if (mine) uri else upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = if (mine) emptyMap() else upstream.responseHeaders

    override fun close() {
        if (!mine) { upstream.close(); return }
        runCatching { sock?.close() }
        sock = null; input = null
    }

    private fun line(inp: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 8192) throw IOException("a header too long")
        }
        return sb.toString()
    }

    companion object {
        /** http to a literal private IPv4 address: the local network, nothing else. */
        fun isLan(u: Uri): Boolean {
            if (u.scheme != "http") return false
            val p = u.host?.split('.')?.mapNotNull { it.toIntOrNull() } ?: return false
            if (p.size != 4 || p.any { it !in 0..255 }) return false
            return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
        }
    }
}
