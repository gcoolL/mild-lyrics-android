package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * Coming soon -- the desktop's shelf of announced releases by the artists
 * you play most: Apple's catalogue lists pre-releases with the day they come
 * out. Each artist is asked once a day, and what was found is kept.
 */
object Upcoming {
    data class Release(val title: String, val artist: String, val art: String, val at: Long, val url: String)

    private const val AGAIN = 86_400_000L
    private const val ARTISTS = 30

    private fun get(u: String) = JSONObject(java.net.URL(u).openStream().use { it.readBytes().decodeToString() })

    private fun ask(name: String): List<Release> {
        val q = java.net.URLEncoder.encode(name, "UTF-8")
        val a = get("https://itunes.apple.com/search?term=$q&entity=musicArtist&limit=1").optJSONArray("results")?.optJSONObject(0)
            ?: return emptyList()
        if (!a.optString("artistName").equals(name, true)) return emptyList()
        val id = a.optLong("artistId")
        val rows = get("https://itunes.apple.com/lookup?id=$id&entity=album&limit=60&sort=recent").optJSONArray("results") ?: return emptyList()
        val now = System.currentTimeMillis()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { it.optString("wrapperType") == "collection" }
            .mapNotNull { r ->
                val at = runCatching { Instant.parse(r.optString("releaseDate")).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
                if (at <= now) return@mapNotNull null
                Release(r.optString("collectionName"), r.optString("artistName"),
                        r.optString("artworkUrl100").replace("100x100", "400x400"), at, r.optString("collectionViewUrl"))
            }
    }

    /** Releases not out yet by [artists] (most played first), soonest first; asks the stale ones. Blocking. */
    fun soon(ctx: Context, artists: List<String>): List<Release> {
        val f = File(ctx.filesDir, "upcoming.json")
        val kept = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        val now = System.currentTimeMillis()
        var asked = false
        val out = mutableListOf<Release>()
        for (name in artists.distinctBy { it.lowercase() }.take(ARTISTS)) {
            val k = name.lowercase()
            var row = kept.optJSONObject(k)
            if (row == null || now - row.optLong("at") > AGAIN) {
                val got = runCatching { ask(name) }.getOrNull() ?: continue
                row = JSONObject().put("at", now).put("rows", JSONArray().apply {
                    for (r in got) put(JSONObject().put("title", r.title).put("artist", r.artist).put("art", r.art)
                        .put("when", r.at).put("url", r.url))
                })
                kept.put(k, row); asked = true
            }
            val rows = row.optJSONArray("rows") ?: continue
            for (i in 0 until rows.length()) rows.optJSONObject(i)?.let {
                if (it.optLong("when") > now) out.add(Release(it.optString("title"), it.optString("artist"), it.optString("art"),
                                                              it.optLong("when"), it.optString("url")))
            }
        }
        if (asked) runCatching { f.writeWhole(kept.toString()) }
        return out.distinctBy { (it.title + it.artist).lowercase() }.sortedBy { it.at }
    }

    /** "in 3 d 4 h", "in 5 h 12 min", "in 40 min 3 s" -- the countdown, coarse to fine. */
    fun countdown(at: Long, now: Long = System.currentTimeMillis()): String {
        val s = ((at - now) / 1000).coerceAtLeast(0)
        val d = s / 86400; val h = s % 86400 / 3600; val m = s % 3600 / 60
        return when {
            d > 0 -> "in $d d $h h"
            h > 0 -> "in $h h $m min"
            else -> "in $m min ${s % 60} s"
        }
    }
}
