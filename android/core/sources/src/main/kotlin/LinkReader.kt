package lyrics.sources

import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** One song a link names. */
data class LinkSong(
    val name: String,
    val by: String,
    val album: String = "",
    val ms: Long = 0,
    val art: String = "",
    /** `spotify:track:…` where the link was Spotify's, else "". */
    val spotify: String = "",
    /** The page it streams from: an upload (YouTube, SoundCloud, Bandcamp), else "". */
    val stream: String = "",
    /** The song an upload is of, for its words; its own names otherwise. */
    val song: String = name,
    val songBy: String = by,
    val disc: Int = 0,
    val no: Int = 0,
)

/** What a link turned out to be: one song, or an album, artist or playlist with its songs. */
data class LinkFound(
    /** track, album, artist, playlist; "" for a bare number that is more than one thing ([choices]). */
    val kind: String,
    val name: String,
    val sub: String,
    val art: String,
    val songs: List<LinkSong>,
    val service: String = "",
    val choices: List<LinkFound> = emptyList(),
)

/** Why a link could not be read, said to the reader. */
class LinkError(message: String) : Exception(message)

/** An answer that was a refusal. */
class LinkStatus(val code: Int) : java.io.IOException("HTTP $code")

/** What [LinkReader] asks with: canned in the tests. */
interface LinkWeb {
    /** Where [url] ended up and the page there, as a browser gets it; throws [LinkStatus] or an IOException. */
    fun page(url: String): Pair<String, String>

    /** A SoundCloud song or set, or a YouTube playlist, read by the extractor that also streams them. */
    fun uploads(link: Link): LinkFound = throw LinkError("${LINK_NAMES[link.service]} cannot be read here")
}

/**
 * What the songs behind a pasted link are: the desktop's `pasted_links.resolve`.
 * No sign-in and no key: Spotify's embeds, Apple's lookup, Deezer's catalogue,
 * and the pages TIDAL, Bandcamp and Qobuz share. Blocking.
 */
class LinkReader(private val web: LinkWeb, private val clean: (String, String) -> Pair<String, String> = { t, a -> t to a }) {

    /** What [link] stands for; throws [LinkError] where it cannot be read. */
    fun read(link: Link): LinkFound = try {
        resolve(link).let { if (it.service.isEmpty() && it.choices.isEmpty()) it.copy(service = link.service.takeIf { s -> s != "number" }.orEmpty()) else it }
    } catch (e: LinkError) {
        throw e
    } catch (e: Exception) {
        throw LinkError("${LINK_NAMES[link.service] ?: "It"} did not answer")
    }

    private fun resolve(given: Link): LinkFound {
        val link = if (given.kind != "short") given else
            follow(given) ?: throw LinkError("that ${LINK_NAMES[given.service]} short link leads nowhere this can read")
        return when (link.service) {
            "number" -> numbered(link.id)
            "spotify" -> if (link.kind != "id") spotify(link) else
                attempt { spotify(link.copy(kind = "track")) } ?: spotify(link.copy(kind = "album"))
            "youtube" -> if (link.kind == "track") video(link) else web.uploads(link)
            "soundcloud" -> web.uploads(link)
            "apple" -> apple(link)
            "tidal" -> tidal(link)
            "bandcamp" -> bandcamp(link)
            "deezer" -> deezer(link)
            else -> qobuz(link)
        }.let { if (it.service.isEmpty() && link.service != "number") it.copy(service = link.service) else it }
    }

    private fun json(url: String): JsonObject = Json.parseToJsonElement(web.page(url).second).jsonObject
    private fun <T> attempt(ask: () -> T): T? = try { ask() } catch (e: Exception) { null }
    private fun quote(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** A short link's long one: where the redirect lands, else the first link its page names. */
    private fun follow(link: Link): Link? {
        val (landed, page) = web.page(link.url)
        parseLink(landed)?.takeIf { it.kind != "short" }?.let { return it }
        return LINK_URL.findAll(page).firstNotNullOfOrNull { m -> parseLink(plainHtml(m.value))?.takeIf { it.kind != "short" } }
    }

    private fun one(s: LinkSong) = LinkFound("track", s.name, s.by, s.art, listOf(s))

    private fun spotify(link: Link): LinkFound {
        val page = web.page("https://open.spotify.com/embed/${link.kind}/${link.id}").second
        val said = Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .find(page)?.groupValues?.get(1) ?: throw LinkError("Spotify has no such ${if (link.kind == "id") "song" else link.kind}")
        var e = Json.parseToJsonElement(said).jsonObject
        for (k in listOf("props", "pageProps", "state", "data", "entity"))
            e = e[k] as? JsonObject ?: throw LinkError("Spotify has no such ${link.kind}")
        fun big(a: JsonElement?) = (a as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it.said("url").isNotEmpty() }
            .maxByOrNull { i -> i.numOf("maxWidth").takeIf { it > 0 } ?: i.numOf("width") }?.said("url").orEmpty()
        val art = big((e["visualIdentity"] as? JsonObject)?.get("image")).ifEmpty { big((e["coverArt"] as? JsonObject)?.get("sources")) }
        val name = e.said("name")
        if (link.kind == "track")
            return one(LinkSong(name, list(e, "artists").joinToString(", ") { it.said("name") }, "", e.numOf("duration").toLong(), art,
                                spotify = e.said("uri")))
        val rows = list(e, "trackList").filter { it.said("uri").startsWith("spotify:track:") }.map { t ->
            LinkSong(t.said("title"), t.said("subtitle").replace('\u00a0', ' ').replace(Regex(",\\s+"), ", "),
                     if (link.kind == "album") name else "", t.numOf("duration").toLong(), if (link.kind == "album") art else "",
                     spotify = t.said("uri"))
        }
        return LinkFound(link.kind, name, if (link.kind == "artist") "" else e.said("subtitle"), art, rows)
    }

    // ------------------------------------------------------------ Deezer

    private fun list(o: JsonObject?, key: String = "data") = (o?.get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.child(key: String) = get(key) as? JsonObject
    /** A field as text, numbers (every id here) too; "" for none. */
    private fun JsonObject.said(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun cover(vararg of: JsonObject?): String {
        for (o in of) o?.let { it.said("cover_xl").ifEmpty { it.said("cover_big") } }?.takeIf { it.isNotEmpty() }?.let { return it }
        for (o in of) o?.said("md5_image")?.takeIf { Regex("[0-9a-f]{32}").matches(it) }
            ?.let { return "https://cdn-images.dzcdn.net/images/cover/$it/1000x1000-000000-80-0-0.jpg" }
        return ""
    }

    private fun dzSong(t: JsonObject, album: JsonObject? = null): LinkSong? {
        if (t.numOf("id") <= 0) return null
        val al = t.child("album") ?: album
        val names = list(t, "contributors").map { it.said("name") }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(t.child("artist")?.said("name").orEmpty()) }
        return LinkSong(t.said("title"), names.joinToString(", "), al?.said("title").orEmpty(), t.numOf("duration").toLong() * 1000,
                        cover(al, t), disc = t.numOf("disk_number").toInt(), no = t.numOf("track_position").toInt())
    }

    private fun dz(path: String): JsonObject = json("$DZ/$path").also { o ->
        if (o.child("error") != null) throw LinkError("Deezer has nothing with that id")
    }

    private fun deezer(link: Link): LinkFound = when (link.kind) {
        "track" -> one(dzSong(dz("track/${link.id}")) ?: throw LinkError("Deezer has no such song"))
        "album" -> {
            val a = dz("album/${link.id}")
            // The album object's own list stops at 25 songs and says nothing of discs.
            val all = attempt {
                val out = mutableListOf<JsonObject>()
                var url = "$DZ/album/${link.id}/tracks?limit=200"
                while (url.isNotEmpty() && out.size < 1000) {
                    val o = json(url)
                    out += list(o)
                    url = o.said("next").takeIf { it.startsWith(DZ) }.orEmpty()
                }
                out.ifEmpty { null }
            } ?: list(a.child("tracks"))
            val songs = all.mapNotNull { dzSong(it, a) }.withIndex()
                .sortedWith(compareBy({ maxOf(1, it.value.disc) }, { if (it.value.no > 0) it.value.no else it.index })).map { it.value }
            val by = a.child("artist")?.said("name").orEmpty(); val year = a.said("release_date").take(4)
            LinkFound("album", a.said("title"), listOf(by, year).filter { it.isNotEmpty() }.joinToString(" · "), cover(a), songs)
        }
        "artist" -> {
            val a = dz("artist/${link.id}")
            val top = list(attempt { dz("artist/${link.id}/top?limit=10") })
            // The name in the case their songs credit it in: Deezer's record says "SLAYR" where they say "slayr".
            val name = a.said("name")
            val said = top.mapNotNull { it.child("artist") }.filter { it.said("id") == a.said("id") }.map { it.said("name") }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            LinkFound("artist", said?.takeIf { it.equals(name, true) } ?: name, "Artist",
                      a.said("picture_xl").ifEmpty { a.said("picture_big") }, top.mapNotNull { dzSong(it) })
        }
        else -> {
            val p = dz("playlist/${link.id}")
            LinkFound("playlist", p.said("title"), p.said("description").ifEmpty { p.child("creator")?.said("name").orEmpty() },
                      p.said("picture_xl"), list(p.child("tracks")).mapNotNull { dzSong(it) })
        }
    }

    // ------------------------------------------------------------- Apple

    private fun appleArt(r: JsonObject) = r.said("artworkUrl100").replace(Regex("/\\d+x\\d+bb\\."), "/600x600bb.")

    private fun apple(link: Link): LinkFound {
        if (link.kind == "playlist") throw LinkError("Apple Music playlists can only be read signed in")
        val entity = if (link.kind == "track") "" else "&entity=song" + if (link.kind == "artist") "&limit=10" else ""
        val got = list(json("https://itunes.apple.com/lookup?id=${link.id}&country=${link.cc}$entity"), "results")
        var songs = got.filter { it.said("wrapperType") == "track" && it.said("kind") == "song" }
        // An artist's lookup also brings songs they only feature on.
        if (link.kind == "artist") songs = songs.filter { it.said("artistId") == link.id }.ifEmpty { songs }
        val rows = songs.map { LinkSong(it.said("trackName"), it.said("artistName"), it.said("collectionName"),
                                        it.numOf("trackTimeMillis").toLong(), appleArt(it)) }
        if (link.kind == "track") return one(rows.firstOrNull() ?: throw LinkError("Apple Music has no such song here"))
        val head = got.firstOrNull { it.said("wrapperType") in setOf("collection", "artist") }
        val album = link.kind == "album"
        val name = head?.said(if (album) "collectionName" else "artistName").orEmpty()
        if (name.isEmpty()) throw LinkError("Apple Music has no such ${link.kind}")
        return LinkFound(link.kind, name, if (album) head!!.said("artistName") else "",
                         if (album) appleArt(head!!) else rows.firstOrNull()?.art.orEmpty(), rows)
    }

    /** An Apple id with no link round it: whatever it is, a song, an album or an artist. */
    private fun appleId(id: String): LinkFound {
        val got = list(json("https://itunes.apple.com/lookup?id=$id&country=us"), "results").firstOrNull()
        val kind = mapOf("track" to "track", "collection" to "album", "artist" to "artist")[got?.said("wrapperType")]
            ?: throw LinkError("Apple Music has nothing with that id")
        return apple(Link("apple", kind, id, "", "us"))
    }

    // ------------------------------------------------------------- TIDAL

    private fun meta(page: String, name: String) =
        Regex("<meta[^>]+(?:property|name)=\"${Regex.escape(name)}\"[^>]+content=\"([^\"]*)\"").find(page)
            ?.let { plainHtml(it.groupValues[1]).trim() }.orEmpty()

    /**
     * TIDAL's share page: its tags name the song or release. An album's or
     * artist's songs come from the same one on Deezer; a playlist's are not on the page.
     */
    private fun tidal(link: Link): LinkFound {
        if (link.kind == "playlist") throw LinkError("TIDAL playlists can only be read signed in")
        val page = web.page(link.url).second
        val og = meta(page, "og:title"); val art = meta(page, "og:image")
        if (og.isEmpty()) throw LinkError("TIDAL has no such ${link.kind}")
        if (link.kind == "artist") return onDeezer("artist", og, "")
        val name = meta(page, "og:description").replace(Regex("^Listen to (.*) on TIDAL$"), "$1")
        val artist = if (name.isNotEmpty() && og.endsWith(name)) og.dropLast(name.length).trimEnd(' ', '-') else og.substringBefore(" - ")
        if (link.kind == "album") return onDeezer("album", name, artist)
        val album = Regex("from the album (.*) on TIDAL$").find(meta(page, "description"))?.groupValues?.get(1).orEmpty()
        return one(LinkSong(name, artist.replace(" & ", ", "), album, 0, art))
    }

    /** The release or artist a page only names, found on Deezer by that name; an album else on Apple Music. */
    private fun onDeezer(kind: String, name: String, artist: String): LinkFound {
        val key = if (kind == "album") "title" else "name"
        val rows = list(attempt { dz("search/$kind?q=${quote("$artist $name".trim())}&limit=12") })
        val who = if (artist.isEmpty()) "" else norm(artist.split(Regex("\\s*(?:&|,| and )\\s*"))[0])
        fun by(r: JsonObject) = norm((if (kind == "album") r.child("artist")?.said("name") else r.said("name")).orEmpty())
        val theirs = rows.filter { who.isEmpty() || who in by(it) }
        val want = norm(name)
        val hit = theirs.firstOrNull { norm(it.said(key)) == want } ?: theirs.firstOrNull { r ->
            val t = norm(r.said(key)); want.isNotEmpty() && t.isNotEmpty() && (t.startsWith(want) || want.startsWith(t))
        }
        if (hit != null) return deezer(Link("deezer", kind, hit.said("id"), ""))
        if (kind == "album")
            for (r in list(attempt { json("https://itunes.apple.com/search?entity=album&limit=10&term=${quote("$artist $name")}") }, "results"))
                if (norm(r.said("collectionName")).startsWith(want) && (who.isEmpty() || who in norm(r.said("artistName"))))
                    return apple(Link("apple", "album", r.said("collectionId"), "", "us"))
        throw LinkError("couldn’t find the songs of “$name” anywhere that can be read")
    }

    // ------------------------------------------------------------- Qobuz

    /** The app id open.qobuz.com's own page asks Qobuz with, read from its script once a run. */
    private fun qobuzApp(fresh: Boolean): String = synchronized(LinkReader) {
        if (app.isNotEmpty() && !fresh) return app
        val src = Regex("src=\"(/resources/[^\"]+/main\\.js)\"").find(web.page("https://open.qobuz.com/track/1").second)
            ?: throw LinkError("Qobuz's page has changed")
        val m = Regex("app_id:\"(\\d+)\"").find(web.page("https://open.qobuz.com" + src.groupValues[1]).second)
            ?: throw LinkError("Qobuz's page has changed")
        app = m.groupValues[1]
        app
    }

    private fun askQobuz(path: String): JsonObject {
        for (fresh in listOf(false, true)) try {
            return json("https://www.qobuz.com/api.json/0.2/$path&app_id=${qobuzApp(fresh)}")
        } catch (e: LinkStatus) {
            if (e.code == 404) throw LinkError("Qobuz has nothing with that id")
            if (e.code !in setOf(400, 401) || fresh) throw e          // an app id Qobuz no longer takes: read it again
        }
        throw LinkError("Qobuz did not answer")
    }

    private fun qobuz(link: Link): LinkFound {
        fun row(t: JsonObject, album: JsonObject? = null): LinkSong {
            val al = album ?: t.child("album")
            val version = t.said("version")
            val name = t.said("title") + if (version.isNotEmpty() && !t.said("title").contains(version, true)) " ($version)" else ""
            return LinkSong(name, t.child("performer")?.said("name").orEmpty().ifEmpty { al?.child("artist")?.said("name").orEmpty() },
                            al?.said("title").orEmpty(), t.numOf("duration").toLong() * 1000, al?.child("image")?.said("large").orEmpty())
        }
        return when (link.kind) {
            "track" -> one(row(askQobuz("track/get?track_id=${link.id}")))
            "album" -> askQobuz("album/get?album_id=${link.id}").let { a ->
                LinkFound("album", a.said("title"), a.child("artist")?.said("name").orEmpty(), a.child("image")?.said("large").orEmpty(),
                          list(a.child("tracks"), "items").map { row(it, a) })
            }
            "playlist" -> askQobuz("playlist/get?playlist_id=${link.id}&extra=tracks&limit=100").let { p ->
                LinkFound("playlist", p.said("name"), p.child("owner")?.said("name").orEmpty(),
                          ((p["images300"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty(),
                          list(p.child("tracks"), "items").map { row(it) })
            }
            else -> askQobuz("artist/get?artist_id=${link.id}&extra=tracks_appears_on&limit=25").let { a ->
                val own = list(a.child("tracks_appears_on"), "items").filter { it.child("performer")?.said("id") == a.said("id") }
                LinkFound("artist", a.said("name"), "", a.child("image")?.said("large").orEmpty(), own.map { row(it) }.take(10))
            }
        }
    }

    // ---------------------------------------------------------- Bandcamp, YouTube

    private fun bandcamp(link: Link): LinkFound {
        val page = web.page(link.url).second
        val props = Regex("name=\"bc-page-properties\" content=\"([^\"]+)\"").find(page)
            ?.let { Json.parseToJsonElement(plainHtml(it.groupValues[1])).jsonObject }
        val band = (Regex("data-band-id=\"(\\d+)\"").find(page) ?: Regex("band_id&quot;:(\\d+)").find(page))?.groupValues?.get(1)
        if (props == null || band == null) throw LinkError("not a Bandcamp song or album page")
        val d = json("https://bandcamp.com/api/mobile/25/tralbum_details?band_id=$band" +
                     "&tralbum_type=${props.said("item_type")}&tralbum_id=${props.said("item_id")}")
        val art = d.said("art_id").takeIf { it.isNotEmpty() }?.let { "https://f4.bcbits.com/img/a${it}_10.jpg" }.orEmpty()
        val album = link.kind == "album"
        val host = URI(link.url).host
        val rows = list(d, "tracks").mapNotNull { t ->
            val from = t.said("track_url").ifEmpty {
                t.said("title_link").takeIf { it.isNotEmpty() }?.let { "https://$host/track/${it.substringAfterLast('/')}" }
                    ?: if (album) return@mapNotNull null else link.url
            }
            LinkSong(t.said("title"), t.said("band_name").ifEmpty { d.said("tralbum_artist") },
                     d.said(if (album) "title" else "album_title"), (t.numOf("duration") * 1000).toLong(), art, stream = from)
        }
        if (album) return LinkFound("album", d.said("title"), d.said("tralbum_artist"), art, rows)
        return one(rows.firstOrNull() ?: throw LinkError("this Bandcamp song cannot be streamed"))
    }

    private fun video(link: Link): LinkFound {
        val o = json("https://www.youtube.com/oembed?format=json&url=${quote(link.url)}")
        return one(upload(o.said("title"), o.said("author_name"), link.url, "https://i.ytimg.com/vi/${link.id}/hqdefault.jpg", 0))
    }

    /** A video as a song row: its own title and channel, and the song it is of for its words. */
    fun upload(title: String, channel: String, url: String, art: String, ms: Long): LinkSong {
        val by = channel.replace(Regex("\\s*-\\s*Topic$|VEVO$"), "")
        val (t, a) = lyrics.clock.songOfVideo(title, by, clean)
        return LinkSong(title, by, "", ms, art, stream = url, song = t, songBy = a)
    }

    // ----------------------------------------------------------- a number

    /**
     * A bare number: asked of Apple Music, TIDAL, Deezer and Qobuz at once.
     * One that answers is the song; more than one, and they are all offered.
     */
    private fun numbered(num: String): LinkFound {
        val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "links").apply { isDaemon = true } }
        val got = try {
            listOf<Pair<String, () -> LinkFound>>(
                "deezer" to { resolve(Link("deezer", "track", num, "")) },
                "tidal" to { resolve(Link("tidal", "track", num, "https://tidal.com/browse/track/$num")) },
                "apple" to { appleId(num) },
                "qobuz" to { resolve(Link("qobuz", "track", num, "")) },
            ).map { (s, ask) -> s to pool.submit(Callable { attempt(ask) }) }
                .mapNotNull { (s, f) -> f.get()?.copy(service = s) }
        } finally { pool.shutdown() }
        if (got.isEmpty()) throw LinkError("no song on Apple Music, TIDAL, Deezer or Qobuz has the id $num")
        val same = got.map { norm(it.name) to norm(it.sub.substringBefore(',')) }.toSet()
        if (got.size == 1 || same.size == 1) return got[0]
        return LinkFound("", "", "", "", emptyList(), choices = got.map {
            it.copy(sub = it.sub.ifEmpty { it.kind.replaceFirstChar(Char::uppercase) } + " · " + LINK_NAMES[it.service])
        })
    }

    private companion object {
        const val DZ = "https://api.deezer.com"
        @Volatile var app = ""
    }
}

/** HTML's entities undone: the named ones pages use in their tags, and every numbered one. */
internal fun plainHtml(s: String): String = Regex("&(#x?[0-9a-fA-F]+|[a-z]+);").replace(s) { m ->
    val n = m.groupValues[1]
    when {
        n.startsWith("#x", true) -> n.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
        n.startsWith("#") -> n.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) }
        else -> ENTITIES[n]
    } ?: m.value
}

private val ENTITIES = mapOf("amp" to "&", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">", "nbsp" to "\u00a0",
    "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "ndash" to "–", "mdash" to "—", "hellip" to "…",
    "eacute" to "é", "egrave" to "è", "uuml" to "ü", "ouml" to "ö", "auml" to "ä", "middot" to "·")
