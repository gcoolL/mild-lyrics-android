package lyrics.player

import java.text.Normalizer
import java.util.concurrent.atomic.AtomicLong

/**
 * A playlist's song: its names, enough to show it, find it on this phone and
 * stream it where the phone hasn't got it. [stream] is the page of one certain
 * upload (a video, a SoundCloud song), where the song was added as that.
 */
data class ListSong(val title: String, val artist: String, val album: String = "", val length: Double = 0.0,
                    val art: String = "", val stream: String = "") {
    /** This row of its playlist, whatever moves around it. */
    val row: Long = rows.incrementAndGet()
    val key: String get() = Lists.songKey(title, artist)

    private companion object { val rows = AtomicLong() }
}

/** A playlist of the reader's own. */
class OwnList(val id: String, val name: String, val created: Long, val songs: List<ListSong>) {
    fun with(name: String = this.name, songs: List<ListSong> = this.songs) = OwnList(id, name, created, songs)
}

/** What can be done to the reader's playlists: the desktop's `library.py`, each giving the new list of them. */
object Lists {
    private val marks = Regex("[\\u0300-\\u036f]")
    private val brackets = Regex("[(\\[].*?[)\\]]")
    private val tail = Regex("\\s+-\\s+(remaster|live|edit|from|version).*$")
    private val quotes = Regex("['’‘ʼ`]")
    private val other = Regex("[^\\p{L}\\p{N}_]+")

    /** `library._norm`. */
    fun norm(s: String): String {
        var t = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFKD).lowercase(), "")
        t = tail.replace(brackets.replace(t, " "), " ")
        return other.replace(quotes.replace(t, ""), " ").trim()
    }

    /** `library.song_key`: the same song whichever catalogue it came from, by its name and first artist. */
    fun songKey(title: String, artist: String) = norm(title) + "|" + norm(artist.substringBefore(','))

    private fun List<OwnList>.change(id: String, f: (OwnList) -> OwnList) = map { if (it.id == id) f(it) else it }

    fun rename(all: List<OwnList>, id: String, name: String) =
        if (name.isBlank()) all else all.change(id) { it.with(name = name.trim()) }

    /** [songs] at the end of a playlist, those already in it left out; and how many went in. */
    fun add(all: List<OwnList>, id: String, songs: List<ListSong>): Pair<List<OwnList>, Int> {
        val to = all.firstOrNull { it.id == id } ?: return all to 0
        val have = to.songs.mapTo(HashSet()) { it.key }
        val new = songs.filter { have.add(it.key) }
        return (if (new.isEmpty()) all else all.change(id) { it.with(songs = it.songs + new) }) to new.size
    }

    fun put(all: List<OwnList>, id: String, songs: List<ListSong>) = all.change(id) { it.with(songs = songs) }

    /** The song at [from] taken out and put in at [to]. */
    fun <T> move(songs: List<T>, from: Int, to: Int): List<T> =
        if (from !in songs.indices) songs
        else songs.toMutableList().apply { val s = removeAt(from); add(to.coerceIn(0, size), s) }
}
