package lyrics.player

/** An album as far as it is on this phone: files, downloads and songs kept once heard together. */
class HereAlbum(val title: String, val by: String, val songs: List<Track>)

/** The first artist a song credits, as compared. */
private fun leadOf(t: Track) = Filing.plain(t.artist.substringBefore(","))

/** The most often said of [all], the first of them where two are. */
private fun mostSaid(all: List<String>): String = all.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()

/**
 * Songs under one album name, split into the albums they are (two artists can each have a "Human"),
 * each in its order and each song once. The same folder or cover makes one album of several artists'
 * songs. The desktop's `offline_songs._one_album`.
 */
internal fun oneAlbum(songs: List<Track>, artOf: (Track) -> String): List<List<Track>> {
    var groups = listOf<Pair<Set<String>, List<Track>>>()
    for (t in songs) {
        val marks = setOfNotNull("by " + leadOf(t), if (t.path.isNotEmpty()) "in " + t.path.substringBeforeLast('/')
                                 else artOf(t).takeIf { it.isNotEmpty() }?.let { "art $it" })
        val (same, rest) = groups.partition { g -> g.first.any { it in marks } }
        groups = rest + (same.fold(marks) { a, g -> a + g.first } to same.flatMap { it.second } + t)
    }
    return groups.map { (_, got) ->
        // Its track number, else when its file was saved: downloads carry no number, and are saved in the album's order.
        got.sortedWith(compareBy<Track>({ if (it.trackNo > 0) it.place else 99999 }, { it.path.isEmpty() }, { if (it.id > 0) it.id else 0 }, { it.title.lowercase() }))
            .distinctBy { it.title.trim().lowercase() }
    }
}

/** The albums with songs on this phone, the most songs first: the desktop's `_albums_here`. */
fun albumsHere(songs: List<Track>, artOf: (Track) -> String): List<HereAlbum> =
    songs.groupBy { Filing.plain(it.album) }.filterKeys { it.isNotEmpty() }.flatMap { (k, all) ->
        oneAlbum(all, artOf).mapNotNull { group ->
            // A single is its song, not an album.
            if (group.size == 1 && Filing.plain(group[0].title) == k) null
            else HereAlbum(mostSaid(group.map { it.album }), if (group.map(::leadOf).distinct().size == 1)
                mostSaid(group.map { it.artist.substringBefore(",").trim() }) else "Various artists", group)
        }
    }.sortedWith(compareBy({ -it.songs.size }, { it.title.lowercase() }))

/** The artists of the songs on this phone, the most songs first. */
fun artistsHere(songs: List<Track>, most: Int = 40): List<Pair<String, List<Track>>> =
    songs.filter { it.artist.isNotBlank() && it.artist != "<unknown>" }.groupBy(::leadOf).filterKeys { it.isNotEmpty() }.values
        .sortedByDescending { it.size }.take(most).map { it[0].artist.substringBefore(",").trim() to it }
