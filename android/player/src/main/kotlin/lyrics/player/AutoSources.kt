package lyrics.player

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import lyrics.player.Autoplay.Cand

/**
 * Where autoplay's songs come from, as the desktop asks them
 * (`stream_source.py`): YouTube Music's own "Start radio" for a song, and
 * Deezer's artist radio, related artists and their top songs. No key, no
 * account. Every call is blocking (the station's network thread), may fail,
 * and answers null for "could not ask" as against an empty list.
 */
object AutoSources {
    private const val YTM_NEXT = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
    private const val YTM_SEARCH = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    private const val YTM_SONGS = "EgWKAQIIAWoMEA4QChADEAQQCRAF"
    private const val YTM_VIDEOS = "EgWKAQIQAWoMEA4QChADEAQQCRAF"
    private const val YTM_ARTISTS = "EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"
    private const val YTM_BROWSE = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val DZ = "https://api.deezer.com"
    private const val KEEP_MS = 30 * 60_000L

    private val held = ConcurrentHashMap<String, Pair<Long, Any>>()

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> kept(key: String, ask: () -> T?): T? {
        held[key]?.let { (at, v) -> if (System.currentTimeMillis() - at < KEEP_MS) return v as T }
        val got = runCatching { ask() }.getOrNull() ?: return null
        held[key] = System.currentTimeMillis() to got
        return got
    }

    private fun client() = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20241023.01.00").put("hl", "en")

    /** One request and its answer's text, a POST where it has a body; the tests put recorded answers in its place. */
    internal var web: (String, String?) -> String = { url, body ->
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = if (body != null) 10_000 else 8000; c.readTimeout = c.connectTimeout
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                c.setRequestProperty("Origin", "https://music.youtube.com")
                c.setRequestProperty("Referer", "https://music.youtube.com/")
                c.outputStream.use { it.write(body.toByteArray()) }
            } else c.setRequestProperty("Accept", "application/json")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
    internal fun forget() = held.clear()

    private fun post(url: String, body: JSONObject): JSONObject = JSONObject(web(url, body.toString()))

    private fun ytm(url: String, vararg ask: Pair<String, String>): JSONObject =
        post(url, JSONObject().put("context", JSONObject().put("client", client())).also { b -> for ((k, v) in ask) b.put(k, v) })

    /** Deezer refuses (its quota, a bad id) with a 200: a failure, not an empty answer to keep. */
    private fun get(url: String): JSONObject = JSONObject(web(url, null)).also { o ->
        o.optJSONObject("error")?.let { throw java.io.IOException("Deezer: " + it.optString("message")) }
    }

    /** Every [key] object in a YouTube Music answer, in order. */
    private fun find(o: Any?, key: String, out: MutableList<JSONObject>) {
        when (o) {
            is JSONObject -> {
                if (o.has(key)) { o.optJSONObject(key)?.let { out.add(it) }; return }
                for (k in o.keys()) find(o.opt(k), key, out)
            }
            is JSONArray -> for (i in 0 until o.length()) find(o.opt(i), key, out)
        }
    }

    private fun runs(o: JSONObject?, key: String): List<JSONObject> {
        val a = o?.optJSONObject(key)?.optJSONArray("runs") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun pageOf(run: JSONObject) = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
        ?.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")
        ?.optString("pageType").orEmpty()

    /** The YouTube video id in a watch link, or "". */
    fun vidOf(uri: String): String = VID.find(uri)?.groupValues?.get(1).orEmpty()
    private val VID = Regex("(?:v=|youtu\\.be/|/shorts/)([A-Za-z0-9_-]{11})")

    fun watchUrl(vid: String) = "https://www.youtube.com/watch?v=$vid"

    private fun text(o: JSONObject?, key: String) = runs(o, key).joinToString("") { it.optString("text") }

    private fun seconds(said: String): Int {
        var secs = 0
        for (x in said.split(":")) x.trim().toIntOrNull()?.let { n -> secs = secs * 60 + n }
        return secs
    }

    /**
     * YouTube Music's radio for one song (its "Start radio", RDAMVM<id>):
     * about 50 songs from co-listening, the song itself left out. Art Tracks,
     * and official videos as the song they are of -- with no video id, so the
     * player finds the studio audio instead of a video with its skits.
     */
    fun ytRadio(vid: String): Autoplay.Radio? = kept("yt:$vid") {
        val got = post(YTM_NEXT, JSONObject().put("context", JSONObject().put("client", client()))
            .put("videoId", vid).put("playlistId", "RDAMVM$vid").put("isAudioOnly", true))
        val rows = mutableListOf<JSONObject>()
        find(got, "playlistPanelVideoRenderer", rows)
        if (rows.isEmpty()) return@kept null      // a refusal or a changed page: not kept as "no songs"
        fun kind(it: JSONObject) = it.optJSONObject("navigationEndpoint")?.toString().orEmpty()
        // The artists its Art Tracks link, and a credit line's names as they spell them.
        val known = HashMap<String, String>()
        for (r in rows) if ("MUSIC_VIDEO_TYPE_ATV" in kind(r)) for (x in runs(r, "longBylineText"))
            if (pageOf(x) == "MUSIC_PAGE_TYPE_ARTIST") Autoplay.norm(x.optString("text")).let { n -> if (n.isNotEmpty()) known[n] = x.optString("text") }
        fun creditedHere(s: String): List<String> {
            known[Autoplay.norm(s)]?.let { return listOf(it) }
            val parts = s.split(CREDITED).map { it.trim() }.filter { it.isNotEmpty() }
            return if (parts.isNotEmpty() && Autoplay.norm(parts[0]) in known) parts.map { known[Autoplay.norm(it)] ?: it } else emptyList()
        }
        var seed = ""; var kids = 0; var ugc = 0
        val tracks = rows.mapNotNull { r ->
            val v = r.optString("videoId"); val how = kind(r)
            if (v == vid && seed.isEmpty()) seed = Regex("MUSIC_VIDEO_TYPE_(\\w+)").find(how)?.groupValues?.get(1).orEmpty()
            if (v != vid && "MUSIC_VIDEO_TYPE_UGC" in how) ugc++
            val by = runs(r, "longBylineText")
            val line = by.joinToString("") { it.optString("text") }
            var title = text(r, "title")
            val child = v != vid && Autoplay.isKids(title, line)
            if (child) kids++
            val mv = "MUSIC_VIDEO_TYPE_OMV" in how
            if (v.isEmpty() || v == vid || !(mv || "MUSIC_VIDEO_TYPE_ATV" in how)) return@mapNotNull null
            var artists = by.filter { pageOf(it) == "MUSIC_PAGE_TYPE_ARTIST" }.map { it.optString("text") }
                .ifEmpty { listOf(line.substringBefore(" • ")) }
            val album = by.firstOrNull { pageOf(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty()
            val thumbs = r.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val art = thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty()
                .ifEmpty { "https://i.ytimg.com/vi/$v/hqdefault.jpg" }
            if (!mv) return@mapNotNull Cand(title, artists.filter { it.isNotEmpty() }.joinToString(", "), album, art,
                                            seconds(text(r, "lengthText")).toDouble(), yt = v, child = child)
            var (song, said) = lyrics.clock.songOfVideo(title, artists[0])
            if (artists.none { it.isNotEmpty() && (Autoplay.norm(it) in Station.credits(said) || Autoplay.norm(it) == Autoplay.norm(said)) }) {
                // A lyrics channel's upload: "Treat You Better - Shawn Mendes", either way round.
                artists = creditedHere(said).ifEmpty {
                    creditedHere(song).also { if (it.isNotEmpty()) song = lyrics.clock.songOfVideo(said, "") { t, _ -> t to "" }.first }
                }.ifEmpty { return@mapNotNull null }       // neither half is an artist the radio credits
            }
            title = song
            // The video's length is not the song's.
            Cand(title, artists.filter { it.isNotEmpty() }.joinToString(", "), album, art, 0.0, child = child)
        }
        Autoplay.Radio(tracks, seed, kids, ugc)
    }
    private val CREDITED = Regex("\\s*(?:,|&|\\s(?:feat|ft)\\.?\\s|\\sx\\s)\\s*", RegexOption.IGNORE_CASE)

    /**
     * YouTube Music's "Songs" search, Art Tracks only: what a fan song's or
     * meme's theme is found by ("minecraft parody" gave 20 Minecraft parodies).
     */
    fun ytSongs(q: String): List<Cand>? = kept("ytsongs:$q") {
        val rows = mutableListOf<JSONObject>()
        find(ytm(YTM_SEARCH, "query" to q, "params" to YTM_SONGS), "musicResponsiveListItemRenderer", rows)
        rows.filter { "MUSIC_VIDEO_TYPE_ATV" in it.toString() }.mapNotNull { songRow(it) }
    }

    /** The id of a song's official music video on YouTube Music, or "". */
    fun ytVideoOf(title: String, artist: String): String? = kept("mv:$title|$artist") {
        val want = Autoplay.norm(title); val who = Autoplay.norm(artist.substringBefore(","))
        val rows = mutableListOf<JSONObject>()
        find(ytm(YTM_SEARCH, "query" to "$title $artist", "params" to YTM_VIDEOS), "musicResponsiveListItemRenderer", rows)
        rows.firstNotNullOfOrNull { r ->
            val vid = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            val cols = columns(r)
            if (vid.isEmpty() || cols.size < 2 || "MUSIC_VIDEO_TYPE_OMV" !in r.toString()) return@firstNotNullOfOrNull null
            val by = cols[1].joinToString("") { it.optString("text") }.substringBefore(" • ")
            val name = cols[0].joinToString("") { it.optString("text") }
            vid.takeIf { (who in Station.credits(by) || who == Autoplay.norm(by)) &&
                Autoplay.norm(lyrics.clock.songOfVideo(name, by).first) == want }
        } ?: ""
    }

    private fun columns(r: JSONObject): List<List<JSONObject>> {
        val cols = mutableListOf<JSONObject>()
        find(r.opt("flexColumns"), "musicResponsiveListItemFlexColumnRenderer", cols)
        return cols.map { runs(it, "text") }
    }

    private fun songRow(r: JSONObject): Cand? {
        val vid = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
        val cols = columns(r)
        if (vid.isEmpty() || cols.size < 2) return null
        val sub = cols[1]
        val artists = sub.filter { pageOf(it) == "MUSIC_PAGE_TYPE_ARTIST" }.map { it.optString("text") }
            .ifEmpty { listOf(sub.joinToString("") { it.optString("text") }.substringBefore(" • ")) }
        val album = sub.firstOrNull { pageOf(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty()
        val last = sub.joinToString("") { it.optString("text") }.substringAfterLast(" • ").trim()
        val secs = if (Regex("\\d+:\\d{2}(:\\d{2})?").matches(last)) seconds(last) else 0
        return Cand(cols[0].joinToString("") { it.optString("text") }, artists.filter { it.isNotEmpty() }.joinToString(", "), album,
                    "https://i.ytimg.com/vi/$vid/hqdefault.jpg", secs.toDouble(), yt = vid)
    }

    /** The YouTube Music artist page of the artist search's hit spelt [name], or "". */
    private fun ytArtistId(name: String): String {
        val rows = mutableListOf<JSONObject>()
        find(ytm(YTM_SEARCH, "query" to name, "params" to YTM_ARTISTS), "musicResponsiveListItemRenderer", rows)
        val hits = rows.mapNotNull { r ->
            val id = r.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            columns(r).firstOrNull()?.takeIf { id.startsWith("UC") }?.let { c -> c.joinToString("") { it.optString("text") } to id }
        }
        fun bare(s: String) = Regex("\\p{M}+").replace(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD), "")
            .lowercase().trim().replace(Regex("\\s+"), " ")
        // Spelt exactly, then differing in case or accents, then only without punctuation: "Yves" came before "Yves!".
        return (hits.firstOrNull { it.first == name } ?: hits.firstOrNull { bare(it.first) == bare(name) }
            ?: hits.firstOrNull { Autoplay.norm(it.first) == Autoplay.norm(name) })?.second.orEmpty()
    }

    /** "Fans might also like" on an artist's YouTube Music page, as (name, page id): for an artist Deezer cannot place. */
    fun ytRelated(name: String): List<Pair<String, String>>? = kept("ytrel:$name") {
        val id = ytArtistId(name).ifEmpty { return@kept emptyList() }
        val shelves = mutableListOf<JSONObject>()
        find(ytm(YTM_BROWSE, "browseId" to id), "musicCarouselShelfRenderer", shelves)
        val shelf = shelves.firstOrNull { sh ->
            text(sh.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer"), "title").trim()
                .equals("fans might also like", true)
        }?.optJSONArray("contents") ?: return@kept emptyList()
        (0 until shelf.length()).mapNotNull { i ->
            val r = shelf.optJSONObject(i)?.optJSONObject("musicTwoRowItemRenderer") ?: return@mapNotNull null
            val b = r.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            text(r, "title").trim().takeIf { it.isNotEmpty() && b.startsWith("UC") }?.let { it to b }
        }
    }

    /** The top songs an artist's YouTube Music page lists, most played first. */
    fun ytTop(name: String, page: String = ""): List<Cand>? = kept("yttop:$name") {
        val id = page.ifEmpty { ytArtistId(name) }.ifEmpty { return@kept emptyList() }
        val shelves = mutableListOf<JSONObject>()
        find(ytm(YTM_BROWSE, "browseId" to id), "musicShelfRenderer", shelves)
        val shelf = shelves.firstOrNull { text(it, "title").lowercase() in setOf("top songs", "songs") } ?: return@kept emptyList()
        val rows = mutableListOf<JSONObject>()
        find(shelf.opt("contents"), "musicResponsiveListItemRenderer", rows)
        rows.mapNotNull { r ->
            if ("MUSIC_VIDEO_TYPE_ATV" !in (r.opt("overlay") ?: "").toString()) return@mapNotNull null
            songRow(r)?.let { t ->
                val cols = columns(r)
                val album = cols.drop(2).map { c -> c.joinToString("") { it.optString("text") } }
                    .firstOrNull { it.isNotEmpty() && !Regex("plays?$", RegexOption.IGNORE_CASE).containsMatchIn(it) }.orEmpty()
                val names = cols[1].filter { it.optJSONObject("navigationEndpoint")?.has("browseEndpoint") == true }.map { it.optString("text") }
                t.copy(artist = names.joinToString(", ").ifEmpty { t.artist }, album = album)
            }
        }
    }

    /**
     * The YouTube Music song (Art Track) for a title and artist, as a video id,
     * or "" when it has none: what a local file or a Deezer song is asked
     * about, so its own song radio can lead.
     */
    fun ytSongOf(title: String, artist: String): String? = kept("ytsong:${Autoplay.songKey(title, artist)}") {
        val got = post(YTM_SEARCH, JSONObject().put("context", JSONObject().put("client", client()))
            .put("query", "$title ${artist.substringBefore(",")}".trim()).put("params", YTM_SONGS))
        val rows = mutableListOf<JSONObject>()
        find(got, "musicResponsiveListItemRenderer", rows)
        val want = Autoplay.titleOf(title); val who = Autoplay.artistOf(artist)
        for (r in rows.take(5)) {
            val vid = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            if (vid.isEmpty()) continue
            val cols = mutableListOf<JSONObject>()
            find(r.opt("flexColumns"), "musicResponsiveListItemFlexColumnRenderer", cols)
            val name = runs(cols.getOrNull(0), "text").joinToString("") { it.optString("text") }
            val sub = runs(cols.getOrNull(1), "text").joinToString("") { it.optString("text") }
            if (Autoplay.titleOf(name) == want && (who.isEmpty() || who in Autoplay.norm(sub))) return@kept vid
        }
        ""
    }

    /**
     * YouTube Music's song search, as its own app shows it: title, artists,
     * album, length and cover. The cover is asked for at 544 px rather than
     * the 60 px the list is drawn with. Null when it could not be asked.
     */
    fun ytSearch(q: String): List<Cand>? = kept("yts:${q.trim().lowercase()}") {
        val got = post(YTM_SEARCH, JSONObject().put("context", JSONObject().put("client", client()))
            .put("query", q).put("params", YTM_SONGS))
        val rows = mutableListOf<JSONObject>()
        find(got, "musicResponsiveListItemRenderer", rows)
        rows.mapNotNull { r ->
            val vid = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            if (vid.isEmpty()) return@mapNotNull null
            val cols = mutableListOf<JSONObject>()
            find(r.opt("flexColumns"), "musicResponsiveListItemFlexColumnRenderer", cols)
            val title = runs(cols.getOrNull(0), "text").joinToString("") { it.optString("text") }
            val sub = runs(cols.getOrNull(1), "text")
            val artists = sub.filter { pageOf(it) == "MUSIC_PAGE_TYPE_ARTIST" }.map { it.optString("text") }
                .ifEmpty { listOf(sub.joinToString("") { it.optString("text") }.substringBefore(" • ")) }
            val album = sub.firstOrNull { pageOf(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty()
            var secs = 0
            sub.lastOrNull()?.optString("text")?.takeIf { Regex("^\\d+(:\\d{2})+$").matches(it.trim()) }
                ?.split(":")?.forEach { secs = secs * 60 + (it.trim().toIntOrNull() ?: 0) }
            val arr = r.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val art = arr?.optJSONObject(arr.length() - 1)?.optString("url").orEmpty()
                .replace(Regex("=w\\d+-h\\d+"), "=w544-h544")
            Cand(title, artists.filter { it.isNotEmpty() }.joinToString(", "), album, art, secs.toDouble(), yt = vid)
        }.filter { it.title.isNotEmpty() }
    }

    private fun dzTrack(o: JSONObject?, album: JSONObject? = null): Cand? {
        o ?: return null
        val title = o.optString("title").ifEmpty { return null }
        val al = o.optJSONObject("album") ?: album
        val names = o.optJSONArray("contributors")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") } }
            .orEmpty().filter { it.isNotEmpty() }.ifEmpty { listOf(o.optJSONObject("artist")?.optString("name").orEmpty()) }
        return Cand(title, names.joinToString(", "), al?.optString("title").orEmpty(),
                    al?.optString("cover_medium").orEmpty(), o.optDouble("duration", 0.0))
    }

    private fun rows(o: JSONObject): List<JSONObject> =
        o.optJSONArray("data")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

    private fun dzList(url: String): List<Cand> = rows(get(url)).mapNotNull { dzTrack(it) }

    private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** An artist on Deezer; [fans] 0 where it was not counted (a credit). */
    data class DzArtist(val id: Long, val name: String, val fans: Int = 0)

    /**
     * Deezer's artist for a song: the first of its credited names Deezer knows
     * by that very name (of namesakes, the one its copy of the song credits),
     * else that copy's artist; null for none. The names in [creditNames]' order.
     */
    fun dzArtist(title: String, artist: String): DzArtist? = kept("dza:${Autoplay.songKey(title, artist)}") {
        fun named(o: JSONObject?) = o?.takeIf { it.optLong("id") > 0 }?.let { DzArtist(it.optLong("id"), it.optString("name"), it.optInt("nb_fan")) }
        fun copies(who: String) = rows(get("$DZ/search?limit=25&q=" + esc("$title $who")))
            .filter { Autoplay.norm(it.optString("title")) == Autoplay.norm(title) }.mapNotNull { it.optJSONObject("artist") }
        val names = creditNames(artist)
        for (who in names) {
            val same = rows(get("$DZ/search/artist?limit=12&q=" + esc(who))).filter { Autoplay.norm(it.optString("name")) == Autoplay.norm(who) }
            if (same.isEmpty()) continue
            // Spelt exactly, then the best known; an exact spelling with no albums of its own gives way ("JAŸ-Z").
            var best = same.maxWithOrNull(compareBy({ it.optString("name").equals(who, true) }, { it.optInt("nb_fan") }))!!
            if (best.has("nb_album") && best.optInt("nb_album") == 0) {
                val other = same.filter { it.optInt("nb_album") > 0 && it.optInt("nb_fan") > best.optInt("nb_fan") }.maxByOrNull { it.optInt("nb_fan") }
                // "Baby Keem & Kendrick Lamar": a collaboration's name, with nothing under it.
                if (other == null && who.split(CREDIT).size > 1) continue
                best = other ?: best
            }
            if (same.size > 1 && title.isNotEmpty())        // namesakes: the song's own copy says which one
                copies(who).firstOrNull { c -> same.any { it.optLong("id") == c.optLong("id") } }
                    ?.let { return@kept DzArtist(it.optLong("id"), it.optString("name")) }
            return@kept named(best) ?: NONE
        }
        (if (title.isNotEmpty() && names.isNotEmpty()) copies(names[0]).firstOrNull()?.let { DzArtist(it.optLong("id"), it.optString("name")) } else null) ?: NONE
    }?.takeIf { it.id > 0 }
    private val NONE = DzArtist(0, "")

    /**
     * The names a credit line may mean, in the order they are asked for: the line up to a "feat.", uncut
     * ("Earth, Wind & Fire", "Tyler, The Creator"), then its comma pieces ("Of Mice & Men" of a longer
     * line), then all the cut-up names. Pieces first, "Earth" and "Tyler" were taken, who are others.
     */
    internal fun creditNames(artist: String): List<String> {
        val line = artist.split(FEAT, 2)[0].trim()
        return (listOf(line) + line.split(",") + artist.split(CREDIT)).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
    private val FEAT = Regex("\\s*\\b(?:feat\\.?|ft\\.?|featuring)\\s", RegexOption.IGNORE_CASE)
    private val CREDIT = Regex("\\s*(?:,|&|\\+|\\bfeat\\.?(?=\\s)|\\bft\\.?(?=\\s)|\\bfeaturing\\b|\\bwith\\b|\\s[xX]\\s)\\s*")

    /** Deezer's radio for an artist: their songs and ones like them. */
    fun dzRadio(id: Long): List<Cand>? = kept("dzr:$id") { dzList("$DZ/artist/$id/radio?limit=40") }

    /** An artist's top songs alone. */
    fun dzTop(id: Long): List<Cand>? = kept("dzt:$id") { dzList("$DZ/artist/$id/top?limit=10") }

    /** The artists Deezer relates to this one. */
    fun dzRelated(id: Long): List<DzArtist>? = kept("dzrel:$id") {
        rows(get("$DZ/artist/$id/related?limit=12")).filter { it.optLong("id") > 0 }
            .map { DzArtist(it.optLong("id"), it.optString("name"), it.optInt("nb_fan")) }
    }

    data class DzAlbum(val id: Long, val name: String, val count: Int)

    /** Deezer's album search alone: a soundtrack's sister volumes. */
    fun dzAlbums(q: String): List<DzAlbum>? = kept("dzal:$q") {
        rows(get("$DZ/search/album?q=${esc(q)}&limit=25")).filter { it.optLong("id") > 0 }
            .map { DzAlbum(it.optLong("id"), it.optString("title"), it.optInt("nb_tracks")) }
    }

    /** An album's songs, in order. */
    fun dzAlbumSongs(id: Long, name: String): List<Cand>? = kept("dzas:$id") {
        val album = JSONObject().put("title", name)
        rows(get("$DZ/album/$id/tracks?limit=200")).withIndex()
            .sortedWith(compareBy({ maxOf(1, it.value.optInt("disk_number")) }, { it.value.optInt("track_position").let { n -> if (n > 0) n else it.index } }))
            .mapNotNull { dzTrack(it.value, album) }
    }
}
