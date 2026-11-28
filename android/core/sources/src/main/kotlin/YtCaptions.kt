package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * YouTube's captions for a video, and the lyrics moved onto that video's clock.
 *
 * A port of the desktop's `yt_captions.py` (its notes: docs/notes/mild-lyrics/yt_captions.md).
 * The words and their timing stay the chosen source's; the captions only say
 * where each stretch of the song sits in the video (an intro, a skit, a cut).
 */
object YtCaptions {
    /** An anchor this close to a stretch's shift belongs to it. */
    const val TOL = 1.0
    /** What a change of shift costs the chain, in anchors. */
    const val JUMP = 3.0
    /** A stretch needs this much behind it: a caption word counts 1, a subtitle line 2. */
    const val MIN_WEIGHT = 4.0
    /** Every stretch nearer than this: the video already runs on the lyrics' clock. */
    const val SHIFT_MIN = 0.5
    /** A video's captions, or that it has none, kept this long (seconds). */
    const val KEEP_FOR = 7 * 86400L

    private val NOISE = Regex(
        "\\[[^\\]]*\\]|\\([^)]*\\b(?:music|applause|laugh\\w*|sound\\w*|cheer\\w*|instrumental|" +
            "silence|singing|vocali\\w*|humming)\\b[^)]*\\)|♪|>>", RegexOption.IGNORE_CASE)
    private val APOS = Regex("['’‘ʼ`]")
    private val WORD = Regex("[\\p{L}\\p{N}]+")

    /** A caption word, or a subtitle line's first word: its time, the word, the one after it. */
    data class Heard(val t: Double, val w: String, val follow: String)

    /** One stretch: lyric seconds [first, last] sit [shift] seconds later in the video. */
    data class Run(val first: Double, val last: Double, val shift: Double)

    /** Automatic captions as (seconds, word); uploaded subtitles as (start, end, words). */
    data class Caps(val words: List<Pair<Double, String>> = emptyList(),
                    val lines: List<Triple<Double, Double, String>> = emptyList()) {
        fun isEmpty() = words.isEmpty() && lines.isEmpty()
    }

    /** Words as both sides are compared: lower case, no apostrophes, "drinkin'" as "drinking". */
    fun tokens(text: String?): List<String> =
        WORD.findAll(APOS.replace((text ?: "").lowercase(), "")).map { m ->
            val w = m.value
            if (w.length > 4 && w.endsWith("in")) w + "g" else w
        }.toList()

    // ------------------------------------------------------------ captions

    private fun JsonObject.num(k: String): Double = (this[k] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull ?: ""
    private fun events(j: JsonObject?): List<JsonObject> = (j?.get("events") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun segs(e: JsonObject): List<JsonObject> = (e["segs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun r3(x: Double) = Math.round(x * 1000.0) / 1000.0

    /** Automatic captions (json3) as (seconds, word), one per recognised word. */
    fun words(j: JsonObject?): List<Pair<Double, String>> {
        val out = ArrayList<Pair<Double, String>>()
        for (e in events(j)) {
            val t0 = e.num("tStartMs")
            for (s in segs(e)) for (w in tokens(NOISE.replace(s.str("utf8"), " ")))
                out += r3((t0 + s.num("tOffsetMs")) / 1000.0) to w
        }
        return out
    }

    /** Uploaded subtitles (json3) as (start, end, words), ♪ and sound descriptions gone. */
    fun lines(j: JsonObject?): List<Triple<Double, Double, String>> {
        val out = ArrayList<Triple<Double, Double, String>>()
        for (e in events(j)) {
            val ws = tokens(NOISE.replace(segs(e).joinToString("") { it.str("utf8") }, " "))
            if (ws.isNotEmpty()) {
                val t0 = e.num("tStartMs") / 1000.0
                out += Triple(r3(t0), r3(t0 + e.num("dDurationMs") / 1000.0), ws.joinToString(" "))
            }
        }
        return out
    }

    /** Captions from the two json3 texts (either may be null). */
    fun caps(uploaded: String?, auto: String?): Caps {
        fun parse(s: String?) = s?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        return Caps(words = words(parse(auto)), lines = lines(parse(uploaded)))
    }

    // ------------------------------------------------------------ shown as captions

    /** A caption as shown: its span, its text, and its words' own times where the recogniser gave them. */
    data class Cue(val start: Double, val end: Double, val text: String, val words: List<Triple<Double, Double, String>>)

    /**
     * A json3 track as captions to show, in order: uploaded subtitles a line
     * each, automatic captions an event each with their words' times. An
     * automatic event's span is cut where the next one starts (they roll over
     * one another on YouTube's screen).
     */
    fun cues(text: String?): List<Cue> {
        val j = text?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return emptyList()
        val out = ArrayList<Cue>()
        for (e in events(j)) {
            if ((e["aAppend"] as? JsonPrimitive)?.intOrNull == 1) continue
            val ss = segs(e)
            val t0 = e.num("tStartMs") / 1000.0
            val end = t0 + e.num("dDurationMs") / 1000.0
            val line = ss.joinToString("") { it.str("utf8") }.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
            if (line.isEmpty()) continue
            val timed = ss.size > 1 || ss.any { it["tOffsetMs"] != null }
            // YouTube times a word's start only. A word ends where the next starts, but no later than a
            // word of the caption's own pace would take (a pause is not one long word); the last word,
            // whose "end" was the event's, which can be seconds on, is given that pace too.
            val starts = if (!timed) emptyList() else ss.mapNotNull { sg ->
                val w = sg.str("utf8").replace('\n', ' ').trim()
                if (w.isEmpty()) null else (t0 + sg.num("tOffsetMs") / 1000.0) to w
            }
            val gaps = starts.zipWithNext { a, b -> b.first - a.first }.filter { it > 0.0 }
            val pace = if (gaps.isEmpty()) 0.35 else median(gaps)
            val words = starts.mapIndexed { k, (a, w) ->
                val next = starts.getOrNull(k + 1)?.first
                val most = if (next == null) (pace).coerceIn(0.2, 0.6) else (pace * 1.5).coerceIn(0.2, 0.8)
                val b = minOf(next ?: (a + most), a + most, maxOf(end, a + 0.2))
                Triple(a, maxOf(a + 0.05, b), w)
            }
            out += Cue(t0, end, line, words)
        }
        out.sortBy { it.start }
        return out.mapIndexed { k, c ->
            val next = out.getOrNull(k + 1)?.start
            if (c.words.isNotEmpty() && next != null && next < c.end) c.copy(end = maxOf(c.start + 0.3, next)) else c
        }
    }

    // ------------------------------------------------------------ retiming

    private fun payloadOf(body: JsonObject): JsonObject =
        (body["Content"] as? JsonObject) ?: body

    private fun itemsOf(doc: JsonObject): List<JsonElement> {
        for (k in listOf("Content", "Lines")) (doc[k] as? JsonArray)?.let { return it }
        return emptyList()
    }

    private class Base(val line: Int, val t: Double?, val w: String)

    /**
     * The lyrics' words as (line index, seconds, word); null past a line's first
     * word where the words have no times of their own (an even spread would be
     * a guess, and guesses skew the shift).
     */
    private fun baseWords(items: List<JsonElement>): List<Base> {
        val out = ArrayList<Base>()
        items.forEachIndexed { i, el ->
            val it = el as? JsonObject ?: return@forEachIndexed
            val start = lineStart(it) ?: return@forEachIndexed
            val syls = ((it["Lead"] as? JsonObject)?.get("Syllables") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            if (syls.isNotEmpty() && syls.all { s -> (s["StartTime"] as? JsonPrimitive)?.doubleOrNull != null }) {
                var word = StringBuilder(); var at: Double? = null
                for (s in syls) {
                    if (at == null) at = s.num("StartTime")
                    word.append(s.str("Text"))
                    val part = (s["IsPartOfWord"] as? JsonPrimitive)?.booleanOrNull ?: false
                    if (!part) {
                        for (w in tokens(word.toString())) out += Base(i, at, w)
                        word = StringBuilder(); at = null
                    }
                }
                if (word.isNotEmpty()) for (w in tokens(word.toString())) out += Base(i, at, w)
                return@forEachIndexed
            }
            tokens(lineText(it)).forEachIndexed { k, w -> out += Base(i, if (k == 0) start else null, w) }
        }
        return out
    }

    private class Anchor(val b: Double, val v: Double, val weight: Double)

    /**
     * The best in-order pairing of the lyrics' words with timed caption words,
     * as anchors. Candidates are word pairs that also agree on the next word.
     * The chain counts anchors and pays [JUMP] for every change of shift, so
     * one steady shift wins.
     */
    private fun chain(base: List<Base>, theirs: List<Heard>, weight: Double): List<Anchor> {
        val nxt = HashMap<Pair<String, String>, MutableList<Int>>()
        theirs.forEachIndexed { j, h -> nxt.getOrPut(h.w to h.follow) { ArrayList() }.add(j) }
        data class Cand(val i: Int, val j: Int, val d: Double)
        val cands = ArrayList<Cand>()
        for (i in 0 until base.size - 1) {
            val t = base[i].t ?: continue
            for (j in nxt[base[i].w to base[i + 1].w].orEmpty()) cands += Cand(i, j, theirs[j].t - t)
        }
        cands.sortWith(compareBy<Cand>({ it.i }, { it.j }, { it.d }))
        val best = DoubleArray(cands.size); val back = IntArray(cands.size)
        for (k in cands.indices) {
            val (i, j, d) = cands[k]
            var score = weight; var prev = -1
            var p = k - 1
            while (p > maxOf(-1, k - 400)) {               // nearby predecessors are enough
                val c = cands[p]
                if (c.i < i && c.j < j) {
                    val s = best[p] + weight - (if (Math.abs(c.d - d) > TOL) JUMP else 0.0)
                    if (s > score) { score = s; prev = p }
                }
                p--
            }
            best[k] = score; back[k] = prev
        }
        if (cands.isEmpty()) return emptyList()
        var k = best.indices.maxByOrNull { best[it] }!!   // the first of the best, as Python's max
        val out = ArrayList<Anchor>()
        while (k >= 0) {
            val c = cands[k]
            val t = base[c.i].t!!
            out += Anchor(t, t + c.d, weight)
            k = back[k]
        }
        return out.reversed()
    }

    private fun median(xs: List<Double>): Double {
        val s = xs.sorted(); val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }

    private fun stretches(base: List<Base>, caps: Caps): List<Run> {
        val cw = caps.words
        val words = cw.mapIndexed { k, (t, w) -> Heard(t, w, if (k + 1 < cw.size) cw[k + 1].second else "") }
        val firsts = caps.lines.mapNotNull { (start, _, text) ->
            val ws = text.split(" ").filter { it.isNotEmpty() }
            if (ws.size >= 2) Heard(start, ws[0], ws[1]) else null
        }
        val anchors = (chain(base, words, 1.0) + chain(base, firsts, 2.0))
            .sortedWith(compareBy<Anchor>({ it.b }, { it.v }, { it.weight }))
        class A(val b: Double, val d: Double, val w: Double)
        val runs = ArrayList<MutableList<A>>()
        for (a in anchors) {
            val d = a.v - a.b
            if (runs.isNotEmpty() && Math.abs(d - median(runs.last().map { it.d })) <= TOL) runs.last() += A(a.b, d, a.weight)
            else runs += mutableListOf(A(a.b, d, a.weight))
        }
        val kept = ArrayList<MutableList<A>>()
        for (r in runs.filter { r -> r.sumOf { it.w } >= MIN_WEIGHT }) {
            if (kept.isNotEmpty() && Math.abs(median(kept.last().map { it.d }) - median(r.map { it.d })) <= TOL / 2)
                kept.last() += r            // the same shift either side of a stretch too thin to count
            else kept += r
        }
        return kept.map { r -> Run(r.first().b, r.last().b, r3(median(r.map { it.d }))) }
    }

    /** [(first, last, shift)] for a document against its video's captions. */
    fun stretches(body: JsonObject, caps: Caps): List<Run> {
        val base = baseWords(itemsOf(payloadOf(body)))
        if (base.isEmpty() || caps.isEmpty()) return emptyList()
        return stretches(base, caps)
    }

    /** How much later the video has the moment [t] of the lyrics: its stretch's, or the nearest one's. */
    fun shiftAt(runs: List<Run>, t: Double): Double = runs.minByOrNull { r ->
        if (r.first - TOL <= t && t <= r.last + TOL) 0.0 else minOf(Math.abs(t - r.first), Math.abs(t - r.last))
    }!!.shift

    private fun shift(node: JsonElement, by: Double): JsonElement = when (node) {
        is JsonObject -> JsonObject(node.mapValues { (k, v) ->
            if ((k == "StartTime" || k == "EndTime") && v is JsonPrimitive && !v.isString && v.doubleOrNull != null)
                JsonPrimitive(r3(v.double + by))
            else if (v is JsonObject || v is JsonArray) shift(v, by) else v
        })
        is JsonArray -> JsonArray(node.map { shift(it, by) })
        else -> node
    }

    /** The document on the video's clock, or null where the captions say nothing about it. */
    fun retime(body: JsonObject, caps: Caps): JsonObject? {
        val base = baseWords(itemsOf(payloadOf(body)))
        if (base.isEmpty() || caps.isEmpty()) return null
        return shifted(body, stretches(base, caps))
    }

    /**
     * The document with each line moved by its stretch's shift; null where every
     * shift is too small to matter. An envelope stays an envelope.
     */
    fun shifted(body: JsonObject, runs: List<Run>): JsonObject? {
        if (runs.isEmpty() || runs.all { Math.abs(it.shift) < SHIFT_MIN }) return null
        val doc = payloadOf(body)
        val key = listOf("Content", "Lines").firstOrNull { doc[it] is JsonArray } ?: return null
        val moved = JsonArray(itemsOf(doc).map { el ->
            val start = (el as? JsonObject)?.let { lineStart(it) }
            if (start != null) shift(el, shiftAt(runs, start)) else el
        })
        val its = moved.filterIsInstance<JsonObject>()
        val starts = its.mapNotNull { lineStart(it) }
        val ends = its.mapNotNull { (it["EndTime"] as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull }
        val out = doc.toMutableMap()
        out[key] = moved
        if (starts.isNotEmpty() && (doc["StartTime"] as? JsonPrimitive)?.doubleOrNull != null) out["StartTime"] = JsonPrimitive(starts.min())
        if (ends.isNotEmpty() && (doc["EndTime"] as? JsonPrimitive)?.doubleOrNull != null) out["EndTime"] = JsonPrimitive(ends.max())
        out["_yt_shift"] = JsonArray(runs.map { JsonArray(listOf(JsonPrimitive(it.first), JsonPrimitive(it.last), JsonPrimitive(it.shift))) })
        val newDoc = JsonObject(out)
        return if (body["Content"] is JsonObject) JsonObject(body + ("Content" to newDoc)) else newDoc
    }
}
