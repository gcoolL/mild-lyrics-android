package lyrics.player

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/** Kept songs and downloads: what the desktop calls them (`tools/dump_downloads.py`), and what plays offline. */
class HeardStoreTest {
    private val gold = File("src/test/resources/goldens/downloads.json").takeIf { it.isFile }?.let { JSONObject(it.readText()) }
    private fun rows(k: String) = gold!!.getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONArray(it) } }

    @Test
    fun namesFilesAsTheDesktop() {
        if (gold == null) return println("  -- no downloads.json; run python3 tools/dump_downloads.py")
        for (r in rows("clean")) assertEquals(r.getString(1), Filing.cleanName(r.getString(0)))
        for (r in rows("place")) assertEquals(r.getString(3), Filing.place(r.getString(0), r.getString(1), r.getString(2)).let { it.first + "/" + it.second })
        for (r in rows("own")) assertEquals(r.getString(2), Filing.ownTitle(r.getString(0), r.getString(1)), "${r.getString(0)} / ${r.getString(1)}")
        for (r in rows("plain")) assertEquals(r.getString(1), Filing.plain(r.getString(0)))
        for (r in rows("caps")) assertEquals(r.getLong(1), HeardStore.capOf(r.getString(0)))
        for (r in rows("names")) {
            val want = r.getJSONArray(2).let { a: JSONArray -> (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } } }.toSet()
            assertEquals(want, namesOf(r.getString(0), r.getString(1)))
        }
    }

    @Test
    fun knowsAnUpload() {
        assertEquals("dQw4w9WgXcQ", HeardStore.idOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("", HeardStore.idOf("find:Song\u0001Someone"))
        assertEquals("", HeardStore.idOf("http://192.168.1.4:8000/a.flac"))
        val a = HeardStore.idOf("https://soundcloud.com/someone/a-song")
        assertTrue(a.startsWith("u_") && a.length == 14 && a != HeardStore.idOf("https://soundcloud.com/someone/another"))
        assertTrue(sameCut("Papercut", "Papercut (feat. X)"))
        assertFalse(sameCut("Papercut", "Papercut - Live at BBC1"))
    }

    @Test
    fun remembersASong() {
        val s = HeardSong("dQw4w9WgXcQ", "dQw4w9WgXcQ/251-3300000", "Title 夜", "A, B", "Album", "https://a/b.jpg", 212.4, 5L, "https://kept.googlevideo.com/?mime=audio%2Fwebm",
                          "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertEquals(s, HeardSong.of(JSONObject(s.json().toString())))
    }

    @Test
    fun gathersAlbumsAsTheDesktop() {
        if (gold == null) return
        val art = HashMap<Track, String>()
        val songs = rows("here").map { r ->
            Track(r.getLong(0).let { if (it == 0L) -r.getString(1).hashCode().toLong().and(0xffff) - 1 else it }, "", r.getString(1), r.getString(2), r.getString(3), 0, 100.0, 0,
                  r.getInt(4), path = r.getString(5)).also { art[it] = r.getString(6) }
        }
        val want = rows("albums").map { Triple(it.getString(0), it.getString(1), it.getJSONArray(2).let { a -> (0 until a.length()).map(a::getString) }) }
        assertEquals(want, albumsHere(songs) { art[it].orEmpty() }.map { Triple(it.title, it.by, it.songs.map { t -> t.title }) })
    }

    @Test
    fun findsCopiesAsTheDesktop() {
        if (gold == null) return
        val songs = rows("copies").mapIndexed { i, r -> Track(i.toLong(), "", r.getString(0), r.getString(1), "", 0, r.getInt(2) / 1000.0, 0, 0, path = "/m/$i") }
        val want = rows("twice").map { a -> (0 until a.length()).map { a.getLong(it) } }
        assertEquals(want, Twice.of(songs).map { g -> g.map { it.id } })
    }

    private fun song(id: Long, title: String, artist: String) = Track(id, "content://$id", title, artist, "", 0, 200.0, 0, 0)

    @Test
    fun picksOfflineAsTheDesktop() {
        val here = (1L..9L).map { song(it, "Mine $it", "Same") } + (10L..12L).map { song(it, "Near $it", "Other $it") } +
            (13L..16L).map { song(it, "Far $it", "Far $it") } + song(17, "Nobody", "<unknown>") + song(18, "Playing", "Same")
        val genre = { id: Long -> if (id in 10..12) "Rock" else "Pop" }
        val got = pickHere(song(18, "Playing", "Same, Guest"), here, "Rock", genre, { (it.id == 15L).compareTo(false) * 9 }, hashSetOf("playing"), 40)
        assertEquals(List(5) { "Same" }, got.take(5).map { it.artist })
        assertEquals(setOf(10L, 11L, 12L), got.subList(5, 8).map { it.id }.toSet())
        assertEquals(15L, got[8].id)                                        // the most played of the rest
        assertEquals(List(4) { "Same" }, got.takeLast(4).map { it.artist }) // and what was left of the artist
        assertEquals(16, got.map { it.id }.toSet().size)
        assertEquals(3, pickHere(song(18, "Playing", "Same"), here, "", genre, { 0 }, hashSetOf("playing"), 3).size)
    }
}
