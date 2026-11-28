package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.lineStart
import lyrics.document.parseLrc
import lyrics.document.payload
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The desktop's tests/test_yt_captions.py, on its fixtures (real captions of three videos, fetched 2026-10-22). */
class YtCaptionsTest {
    private val dir = File("src/test/resources/yt_captions")
    /** The captions are real videos' and not in git: without them these skip, as [Goldens] does. */
    private fun skip(): Boolean {
        if (File(dir, "shape.auto.json3").isFile) return false
        println("  -- no src/test/resources/yt_captions (real captions, kept out of git); skipped")
        return true
    }
    private fun j(name: String) = Json.parseToJsonElement(File(dir, name).readText()).jsonObject
    private fun lrc(name: String) = parseLrc(File(dir, name).readText())!!
    private fun shifts(doc: JsonObject, caps: YtCaptions.Caps) =
        YtCaptions.stretches(doc, caps).map { Math.round(it.shift * 10) / 10.0 }
    private fun first(doc: JsonObject) = lineStart(items(payload(doc))[0])!!

    @Test fun superhero() {
        if (skip()) return
        val hero = j("superhero.doc.json")
        val caps = YtCaptions.Caps(lines = YtCaptions.lines(j("superhero.uploaded.json3")))
        assertEquals(listOf(40.9), shifts(hero, caps))
        val out = YtCaptions.retime(hero, caps)!!
        assertEquals(42.44, Math.round(first(out) * 100) / 100.0)
        val a = items(payload(out))[5]["Lead"]!!.jsonObject["Syllables"]!!.jsonArray
        val b = items(payload(hero))[5]["Lead"]!!.jsonObject["Syllables"]!!.jsonArray
        assertEquals(listOf(40.9, 40.9, 40.9), (0..2).map {
            Math.round((a[it].jsonObject["StartTime"]!!.jsonPrimitive.double - b[it].jsonObject["StartTime"]!!.jsonPrimitive.double) * 100) / 100.0 })
    }

    @Test fun shapeOfYou() {
        if (skip()) return
        val caps = YtCaptions.Caps(YtCaptions.words(j("shape.auto.json3")), YtCaptions.lines(j("shape.uploaded.json3")))
        assertEquals(listOf(6.3, 7.4), shifts(lrc("shape.lrc"), caps))
    }

    @Test fun dreamflasher() {
        if (skip()) return
        val caps = YtCaptions.Caps(words = YtCaptions.words(j("dream.auto.json3")))
        assertEquals(listOf(2.2), shifts(lrc("dream.lrc"), caps))
    }

    @Test fun noiseIsNoWords() {
        val got = YtCaptions.words(Json.parseToJsonElement("""{"events": [{"tStartMs": 0, "segs": [{"utf8": "[Music]"}]},
            {"tStartMs": 2000, "segs": [{"utf8": ">> ♪ hello"}, {"utf8": " there", "tOffsetMs": 500}]}]}""").jsonObject)
        assertEquals(listOf(2.0 to "hello", 2.5 to "there"), got)
    }

    private val chorus = "please god save me im so turnt right now"
    private val texts = listOf("verse one goes like this tonight", chorus, "verse two is not the same at all", chorus,
                               "a bridge with other words in it", chorus)
    private val doc = buildJsonObject {
        put("Type", "Line")
        putJsonArray("Content") { texts.forEachIndexed { k, t -> addJsonObject {
            put("Text", t); put("StartTime", 10.0 + 20 * k); put("EndTime", 15.0 + 20 * k) } } }
    }
    private val heard = texts.flatMapIndexed { k, t -> if (k == 1) emptyList()
        else t.split(" ").mapIndexed { n, w -> (10.0 + 20 * k + 0.4 * n) to w } }

    @Test fun missedChorus() {
        assertNull(YtCaptions.retime(doc, YtCaptions.Caps(words = heard)))
        val out = YtCaptions.retime(doc, YtCaptions.Caps(words = heard.map { (t, w) -> (t + 30.0) to w }))!!
        assertEquals(List(6) { 30.0 }, items(out).zip(items(doc)).map { (a, b) -> Math.round((lineStart(a)!! - lineStart(b)!!) * 10) / 10.0 })
    }

    @Test fun leftAlone() {
        val subs = texts.mapIndexed { k, t -> Triple(10.0 + 20 * k - 0.2, 15.0 + 20 * k, YtCaptions.tokens(t).joinToString(" ")) }
        assertNull(YtCaptions.retime(doc, YtCaptions.Caps(lines = subs)))
        assertNull(YtCaptions.retime(doc, YtCaptions.Caps()))
        val static = buildJsonObject { put("Type", "Static"); putJsonArray("Lines") { texts.forEach { addJsonObject { put("Text", it) } } } }
        assertNull(YtCaptions.retime(static, YtCaptions.Caps(words = heard.map { (t, w) -> (t + 30.0) to w })))
    }

    @Test fun tokens() = assertEquals(listOf("drinking", "dope", "im", "on", "it"), YtCaptions.tokens("Drinkin' dope, I'm on it"))

    @Test fun cuesToShow() {
        if (skip()) return
        val up = YtCaptions.cues(File(dir, "shape.uploaded.json3").readText())
        val auto = YtCaptions.cues(File(dir, "shape.auto.json3").readText())
        println("uploaded ${up.size}: ${up.take(3)}")
        println("auto ${auto.size}: ${auto.take(2)}")
        kotlin.test.assertTrue(up.size > 20 && up.all { it.words.isEmpty() && it.text.isNotBlank() })
        kotlin.test.assertTrue(auto.size > 20 && auto.any { it.words.size > 2 })
        // Start times only: no word, the last of a caption included, is lit over more than 0.8 s.
        kotlin.test.assertTrue(auto.all { c -> c.words.all { it.second - it.first <= 0.8 + 1e-9 } })
        val club = auto.first { it.text.startsWith("The club") }.words.last()
        println("last word: $club")
        kotlin.test.assertTrue(club.second - club.first <= 0.6 + 1e-9)
        kotlin.test.assertTrue(auto.zipWithNext().all { (a, b) -> a.end <= b.start + 1e-9 || a.words.isEmpty() })
    }
}
