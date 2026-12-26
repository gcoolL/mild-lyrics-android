package lyrics.player

import lyrics.document.writeWhole
import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Identify songs -- the desktop's `home_identify`: a file whose tags do not
 * say what it is ("Track 03", an unknown artist, the file name as its title)
 * is matched to a Deezer song by its tags or its cleaned file name, within
 * 3 s of its length, and is listed, played and looked up as that song.
 * Matches (and misses) are kept, so each file is asked about once.
 */
class Identify(private val ctx: Context) {
    private val file = File(ctx.filesDir, "identified.json")
    private val known: JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    fun on(): Boolean = ctx.getSharedPreferences("mild-settings", Context.MODE_PRIVATE).getBoolean("home_identify", false)

    /** Whether a track's own tags are not enough to name it. */
    fun unsure(t: Track): Boolean {
        val a = t.artist.trim().lowercase()
        val title = t.title.trim()
        return a.isEmpty() || a == "<unknown>" || a == "unknown" || a == "unknown artist" ||
            Regex("^(track|piste|titel)\\s*\\d+$", RegexOption.IGNORE_CASE).matches(title) ||
            title.equals(t.uri.substringAfterLast('/').substringBeforeLast('.'), true)
    }

    /** The tracks with what is already known laid over them. */
    @Synchronized
    fun overlay(list: List<Track>): List<Track> = list.map { t ->
        val o = known.optJSONObject(t.id.toString()) ?: return@map t
        if (!o.has("title")) t else t.copy(title = o.getString("title"), artist = o.getString("artist"),
                                            album = o.optString("album").ifEmpty { t.album })
    }

    /** Its details were changed by hand: what was found for it no longer stands over them, and is not looked for again. */
    @Synchronized
    fun byHand(id: Long) { known.put(id.toString(), JSONObject().put("hand", true)); runCatching { file.writeWhole(known.toString()) } }

    /** Ask about the unsure tracks not asked about yet (blocking; a worker). How many were named. */
    fun run(list: List<Track>, most: Int = 40): Int {
        var named = 0
        for (t in list.filter { unsure(it) && !known.has(it.id.toString()) }.take(most)) {
            val q = query(t)
            val hit = runCatching { search(q, t.length) }.getOrNull()
            synchronized(this) {
                known.put(t.id.toString(), if (hit == null) JSONObject().put("miss", System.currentTimeMillis())
                    else JSONObject().put("title", hit.first).put("artist", hit.second).put("album", hit.third))
            }
            if (hit != null) named++
            Thread.sleep(250)
        }
        synchronized(this) { runCatching { file.writeWhole(known.toString()) } }
        return named
    }

    /** What to search for: the tags where they say something, else the cleaned file name. */
    private fun query(t: Track): String {
        val a = t.artist.trim().takeUnless { it.isEmpty() || it.startsWith("<") || it.equals("unknown", true) }
        val name = t.uri.substringAfterLast('/').substringBeforeLast('.').let { android.net.Uri.decode(it) }
        val title = if (Regex("^(track|piste|titel)\\s*\\d+$", RegexOption.IGNORE_CASE).matches(t.title.trim())) name else t.title
        val clean = title.replace(Regex("^\\d{1,3}[ ._-]+"), "").replace('_', ' ')
            .replace(Regex("\\[[^]]*]|\\((official|lyrics?|audio|video|hq|hd)[^)]*\\)", RegexOption.IGNORE_CASE), " ")
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (a != null) "$a $clean" else clean
    }

    private fun search(q: String, length: Double): Triple<String, String, String>? {
        val u = "https://api.deezer.com/search?limit=10&q=" + java.net.URLEncoder.encode(q, "UTF-8")
        val data = JSONObject(java.net.URL(u).openStream().use { it.readBytes().decodeToString() }).optJSONArray("data") ?: return null
        for (i in 0 until data.length()) {
            val r = data.getJSONObject(i)
            if (length > 0 && Math.abs(r.optDouble("duration", 0.0) - length) > 3.0) continue
            return Triple(r.optString("title"), r.optJSONObject("artist")?.optString("name").orEmpty(),
                          r.optJSONObject("album")?.optString("title").orEmpty())
        }
        return null
    }
}
