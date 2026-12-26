package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.lineEnd
import lyrics.document.lineStart
import lyrics.document.lineText
import lyrics.document.payload

/**
 * The reconciling passes: what a document needs doing to it before it is drawn.
 *
 * Ported from `close_holes`, `no_overlap` and `quiet_marks` in
 * `aligner/lyric_sources.py`. All three are about the SCREEN rather than about
 * the words -- a hole that reads as a word cutting out, two lines lit at once,
 * a fill crawling across a dash for twenty seconds of instrumental.
 */

/** A gap this small inside a line is phrasing, not silence. */
const val HOLE_GAP = 0.35

/**
 * Ends that were not written, made ends a reader can see.
 *
 * At the scale a lyric is read at, a tenth of a second of dead air in the
 * middle of a phrase does not read as phrasing -- it reads as the word cutting
 * out. A word held to the next word's start is what everybody who has
 * hand-timed a line writes.
 *
 * INSIDE A LINE ONLY. These sources write a line's end deliberately and the
 * player draws a line for exactly as long as it lasts, so holding the last
 * word of a line into the next one lights both at once. Backing groups get the
 * same treatment separately -- an ad-lib is its own phrase and its last word
 * has nothing after it to run to.
 */
fun closeHoles(doc: JsonObject?): JsonObject? {
    val body = payload(doc)
    val its = items(body)
    if (its.isEmpty()) return doc
    var touched = 0
    val out = mutableListOf<JsonObject>()
    for (it in its) {
        var got = it
        for (key in listOf("Lead", "Background")) {
            val groups = when (val g = got[key]) {
                is JsonObject -> listOf(g)
                is JsonArray -> g.mapNotNull { x -> x as? JsonObject }
                else -> emptyList()
            }
            if (groups.isEmpty()) continue
            val fresh = groups.map { g ->
                val syls = (g["Syllables"] as? JsonArray).orEmpty()
                    .mapNotNull { y -> y as? JsonObject }
                if (syls.isEmpty()) return@map g
                val said = syls.mapIndexed { i, a ->
                    val b = syls.getOrNull(i + 1) ?: return@mapIndexed a
                    val gap = (b.numOrNull("StartTime") ?: 0.0) -
                        (a.numOrNull("EndTime") ?: 0.0)
                    if (gap > 1e-6 && gap <= HOLE_GAP) {
                        touched++
                        a.edit("EndTime" to (b["StartTime"] ?: JsonNull))
                    } else a
                }
                g.edit("Syllables" to JsonArray(said))
            }
            got = got.edit(key to if (key == "Lead") fresh[0] else JsonArray(fresh))
        }
        out.add(got)
    }
    if (touched == 0) return doc
    return body.edit("Content" to null, "Lines" to null)
        .edit("Content" to JsonArray(out))
}

/**
 * No line drawn past the start of the line after it, where the part of it past
 * that start is slack rather than singing.
 *
 * Every other rule here is about what a line SAYS; this one is about the
 * screen, where two lines lit at once is two lines the reader has to choose
 * between.
 *
 * The line's own end is what gives way, because the next line's start is a
 * measurement and the end usually is not -- it is a held tail, or a stamp
 * somebody put where the next line begins. But only as far as its own content:
 * an end is never pulled below the last thing the line is actually singing,
 * and a syllable is clipped only where it STRADDLES that start AND is the last
 * of its group, because only then is its end slack.
 *
 * **This runs over a blend and nothing else.** Every overrun it repairs is one
 * source's end landing on another source's lines. A document from ONE source
 * is not that: its ends and the starts they run past were written by the same
 * hand, in one pass, against one clock, and where they overlap that is what
 * was heard. On "In the End" the echo answering "watch you go" holds its last
 * vowel over three lines of the verse under it, and clipping it took 6.97s of
 * a 7.33s syllable off a note that is plainly still being sung.
 */
fun noOverlap(doc: JsonObject?): JsonObject {
    val body = payload(doc)
    if (!blended(doc)) return body
    val its = items(body)
    if (its.size < 2) return body
    val key = if (body["Content"] is JsonArray) "Content" else "Lines"

    fun later(a: Double?, b: Double?): Double? =
        if (a == null) b else if (b == null) a else maxOf(a, b)

    val out = mutableListOf<JsonObject>()
    for ((n, it) in its.withIndex()) {
        val nxt = its.getOrNull(n + 1)?.let { lineStart(it) }
        val end = lineEnd(it)
        val start = lineStart(it)
        if (nxt == null || end == null || end <= nxt) { out.add(it); continue }
        // Wholly inside the next line's time: nothing here is a tail.
        if (start != null && start >= nxt) { out.add(it); continue }

        fun clip(group: JsonObject): Pair<JsonObject, Double?> {
            var got = group
            val at = got.numOrNull("StartTime")
            val done = got.numOrNull("EndTime")
            // A group that begins past that start is a voice singing there,
            // not a tail running over. Left alone entirely.
            if (at != null && at >= nxt)
                return got to (if (done != null) maxOf(at, done) else at)
            var sung = at
            val syls = (got["Syllables"] as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
            val last = syls.size - 1
            val fresh = syls.mapIndexed { i, y ->
                val st = y.numOrNull("StartTime")
                val en = y.numOrNull("EndTime")
                if (st == null || en == null) return@mapIndexed y
                // Only the last syllable's end is slack. An interior one's end
                // IS the next one's onset -- a measurement, and moving it ends
                // a word before it is sung.
                if (i == last && st < nxt && nxt < en) {
                    sung = if (sung == null) nxt else maxOf(sung!!, nxt)
                    y.edit("EndTime" to JsonPrimitive(nxt))
                } else {
                    sung = if (sung == null) en else maxOf(sung!!, en)
                    y
                }
            }
            if (fresh.isNotEmpty()) got = got.edit("Syllables" to JsonArray(fresh))
            val e = got.numOrNull("EndTime")
            if (e != null && e > nxt) got = got.edit(
                "EndTime" to JsonPrimitive(if (sung == null) nxt else maxOf(nxt, sung!!)))
            return got to sung
        }

        var made = it
        var floor: Double? = start
        (it["Lead"] as? JsonObject)?.let { lead ->
            val (g, sung) = clip(lead)
            made = made.edit("Lead" to g)
            floor = later(floor, sung)
        }
        val bg = (it["Background"] as? JsonArray).orEmpty()
            .mapNotNull { g -> g as? JsonObject }
        if (bg.isNotEmpty()) {
            val done = bg.map { clip(it) }
            made = made.edit("Background" to JsonArray(done.map { it.first }))
            for ((_, sung) in done) floor = later(floor, sung)
        }
        made = made.edit("EndTime" to JsonPrimitive(
            if (floor == null) nxt else maxOf(nxt, floor!!)))
        out.add(made)
    }
    return body.edit(key to JsonArray(out))
}

/** Marks that open onto the word after them. */
private const val OPENING_MARKS = "«“‘¿¡([{"

/**
 * Timing taken off a syllable that is nothing but punctuation.
 *
 * A source that stamps "..." or an em dash as a syllable of its own gives it a
 * turn on screen, and the turn can be enormous: the mark sits between two
 * verses and its stamp spans the instrumental break, so the fill crawls across
 * a dash for twenty seconds while nobody sings.
 *
 * It is not sung, so it does not get a clock. Its text rides on the word
 * before it -- or the word after, where it opens the line or is an opening
 * mark ("«", "(") -- and that
 * neighbour keeps its OWN times, which is the whole point.
 *
 * A masked word is not one of these. A line that is nothing but marks is left
 * alone: there is no word for it to ride on, and a line of dots between verses
 * is a real thing a lyricist writes.
 */
fun quietMarks(doc: JsonObject?): JsonObject {
    fun opener(text: String): Boolean = text.isNotBlank() && text.all { it.isWhitespace() || it in OPENING_MARKS }
    fun fixed(group: JsonObject): JsonObject {
        val syls = (group["Syllables"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
        if (syls.size < 2 || syls.all { markOnly(it.textOf("Text")) }) return group
        val out = mutableListOf<JsonObject>()
        var held = ""
        for ((i, y) in syls.withIndex()) {
            val text = y.textOf("Text")
            // An opening mark belongs to the word after it: "moi", "«", "Merci »"
            // is "moi « Merci »", never "moi« Merci »".
            if (markOnly(text) && opener(text) && i + 1 < syls.size && !markOnly(syls[i + 1].textOf("Text"))) {
                held += text; continue
            }
            if (held.isNotEmpty()) {
                out.add(y.edit("Text" to JsonPrimitive(held + text))); held = ""; continue
            }
            if (!markOnly(text) || out.isEmpty() || spokenMark(out.last(), y, syls.getOrNull(i + 1))) { out.add(y); continue }
            val prev = out.removeAt(out.size - 1)
            out.add(prev.edit(
                "Text" to JsonPrimitive(prev.textOf("Text") + y.textOf("Text")),
                "IsPartOfWord" to JsonPrimitive(y.flagOf("IsPartOfWord"))))
        }
        while (out.size > 1 && markOnly(out[0].textOf("Text"))) {
            out[1] = out[1].edit("Text" to
                JsonPrimitive(out[0].textOf("Text") + out[1].textOf("Text")))
            out.removeAt(0)
        }
        if (out.size == syls.size) return group
        return group.edit(
            "Syllables" to JsonArray(out),
            "StartTime" to (out.first()["StartTime"] ?: group["StartTime"]),
            "EndTime" to (out.last()["EndTime"] ?: group["EndTime"]))
    }

    val body = payload(doc)
    val key = if (body["Content"] is JsonArray) "Content" else "Lines"
    val its = items(body)
    if (its.isEmpty()) return body
    var touched = false
    val out = mutableListOf<JsonObject>()
    for (it in its) {
        var made = it
        (it["Lead"] as? JsonObject)?.let { lead ->
            val got = fixed(lead)
            if (got !== lead) touched = true
            made = made.edit("Lead" to got)
        }
        val bg = (it["Background"] as? JsonArray).orEmpty()
            .mapNotNull { g -> g as? JsonObject }
        if (bg.isNotEmpty()) {
            val got = bg.map { fixed(it) }
            if (got.indices.any { got[it] !== bg[it] }) touched = true
            made = made.edit("Background" to JsonArray(got))
        }
        out.add(made)
    }
    if (!touched) return body
    return body.edit(key to JsonArray(out))
}

/**
 * Lines that are an ad-lib somebody filed as a line of their own.
 *
 * Sources disagree about this constantly. Apple marks "(What)" inline and
 * gives "Oh, God" a line to itself on the same song; QQ and NetEase file both
 * as lines. Read as lines they are sung by the lead voice, in the lead voice's
 * type, and they take a turn in the scroll that nobody sang.
 *
 * Nothing here is marked, so it is inferred, and the inference is kept narrow
 * because the cost of being wrong is a real lyric drawn as an afterthought.
 * All of:
 *
 *  * the line is nothing but shouting -- every word of it in [CRIES];
 *  * it is short, and it repeats somewhere else, because an ad-lib is a thing
 *    a song does more than once;
 *  * both its neighbours are full lines, so a run of "Go, go, go!" against
 *    itself is left alone -- that is a refrain, not an ad-lib;
 *  * it is neither the first line nor the last.
 *
 * A looser version -- short, repeated, between two long lines, no vocabulary
 * -- folded 3.2% of every line in the desktop's library and swallowed "You big
 * disgrace" and "Suffocation, no breathing". With the vocabulary it folds
 * 0.29%, and they are all "Yeah", "Ooh", "Come on".
 */
internal fun cryLines(items: List<JsonObject>): Set<Int> {
    val texts = items.map { lineText(it) }
    val keys = texts.map { lineKey(it) }
    val sizes = texts.map { wordsOf(it).size }
    val seen = HashMap<String, Int>()
    for (i in keys.indices)
        if (keys[i].isNotEmpty() && sizes[i] <= CRY_WORDS)
            seen.merge(keys[i], 1, Int::plus)
    val out = mutableSetOf<Int>()
    for (i in keys.indices) {
        val k = keys[i]
        if (k.isEmpty() || sizes[i] > CRY_WORDS || (seen[k] ?: 0) < 2) continue
        if (i == 0 || i + 1 >= items.size) continue
        if (keys[i - 1] == k || keys[i + 1] == k) continue
        if (sizes[i - 1] <= CRY_WORDS || sizes[i + 1] <= CRY_WORDS) continue
        if (aCry(texts[i])) out.add(i)
    }
    return out
}

/**
 * Ad-libs filed as their own lines, folded onto the line before them.
 *
 * Their timing comes with them untouched -- the point is not to re-time
 * anything, only to stop a shout taking a line's worth of the screen and a
 * turn in the scroll.
 */
fun foldCries(doc: JsonObject?): JsonObject? {
    val body = payload(doc)
    val its = items(body)
    val picks = if (its.size > 2) cryLines(its) else emptySet()
    if (picks.isEmpty()) return doc
    val out = mutableListOf<MutableMap<String, JsonElement>>()
    for ((i, it) in its.withIndex()) {
        val syls = leadSyls(it)
        if (i in picks && out.isNotEmpty() && syls.isNotEmpty()) {
            val host = out.last()
            var end = lineEnd(it)
            val groups = (host["Background"] as? JsonArray).orEmpty()
                .mapNotNull { g -> g as? JsonObject }.toMutableList()
            groups.add(buildJsonObject {
                put("Syllables", JsonArray(syls))
                put("StartTime", lineStart(it))
                put("EndTime", end)
            })
            for (g in (it["Background"] as? JsonArray).orEmpty()
                     .mapNotNull { g -> g as? JsonObject }) {
                groups.add(g)
                g.numOrNull("EndTime")?.let { e ->
                    end = if (end == null) e else maxOf(end!!, e)
                }
            }
            host["Background"] = JsonArray(groups)
            val was = JsonObject(host).numOrNull("EndTime")
            if (end != null && was != null)
                host["EndTime"] = JsonPrimitive(maxOf(was, end!!))
            continue
        }
        out.add(LinkedHashMap(it))
    }
    return body.edit("Content" to null, "Lines" to null)
        .edit("Content" to JsonArray(out.map { JsonObject(it) }))
}

/**
 * The document as it is drawn: unlumped, its holes closed, its marks quieted.
 *
 * Ported from `Fetcher._shaped` in `aligner/lyrics_gui.py`. The ORDER is the
 * whole of it -- `no_overlap` runs last, over whatever every step above left
 * behind, because each of them can move an end.
 *
 * The ad-lib repair runs only over a document that still has its ad-libs
 * written into its lyric: NetEase, QQ and Kugou, whose shape has nowhere else
 * to put them, and any document that was line-synced until a donor lent it
 * word timing. Everything else is handed on as its source wrote it, which is
 * what keeps an amll document on the screen line for line the same as the one
 * amll draws itself.
 *
 * `split_asides` runs where the fold does, after the marks are quieted:
 * bracketed ad-libs inside the lyric are lifted into backing groups, timed by
 * the line's own syllables. See [splitAsides].
 */
fun shaped(doc: JsonObject?, fold: Boolean = true): JsonObject? {
    var body = doc
    val wantFold = fold && needsAdlibs(body)
    if (wantFold) body = foldCries(body)
    body = unlump(body)
    if (lrcShaped(body)) body = closeHoles(body)
    body = quietMarks(body)
    if (wantFold) body = splitAsides(body)
    return noOverlap(body)
}
