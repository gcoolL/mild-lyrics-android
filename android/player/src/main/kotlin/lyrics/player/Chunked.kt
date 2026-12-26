package lyrics.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * YouTube's audio read in bounded ranges.
 *
 * googlevideo.com serves an open-ended request at about the speed it plays
 * (measured 2026-11-23: 475 KB in 15 s), so the player could never get ahead:
 * the next song was never pre-loaded and a seek forward waited on the network.
 * The same file asked for in ranges comes whole in half a second. Everything
 * else passes straight through.
 */
@UnstableApi
class Chunked(private val upstream: DataSource) : DataSource {

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource() = Chunked(upstream.createDataSource())
    }

    private var through = false
    private var spec: DataSpec? = null
    private var pos = 0L
    private var end = -1L               // exclusive; -1 while the size is unknown
    private var chunkLeft = 0L
    private var chunkShort = false      // the last chunk came back short: the file ended

    override fun addTransferListener(l: TransferListener) = upstream.addTransferListener(l)

    override fun open(dataSpec: DataSpec): Long {
        through = dataSpec.uri.host?.endsWith("googlevideo.com") != true
        if (through) return upstream.open(dataSpec)
        spec = dataSpec
        pos = dataSpec.position
        end = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> pos + dataSpec.length
            else -> dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() ?: -1L
        }
        chunkShort = false
        openChunk()
        return if (end >= 0) end - pos else C.LENGTH_UNSET.toLong()
    }

    private fun openChunk() {
        val s = spec!!
        val want = if (end >= 0) minOf(CHUNK, end - pos) else CHUNK
        val got = upstream.open(s.subrange(pos - s.position, want))
        if (end < 0) {
            // "bytes 0-1048575/3264188": the size, for the chunks after this one.
            upstream.responseHeaders["Content-Range"]?.firstOrNull()
                ?.substringAfterLast('/')?.trim()?.toLongOrNull()?.let { end = it }
        }
        chunkLeft = if (got == C.LENGTH_UNSET.toLong()) want else got
        chunkShort = got != C.LENGTH_UNSET.toLong() && got < want
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (through) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        var r = C.RESULT_END_OF_INPUT
        for (attempt in 0..1) {
            if (end in 0..pos) return C.RESULT_END_OF_INPUT
            if (chunkLeft > 0) {
                r = upstream.read(buffer, offset, length)
                if (r != C.RESULT_END_OF_INPUT) break
            }
            // This chunk is done: the next one, unless the file is.
            if (chunkShort) return over()
            upstream.close()
            if (end in 0..pos) return C.RESULT_END_OF_INPUT
            openChunk()
        }
        if (r == C.RESULT_END_OF_INPUT) return over()
        pos += r
        chunkLeft -= r
        return r
    }

    /** The host stopped sending: the end only where the file ends, else the song would end in the middle. */
    private fun over(): Int {
        if (end >= 0 && pos < end) throw java.io.EOFException("the stream ended early: $pos of $end bytes")
        return C.RESULT_END_OF_INPUT
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    companion object {
        /** About a minute of audio: fast to fetch, and a seek opens a fresh one where it lands. */
        const val CHUNK = 1L shl 20
    }
}
