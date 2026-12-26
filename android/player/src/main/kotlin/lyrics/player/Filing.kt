package lyrics.player

/** What a download's file is called, and where it goes: the desktop's `downloads.py`. */
object Filing {
    /** Under the phone's Music folder. */
    const val FOLDER = "Mild Lyrics"

    /** A title as a file or folder name on any system. */
    fun cleanName(s: String, or: String = ""): String {
        var t = s.replace(Regex("[<>:\"/\\\\|?*\\u0000-\\u001f]"), "_").trim().trimEnd('.', ' ')
        t = t.substring(0, t.offsetByCodePoints(0, minOf(100, t.codePointCount(0, t.length)))).trim()
        if (Regex("(con|prn|aux|nul|com\\d|lpt\\d)", RegexOption.IGNORE_CASE).matches(t) || t.startsWith(".")) t = "_" + t.trimStart('.')
        return t.ifEmpty { or }
    }

    /** Artist/Album and Title, without the ending. */
    fun place(title: String, artist: String, album: String): Pair<String, String> {
        val by = cleanName(artist.substringBefore(","), "Unknown artist")
        val on = cleanName(album)
        return (if (on.isEmpty()) by else "$by/$on") to cleanName(title, "Song")
    }

    /**
     * The file's title: the catalogue's tidier one, unless it dropped which cut this is
     * ("Papercut - Live at BBC1" is not "Papercut").
     */
    fun ownTitle(row: String, card: String): String {
        if (row.isEmpty() || card.isEmpty()) return card.ifEmpty { row }
        val (r, c) = plain(row) to plain(card)
        val extra = if (r.startsWith(c)) r.substring(c.length) else r
        return if (extra.isNotEmpty() && CUT.containsMatchIn(extra) && !CUT.containsMatchIn(card)) row else card
    }

    /** `stream_source.norm`: as [Autoplay.norm], but what follows a dash or a bracketless "with" stays. */
    fun plain(s: String): String {
        var t = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD).lowercase().replace(Regex("[\\u0300-\\u036f]"), "")
        val quotes = Regex("['’‘ʼ`]"); val rest = Regex("[^\\p{L}\\p{N}_]+")
        val whole = t
        t = t.replace(Regex("[(\\[].*?[)\\]]"), " ").replace(Regex("\\b(feat|ft)\\.?\\b.*"), " ").replace(quotes, "")
        return t.replace(rest, " ").trim().ifEmpty { whole.replace(quotes, "").replace(rest, " ").trim() }
    }

    /** Whether a file of the library was downloaded here. */
    fun isDownload(t: Track): Boolean = "/Music/$FOLDER/" in t.path
}
