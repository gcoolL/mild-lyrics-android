package lyrics.clock

import java.security.MessageDigest

/**
 * Turning what a player says into a song.
 *
 * Ported from `aligner/lyrics_gui.py`. This is the layer that lets a browser
 * tab become a track: it decides whether a reading is music at all, strips the
 * packaging a video carries and a song does not, and gives what is left an id.
 *
 * Every pattern here avoids the JDK-only regex constructs -- Android's engine
 * is ICU and rejects them. `\W`, `\w` and `\s` without the JDK's Unicode flag
 * mean only ASCII, and this code has to agree with Python's Unicode-aware
 * versions, so the classes are written out. See `PortabilityTest`.
 */

private const val WS =
    " \\t\\n\\u000b\\u000c\\r\\u001c\\u001d\\u001e\\u001f\\u0085\\u00a0" +
        "\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000"

/** Not a letter, digit or underscore -- Python's Unicode-aware `\W`. */
private const val NONWORD = "[^\\p{L}\\p{N}_]"

/** A letter or a digit -- Python's `[^\W_]`. */
private const val WORDY = "[\\p{L}\\p{N}]"

private val IC = setOf(RegexOption.IGNORE_CASE)

val VIDEO_SITES = listOf(
    "netflix.", "twitch.tv", "vimeo.", "disneyplus.", "hulu.",
    "primevideo.", "iplayer.", "crunchyroll.", "tiktok.", "dailymotion.", "ted.com",
)
val MUSIC_SITES = listOf(
    "music.youtube.", "open.spotify.", "soundcloud.", "bandcamp.",
    "music.apple.", "deezer.", "tidal.", "music.amazon.", "mixcloud.", "audiomack.",
)
val VIDEO_EXT = listOf(".mp4", ".mkv", ".webm", ".avi", ".mov", ".m4v",
                       ".mpg", ".mpeg", ".wmv", ".ts")
val AUDIO_EXT = listOf(".mp3", ".flac", ".ogg", ".opus", ".m4a", ".wav",
                       ".aac", ".wma", ".aif", ".aiff")
val VIDEO_APPS = listOf("kodi", "plex", "jellyfin", "stremio", "mpvpaper", "obs")

const val SONG_SHORT = 20.0
const val SONG_MAX = 15.0

/**
 * Whether this reading is a song rather than something being watched.
 *
 * [longest] is the ceiling in MINUTES -- the setting's own unit, so the number
 * in the menu is the number compared.
 *
 * [kind] is read ONE WAY ONLY. "music" is taken as a yes, because a player
 * that bothered to say so is describing a song. "video" is ignored, and that
 * is deliberate: a browser sets it from the element the page is playing, and
 * YouTube plays its music through a `<video>` like everything else -- so
 * believing a no there would refuse the exact case this exists for.
 */
fun looksLikeASong(
    meta: Meta,
    who: String = "",
    longest: Double = SONG_MAX,
    kind: String = "",
): Boolean {
    if (meta.title.trim().isEmpty()) return false
    if (VIDEO_APPS.any { it in who }) return false
    if (kind == "music") return true

    val url = meta.url.lowercase()
    val path = url.substringBefore("?").substringBefore("#")
    if (VIDEO_EXT.any { path.endsWith(it) }) return false
    if (AUDIO_EXT.any { path.endsWith(it) }) return true

    val host = url.replace(Regex("^[a-z]+://(?:www\\.)?"), "").substringBefore("/")
    if (host.isNotEmpty() && MUSIC_SITES.any { it in host }) return true
    if (host.isNotEmpty() && VIDEO_SITES.any { it in host }) return false

    val length = meta.length
    return length == 0.0 || (length in SONG_SHORT..(longest * 60.0))
}

private val VIDEO_NOISE = setOf(
    "official", "officiel", "oficial", "video", "videos", "videoclip",
    "audio", "lyric", "lyrics", "lyrical", "visualizer", "visualiser",
    "mv", "m/v", "pv", "hd", "hq", "4k", "8k", "uhd", "full", "clip",
    "teaser", "trailer", "premiere", "release", "out", "now", "free",
    "download", "stream", "music", "song", "track", "new", "the", "a",
    "an", "and", "with", "版", "官方",
    "youtube", "yt", "spotify", "soundcloud", "bandcamp", "vimeo", "deezer",
    "tidal", "apple", "watch", "listen", "play",
)

private val VERSION_ONLY = Regex(
    "^(?:$NONWORD*(?:radio|album|single|extended|club|original|instrumental|" +
        "acoustic|live|remaster(?:ed)?|remix|edit|mix|version|vip|bootleg|" +
        "cover|sped[$WS]*up|slowed|reverb|\\d{4})$NONWORD*)+$", IC)
private val A_LETTER = Regex("\\p{L}")
private val BRACKETS = Regex("[\\(\\[\\{【『「]([^\\)\\]\\}】』」]*)[\\)\\]\\}】』」]")
private val TRAILING_NOISE = Regex(
    "(?:[$WS]*[-–—,]?[$WS]*\\b(?:official(?:[$WS]+(?:music[$WS]+)?(?:video|audio|" +
        "visuali[sz]er))?|(?:music|lyric)[$WS]+video|lyrics?|visuali[sz]er" +
        "|mv|hd|hq|uhd|4k|8k" +
        "|youtube(?:[$WS]+music)?|apple[$WS]+music|soundcloud|bandcamp|vimeo" +
        "|tidal|deezer|spotify)\\b$NONWORD*)+$", IC)
private val TAB_COUNT = Regex("^[$WS]*\\([$WS]*\\d+[$WS]*\\)[$WS]*")
private val WORDS = Regex("$WORDY+")

/**
 * Whether the far side of a dash names a version rather than a song.
 *
 * A year on its own does not count, or The Smashing Pumpkins' "1979" is a
 * remaster of something by a band called The Smashing Pumpkins. It only counts
 * alongside a word, which is why the test is for a letter and not a match.
 */
private fun versionOnly(text: String): Boolean =
    VERSION_ONLY.matchesAt(text, 0) && A_LETTER.containsMatchIn(text)

/** Whether a bracket holds nothing but what the upload was dressed in. */
private fun packaging(text: String): Boolean {
    val words = WORDS.findAll(text.lowercase()).map { it.value }.toList()
    if (words.isEmpty()) return false
    if (words.size <= 3 && words.last() in setOf("release", "premiere", "exclusive")) return true
    return words.all { it in VIDEO_NOISE }
}

/**
 * The song's name and its artist, out of what a video was called.
 *
 * Returns the pair unchanged where there is nothing to do, which is every
 * player that files its music properly and most of the ones that do not.
 */
fun songFromVideo(title: String?, artist: String?): Pair<String, String> {
    var t = (title ?: "").trim()
    var a = (artist ?: "").trim()
    val was = t
    if (t.isEmpty()) return t to a

    a = Regex("[$WS]*-[$WS]*topic$", IC).replace(a, "").trim()
    if (a.length > 4) a = Regex("vevo$", IC).replace(a, "").trim()

    // Packaging carried after a // or a | -- one segment at a time, because a
    // title can be dressed more than once.
    while (true) {
        val cut = Regex("[$WS]*(?://|\\|)[$WS]*").split(t)
        if (cut.size < 2 || !packaging(cut.last())) break
        t = cut.dropLast(1).joinToString("  ").trim()
    }

    t = BRACKETS.replace(t) { m -> if (packaging(m.groupValues[1])) " " else m.value }
    t = TRAILING_NOISE.replace(TAB_COUNT.replace(t, ""), " ")
    t = Regex("(?:[$WS]+#$WORDY+)+$").replace(t, " ")
    t = Regex("[$WS]*[-–—][$WS]*$").replace(t, " ")
    t = Regex("[$WS]{2,}").replace(t, " ").trim().trim('"', '\'', '“', '”', '‘', '’', ' ').trim()

    val halves = Regex("[$WS]+[-–—][$WS]+").split(t, 2)
    if (halves.size == 2 && halves.all { it.trim().isNotEmpty() } &&
        halves[0].length <= 45 && !versionOnly(halves[1])
    ) {
        a = halves[0].trim()
        t = halves[1].trim()
    }
    return (t.ifEmpty { was }) to a
}

private val COVER_BITS = Regex("[$WS]*[(\\[][^)\\]]*\\b(cover|remix|version|live|lyrics?|audio|video|visuali[sz]er|" +
    "official|mv|m/v|ft\\.?|feat\\.?)\\b[^)\\]]*[)\\]]", IC)

/** The song a video is of, for its lyrics: [clean]'s reading of its name, then what covers add (the desktop's `song_of_video`). */
fun songOfVideo(raw: String, channel: String,
                clean: (String, String) -> Pair<String, String> = { t, a -> songFromVideo(t, a) }): Pair<String, String> {
    val (said, artist) = clean(raw, channel)
    var t = COVER_BITS.replace(said, "")
    t = Regex("[$WS]+(by|ft\\.?|feat\\.?)[$WS]+.*$", IC).replace(t, "")
    t = Regex("[$WS]*\\|.*$").replace(t, "").trim(' ', '-', '–', '|')
    t = Regex("[$WS]+(cover|remix|acoustic|live)$", IC).replace(t, "").trim()
    return t.ifEmpty { raw } to artist
}

/**
 * An id for a player that has no Spotify track id to give.
 *
 * Twenty-two characters, like Spotify's, so everything downstream that only
 * wants "some id for this song" is satisfied -- and hex rather than base62, so
 * nothing takes it for a real one.
 */
fun songKey(title: String, artist: String): String {
    val k = "$title $artist"
    keys[k]?.let { return it }
    val d = MessageDigest.getInstance("SHA-1").digest(k.toByteArray(Charsets.UTF_8))
    // Hex by hand: `"%02x".format` per byte was most of the cost, and this is
    // asked for on every reading of the player, four times a second.
    val out = CharArray(22)
    for (i in 0 until 11) {
        val b = d[i].toInt() and 0xff
        out[2 * i] = HEX[b ushr 4]; out[2 * i + 1] = HEX[b and 15]
    }
    return String(out).also { synchronized(keys) { keys[k] = it } }
}

private val HEX = "0123456789abcdef".toCharArray()

/** The last few songs' keys: the same song is asked about again and again. */
private val keys = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, String>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
})
