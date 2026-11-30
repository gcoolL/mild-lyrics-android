package lyrics.sources

import kotlinx.serialization.json.*

/**
 * Spotify, for finding a song's Spotify id when the player playing it is NOT
 * Spotify, so Spicy Lyrics (which is asked by Spotify id) can answer for it --
 * by the web player's own search ([SpotifyPartner]).
 */
class SpotifyWeb(
    /** The in-app login's `sp_dc` cookie; only to tell when the reader logs in again or out. */
    private val spDc: () -> String = { "" },
    /**
     * The web player's own token, where one can be had ("" otherwise) -- the
     * phone's stand-in for the desktop taking the running Spotify app's.
     */
    webToken: (() -> String)? = null,
) {
    private val partner = webToken?.let { SpotifyPartner(it) }
    @Volatile var lastFault = ""
        private set

    /** Which login this is; changes when the reader logs in, out, or as someone else. */
    val signature get() = spDc().trim()

    /** Whether a song can be looked up at all. */
    val canSearch get() = partner != null

    private fun search(q: String): List<JsonObject> = searchRaw(q).also { rows ->
        lastSearch = lastSearch + "search \"$q\": ${rows.size} result(s)${if (rows.isEmpty() && lastFault.isNotEmpty()) " ($lastFault)" else ""}" +
            rows.map { row ->
                val who = (row["artists"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.textOf("name") }.joinToString(", ")
                val len = (row.numOf("duration_ms") / 1000).toInt()
                "  ${row.textOf("name")} — $who (${len / 60}:${"%02d".format(len % 60)}) ${row.textOf("id")}"
            }
    }

    private fun searchRaw(q: String): List<JsonObject> {
        val p = partner ?: return emptyList()
        p.search(q)?.let { lastFault = ""; return it }
        lastFault = p.lastFault
        return emptyList()
    }

    /**
     * This song's Spotify track id, or null, by name, checked the way every other source here checks a match: the title, an
     * artist on the byline, the length.
     */
    /** What the last [trackId] asked and got back, one line per result, for showing. */
    @Volatile var lastSearch: List<String> = emptyList()
        private set

    fun trackId(meta: Track): String? {
        lastFault = ""
        lastSearch = emptyList()
        val title = meta.title.trim()
        val artist = meta.artist.trim()
        if (title.isEmpty()) return null
        val lead = artist.split(",", "&", " feat", " ft.").first().trim()
        val rows = search("$title $lead".trim()).ifEmpty { search(title) }
        val named = rows.filter { row ->
            val who = (row["artists"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.textOf("name") }
                .joinToString(", ")
            sameSong(row.textOf("name"), title) && (artist.isEmpty() || sameArtist(who, artist).second)
        }
        // The length decides between versions; an unknown length, or no
        // version close enough, falls back to the best-ranked named match
        // only when the lengths are at least in the same ballpark.
        val len = meta.length
        val hit = if (len <= 0) named.firstOrNull()
            else named.firstOrNull { near(it.numOf("duration_ms") / 1000.0, len) }
                ?: named.firstOrNull { kotlin.math.abs(it.numOf("duration_ms") / 1000.0 - len) < 15 }
        return hit?.textOf("id")?.takeIf { it.isNotEmpty() }
    }
}
