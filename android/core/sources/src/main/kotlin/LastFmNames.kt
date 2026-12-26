package lyrics.sources

import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Under which spelling a song is scrobbled: Last.fm has a page for each, and most people's plays
 * are on one. The desktop's `online/lastfm_names.py` (its PR #18, by slxxpy), and the choosing and
 * keeping in its `online/lastfm.py`.
 */
data class Spelling(val artist: String, val track: String)

/** How often a spelling was scrobbled: 0 where it has no page, null where Last.fm did not say.
 *  [refused]: it did answer, with something else (a page that checks for a browser, an error). */
class Plays(val count: Long?, val refused: Boolean = false)

object LastFmNames {
    const val PAGE = "https://www.last.fm/music/"
    /** A browser's, as on the desktop: under a program's own name most asks got a page that checks for one.
     *  The API's own answer (track.getInfo) needs a paid account. */
    private const val BROWSER = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Safari/537.36"
    /** Listeners first, then scrobbles. */
    private val COUNTS = Regex("js-abbreviated-counter\"\\s+title=\"([\\d,]+)\"")
    private val GUEST = Regex("\\s*[(\\[]\\s*(?:feat|ft|featuring|with)\\b\\.?\\s[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
    private val BETWEEN = Regex("\\s*,\\s*|\\s+&\\s+|\\s+(?:feat\\.?|ft\\.?|featuring|with|x)\\s+", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("\\s+")
    private const val TIMEOUT_S = 8L
    private const val CHUNK = 16384
    /** Bytes of a page's html read at most: the counts are about 35,000 in. */
    private const val READ_MAX = 300_000
    private const val AT_ONCE = 4
    /** Spellings asked about, at most. */
    const val MOST = 8
    /** Another spelling needs this many times the plays of the player's own. */
    const val TIMES = 2

    private val client: OkHttpClient by lazy { Net.client.newBuilder().callTimeout(TIMEOUT_S, TimeUnit.SECONDS).build() }

    /** The ways an artist line is written: as it is, with commas, and the lead alone. */
    private fun credits(artist: String): List<String> {
        val parts = BETWEEN.split(artist).map { it.trim() }.filter { it.isNotEmpty() }
        return listOf(artist, parts.joinToString(", "), parts.firstOrNull().orEmpty()).filter { it.isNotEmpty() }.distinct()
    }

    /** This recording as it may be written on Last.fm, the player's own way first. [home]: its names where
     *  it comes from, where the player translates them. */
    fun spellings(artist: String, track: String, home: Spelling? = null): List<Spelling> {
        val out = mutableListOf<Spelling>()
        fun add(by: String, title: String) {
            val bare = SPACES.replace(GUEST.replace(title, ""), " ").trim()
            for (a in credits(by.trim())) for (t in listOf(title.trim(), bare).distinct()) if (t.isNotEmpty()) out.add(Spelling(a, t))
        }
        add(artist, track)
        if (home != null && home.artist.isNotBlank() && home.track.isNotBlank()) add(home.artist, home.track)
        return out.distinctBy { it.artist.lowercase() to it.track.lowercase() }.take(MOST)
    }

    /** Its own pages write "+44" so. */
    private fun path(name: String) = URLEncoder.encode(name, "UTF-8").replace("%2B", "%252B")

    /** How often a spelling was scrobbled, off its page, read only as far as the counts. */
    fun plays(s: Spelling, page: String = PAGE): Plays {
        val req = Request.Builder().url("$page${path(s.artist)}/_/${path(s.track)}")
            .header("User-Agent", BROWSER).header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9").build()
        return try {
            client.newCall(req).execute().use { r ->
                if (r.code == 404) return Plays(0)
                if (r.code != 200) return Plays(null, refused = true)
                val html = ByteArrayOutputStream()
                val buf = ByteArray(CHUNK)
                val from = r.body!!.byteStream()
                var got = emptyList<String>()
                while (html.size() < READ_MAX && got.size < 2) {
                    val n = from.read(buf)
                    if (n < 0) break
                    html.write(buf, 0, n)
                    got = COUNTS.findAll(html.toString("ISO-8859-1")).map { it.groupValues[1] }.toList()
                }
                got.getOrNull(1)?.replace(",", "")?.toLongOrNull()?.let { Plays(it) } ?: Plays(null, refused = true)
            }
        } catch (e: java.io.IOException) { Plays(null) }
    }

    /** What [mostPlayed] came to; no [best] where any spelling went unanswered: the one missing may be the one. */
    class Choice(val best: Spelling?, val refused: Boolean = false)

    /** The spelling to scrobble under: the player's own (the first), or one with [TIMES] its plays. */
    fun mostPlayed(ways: List<Spelling>, ask: (Spelling) -> Plays = { plays(it) }): Choice {
        if (ways.size < 2) return Choice(ways.firstOrNull())
        val pool = Executors.newFixedThreadPool(minOf(AT_ONCE, ways.size)) { r -> Thread(r, "lastfm-names").apply { isDaemon = true } }
        val said = try { pool.invokeAll(ways.map { w -> Callable { ask(w) } }).map { it.get() } } finally { pool.shutdownNow() }
        if (said.any { it.count == null }) return Choice(null, refused = said.any { it.refused })
        val counts = said.map { it.count!! }
        val top = counts.indexOf(counts.max())
        return Choice(if (counts[top] > 0 && counts[top] >= TIMES * counts[0]) ways[top] else ways[0])
    }
}

/**
 * The spellings chosen, each kept for a month so its song is not asked about at every play.
 * [read] and [write] hold them between runs ([write] null: gone).
 */
class LastFmBook(
    private val read: () -> String?,
    private val write: (String?) -> Unit,
    /** The song's names where it comes from. */
    private val home: (Track) -> Home,
    private val ask: (Spelling) -> Plays = { LastFmNames.plays(it) },
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    /** [names] null: it has none of its own. [unasked]: they could not be asked for. */
    class Home(val names: Spelling?, val unasked: Boolean = false)

    private class Kept(val to: Spelling, val at: Long)

    private val chosen: LinkedHashMap<String, Kept> by lazy { load() }
    private var restUntil = 0L

    /** What to scrobble a song under; null: as the player says it. [looks]: whether anything may be looked up. Blocking. */
    @Synchronized
    fun of(t: Track, looks: Boolean): Spelling? {
        val artist = t.artist.trim(); val track = t.title.trim()
        if (artist.isEmpty() || track.isEmpty()) return null
        val mark = "$artist\n$track".lowercase()
        chosen[mark]?.takeIf { now() - it.at in 0 until KEEP_MS }?.let { return it.to }
        if (!looks || now() < restUntil) return null
        val from = home(t)
        val got = LastFmNames.mostPlayed(LastFmNames.spellings(artist, track, from.names), ask)
        val best = got.best
        if (best == null) {
            // Last.fm's pages answer oddly: left alone for a while. No connection says nothing about them.
            restUntil = now() + if (got.refused) REST_MS else NO_ANSWER_MS
            return null
        }
        // Its names at home went unanswered: for this play only.
        if (from.unasked) return best
        chosen.remove(mark)
        chosen[mark] = Kept(best, now())
        while (chosen.size > KEPT) chosen.remove(chosen.keys.first())
        save()
        return best
    }

    @Synchronized
    fun forget() { chosen.clear(); restUntil = 0L; write(null) }

    private fun load(): LinkedHashMap<String, Kept> {
        val out = LinkedHashMap<String, Kept>()
        val rows = runCatching { Json.parseToJsonElement(read() ?: "{}").jsonObject }.getOrNull() ?: return out
        for ((k, v) in rows.entries.sortedBy { (it.value as? JsonObject)?.numOf("at") ?: 0.0 }) {
            val o = v as? JsonObject ?: continue
            if (o.textOf("artist").isEmpty() || o.textOf("track").isEmpty()) continue
            out[k] = Kept(Spelling(o.textOf("artist"), o.textOf("track")), (o.numOf("at") * 1000).toLong())
        }
        return out
    }

    private fun save() = write(JsonObject(chosen.mapValues { (_, k) ->
        buildJsonObject { put("artist", k.to.artist); put("track", k.to.track); put("at", k.at / 1000) } }).toString())

    companion object {
        const val KEEP_MS = 30 * 86400_000L
        /** Songs whose spelling is kept. */
        const val KEPT = 1000
        /** Without asking, once Last.fm's pages answered with something else; and once nothing answered. */
        const val REST_MS = 1800_000L
        const val NO_ANSWER_MS = 60_000L
    }
}
