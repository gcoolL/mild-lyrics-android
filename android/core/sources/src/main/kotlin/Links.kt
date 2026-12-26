package lyrics.sources

import java.net.URI
import java.net.URLDecoder

/**
 * Which song, album, artist or playlist a pasted or shared link is: Spotify,
 * YouTube, SoundCloud, Apple Music, TIDAL, Bandcamp, Deezer, Qobuz and
 * song.link. The desktop's `pasted_links.find`, form for form.
 */
data class Link(
    /** One of [LINK_NAMES], or "number": a bare number, which Apple, TIDAL, Deezer and Qobuz all use. */
    val service: String,
    /** track, album, artist, playlist; "short" (a short link); "id" (a bare id). */
    val kind: String,
    val id: String,
    val url: String,
    /** Apple's storefront, from the link. */
    val cc: String = "",
)

val LINK_NAMES = mapOf("spotify" to "Spotify", "youtube" to "YouTube", "soundcloud" to "SoundCloud", "apple" to "Apple Music",
    "tidal" to "TIDAL", "bandcamp" to "Bandcamp", "deezer" to "Deezer", "qobuz" to "Qobuz", "songlink" to "song.link")

private val SHORT = mapOf("spotify.link" to "spotify", "spoti.fi" to "spotify", "spotify.app.link" to "spotify",
    "on.soundcloud.com" to "soundcloud", "soundcloud.app.goo.gl" to "soundcloud", "link.deezer.com" to "deezer",
    "deezer.page.link" to "deezer", "dzr.page.link" to "deezer", "apple.co" to "apple")

/** An id's end: `(?![A-Za-z0-9])`, so 22 characters are the whole id. */
private const val END = "(?![A-Za-z0-9])"
private val I = RegexOption.IGNORE_CASE
internal val LINK_URL = Regex("(?:https?://|(?<![\\w.])(?=(?:[\\w-]+\\.)*(?:spotify|youtube|youtu|soundcloud|apple|tidal|" +
    "bandcamp|deezer|spoti|qobuz|song|album|odesli)\\.[a-z]+/))[^\\s<>\"']+", I)
private val SP_URI = Regex("spotify:(?://|user:[^:\\s]+:)?(track|album|artist|playlist)[:/]([A-Za-z0-9]{22})$END")
private val SP_ID = Regex("^([A-Za-z0-9]{22})$END")
private val SP_22 = Regex("[A-Za-z0-9]{22}")
private val YT_ID = Regex("[A-Za-z0-9_-]{11}")
private val VND = Regex("\\bvnd\\.youtube:(?://)?([A-Za-z0-9_-]{11})\\b")
private val LINK_URI = Regex("\\b(tidal|deezer|youtube|apple|applemusic|music|qobuz):(track|song|video|album|artist|playlist):([A-Za-z0-9_-]+)\\b", I)

/** Characters copied along with a link that nobody sees. */
private val UNSEEN = Regex("[\\u00ad\\u200b-\\u200f\\u2028-\\u202e\\u2060-\\u2064\\ufeff]")
private val KINDS4 = setOf("track", "album", "artist", "playlist")

private fun unquote(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

/**
 * The first link in [text] this reads, or null; a short link comes back as
 * kind "short", for [LinkReader] to follow. Read through what copying did to
 * it: a shell's backslashes (`track/x\?si\=y`), %-encoding, unseen
 * characters, a line break in the middle.
 */
fun findLink(text: String?): Link? {
    val t = UNSEEN.replace(text ?: "", "").replace(Regex("\\\\(?=[^\\w\\s])"), "")
    return findIn(t)
        ?: (if (Regex("https?%3A", I).containsMatchIn(t)) findIn(unquote(t)) else null)
        ?: (if ("://" in t && Regex("\\s").containsMatchIn(t.trim())) linkedIn(t.replace(Regex("\\s+"), "")) else null)
}

/** Whether [text] is a link and nothing else, one this reads or not: never words to search for. */
fun isLink(text: String?): Boolean = Regex("https?://[^\\s/]+\\.\\S+", I).matches(UNSEEN.replace(text ?: "", "").trim())

private fun linkedIn(text: String): Link? =
    LINK_URL.findAll(text).firstNotNullOfOrNull { parseLink(it.value.trimEnd(')', '.', ',', ';', '!', '?', ']', '}', '…')) }

private fun findIn(text: String): Link? {
    SP_URI.find(text)?.let { m ->
        val (k, id) = m.destructured
        return Link("spotify", k, id, "https://open.spotify.com/$k/$id")
    }
    linkedIn(text)?.let { return it }
    VND.find(text)?.let { return parseLink("https://youtu.be/" + it.groupValues[1]) }
    LINK_URI.find(text)?.let { m ->
        val service = m.groupValues[1].lowercase().let { if (it == "applemusic" || it == "music") "apple" else it }
        val kind = m.groupValues[2].lowercase().let { if (it == "song" || it == "video") "track" else it }
        val id = m.groupValues[3]
        return parseLink(when (service) {
            "tidal" -> "https://tidal.com/browse/$kind/$id"
            "deezer" -> "https://www.deezer.com/$kind/$id"
            "youtube" -> "https://youtu.be/$id"
            "qobuz" -> "https://open.qobuz.com/$kind/$id"
            else -> "https://music.apple.com/us/${if (kind == "track") "song" else kind}/$id"
        })
    }
    return bareId(text)
}

/**
 * A pasted id with nothing round it: Spotify's 22 characters, YouTube's 11, or
 * a number of six digits or more (shorter ones are song names: "1999", "22").
 */
private fun bareId(text: String): Link? {
    val t = text.trim()
    val low = t.any { it in 'a'..'z' }; val up = t.any { it in 'A'..'Z' }; val num = t.any { it in '0'..'9' }
    return when {
        SP_22.matches(t) && num && up && low -> Link("spotify", "id", t, "https://open.spotify.com/track/$t")
        YT_ID.matches(t) && up && low && (num || '_' in t || '-' in t) -> Link("youtube", "track", t, "https://www.youtube.com/watch?v=$t")
        Regex("[0-9]{6,12}").matches(t) -> Link("number", "id", t, t)
        else -> null
    }
}

/** What one link is; [inside] also looks for one in its query (a redirect's `?url=`, a player's). */
internal fun parseLink(given: String, inside: Boolean = true): Link? {
    var url = if (Regex("^https?://", I).containsMatchIn(given)) given else "https://$given"
    if (Regex("%3f", I).containsMatchIn(url.substringBefore('?'))) url = unquote(url)     // its own "?" encoded
    val rest = url.substringAfter("://")
    val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
    val host = authority.substringAfterLast('@').substringBefore(':').lowercase().removePrefix("www.")
    val tail = rest.drop(authority.length).substringBefore('#')
    var parts = tail.substringBefore('?').split('/').filter { it.isNotEmpty() }
    val qs = linkedMapOf<String, String>()
    val all = tail.substringAfter('?', "").split('&').mapNotNull { p ->
        val v = unquote(p.substringAfter('=', "").replace('+', ' ')).ifEmpty { return@mapNotNull null }
        unquote(p.substringBefore('=')).let { k -> qs.putIfAbsent(k, v); v }
    }
    fun part(i: Int) = parts.getOrElse(i) { "" }
    fun digits(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' }

    SHORT[host]?.let { if (parts.isNotEmpty()) return Link(it, "short", "", url) }
    if (host in setOf("song.link", "album.link", "odesli.co") && parts.isNotEmpty()) {
        val what = if (host == "album.link") "album" else "track"
        val id = part(1)
        return when (if (id.isEmpty()) "" else part(0)) {
            "s" -> parseLink("https://open.spotify.com/$what/$id")
            "i" -> parseLink("https://music.apple.com/us/${if (what == "album") "album" else "song"}/$id")
            "y" -> parseLink("https://youtu.be/$id")
            "t" -> parseLink("https://tidal.com/browse/$what/$id")
            "d" -> parseLink("https://www.deezer.com/$what/$id")
            else -> Link("songlink", "short", "", url)
        }
    }
    when {
        host == "open.spotify.com" || host == "play.spotify.com" || host == "embed.spotify.com" -> {
            while (part(0).startsWith("intl-") || part(0) == "embed" || part(0) == "embed-podcast") parts = parts.drop(1)
            if (parts.size >= 4 && part(0) == "user" && part(2) == "playlist") parts = parts.drop(2)    // the old playlist links
            fun whole(s: String?) = s?.let { SP_URI.matchEntire(it) }?.let { it.groupValues[1] to it.groupValues[2] }
            whole(qs["uri"])?.let { (k, id) -> return Link("spotify", k, id, "https://open.spotify.com/$k/$id") }
            whole(qs["highlight"])?.takeIf { part(0) == "album" && it.first == "track" }        // a song picked on its album's page
                ?.let { (k, id) -> return Link("spotify", k, id, "https://open.spotify.com/$k/$id") }
            val id = SP_ID.find(part(1))?.groupValues?.get(1)
            return if (part(0) in KINDS4 && id != null) Link("spotify", part(0), id, url) else null
        }
        host in setOf("youtube.com", "m.youtube.com", "music.youtube.com", "gaming.youtube.com", "youtu.be", "youtube-nocookie.com") -> {
            if (part(0) == "attribution_link" && qs["u"].orEmpty().startsWith("/"))
                return parseLink("https://www.youtube.com" + qs["u"], false)
            val vid = when {
                host == "youtu.be" -> part(0)
                part(0) == "watch" && qs["v"] != null -> qs.getValue("v")
                part(0) in setOf("watch", "shorts", "live", "embed", "v", "e") -> part(1)
                else -> ""
            }
            if (YT_ID.matches(vid)) return Link("youtube", "track", vid, "https://www.youtube.com/watch?v=$vid")
            if (parts.size == 2 && part(0) == "browse" && part(1).startsWith("MPREb_"))       // YouTube Music's album
                return Link("youtube", "playlist", part(1), "https://music.youtube.com/browse/${part(1)}")
            val list = qs["list"].orEmpty()
            return if (part(0) == "playlist" && Regex("[A-Za-z0-9_-]{10,}").matches(list))
                Link("youtube", "playlist", list, "https://www.youtube.com/playlist?list=$list") else null
        }
        host == "soundcloud.com" || host == "m.soundcloud.com" -> {
            val path = parts.take(3).joinToString("/")
            return when {
                parts.size >= 3 && part(1) == "sets" -> Link("soundcloud", "playlist", path, "https://soundcloud.com/$path")
                parts.size == 2 && part(1) !in SC_PAGES -> Link("soundcloud", "track", path, "https://soundcloud.com/$path")
                parts.size == 3 && Regex("s-\\w+").matches(part(2)) -> Link("soundcloud", "track", path, "https://soundcloud.com/$path")
                else -> null
            }
        }
        host in setOf("music.apple.com", "itunes.apple.com", "geo.music.apple.com", "embed.music.apple.com") -> {
            val cc = part(0).takeIf { Regex("[a-z]{2}").matches(it) }.orEmpty()
            val r = if (cc.isEmpty()) parts else parts.drop(1)
            if (r.size < 2 || r[0] !in setOf("album", "song", "artist", "playlist")) return null
            val shop = cc.ifEmpty { "us" }
            val track = qs["i"].orEmpty()
            if (r[0] == "album" && digits(track)) return Link("apple", "track", track, url, shop)
            if (r[0] == "playlist") return Link("apple", "playlist", r.last(), url, shop)
            val num = Regex("(?:id)?([0-9]+)").matchEntire(r.last())?.groupValues?.get(1) ?: return null
            return Link("apple", if (r[0] == "song") "track" else r[0], num, url, shop)
        }
        host in setOf("tidal.com", "listen.tidal.com", "embed.tidal.com", "desktop.tidal.com") -> {
            if (part(0) == "browse") parts = parts.drop(1)
            if (parts.size >= 4 && part(0) == "album" && part(2) == "track") parts = parts.drop(2)
            val kind = part(0).trimEnd('s')
            if (kind !in KINDS4 || !Regex(if (kind == "playlist") "[0-9a-f-]{36}" else "[0-9]+").matches(part(1))) return null
            return Link("tidal", kind, part(1), "https://tidal.com/browse/$kind/${part(1)}")
        }
        host.endsWith(".bandcamp.com") && parts.size >= 2 && part(0) in setOf("track", "album") ->
            return Link("bandcamp", part(0), part(1), "https://$host/${part(0)}/${part(1)}")
        host in setOf("open.qobuz.com", "play.qobuz.com", "qobuz.com") -> {
            if (Regex("[a-z]{2}-[a-z]{2}").matches(part(0))) {      // the store: /us-en/album/<slug>/<id>
                parts = parts.drop(1)
                if (parts.size == 3 && part(0) in setOf("album", "interpreter"))
                    parts = listOf(if (part(0) == "interpreter") "artist" else part(0), part(2))
            }
            return if (part(0) in KINDS4 && Regex("[A-Za-z0-9]+").matches(part(1)))
                Link("qobuz", part(0), part(1), "https://open.qobuz.com/${part(0)}/${part(1)}") else null
        }
        host == "deezer.com" || host.endsWith(".deezer.com") -> {
            if (Regex("[a-z]{2}(?:-[a-z]{2})?").matches(part(0))) parts = parts.drop(1)
            if (part(0) == "widget") parts = parts.drop(2)
            return if (part(0) in KINDS4 && digits(part(1))) Link("deezer", part(0), part(1), url) else null
        }
    }
    if (!inside) return null
    return all.firstNotNullOfOrNull { v -> if (Regex("^https?://", I).containsMatchIn(v)) parseLink(v, false) else null }
}

private val SC_PAGES = setOf("tracks", "albums", "sets", "reposts", "likes", "followers", "following", "popular-tracks", "comments")
