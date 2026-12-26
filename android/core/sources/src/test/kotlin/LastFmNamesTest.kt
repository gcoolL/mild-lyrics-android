package lyrics.sources

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A song is scrobbled under the spelling most people's plays are on: the desktop's `test_lastfm_names.py`. */
class LastFmNamesTest {
    private fun ways(artist: String, track: String, home: Spelling? = null) =
        LastFmNames.spellings(artist, track, home).map { it.artist to it.track }

    @Test fun spellings() {
        assertEquals(listOf("YOASOBI" to "Monster"), ways("YOASOBI", "Monster"))
        assertEquals(listOf("femtanyl & ISSBROKIE" to "N!", "femtanyl, ISSBROKIE" to "N!", "femtanyl" to "N!"), ways("femtanyl & ISSBROKIE", "N!"))
        assertEquals("Earth, Wind & Fire" to "September", ways("Earth, Wind & Fire", "September").first())
        assertEquals(listOf("DryftiN" to "Overclocked (feat. Kasane Teto)", "DryftiN" to "Overclocked"), ways("DryftiN", "Overclocked (feat. Kasane Teto)"))
        // "(without ...)" and "(withheld)" are no guests.
        assertEquals(2, ways("A", "Song (without you)").size + ways("A", "Song (withheld)").size)
        assertEquals(listOf("YOASOBI" to "Monster", "YOASOBI" to "怪物"), ways("YOASOBI", "Monster", Spelling("YOASOBI", "怪物")))
        assertEquals(LastFmNames.MOST, ways("A & B", "T (feat. C)", Spelling("E & F", "U (feat. D)")).size)
    }

    @Test fun thePage() {
        val page = "<html>" + "x".repeat(30000) + "<abbr class=\"intabbr js-abbreviated-counter\" title=\"433,084\">433K</abbr>" +
            "<abbr class=\"intabbr js-abbreviated-counter\" title=\"5,523,227\">5.5M</abbr>" + "y".repeat(400000)
        val went = Collections.synchronizedList(mutableListOf<String>())
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.executor = Executors.newCachedThreadPool()
        srv.createContext("/") { x ->
            val at = x.requestURI.rawPath; went.add(at)
            val (code, body) = when {
                "gone" in at -> 404 to "no such page"
                "check" in at -> 200 to "<title>Client Challenge</title>"
                "down" in at -> 503 to ""
                else -> 200 to page
            }
            val out = java.io.ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(body.toByteArray()) } }.toByteArray()
            x.responseHeaders.add("Content-Encoding", "gzip")
            x.sendResponseHeaders(code, out.size.toLong())
            runCatching { x.responseBody.use { it.write(out) } }
        }
        srv.start()
        try {
            val base = "http://127.0.0.1:${srv.address.port}/music/"
            fun plays(a: String, t: String) = LastFmNames.plays(Spelling(a, t), base)
            assertEquals(5523227L, plays("YOASOBI", "怪物").count, "the scrobbles, not the listeners")
            assertEquals(0L, plays("A", "gone").count)
            for (t in listOf("check", "down")) plays("A", t).let { assertNull(it.count); assertTrue(it.refused) }
            plays("+44", "AC/DC")
            assertEquals("/music/%252B44/_/AC%2FDC", went.last())
        } finally { srv.stop(0) }
        LastFmNames.plays(Spelling("A", "B"), "http://127.0.0.1:1/").let { assertNull(it.count); assertTrue(!it.refused) }
    }

    private val duo = listOf(Spelling("A & B", "S"), Spelling("A, B", "S"), Spelling("A", "S"))
    private fun pick(vararg said: Pair<Int, Long?>): Spelling? {
        val by = said.toMap()
        return LastFmNames.mostPlayed(duo) { w -> duo.indexOf(w).let { Plays(if (it in by) by[it] else 0L) } }.best
    }

    @Test fun whichOne() {
        assertEquals(duo[2], pick(0 to 68613, 1 to 59540, 2 to 2074964))
        assertEquals(duo[0], pick(0 to 100, 2 to 150), "a small lead does not move it")
        assertEquals(duo[1], pick(1 to 715))
        assertEquals(duo[0], pick())
        assertNull(pick(0 to 5, 1 to null, 2 to 900), "one unanswered: not decided")
        assertEquals(Spelling("A", "S"), LastFmNames.mostPlayed(listOf(Spelling("A", "S"))) { error("asked") }.best)
    }

    /** A book over [plays], its clock and its file in hand. */
    private inner class Bench(val plays: Map<Spelling, Plays> = mapOf(duo[0] to Plays(10), duo[2] to Plays(5000))) {
        var file: String? = null
        var time = 1_700_000_000_000L
        var home = LastFmBook.Home(null)
        val asked = Collections.synchronizedList(mutableListOf<Spelling>())
        fun book() = LastFmBook({ file }, { file = it }, { home }, { asked.add(it); plays[it] ?: Plays(0) }, { time })
    }
    private val song = Track("S", "A & B", length = 200.0)

    @Test fun keptForAMonth() {
        val b = Bench()
        assertEquals(duo[2], b.book().of(song, true))
        assertEquals(3, b.asked.size)
        assertEquals(duo[2], b.book().of(song, false), "kept between runs, and used offline")
        assertEquals(3, b.asked.size)
        b.time += LastFmBook.KEEP_MS + 1
        assertEquals(duo[2], b.book().of(song, true))
        assertEquals(6, b.asked.size, "asked anew after that")
        b.book().forget()
        assertNull(b.file)
    }

    @Test fun nothingAskedWhereNothingMayBe() {
        val b = Bench()
        assertNull(b.book().of(song, false))
        assertNull(b.book().of(Track("S", ""), true))
        assertTrue(b.asked.isEmpty()); assertNull(b.file)
    }

    @Test fun leftAloneAfterARefusal() {
        for ((said, rest) in listOf(Plays(null, refused = true) to LastFmBook.REST_MS, Plays(null) to LastFmBook.NO_ANSWER_MS)) {
            val b = Bench(mapOf(duo[1] to said)); val book = b.book()
            assertNull(book.of(song, true)); assertNull(b.file, "not kept")
            val n = b.asked.size
            b.time += rest - 1; assertNull(book.of(Track("R", "A & B"), true)); assertEquals(n, b.asked.size)
            b.time += 2; book.of(Track("R", "A & B"), true); assertTrue(b.asked.size > n)
        }
    }

    @Test fun theNamesAtHome() {
        val native = Spelling("YOASOBI", "怪物")
        val b = Bench(mapOf(Spelling("YOASOBI", "Monster") to Plays(427844), native to Plays(5523227), Spelling("C", "Monster") to Plays(50)))
        b.home = LastFmBook.Home(native)
        assertEquals(native, b.book().of(Track("Monster", "YOASOBI"), true))
        val kept = b.file
        b.home = LastFmBook.Home(null, unasked = true)
        assertEquals(Spelling("C", "Monster"), b.book().of(Track("Monster", "C & D"), true))
        assertEquals(kept, b.file, "for that play only")
    }

    @Test fun onlySoManyKept() {
        val b = Bench(emptyMap()); val book = b.book()
        repeat(LastFmBook.KEPT + 5) { b.time += 1000; book.of(Track("S$it", "A"), true) }
        val rows = Json.parseToJsonElement(b.file!!).jsonObject
        assertEquals(LastFmBook.KEPT, rows.size)
        assertTrue("a\ns0" !in rows && "a\ns${LastFmBook.KEPT + 4}" in rows)
    }

    @Test fun theHomeStorefront() {
        fun row(name: String, by: String, ms: Int, isrc: String = "JPU902003749") = buildJsonObject {
            put("attributes", buildJsonObject { put("name", name); put("artistName", by); put("durationInMillis", ms); put("isrc", isrc) }) }
        val asked = mutableListOf<String>()
        val http = object : Http {
            override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
                asked.add(url)
                val rows = JsonArray(listOf(if ("/catalog/jp/" in url) row("怪物", "YOASOBI", 206000) else row("Monster", "YOASOBI", 206000)))
                return (if ("filter[isrc]" in url) buildJsonObject { put("data", rows) }
                    else buildJsonObject { put("results", buildJsonObject { put("songs", buildJsonObject { put("data", rows) }) }) }).toString().toByteArray()
            }
        }
        val store = MemoryStore().also { it.write("apple-token.json", "{\"token\":\"primed\",\"exp\":${System.currentTimeMillis() / 1000 + 86400}}") }
        assertEquals(Spelling("YOASOBI", "怪物"), nativeNames(Track("Monster", "YOASOBI", length = 206.0), http, store))
        asked.clear()
        assertNull(nativeNames(Track("怪物", "YOASOBI", length = 206.0), http, store), "at home already")
        assertTrue(asked.isEmpty())
    }

    /** The real pages, asked only when wanted: LASTFM_LIVE=1. */
    @Test fun live() {
        if (System.getenv("LASTFM_LIVE") != "1") return
        for (t in listOf(Track("Monster", "YOASOBI", length = 206.0), Track("September", "Earth, Wind & Fire", length = 215.0),
                         Track("See You Again (feat. Kali Uchis)", "Tyler, The Creator", length = 180.0), Track("Under Pressure", "Queen & David Bowie", length = 248.0))) {
            val walk = Walk(); val store = MemoryStore(); val t0 = System.nanoTime()
            val home = walk.asks("home") { nativeNames(t, OkHttp(walk), store) }
            val ways = LastFmNames.spellings(t.artist, t.title, home); val t1 = System.nanoTime()
            val said = ways.map { LastFmNames.plays(it) }; val t2 = System.nanoTime()
            val best = LastFmNames.mostPlayed(ways)
            println("LIVE ${t.artist} / ${t.title}: home=$home ${walk.faultsNow()} -> ${best.best}; " +
                "names ${(t1 - t0) / 1_000_000} ms, pages at once ${(System.nanoTime() - t2) / 1_000_000} ms")
            for ((w, p) in ways.zip(said)) println("LIVE    ${p.count} refused=${p.refused}  $w")
        }
    }
}
