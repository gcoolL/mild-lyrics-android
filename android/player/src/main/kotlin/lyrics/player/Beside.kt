package lyrics.player

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * Lyric files that sit beside songs: a .ttml or .lrc with the song's own file name -- the
 * desktop's `file_words`. The store lists them with the music, so no folder has to be opened.
 */
object Beside {
    /** In this order when both are there. */
    private val SIDE = listOf(".ttml", ".lrc")

    /** A lyric file: where to read it, and what it is called. */
    data class Side(val uri: Uri, val name: String)

    private fun stem(path: String) = path.substringBeforeLast('.', path).lowercase()

    private fun like(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** Every one on the phone, by its path without the ending, lower case; or those in the folder of [song]. */
    @Suppress("DEPRECATION")
    fun all(context: Context, song: String? = null): Map<String, Side> {
        val data = MediaStore.Files.FileColumns.DATA
        val where = "(" + SIDE.joinToString(" OR ") { "$data LIKE '%$it'" } + ")" +
            if (song != null) " AND $data LIKE ? ESCAPE '\\'" else ""
        val args = song?.let { arrayOf(like(it.substringBeforeLast('.', it)) + ".%") }
        val found = HashMap<String, Pair<Int, Side>>()
        runCatching {
            context.contentResolver.query(MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns._ID, data), where, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    val at = SIDE.indexOfFirst { path.endsWith(it, ignoreCase = true) }
                    if (at < 0) continue
                    val had = found[stem(path)]
                    if (had != null && had.first <= at) continue
                    found[stem(path)] = at to Side(
                        ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), c.getLong(0)), path.substringAfterLast('/'))
                }
            }
        }
        return found.mapValues { it.value.second }
    }

    /** The one beside the song at [path], or null. */
    fun of(context: Context, path: String): Side? = if (path.isEmpty()) null else all(context, path)[stem(path)]

    private val AMLL = Regex("<amll:meta\\b[^>]*\\bkey=\"(\\w+)\"[^>]*\\bvalue=\"([^\"]*)\"")
    private val TTM = Regex("<ttm:(title|name)[^>]*>([^<]+)</ttm:\\1>")

    private fun plain(s: String): String =
        android.text.Html.fromHtml(s.replace("\n", " "), android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim()

    /** "title", "artist" and "album" as a lyric file names them; only what it does. */
    fun details(text: String, lrc: Boolean): Map<String, String> {
        val got = if (lrc) listOf("title" to "ti", "artist" to "ar", "album" to "al").associate { (k, tag) ->
            k to Regex("^\\s*\\[$tag:([^\\]]*)]", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).find(text)?.groupValues?.get(1)?.trim().orEmpty()
        } else {
            val many = AMLL.findAll(text).groupBy({ it.groupValues[1] }, { plain(it.groupValues[2]) })
            val said = TTM.find(text)?.takeIf { it.groupValues[1] == "title" }?.let { plain(it.groupValues[2]) }
            mapOf("title" to (many["musicName"]?.firstOrNull() ?: said.orEmpty()),
                  "artist" to many["artists"].orEmpty().filter { it.isNotEmpty() }.distinct().joinToString(", "),
                  "album" to many["album"]?.firstOrNull().orEmpty())
        }
        return got.filterValues { it.isNotEmpty() }
    }

    /**
     * [tracks] with what a lyric file beside a song names put where the song's own tags say
     * nothing: over a name read off the file name, never over a tag.
     */
    fun named(context: Context, tracks: List<Track>): List<Track> {
        fun nobody(t: Track) = t.artist.isBlank() || t.artist == "<unknown>"
        if (tracks.none { nobody(it) && it.path.isNotEmpty() }) return tracks
        val sides = all(context)
        if (sides.isEmpty()) return tracks
        return tracks.map { t ->
            val side = if (nobody(t)) sides[stem(t.path)] else null
            if (side == null) return@map t
            val text = runCatching {
                context.contentResolver.openInputStream(side.uri)?.use { s -> s.readNBytesCompat(20_000).decodeToString() }
            }.getOrNull() ?: return@map t
            val d = details(text.removePrefix("\ufeff"), side.name.endsWith(".lrc", ignoreCase = true))
            // The store calls a song without a title by its file name, and its album by its folder.
            val fileName = t.path.substringAfterLast('/').substringBeforeLast('.')
            t.copy(title = if (t.title.isBlank() || t.title == fileName) d["title"] ?: t.title else t.title,
                   artist = d["artist"] ?: t.artist,
                   album = if (t.album.isBlank() || t.path.substringBeforeLast('/').endsWith("/" + t.album)) d["album"] ?: t.album else t.album)
        }
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = ByteArray(n)
        var at = 0
        while (at < n) { val got = read(out, at, n - at); if (got < 0) break; at += got }
        return out.copyOf(at)
    }
}
