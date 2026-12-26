package lyrics.syllables

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The playback model, against the desktop's own answers.
 *
 * Two halves: the rows themselves -- text, syllables, readings, which order
 * they are drawn in -- and what `activeIndices` and `focusIndex` say at a
 * spread of moments across each song, including a tick either side of every
 * line's start, end and last sung word, which is where an off-by-one lives.
 */
class TimelineTest {

    private fun rows(): JsonArray? {
        val f = File("src/test/resources/goldens/timeline.json")
        if (!f.isFile) {
            println("  -- no timeline.json; run `python3 android/tools/dump_goldens.py`")
            return null
        }
        return Json.parseToJsonElement(f.readText()).jsonArray
    }

    private fun num(e: JsonElement?): Double? =
        (e as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.doubleOrNull

    private fun pieces(e: JsonElement?): List<Piece> =
        (e as? JsonArray).orEmpty().map {
            val a = it.jsonArray
            Piece(a[0].jsonPrimitive.double, a[1].jsonPrimitive.double,
                  a[2].jsonPrimitive.content, a[3].jsonPrimitive.boolean)
        }

    /** How many pieces matched, where the words are the dictionary's to pick. */
    private var agreed = 0
    private var counted = 0

    /**
     * Compare a run of pieces.
     *
     * [byDictionary] is set for a romanisation of Japanese or Chinese, where
     * the desktop reads with pykakasi or pypinyin and the APK reads with
     * Kuromoji or the exported pinyin table. The TIMINGS there are still the
     * document's and are held to the letter; the words are not, and are
     * measured instead -- neither engine is authoritative and, on the six
     * lines that disagree here, Kuromoji is right on five of them.
     */
    private fun same(want: List<Piece>, got: List<Piece>, at: String,
                     faults: MutableList<String>, byDictionary: Boolean = false) {
        if (want.size != got.size) {
            if (byDictionary) { counted += maxOf(want.size, got.size); return }
            faults.add("$at: ${got.size} piece(s), wanted ${want.size}")
            return
        }
        for (i in want.indices) {
            val w = want[i]
            val g = got[i]
            if (Math.abs(w.start - g.start) > 1e-9 || Math.abs(w.end - g.end) > 1e-9) {
                faults.add("$at[$i]: timed ${g.start}..${g.end}, wanted ${w.start}..${w.end}")
                return
            }
            if (byDictionary) {
                counted++
                if (w.text == g.text && w.part == g.part) agreed++
                continue
            }
            if (w.text != g.text || w.part != g.part) {
                faults.add("$at[$i]: wanted $w, got $g")
                return
            }
        }
    }

    @Test
    fun buildsTheSameRowsTheDesktopDoes() {
        val rows = rows() ?: return
        val faults = mutableListOf<String>()
        var lines = 0
        var romanised = 0
        var onlyHere = 0
        for (r in rows) {
            val o = r.jsonObject
            val file = o["file"]!!.jsonPrimitive.content
            val doc = o["doc"]!!.jsonObject
            // Japanese and Chinese each need a package on the desktop and are
            // bundled in the APK. A reading the desktop declined for want of
            // one is not a reading this is wrong to produce, so those rows are
            // held to "reads it at all" instead of "reads it identically".
            val readers = o["readers"]!!.jsonObject
            val japanese = doc.toString().let { KANA_RE.containsMatchIn(it) }
            val want = o["timeline"]!!.jsonArray
            val got = timeline(doc)
            if (got.size != want.size) {
                faults.add("$file: ${got.size} row(s), wanted ${want.size}")
                continue
            }
            for (i in want.indices) {
                val w = want[i].jsonObject
                val g = got[i]
                val where = "$file[$i]"
                lines++
                if (w["syls_roman"]!!.jsonArray.isNotEmpty()) romanised++
                fun bad(what: String, a: Any?, b: Any?) {
                    faults.add("$where $what: wanted $a, got $b")
                }
                val wants = scriptWanted(g.text, japanese)
                // Japanese and Chinese are read from a dictionary, and the two
                // sides carry different ones. Korean is rules alone, so it is
                // held to the letter like everything else.
                val byDict = wants == "ja" || wants == "zh"
                val theirs = wants.isEmpty() ||
                    (readers[wants] as? JsonPrimitive)?.booleanOrNull != false
                if (!theirs) {
                    // The desktop could not read this one. Check the port did.
                    onlyHere++
                    if (g.textRoman.isEmpty() && g.sylsRoman.isEmpty())
                        faults.add("$where: nothing here reads $wants either")
                    continue
                }
                if (num(w["start"]) != g.start) bad("start", num(w["start"]), g.start)
                else if (num(w["end"]) != g.end) bad("end", num(w["end"]), g.end)
                else if (num(w["sung"]) != g.sung) bad("sung", num(w["sung"]), g.sung)
                else if (w["text"]!!.jsonPrimitive.content != g.text)
                    bad("text", w["text"]!!.jsonPrimitive.content, g.text)
                else if (!byDict &&
                         w["text_roman"]!!.jsonPrimitive.content != g.textRoman)
                    bad("text_roman", w["text_roman"]!!.jsonPrimitive.content, g.textRoman)
                else if (w["background"]!!.jsonPrimitive.boolean != g.background)
                    bad("background", w["background"], g.background)
                else if (w["opposite"]!!.jsonPrimitive.boolean != g.opposite)
                    bad("opposite", w["opposite"], g.opposite)
                else if (w["group"]!!.jsonPrimitive.int != g.group)
                    bad("group", w["group"], g.group)
                else {
                    // The line's own syllables are the document's, always.
                    same(pieces(w["syls"]), g.syls, "$where syls", faults)
                    same(pieces(w["syls_roman"]), g.sylsRoman, "$where syls_roman",
                         faults, byDictionary = byDict)
                }
                if (faults.size > 8) break
            }
            if (faults.size > 8) break
        }
        println("  timeline: ${rows.size} document(s), $lines row(s), " +
            "$romanised with a reading, $onlyHere the desktop had no reader for, " +
            "${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        if (counted > 0)
            println("    readings from a dictionary: $agreed of $counted agree " +
                "(${agreed * 100 / counted}%) -- see the note on `same`")
        assertEquals(0, faults.size, "the timeline disagrees with the desktop")
        assertTrue(romanised > 0, "not one line carried a romanisation")
        // The desktop had no Chinese reader once, and has one now: only where it says it read none is the phone on its own.
        if (rows.any { r -> r.jsonObject["readers"]!!.jsonObject.values.any { (it as? JsonPrimitive)?.booleanOrNull == false } })
            assertTrue(onlyHere > 0, "the Chinese document was not read here either")
        // A drift alarm, not a quality bar. 71% is what the two engines agree
        // at on THIS measure today -- which counts the word-grouping flag as
        // well as the letters, and so reads lower than the 84% measured per
        // syllable when Kuromoji was chosen over pykakasi. Neither engine is
        // authoritative: of the six lines that disagree in 夜に駆ける, Kuromoji
        // is right on five (higa, kimino, goshi, atta, wakat-ta) and pykakasi
        // on one (futari). The floor is set below today's figure so that a
        // real change in either dictionary shows up without a normal one
        // failing the build.
        assertTrue(counted == 0 || agreed * 100 / counted >= 65,
                   "the two readers agree far less than the 71% measured here")
    }

    @Test
    fun setsTheSameReadingsOverTheSameCharacters() {
        val rows = rows() ?: return
        val faults = mutableListOf<String>()
        var asked = 0
        var over = 0
        var byDict = 0
        for (r in rows) {
            val o = r.jsonObject
            val readers = o["readers"]!!.jsonObject
            for (row in (o["rubies"] as? JsonArray).orEmpty()) {
                val x = row.jsonObject
                val where = "${x["file"]!!.jsonPrimitive.content}[${x["line"]!!.jsonPrimitive.int}]"
                val texts = x["texts"]!!.jsonArray.map { it.jsonPrimitive.content }
                val jp = x["japanese"]!!.jsonPrimitive.boolean
                asked++
                val want = x["ruby"]!!.jsonArray.map { piece ->
                    piece.jsonArray.map {
                        val a = it.jsonArray
                        Ruby(a[0].jsonPrimitive.int, a[1].jsonPrimitive.int,
                             a[2].jsonPrimitive.content)
                    }
                }
                val got = ruby(texts, jp)
                if (want.any { it.isNotEmpty() }) over++

                // Same split as the timeline's readings: Japanese and Chinese
                // come out of a dictionary and the two sides carry different
                // ones, so a difference there is the dictionary's. Korean is
                // rules alone and is held to the letter.
                val wants = texts.map { scriptWanted(it, jp) }.firstOrNull { it.isNotEmpty() } ?: ""
                val theirs = wants.isEmpty() ||
                    (readers[wants] as? JsonPrimitive)?.booleanOrNull != false
                if (!theirs || wants == "ja" || wants == "zh") {
                    byDict++
                    // Not compared character for character -- the spans come
                    // out of the segmenter and the two sides carry different
                    // ones -- but held to the weaker claim that still means
                    // something: where the desktop set a reading over this
                    // line, so does this, and over the same number of pieces.
                    if (got.size != want.size)
                        faults.add("$where: ${got.size} piece(s), wanted ${want.size}")
                    else if (want.any { it.isNotEmpty() } && got.none { it.isNotEmpty() })
                        faults.add("$where: the desktop set a reading over it, " +
                            "this set none")
                    continue
                }

                if (got.size != want.size) {
                    faults.add("$where: ${got.size} piece(s), wanted ${want.size}")
                    continue
                }
                for (i in want.indices) {
                    if (got[i] != want[i]) {
                        faults.add("$where[$i]: wanted ${want[i]}, got ${got[i]}")
                        break
                    }
                }
            }
            if (faults.size > 8) break
        }
        println("  ruby: $asked line(s), $over with something set over them, " +
            "$byDict left to the dictionary, ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the readings sit over different characters")
        assertTrue(asked > 0, "no line was asked for a reading over it")
    }

    @Test
    fun lightsTheSameLinesAtTheSameMoments() {
        val rows = rows() ?: return
        val faults = mutableListOf<String>()
        var asked = 0
        for (r in rows) {
            val o = r.jsonObject
            val file = o["file"]!!.jsonPrimitive.content
            val lines = timeline(o["doc"]!!.jsonObject)
            for (ask in o["asks"]!!.jsonArray) {
                val a = ask.jsonObject
                val at = a["at"]!!.jsonPrimitive.double
                asked++
                val wantActive = a["active"]!!.jsonArray.map { it.jsonPrimitive.int }
                val gotActive = activeIndices(lines, at)
                if (gotActive != wantActive) {
                    faults.add("$file @$at active: wanted $wantActive, got $gotActive")
                    continue
                }
                val wantFocus = a["focus"]!!.jsonPrimitive.int
                val gotFocus = focusIndex(lines, at)
                a["next"]?.jsonPrimitive?.int?.let { next ->
                    val got = focusIndex(lines, at, 0.3, atStart = true)
                    if (got != next) faults.add("$file @$at focus at the next start: wanted $next, got $got")
                }
                if (gotFocus != wantFocus)
                    faults.add("$file @$at focus: wanted $wantFocus, got $gotFocus")
                if (faults.size > 8) break
            }
            if (faults.size > 8) break
        }
        println("  active/focus: $asked moment(s), ${faults.size} fault(s)")
        faults.take(6).forEach { println("    $it") }
        assertEquals(0, faults.size, "the view would sit on a different line")
        assertTrue(asked > 0, "no moment was asked about")
    }
}
