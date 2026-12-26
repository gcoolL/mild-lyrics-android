package lyrics.app

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.serialization.json.JsonObject
import lyrics.player.Beside
import lyrics.player.Track
import lyrics.sources.Formats
import lyrics.sources.quality
import lyrics.tags.SongFile
import lyrics.tags.readSong

/**
 * Lyrics that come with a song's own file: a .ttml or .lrc of the same name beside it, or the
 * ones in its tags. The desktop's `file_words.py`.
 */
object FileWords {
    /** Timing told apart, worst first. */
    val RANK = mapOf("none" to 0, "static" to 1, "line" to 2, "syllable" to 3)

    /** The best of them for [song], with what to call it; the file beside it wins a tie with its tags. Blocking. */
    fun read(context: Context, song: Track): Pair<JsonObject, String>? {
        val side = Beside.of(context, song.path)
        var best: Pair<JsonObject, String>? = null
        var rank = 0
        fun offer(name: String, get: () -> JsonObject?) {
            if (rank >= RANK.getValue("syllable")) return
            val doc = runCatching(get).getOrNull() ?: return
            val got = RANK[quality(doc)] ?: 0
            if (got > rank) { best = doc to "Your file · $name"; rank = got }
        }
        if (side != null) offer(side.name) {
            context.contentResolver.openInputStream(side.uri)?.use { Formats.read(it.readBytes(), "." + side.name.substringAfterLast('.')) }
        }
        offer("the song's tags") { open(context, song.uri)?.words?.takeIf { it.isNotEmpty() }?.let { Formats.read(it.toByteArray()) } }
        return best
    }

    /** What the song's file says of itself, or null. Blocking. */
    fun open(context: Context, uri: String, secs: Double = 0.0): SongFile? = runCatching {
        context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.let { fd ->
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { readSong(it.channel, secs) }
        }
    }.getOrNull()
}
