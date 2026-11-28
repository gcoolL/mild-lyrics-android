package lyrics.sources

import kotlinx.serialization.json.*

/**
 * What the catalogues know about a track, for a player that says little --
 * `track_card` and `soundcloud_card` from the desktop. Apple Music first and
 * for everything (its catalogue is edited); SoundCloud after it and for the
 * cover alone, because the songs Apple has never heard of are often there.
 */
private const val SC_API = "https://api-v2.soundcloud.com"
private val SC_ID = Regex("client_id\\s*[:=]\\s*\"([0-9a-zA-Z]{20,})\"")
private const val SC_ID_KEY = "soundcloud-id"

/** The web player's key, kept for a day. */
private fun scClientId(http: Http, store: Store, force: Boolean = false): String {
    if (!force) runCatching {
        val got = store.read(SC_ID_KEY)?.let { Json.parseToJsonElement(it).jsonObject }
        if (got != null && got.numOf("exp") > System.currentTimeMillis() / 1000.0) return got.textOf("id")
    }
    val html = http.get("https://soundcloud.com/", "text/html")?.decodeToString() ?: return ""
    for (src in Regex("src=\"(https://[^\"]+\\.js)\"").findAll(html).map { it.groupValues[1] }.toList().reversed()) {
        val body = http.get(src, "text/javascript")?.decodeToString() ?: continue
        val id = SC_ID.find(body)?.groupValues?.get(1) ?: continue
        runCatching { store.write(SC_ID_KEY, buildJsonObject { put("id", id); put("exp", System.currentTimeMillis() / 1000.0 + 86400) }.toString()) }
        return id
    }
    return ""
}

private fun scSearch(http: Http, cid: String, term: String): List<JsonObject> {
    if (cid.isEmpty()) return emptyList()
    val raw = http.get("$SC_API/search/tracks?${qs("q" to term, "client_id" to cid, "limit" to 10)}", "application/json") ?: return emptyList()
    return runCatching { (Json.parseToJsonElement(raw.decodeToString()).jsonObject["collection"] as? JsonArray)
        ?.filterIsInstance<JsonObject>() }.getOrNull() ?: emptyList()
}

/** SoundCloud's cover at a size worth drawing (the search hands over 100 px). */
private fun scArt(url: String, size: Int = 500) =
    url.replace(Regex("-(large|t\\d+x\\d+|original)\\.(jpg|png)$"), "-t${size}x$size.jpg")

fun soundcloudCard(meta: Track, http: Http, store: Store = NoStore): Card? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty() || artist.isEmpty()) return null
    var rows = scSearch(http, scClientId(http, store), "$artist $title")
    if (rows.isEmpty()) rows = scSearch(http, scClientId(http, store, force = true), "$artist $title")
    val hits = mutableListOf<Pair<Pair<Int, Int>, JsonObject>>()
    for ((rank, row) in rows.withIndex()) {
        val theirs = row.textOf("title")
        val who = ((row["user"] as? JsonObject)?.get("username") as? JsonPrimitive)?.contentOrNull.orEmpty()
        // "Artist - Title" is how an uploader very often writes it.
        val names = listOf(theirs) + (if (" - " in theirs) listOf(theirs.substringAfter(" - ")) else emptyList())
        if (names.none { sameSong(it, title) }) continue
        if (!sameArtist(who, artist).second) continue
        val secs = row.numOf("duration") / 1000.0
        hits.add(((if (near(secs, meta.length)) 0 else 1) to rank) to row)
    }
    val row = hits.minWithOrNull(compareBy({ it.first.first }, { it.first.second }))?.second ?: return null
    val pub = row["publisher_metadata"] as? JsonObject
    return Card(pub?.textOf("album_title").orEmpty(), scArt(row.textOf("artwork_url")),
        (pub?.get("explicit") as? JsonPrimitive)?.booleanOrNull, "SoundCloud")
}

/** Apple's card, with SoundCloud filling what it lacks -- `track_card`. */
fun trackCard(meta: Track, http: Http, store: Store = NoStore): Card? {
    val apple = runCatching { appleCard(meta, http, store) }.getOrNull()
    if (apple != null && apple.art.isNotEmpty()) return apple
    val sc = runCatching { soundcloudCard(meta, http, store) }.getOrNull() ?: return apple
    if (apple == null) return sc
    return Card(apple.album.ifEmpty { sc.album }, apple.art.ifEmpty { sc.art }, apple.explicit ?: sc.explicit, apple.from)
}
