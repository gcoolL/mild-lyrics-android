package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.*

/** The catalogue's rules on made-up rows: search order, namesakes, compilations. */
class ShopTest {
    private fun song(id: Long, title: String, by: Long, artist: String, album: String = "A$id", albumId: Long = id * 10, isrc: String = "") =
        DzSong(id, title, by, artist, album, albumId, "", 200.0, isrc)
    private fun artist(id: Long, name: String, fans: Int) = DzArtist(id, name, "", fans)
    private fun album(id: Long, title: String, by: Long, artist: String, date: String = "2020-01-01") = DzAlbum(id, title, artist, by, date, "", "album")

    @Test fun applesOrderLeavesOutTheLookalike() {
        val got = AppleFound(listOf(AppleHit("1", "songs", "Half Blood", "slayr", "Half Blood", ms = 200_000.0)),
                             listOf(AppleHit("9", "artists", "slayr")), emptyList(), listOf(AppleHit("9", "artists", "slayr")))
        val (faces, sets) = inApplesOrder("slayr", got, listOf(song(1, "Half Blood", 5, "slayr")),
            listOf(artist(7, "Slayyyter", 90_000), artist(5, "slayr", 4_000)),
            listOf(album(70, "Troubled Paradise", 7, "Slayyyter"), album(50, "Half Blood", 5, "slayr")), { null }, { null })!!
        assertEquals(listOf("slayr"), faces.map { it.name })
        assertEquals(listOf("Half Blood"), sets.map { it.title })
    }

    @Test fun deezersOwnOrderDropsTheLookalikeToo() {
        val (faces, sets) = thoseMeant("slayr", (1L..4L).map { song(it, "S$it", 5, "slayr") },
            listOf(artist(7, "Slayyyter", 90_000), artist(5, "slayr", 4_000)),
            listOf(album(70, "Troubled Paradise", 7, "Slayyyter"), album(50, "Half Blood", 5, "slayr")))
        assertEquals(listOf("slayr"), faces.map { it.name })
        assertEquals(listOf("Half Blood"), sets.map { it.title })
    }

    @Test fun aTypedLineFindsItsSong() {
        val got = appleFound(Json.parseToJsonElement("""{"results":{"songs":{"data":[
            {"id":"1","type":"songs","attributes":{"name":"Bohemian Rhapsody","artistName":"Queen","albumName":"X - Single"},
             "meta":{"snippets":[{"kind":"lyric","text":"Is this the real life?"}]}},
            {"id":"2","type":"songs","attributes":{"name":"Real Life","artistName":"B","albumName":"Y"}}]}}}""").jsonObject)
        val one = linesOf("is this the real life", got).single()
        assertEquals("Bohemian Rhapsody" to "X", one.title to one.album)
        assertTrue(one.sure)
        assertFalse(linesOf("real life", got).single().sure)
    }

    @Test fun aNamesakesReleaseComesOff() {
        val day = java.time.LocalDate.parse("2020-01-01")
        val rows = listOf(album(1, "Mine", 3, "Jades"), album(2, "Theirs", 3, "Jades"), album(3, "Same Name", 3, "Jades"))
        val lists = mapOf("a" to listOf("mine" to day, "samename" to day), "b" to listOf("theirs" to day, "samename" to day))
        val split = apart(rows, emptyList(), listOf("Mine"), lists) { it.map { emptySet() } }
        assertEquals("a", split.who)
        assertEquals(setOf(2L), split.others)
        // Nobody of that name known by what is heard: nothing is taken off.
        assertEquals(emptySet(), apart(rows, emptyList(), listOf("Unknown"), lists) { it.map { emptySet() } }.others)
    }

    private fun row(album: String, by: String, set: Boolean, date: String = "2010-01-01", name: String = "Song", ms: Int = 200_000) = buildJsonObject {
        put("name", name); put("artistName", "Band"); put("albumName", album); put("durationInMillis", ms); put("isrc", "X1")
        put("_compilation", set); put("_album_artist", by); put("_album_date", date)
        putJsonObject("artwork") { put("url", "https://a/$album/{w}x{h}.jpg") }
    }
    private val asked = Track("Song", "Band", "", 200.0)

    @Test fun theSongsOwnAlbumBeatsACompilation() {
        val h = homeOf(listOf(listOf(row("Party Hits", "Various Artists", true), row("Debut", "Band", false))), asked) { emptyList() }!!
        assertEquals("Debut", h.album)
        assertTrue(h.isSet("Party Hits (Deluxe)"))
        assertFalse(h.isSet("Debut"))
    }

    @Test fun greatestHitsAndSoundtracksAreNoStrangersSets() {
        val h = homeOf(listOf(listOf(row("Greatest Hits", "Band", true), row("Film (Original Motion Picture Soundtrack)", "Various Artists", true))), asked) { emptyList() }!!
        assertEquals(emptyList(), h.sets)
    }

    @Test fun onlyOnSetsHasNoHome() {
        val h = homeOf(listOf(listOf(row("Party Hits", "Various Artists", true))), asked) { emptyList() }!!
        assertEquals("", h.album)
        assertTrue(h.isSet("Party Hits"))
    }
}
