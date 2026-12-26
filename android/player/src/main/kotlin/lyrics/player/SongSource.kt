package lyrics.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import java.io.FileNotFoundException
import java.io.IOException

/** Nothing to read a song from: no link was given for it, or no connection and no copy here. */
class NoSource(why: String, val offline: Boolean) : IOException(why)

/** A song opened again half way came as another file: its bytes do not go on from the ones read. */
class OtherFile : IOException("the song came back as another file")

/** What went wrong with a read, as far as what to do next goes. */
enum class Trouble {
    /** The host will not honour this link; another one for the same song it will. */
    REFUSED,
    /** No link to be had. */
    NONE,
    OFFLINE,
    /** The connection: it comes back. */
    NET,
    /** Asking again does not help: a file that cannot be read, or not the one begun. */
    BROKEN;

    companion object {
        fun of(e: Throwable?): Trouble {
            for (t in generateSequence(e) { it.cause }.take(8)) when (t) {
                is NoSource -> return if (t.offline) OFFLINE else NONE
                is OtherFile, is ParserException, is FileNotFoundException, is HttpDataSource.CleartextNotPermittedException -> return BROKEN
                is HttpDataSource.InvalidResponseCodeException -> return if (t.responseCode in REFUSALS) REFUSED else NET
                is DataSourceException -> if (DataSourceException.isCausedByPositionOutOfRange(t)) return BROKEN
            }
            return if (generateSequence(e) { it.cause }.take(8).any { it is IOException }) NET else BROKEN
        }

        /** What a link that is dead, or was never good, answers. */
        val REFUSALS = setOf(401, 403, 404, 410)

        /**
         * How long before a read that failed for the [n]th time in a row is tried again, ms; null: give up.
         * A song being loaded this way still counts as playing: the phone stays awake for it and the
         * notification stays, neither of which holds once the player has stopped on an error.
         */
        fun wait(t: Trouble, n: Int): Long? = when (t) {
            REFUSED -> longArrayOf(0, 500, 2000).getOrNull(n - 1)
            NONE -> longArrayOf(2000).getOrNull(n - 1)
            OFFLINE -> if (n <= 8) minOf((n - 1) * 1000L, 5000L) else null         // about 25 s: Wi-Fi giving way to mobile data
            NET -> if (n <= 26) minOf((n - 1) * 1000L, 5000L) else null            // about two minutes
            BROKEN -> null
        }
    }
}

/** ExoPlayer asks here what to do about a read that failed. */
@UnstableApi
class Patience : DefaultLoadErrorHandlingPolicy() {
    // Given up on by the wait alone: with a small number here a read still being tried again counts as failed.
    override fun getMinimumLoadableRetryCount(dataType: Int) = Int.MAX_VALUE

    override fun getRetryDelayMsFor(info: LoadErrorInfo): Long {
        val u = info.loadEventInfo.dataSpec.uri
        // A file here, or a paired device's: media3's own three tries.
        if (u.scheme == "content" || u.scheme == "file" || LanHttp.isLan(u))
            return if (info.errorCount > 3) C.TIME_UNSET else super.getRetryDelayMsFor(info)
        return Trouble.wait(Trouble.of(info.exception), info.errorCount) ?: C.TIME_UNSET
    }
}

/**
 * A queued `stream:<id>` read from where the song is found at that moment ([find]); anything else as it is.
 *
 * One of these serves one song from start to end, and opens it again after each seek and each failed read,
 * by then maybe from another link, or from a file or a kept copy found since. The same file goes on where
 * it was; another one is said to be ([OtherFile]), and the player begins it anew at the same place. Read
 * on as if it were the same it was noise, or an early end of the song.
 */
@UnstableApi
class SongSource(private val upstream: DataSource, private val find: (Long) -> Station.Source) : DataSource {
    class Factory(private val upstream: DataSource.Factory, private val find: (Long) -> Station.Source) : DataSource.Factory {
        override fun createDataSource() = SongSource(upstream.createDataSource(), find)
    }

    private var begun: String? = null

    override fun addTransferListener(l: TransferListener) = upstream.addTransferListener(l)

    override fun open(spec: DataSpec): Long {
        val id = (if (spec.uri.scheme == "stream") spec.uri.schemeSpecificPart.toLongOrNull() else null) ?: return upstream.open(spec)
        val from = find(id)
        val file = fileOf(from.uri)
        if (begun != null && begun != file) throw OtherFile()
        return upstream.open(spec.buildUpon().setUri(from.uri).setKey(from.key).build()).also { begun = file }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = upstream.read(buffer, offset, length)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() = upstream.close()

    companion object {
        /** Which file an address opens: YouTube's by format and size, as each of its links is another address. */
        fun fileOf(uri: String): String {
            val u = Uri.parse(uri)
            if (u.host?.endsWith("googlevideo.com") != true) return uri.substringBefore('?')
            return listOf("itag", "clen").joinToString("-") { u.getQueryParameter(it).orEmpty() }
        }
    }
}

/** [upstream], with each link its host refuses told to [refused], so that nobody is handed it again. */
@UnstableApi
class Refusals(private val upstream: DataSource, private val refused: (String) -> Unit) : DataSource by upstream {
    class Factory(private val upstream: DataSource.Factory, private val refused: (String) -> Unit) : DataSource.Factory {
        override fun createDataSource() = Refusals(upstream.createDataSource(), refused)
    }

    private var link = ""

    private fun <T> told(f: () -> T): T = try { f() } catch (e: IOException) {
        if (link.isNotEmpty() && Trouble.of(e) == Trouble.REFUSED) refused(link)
        throw e
    }

    override fun open(spec: DataSpec): Long { link = spec.uri.toString(); return told { upstream.open(spec) } }
    // A long song is read in ranges, each a request of its own: a later one is refused here.
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = told { upstream.read(buffer, offset, length) }
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
}

/**
 * Whether a song the player stopped on is begun again where it stopped: twice, and as often again once it
 * has got further. Counted for good instead, one refused link when a song began meant that the next one,
 * half way or an hour later, skipped it.
 */
class Again(private val most: Int = 2) {
    private var id = 0L
    private var at = 0L
    private var last = 0L
    private var n = 0

    fun ask(id: Long, at: Long, now: Long): Boolean {
        if (id != this.id || at > this.at + FURTHER || now - last > FORGOTTEN) n = 0
        this.id = id; this.at = at; last = now
        return ++n <= most
    }

    /** Whatever comes next begins to count from none. */
    fun forget() { n = 0; id = 0L }

    private companion object {
        const val FURTHER = 5_000L
        const val FORGOTTEN = 3 * 60_000L
    }
}
