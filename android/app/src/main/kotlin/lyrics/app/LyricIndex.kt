package lyrics.app

import android.content.Context
import lyrics.clock.songKey
import lyrics.document.items
import lyrics.document.lineText
import lyrics.document.payload
import lyrics.player.Track
import lyrics.sources.DocCache
import java.io.File

/**
 * Finding a song by a line of it -- the desktop's search over its lyric index,
 * over the words this phone already has: every answer stored for a track in
 * the library, and every edit or import. Built once, lazily, off the main
 * thread; a song fetched later is found the next time the index is built.
 */
class LyricIndex(context: Context) {
    private val kept = DocCache(File(context.filesDir, "lyrics"))
    private val local = Local(context)
    @Volatile private var built: List<Pair<Track, String>>? = null
    @Volatile private var builtFor = 0

    private fun build(tracks: List<Track>): List<Pair<Track, String>> {
        built?.takeIf { builtFor == tracks.size }?.let { return it }
        val out = ArrayList<Pair<Track, String>>()
        for (t in tracks) {
            val body = local.find(t.title, t.artist)?.first ?: kept.peek(songKey(t.title, t.artist)) ?: continue
            val text = items(payload(body)).joinToString("\n") { lineText(it) }.lowercase()
            if (text.isNotBlank()) out.add(t to text)
        }
        built = out
        builtFor = tracks.size
        return out
    }

    /** Library tracks whose words contain every word of [query], with the line that matched. Blocking. */
    fun search(tracks: List<Track>, query: String, limit: Int = 20): List<Pair<Track, String>> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.length > 1 }
        if (words.isEmpty()) return emptyList()
        val out = mutableListOf<Pair<Track, String>>()
        for ((t, text) in build(tracks)) {
            if (!words.all { it in text }) continue
            val line = text.lines().firstOrNull { l -> words.any { it in l } }.orEmpty()
            out.add(t to line)
            if (out.size >= limit) break
        }
        return out
    }
}
