import lyrics.player.Track
import lyrics.player.artistNames
import lyrics.player.artistsOf
import lyrics.player.songsBy
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryTest {
    private fun t(id: Long, artist: String) = Track(id, "content://$id", "Song $id", artist, "Album", 1, 200.0, 2020, id.toInt())

    @Test fun namesSplitEveryCredit() {
        assertEquals(listOf("Daft Punk"), artistNames("Daft Punk"))
        assertEquals(listOf("The Weeknd", "Daft Punk"), artistNames("The Weeknd feat. Daft Punk"))
        assertEquals(listOf("A", "B", "C"), artistNames("A, B & C"))
        assertEquals(listOf("A", "B"), artistNames("A ft B"))
        assertEquals(listOf("A", "B"), artistNames("A x B"))
        assertEquals(listOf("A", "B"), artistNames("A With B"))
        assertEquals(listOf("A"), artistNames("A, a"))
        assertEquals(listOf("Unknown artist"), artistNames(""))
        assertEquals(listOf("Unknown artist"), artistNames("  "))
    }

    @Test fun aSongCountsUnderEveryArtistItNames() {
        val tracks = listOf(t(1, "A"), t(2, "A feat. B"), t(3, "a, B"), t(4, "C"), t(5, ""))
        val got = artistsOf(tracks).associate { it.first to it.second.map { s -> s.id } }
        assertEquals(mapOf("A" to listOf(1L, 2L, 3L), "B" to listOf(2L, 3L), "C" to listOf(4L), "Unknown artist" to listOf(5L)), got)
        assertEquals(listOf("A", "B", "C", "Unknown artist"), artistsOf(tracks).map { it.first })
    }

    @Test fun songsByMatchesLeadAndFeatured() {
        val tracks = listOf(t(1, "A"), t(2, "B feat. A"), t(3, "AB"), t(4, "C"))
        assertEquals(listOf(1L, 2L), songsBy(tracks, "a").map { it.id })
    }
}
