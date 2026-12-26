package lyrics.syllables

import kotlinx.serialization.json.*
import lyrics.document.*
import lyrics.sources.GeniusRoman

/**
 * The playback model: which line is live, and which syllable inside it.
 *
 * Ported from `timeline`, `last_moment`, `active_indices`, `focus_index` and
 * `karaoke` in `aligner/spicy_lyrics.py`. It lives beside the readers rather
 * than in `core/document` because a line carries its own romanisation with it,
 * and the document module is below the readers and cannot see them.
 */

/** How far ahead of its line an ad-lib may sound and still be drawn first. */
const val BG_LEAD = 0.3

/** One timed piece of a line, as a renderer reads it. */
data class Piece(val start: Double, val end: Double, val text: String,
                 val part: Boolean)

/** One drawable line: a lead, or one of its backing groups. */
data class Row(
    val start: Double?,
    val end: Double?,
    val text: String,
    val syls: List<Piece>,
    val sylsRoman: List<Piece>,
    val textRoman: String,
    val opposite: Boolean,
    val background: Boolean,
    val group: Int,
    val sung: Double?,
    /** An ad-lib written before its lead inside the <p> (`WrittenAhead`), for [asWritten]. */
    val writtenAhead: Boolean = false,
    /** Which of its line's ad-libs this one is, in file order. */
    val bgNth: Int = 0,
    /** An ad-lib drawn as a line of its own by [loneAdlibs]. */
    val loneAdlib: Boolean = false,
)

private fun JsonObject.num(key: String): Double? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

private fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""

private fun JsonObject.flag(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull == true

private fun timedSyls(group: JsonObject?): List<JsonObject> =
    (group?.get("Syllables") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .filter { it.num("StartTime") != null }

/**
 * A document as the rows a renderer draws, in the order it draws them.
 *
 * [split] is carried for the desktop's word-subdividing modes; only "none" --
 * the default, and the only one that invents no boundaries -- is implemented
 * here, because the others need the English syllabifier and that is not ported
 * yet. Anything else is treated as "none" rather than silently guessing.
 */
fun timeline(body: JsonObject?, split: String = "none"): List<Row> {
    val doc = payload(body)
    val items = (listOf("Content", "Lines").firstNotNullOfOrNull { k ->
        (doc[k] as? JsonArray)?.takeIf { it.isNotEmpty() }
    })?.filterIsInstance<JsonObject>() ?: emptyList()
    val japanese = items.any { KANA_RE.containsMatchIn(lineText(it)) }
    val declared = doc.flag("HasTransliterations")

    fun sylsOf(group: JsonObject?, key: String = "Text"): List<Piece> {
        val timed = timedSyls(group)
        return timed.mapIndexed { i, y ->
            val raw = y.str(key).ifEmpty { y.str("Text") }
            val nxt = if (i + 1 < timed.size)
                timed[i + 1].str(key).ifEmpty { timed[i + 1].str("Text") } else ""
            val s = y.num("StartTime")!!
            Piece(s, y.num("EndTime") ?: s, trim(raw),
                  y.flag("IsPartOfWord") && !wordEnds(raw, nxt) && !opensApart(raw, nxt))
        }
    }

    /**
     * Per-syllable romanisation, when the line is in a script that has one.
     * Same timings as the original, so it fills in sync with it; [adlibs] are
     * unglued from it.
     */
    fun romanOf(group: JsonObject?, adlibs: Set<String> = emptySet()): List<Piece> {
        val syls = timedSyls(group)
        if (syls.none { SCRIPTED_RE.containsMatchIn(it.str("Text")) }) return emptyList()
        if (straysOnly(syllablesText(JsonArray(syls)))) return emptyList()
        val texts = syls.map { it.str("Text") }
        if (syls.none { it.str("TransliteratedText").isNotEmpty() }) {
            if (!declared && !canRead(texts, japanese)) return emptyList()
        }
        fun runsOn(i: Int) = syls[i].flag("IsPartOfWord") && !wordEnds(texts[i], texts.getOrElse(i + 1) { "" })
        val (derived, owner) = readings(texts, japanese, texts.indices.map { it > 0 && runsOn(it - 1) })

        // The source gave nothing usable for this syllable.
        fun failed(y: JsonObject): Boolean {
            val r = y.str("TransliteratedText").trim()
            return r.isEmpty() || SCRIPTED_RE.containsMatchIn(r)
        }
        val broken = syls.indices.filter { failed(syls[it]) && owner[it] >= 0 }
            .map { owner[it] }.toSet()

        val timings = sylsOf(group, "TransliteratedText")
        val rows = syls.indices.map { i ->
            var rom = unglue(syls[i].str("TransliteratedText").trim(), adlibs)
            if (failed(syls[i]) || owner[i] in broken)
                rom = derived[i].trim().ifEmpty { rom.ifEmpty { canon(texts[i]) } }
            val t = timings.getOrNull(i)
            Piece(t?.start ?: syls[i].num("StartTime")!!,
                  t?.end ?: syls[i].num("EndTime") ?: syls[i].num("StartTime")!!,
                  rom, false)
        }.toMutableList()

        fun asWritten(k: Int) = scriptWanted(texts[k], japanese).isEmpty() && rows[k].text == trim(texts[k]).trim()
        fun letterwise(k: Int) = scriptWanted(texts[k], japanese) in LETTERWISE
        // A word spanning two syllables stays one word in the reading too, and
        // one already in Latin letters is its own reading: "romance" timed
        // ro / mance was drawn "ro mance".
        for (i in 0 until rows.size - 1) {
            val same = (owner[i] >= 0 && owner[i] == owner[i + 1]) || (letterwise(i) && letterwise(i + 1)) ||
                (asWritten(i) && asWritten(i + 1))
            if (same && runsOn(i)) rows[i] = rows[i].copy(part = true)
        }
        for (i in 0 until rows.size - 1) {
            if (SOKUON_RE.containsMatchIn(syls[i].str("Text"))) {
                val joined = geminate(rows[i].text, rows[i + 1].text)
                if (joined != null) {
                    rows[i] = rows[i].copy(text = joined.first, part = true)
                    rows[i + 1] = rows[i + 1].copy(text = joined.second)
                }
            }
        }
        if (rows.all { SCRIPTED_RE.containsMatchIn(it.text) || it.text.isBlank() })
            return emptyList()
        return rows
    }

    /**
     * The line's romanisation, where the line is in a script that has one.
     *
     * The document is not believed about this: plenty of documents file a
     * TransliteratedText against lines that are already in the Latin alphabet,
     * and drawing that puts a second identical row under a line that needed
     * nothing doing to it. One's ad-libs the line does not sing are left out.
     */
    fun romanText(group: JsonObject?, item: JsonObject?, adlibs: Set<String> = emptySet()): String {
        val raw = syllablesText(group?.get("Syllables")).ifEmpty { item?.str("Text") ?: "" }
        if (!foreign(raw) || straysOnly(raw)) return ""
        val own = romanOf(group, adlibs).filter { it.text.isNotEmpty() }
            .joinToString("") { it.text + if (it.part) "" else " " }.trim()
        for (src in listOf(group, item)) {
            val got = src?.str("TransliteratedText") ?: continue
            if (got.isNotBlank() && !SCRIPTED_RE.containsMatchIn(got)) return GeniusRoman.unsung(got, raw, own)
        }
        return own.ifEmpty { readLine(raw, japanese) }
    }

    /**
     * When a group's own words stop, which is not when it ends.
     *
     * A line's EndTime is routinely stretched over the ad-libs written inside
     * it. Anything asking "is this line done" has to ask the syllables.
     */
    fun lastSung(g: JsonObject?): Double? =
        (g?.get("Syllables") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .mapNotNull { it.num("EndTime") }.maxOrNull()

    // A reading that cannot be made costs the line its romanisation, never the
    // line: a dictionary that failed to load once blanked every Japanese song.
    fun romanOfSafe(g: JsonObject?, a: Set<String> = emptySet()) = runCatching { romanOf(g, a) }.getOrDefault(emptyList())
    fun romanTextSafe(g: JsonObject?, i: JsonObject?, a: Set<String> = emptySet()) = runCatching { romanText(g, i, a) }.getOrDefault("")

    fun firstSung(g: JsonObject?): Double? =
        (g?.get("Syllables") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .mapNotNull { it.num("StartTime") }.minOrNull()

    val out = mutableListOf<Row>()
    // A line runs from its first word to its last; the stated times count only where it has no syllables.
    for ((group, item) in items.withIndex()) {
        val lead = item["Lead"] as? JsonObject
        val end = lastSung(lead) ?: (lead ?: item).num("EndTime")
        val adlibs = adlibWords(lead, item)
        var here = out.size
        out.add(Row(firstSung(lead) ?: lineStart(item), end, lineText(item), sylsOf(lead),
                    romanOfSafe(lead, adlibs), romanTextSafe(lead, item, adlibs),
                    item.flag("OppositeAligned"), false, group, lastSung(lead)))
        val leadStart = out[here].start
        for ((nth, g) in groupsOf(item["Background"]).withIndex()) {
            val gs = firstSung(g) ?: g.num("StartTime")
            val ge = lastSung(g) ?: g.num("EndTime")
            val text = (g["Text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: syllablesText(g["Syllables"])
            if (text.isBlank()) continue
            var at = out.size
            // An ad-lib that sounds well before its line is drawn before it.
            if (gs != null && leadStart != null && gs < leadStart - BG_LEAD) {
                at = here
                here += 1
            }
            out.add(at, Row(gs, ge, text, sylsOf(g), romanOfSafe(g), romanTextSafe(g, g),
                            item.flag("OppositeAligned"), true, group, lastSung(g),
                            writtenAhead = g.flag("WrittenAhead"), bgNth = nth))
        }
    }
    // A romanisation that only repeats the line it is under says nothing.
    for ((i, ln) in out.withIndex()) {
        val rom = ln.textRoman.ifEmpty { ln.sylsRoman.joinToString("") { it.text + if (it.part) "" else " " } }
        if (rom.isNotEmpty() && sameWords(ln.text, rom)) out[i] = ln.copy(textRoman = "", sylsRoman = emptyList())
    }
    val synced = out.filter { it.start != null }
    return if (synced.isEmpty()) out else synced
}

private val HAS_BRACKET = Regex("[(\\[（]")
private val BRACKET_RUN = Regex("[(（]([^()（）]*)[)）]")

/** The words of a line's ad-libs, folded: what its own reading brackets when its text has none, and its backing voices' Latin words. */
private fun adlibWords(lead: JsonObject?, item: JsonObject): Set<String> {
    fun fold(w: String) = w.lowercase().filter { it.isLetterOrDigit() }
    val got = HashSet<String>()
    if (!HAS_BRACKET.containsMatchIn(syllablesText(lead?.get("Syllables")))) for (src in listOf(lead, item))
        for (m in BRACKET_RUN.findAll(src?.str("TransliteratedText") ?: "")) m.groupValues[1].split(Regex("\\s+")).mapTo(got, ::fold)
    for (g in groupsOf(item["Background"])) {
        val syls = (g["Syllables"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if (!SCRIPTED_RE.containsMatchIn(syllablesText(g["Syllables"]))) syls.mapTo(got) { fold(it.str("Text")) }
    }
    return got.filterTo(HashSet()) { w -> w.length > 1 && w.all { it.code < 128 } }
}

/** A syllable's reading without the ad-lib words a file glued onto it ("toHeyHey"): only where a capital meets the reading, never all of it. */
private fun unglue(reading: String, words: Set<String>): String {
    var rom = reading
    var changed = words.isNotEmpty()
    while (changed) {
        changed = false
        for (w in words) {
            val n = w.length
            if (rom.length <= n) continue
            if (rom.takeLast(n).lowercase() == w && rom[rom.length - n].isUpperCase() && rom[rom.length - n - 1].isLowerCase()) {
                rom = rom.dropLast(n); changed = true
            } else if (rom.take(n).lowercase() == w && rom[0].isUpperCase() && rom[n].isUpperCase()) {
                rom = rom.drop(n); changed = true
            }
        }
    }
    return rom
}

/** Whether a romanisation only repeats the line it is under (letters and digits, width and case folded). */
internal fun sameWords(text: String, rom: String): Boolean {
    fun fold(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).lowercase().filter { it.isLetterOrDigit() }
    return fold(text).let { it.isNotEmpty() && it == fold(rom) }
}

/**
 * The last moment anything in this line is still being sung.
 *
 * Not the line's stated end, which can be either side of the truth. It is
 * routinely LATER: a source pads a line out over the ad-lib written inside it.
 * And it can be EARLIER -- an ad-lib holding two voices at once is written as
 * one group, so its syllables are not in time order, and the group's end tends
 * to follow the last of them rather than the one that ends last. Believing
 * that stops the whole ad-lib while a word of it is still being sung.
 */
fun lastMoment(ln: Row): Double? {
    val sung = ln.sung ?: ln.syls.map { it.end }.maxOrNull()
    val end = ln.end ?: return sung
    return if (sung == null) end else maxOf(end, sung)
}

/**
 * Every line covering [pos].
 *
 * Lines overlap -- duets, backing vocals -- so more than one can be live at
 * once, and returning only the newest dropped the other.
 */
fun activeIndices(lines: List<Row>, pos: Double): List<Int> {
    val live = mutableListOf<Int>()
    for ((i, ln) in lines.withIndex()) {
        val s = ln.start ?: continue
        if (s > pos) continue
        val until = lastMoment(ln)
        if (until == null || pos <= until) live.add(i)
    }
    return live
}

/**
 * The lines to treat as current: those covering [pos], or else the line just
 * finished, held through the gap until the next line (an interlude's dots
 * count as one) begins -- the desktop's `sounding`. Without the hold a line
 * lost its sung colour the moment its last word ended.
 */
fun sounding(lines: List<Row>, pos: Double): List<Int> {
    val live = activeIndices(lines, pos)
    if (live.isNotEmpty()) return live
    var held = -1
    var heldEnd = Double.NEGATIVE_INFINITY
    for ((i, ln) in lines.withIndex()) {
        val s = ln.start ?: continue
        if (s > pos) continue
        val end = ln.end ?: s
        if (held < 0 || end >= heldEnd) { held = i; heldEnd = end }
    }
    if (held >= 0) return listOf(held)
    return if (lines.isNotEmpty()) listOf(0) else emptyList()
}

/**
 * When this line stops being sung, which is not always when it ends.
 *
 * Where the syllables say otherwise they are believed: they are the words.
 */
private fun sungTo(ln: Row): Double? = ln.sung ?: ln.end

/**
 * Whether the singing of [ln] is over at [pos].
 *
 * A line with no end of its own -- some line-timed sources give none -- is
 * over when the next line has begun, which is the only statement the document
 * makes about it.
 */
private fun finished(ln: Row, pos: Double, nxt: Row?): Boolean {
    if (ln.text.isBlank()) return true
    val e = sungTo(ln)
    if (e != null) return pos >= e
    val s = nxt?.start
    return s != null && pos >= s
}

/** Whether [here] is still being sung after [then] has finished. */
private fun outlasts(here: Row, then: Row): Boolean {
    val a = sungTo(here)
    val b = sungTo(then)
    return a != null && b != null && a > b
}

/**
 * The line the view should sit on at [pos].
 *
 * Walked forward from the top rather than taken as "the newest thing
 * sounding", because whether the view has earned the next line is a question
 * about the line it is leaving. It moves down from a line only when that line
 * is DONE, or when that line outlasts the one after it -- which makes the next
 * line something sung across the tail of this one, and following it is the
 * whole point.
 *
 * An ad-lib never takes the focus itself -- it is drawn beside the line it
 * belongs to -- but it does carry the view to that line: a chorus answered by
 * its own backing vocals sounds the ad-lib first and the line a beat later.
 *
 * [lead] moves the view early, but only within [lead] seconds of the next
 * line's start and only once the line before it has finished singing. A line
 * still sounding is never scrolled away from to make room for the next one,
 * unless [atStart]: "Overlapping lines scroll at: next start" lets it go once
 * the next one begins.
 */
fun focusIndex(lines: List<Row>, pos: Double, lead: Double = 0.0, atStart: Boolean = false): Int {
    var held = focusHeld
    if (held == null || held.lines !== lines || held.n != lines.size) {
        val opened = HashMap<Int, Double>()
        for (ln in lines) {
            val s = ln.start
            if (ln.background && s != null) opened[ln.group] = minOf(s, opened[ln.group] ?: s)
        }
        held = FocusHeld(lines, lines.size,
            lines.indices.filter { !lines[it].background && lines[it].start != null }.toIntArray(), opened)
        focusHeld = held
    }
    val real = held.real
    val opened = held.opened
    if (real.isEmpty()) {
        val started = lines.indices.filter {
            lines[it].start != null && lines[it].start!! <= pos
        }
        return started.lastOrNull() ?: (if (lines.isNotEmpty()) 0 else -1)
    }
    // Every step taken at an earlier position is taken again at a later one, so the walk
    // picks up where it stopped: a long file was walked from the top each frame.
    val step = held.step
    var at = if (step != null && step.lead == lead && step.atStart == atStart && step.pos <= pos) step.at else 0
    while (at + 1 < real.size) {
        val here = lines[real[at]]
        val then = lines[real[at + 1]]
        val done = finished(here, pos, then)
        if (then.start!! > pos) {
            val early = lead > 0.0 && then.start!! - pos <= lead
            val adlib = opened[then.group]
            if (!((early && (done || atStart)) || (done && adlib != null && adlib <= pos))) break
        } else if (!(atStart || done || outlasts(here, then))) break
        at += 1
    }
    held.step = FocusStep(pos, lead, atStart, at)
    return real[at]
}

private class FocusStep(val pos: Double, val lead: Double, val atStart: Boolean, val at: Int)
private class FocusHeld(val lines: List<Row>, val n: Int, val real: IntArray, val opened: Map<Int, Double>) {
    @Volatile var step: FocusStep? = null
}
@Volatile private var focusHeld: FocusHeld? = null

/** A line with the syllables sung so far marked, for a terminal. */
fun karaoke(line: Row, pos: Double, color: Boolean): String {
    if (line.syls.isEmpty() || !color) return line.text
    val sung = "\u001b[1;36m"
    val unsung = "\u001b[2m"
    val reset = "\u001b[0m"
    val out = StringBuilder()
    for ((i, p) in line.syls.withIndex()) {
        out.append(if (pos >= p.start) sung else unsung).append(p.text).append(reset)
        if (i < line.syls.size - 1 && !p.part) out.append(' ')
    }
    return out.toString()
}


// ---- the ad-lib orders (spicy_lyrics.py as_written, lone_adlibs) ----------

/** An ad-lib run sung this long with no lead line under it is an interlude of its own. */
const val LONE_ADLIB = 2.0
/** ...and that is most of the line, with two words or more started there. */
const val LONE_SHARE = 0.75
/** Ad-libs this close end to start are one run, lifted together. */
const val ADLIB_CHAIN = 0.35

/**
 * The timeline with each line's ad-libs where its file wrote them: those
 * written before the lead above it, the rest under it, in file order. Undoes
 * the BG_LEAD lift; a source that gives no place keeps them all under.
 */
fun asWritten(lines: List<Row>): List<Row> {
    val out = mutableListOf<Row>()
    var i = 0
    while (i < lines.size) {
        val g = lines[i].group
        var j = i + 1
        while (j < lines.size && lines[j].group == g) j++
        val run = lines.subList(i, j)
        val lead = run.filter { !it.background }
        if (lead.size != 1 || run.size == 1) out.addAll(run)
        else {
            val bgs = run.filter { it.background }.sortedBy { it.bgNth }
            out.addAll(bgs.filter { it.writtenAhead }); out.addAll(lead); out.addAll(bgs.filter { !it.writtenAhead })
        }
        i = j
    }
    return out
}

/**
 * The timeline with ad-libs no lead is sung with drawn as lead lines: a group
 * whose lead is empty, and a run of one lead's ad-libs where one line is sung
 * mostly with no lead ([LONE_ADLIB], [LONE_SHARE]); a run under two leads or
 * more is a backing bed and stays. They take the side of the lead above and a
 * group of their own.
 */
fun loneAdlibs(lines: List<Row>): List<Row> {
    fun said(ln: Row) = ln.text.isNotBlank() || ln.syls.isNotEmpty()
    val leads = lines.filter { !it.background && said(it) && it.start != null }
    if (leads.isEmpty()) return lines
    val spans = leads.map { it.start!! to (lastMoment(it) ?: it.start) }.sortedBy { it.first }
    fun bare(s: Double, e: Double): Double {
        var free = 0.0; var at = s
        for ((a, b) in spans) {
            if (b <= at) continue
            if (a >= e) break
            free += maxOf(0.0, a - at)
            at = maxOf(at, b)
            if (at >= e) break
        }
        return free + maxOf(0.0, e - at)
    }
    val leadOf = leads.map { it.group }.toSet()
    val byGroup = LinkedHashMap<Int, MutableList<Int>>()
    for ((i, ln) in lines.withIndex()) if (ln.background && ln.start != null) byGroup.getOrPut(ln.group) { mutableListOf() }.add(i)
    val lift = HashSet<Int>()
    val owned = mutableListOf<Int>()
    for ((g, idx) in byGroup) if (g in leadOf) owned += idx else lift.addAll(idx)
    owned.sortBy { lines[it].start!! }
    val runs = mutableListOf<List<Int>>()
    var run = mutableListOf<Int>(); var end = 0.0
    for (i in owned) {
        if (run.isNotEmpty() && lines[i].start!! - end > ADLIB_CHAIN) { runs.add(run); run = mutableListOf() }
        run.add(i)
        val e = lastMoment(lines[i]) ?: lines[i].start!!
        end = if (run.size == 1) e else maxOf(end, e)
    }
    if (run.isNotEmpty()) runs.add(run)
    for (r in runs) {
        if (r.map { lines[it].group }.toSet().size > 1) continue
        for (i in r) {
            val s = lines[i].start!!
            val e = lastMoment(lines[i]) ?: s
            val free = bare(s, e)
            val alone = lines[i].syls.count { bare(it.start, it.start + 0.01) > 0 }
            if (free >= LONE_ADLIB && free >= LONE_SHARE * (e - s) && (alone >= 2 || lines[i].syls.isEmpty())) {
                lift.addAll(r); break
            }
        }
    }
    if (lift.isEmpty()) return lines
    val first = lines.first { !it.background && said(it) }
    var fresh = (lines.maxOfOrNull { it.group } ?: -1) + 1
    val liftedGroups = lift.map { lines[it].group }.toSet()
    val out = mutableListOf<Row>()
    var side = first.opposite
    for ((i, ln) in lines.withIndex()) {
        if (!ln.background) {
            if (said(ln)) { side = ln.opposite; out.add(ln) }
            else if (!(ln.group in liftedGroups && ln.group !in leadOf)) out.add(ln)
            continue
        }
        if (i !in lift) { out.add(ln); continue }
        val own = ln.group in leadOf
        out.add(ln.copy(background = false, group = fresh, loneAdlib = true, opposite = if (own) ln.opposite else side))
        fresh++
    }
    return out
}
