import lyrics.player.AutoLists
import lyrics.player.AutoSources
import lyrics.player.Autoplay
import lyrics.player.Autoplay.Cand
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLDecoder
import kotlin.test.*

/** Autoplay's lists against the desktop's, both reading the same recorded answers (tools/dump_autoplay.py). */
class AutoListsTest {
    companion object {
        private val gold: JSONObject? by lazy {
            File("src/test/resources/goldens/autoplay.json").takeIf { it.isFile }?.let { JSONObject(it.readText()) }
                .also { if (it == null) println("  -- no autoplay.json; run `python3 android/tools/dump_autoplay.py`") }
        }
    }

    private fun JSONObject.said() = keys().asSequence().toList()
    private fun JSONArray.all(): List<Any?> = (0 until length()).map { opt(it) }

    /** What a request asks, whatever order and escapes it is written in. */
    private fun keyOf(url: String, body: String?): String {
        val u = URI(url)
        if (body != null) return u.path + " " + JSONObject(body).let { b ->
            listOf("browseId", "params", "query", "videoId").filter { b.has(it) }.joinToString("|") { it + "=" + b.getString(it) } }
        return u.path + " " + u.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }
            .map { p -> URLDecoder.decode(p, "UTF-8") }.sorted().joinToString("|")
    }
    private fun keyOf(kept: String): String {
        val path = kept.substringBefore(' '); val rest = kept.substringAfter(' ')
        if (rest.startsWith("{")) return path + " " + JSONObject(rest).let { b -> b.said().sorted().joinToString("|") { it + "=" + b.getString(it) } }
        return path + " " + JSONArray(rest).all().map { (it as JSONArray).let { p -> p.getString(0) + "=" + p.getString(1) } }.sorted().joinToString("|")
    }

    @Test fun theSameRunsFromTheSameAnswers() {
        val g = gold ?: return
        val rec = g.getJSONObject("rec").let { r -> r.said().associate { keyOf(it) to r.getString(it) } }
        val was = AutoSources.web
        AutoSources.web = { url, body -> rec[keyOf(url, body)] ?: throw java.io.IOException("not recorded: " + keyOf(url, body)) }
        try {
            val off = mutableListOf<String>()
            for (r in g.getJSONArray("runs").all().map { it as JSONObject }) {
                AutoSources.forget()
                val s = r.getJSONObject("seed")
                val lists = AutoLists(listOf(AutoLists.Seed(s.getString("title"), s.getString("artist"), s.getString("album"), s.getString("yt"))),
                                      emptyMap(), null)
                val got = lists.gather().map { "${Autoplay.titleOf(it.title)}|${Autoplay.artistOf(it.artist)} @${it.src} x${it.lists}" to it.fused!! }
                val want = r.getJSONArray("songs").all().map { it as JSONArray }
                    .associate { "${it.getString(0)}|${it.getString(1)} @${it.getString(2)} x${it.getInt(3)}" to it.getDouble(4) }
                val junk = r.getJSONArray("junk").all().map { it as String }
                if (lists.junk != junk) off += "${s.getString("title")}: junk ${lists.junk}, wanted $junk"
                val mine = got.toMap()
                val scores = mine.filter { (k, v) -> want[k].let { it == null || Math.abs(it - v) > 2e-6 } }
                if (scores.isNotEmpty() || mine.size != want.size) off += "${s.getString("title")}: ${got.size} songs of ${want.size}; lists ${lists.said}\n" +
                    "   only here  ${scores.entries.take(4)}\n   only there ${(want - mine.keys).entries.take(4)}"
                assertEquals(got.map { it.second }.sortedDescending(), got.map { it.second }, "best first")
            }
            assertTrue(off.isEmpty(), off.joinToString("\n"))
        } finally { AutoSources.web = was; AutoSources.forget() }
    }

    @Test fun whatASongBelongsTo() {
        val g = gold ?: return
        val off = g.getJSONArray("themes").all().map { it as JSONArray }.mapNotNull { r ->
            val want = r.optJSONArray(2)?.let { Autoplay.Theme(it.getString(0), it.getString(1)) }
            val got = Autoplay.themeOf(r.getString(0), r.getString(1))
            if (got == want) null else "${r.getString(0)} / ${r.getString(1)}: $got, wanted $want"
        } + g.getJSONArray("scripts").all().map { it as JSONArray }.mapNotNull { r ->
            val got = Autoplay.script(r.getString(0), r.getString(1))
            if (got == r.getString(2)) null else "${r.getString(0)}: $got, wanted ${r.getString(2)}"
        }
        assertTrue(off.isEmpty(), off.joinToString("\n"))
        println("  ${g.getJSONArray("themes").length()} titles")
    }

    @Test fun aFanUploadsFillerIsJunkAndOtherUploadsAreNot() {
        val songs = List(20) { Cand("S$it", "A$it") }
        assertTrue(Autoplay.junk(Autoplay.Radio(songs, "UGC", ugc = 0), "#SpongebobChaseFreestyle"))
        assertFalse(Autoplay.junk(Autoplay.Radio(songs, "UGC", ugc = 26), "Don't Mine at Night"))
        assertTrue(Autoplay.junk(Autoplay.Radio(songs, "ATV", kids = 2), "Can't Stop"))
        assertFalse(Autoplay.junk(Autoplay.Radio(songs, "ATV", kids = 9), "Baby Shark", "Pinkfong"))
        assertFalse(Autoplay.junk(null))
    }

    @Test fun likesNeedBackingAndTheThemeIsLifted() {
        fun lists(vararg l: List<Cand>) = Autoplay.fuse(l.toList(), l.map { 1.0 }, l.indices.map { "yt:$it" })
        val far = (1..20).map { Cand("Song $it", "Artist $it") }
        val one = lists(far)
        fun top(c: List<Cand>, backed: Boolean, liked: Set<String> = emptySet(), theme: String = "") = Autoplay.pick(c, 1, "x", emptySet(),
            emptySet(), emptySet(), liked, emptyMap(), rnd = kotlin.random.Random(1), backed = backed, theme = theme).first().title
        assertNotEquals("Song 12", top(one, backed = true, liked = setOf("song 12|artist 12")))
        val named = lists(far + Cand("Flip", "K", album = "Rocket League x Monstercat"))
        assertEquals("Flip", top(named, backed = true, theme = "Rocket League"))
        val other = lists(listOf(Cand("봄날", "BTS"), Cand("Plain", "B")))
        assertEquals(listOf("Plain"), Autoplay.pick(other, 5, "", emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(),
            scripts = Autoplay.alphabets("Blinding Lights", "The Weeknd")).map { it.title })
    }
}
