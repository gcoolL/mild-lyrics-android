package lyrics.player

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.json.JSONArray
import org.json.JSONObject

/** Smart playlists against the desktop's own answers (`tools/dump_smart.py`). */
class SmartTest {
    private fun JSONArray.each() = (0 until length()).map { getJSONObject(it) }
    private fun song(o: JSONObject) = ListSong(o.getString("name"), o.getString("sub"), o.optString("album"), o.optDouble("ms", 0.0) / 1000)
    private fun said(e: SmartSong) = listOf(e.song.title, e.song.artist, e.plays, e.recent, e.skips, e.liked, e.here)
    private fun rows(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONArray(i).let { r -> (0 until r.length()).map(r::get) } }

    @Test
    fun fillsAsTheDesktop() {
        val f = File("src/test/resources/goldens/smart.json")
        if (!f.isFile) return println("  -- no smart.json; run python3 tools/dump_smart.py")
        val o = JSONObject(f.readText())
        val now = (o.getDouble("now") * 1000).toLong()
        val log = o.getJSONArray("log").each()
        fun rowsOf(skip: Boolean) = log.filter { it.optBoolean("skip") == skip }.map { song(it) to (it.getDouble("t") * 1000).toLong() }
        val songs = Smart.pool(rowsOf(false), rowsOf(true), o.getJSONArray("liked").each().map(::song), emptyList(), o.getJSONArray("here").each().map(::song), now)
        assertEquals(rows(o.getJSONArray("pool")).toSet(), songs.map(::said).toSet())
        val cat = o.getJSONArray("cat").let { a -> (0 until a.length()).map { a.getJSONArray(it).each().map(::song) } }
        val kinds = listOf("syllable", "static", "line", "none", null)
        val kind = { s: ListSong -> kinds[(s.title + s.artist).length % 5] }
        for (c in o.getJSONArray("cases").each()) {
            val r = Smart.rules(c.getJSONObject("rules"))
            val at = c.getJSONObject("rules").toString()
            assertEquals(c.getString("said"), Smart.said(r).replace("on this phone", "on this computer").replace("On this phone", "On this computer"), at)
            assertEquals(r, Smart.rules(Smart.json(r)), at)
            val new = if (r.fresh) Smart.fresh(songs, r, cat, Smart.pick(songs, r.copy(limit = 0), now, kindOf = kind), now, kind) else emptyList()
            assertEquals(rows(c.getJSONArray("new")).toSet(), new.map(::said).toSet(), at)
            val got = Smart.pick(songs, r, now, kindOf = kind, new = new)
            assertEquals(rows(c.getJSONArray("got")), got.map(::said), at)
        }
    }

    @Test
    fun shufflesOnceADay() {
        val songs = (1..40).map { SmartSong(ListSong("S$it", "A")) }
        val r = SmartRules(order = "random")
        fun got(at: Long, seed: String = "a") = Smart.pick(songs, r, at, seed).map { it.song.title }
        val noon = 1_800_000_000_000L
        assertEquals(got(noon), got(noon + 60_000))
        assert(got(noon) != got(noon + 86_400_000L) && got(noon) != got(noon, "b"))
    }
}
