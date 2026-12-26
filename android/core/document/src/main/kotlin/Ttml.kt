package lyrics.document

import kotlinx.serialization.json.*

/**
 * Apple-style TTML into the document shape the rest of the project reads.
 *
 * Ported from `parse_ttml` and its cast in `aligner/lyric_sources.py`. Almost
 * every branch here is a specific file that was got wrong once, so the shape
 * of the code is the record of that -- this is a transcription, and the
 * goldens are 59 hand-timed documents the desktop has already answered for.
 */

private typealias Dict = MutableMap<String, Any?>

private const val SLACK = 0.25

private val PAIRS = mapOf(
    "(" to ")", "[" to "]", "（" to "）", "「" to "」", "【" to "】")

private val AMLL_LABELS = mapOf(
    "musicName" to "Title", "artists" to "Artist", "album" to "Album")

/** Chinese and Japanese, which are written with no space between words. */
private val CJK = Regex("[぀-ヿ⺀-⿟㐀-䶿一-鿿]")

private val CLOCK = Regex("(\\d+(?:\\.\\d+)?)(ms|s|m|h)?")

/** A TTML clock value in seconds. Handles h:mm:ss.mmm, mm:ss.mmm, 12.5s, 300ms. */
internal fun secs(v: String?): Double? {
    val s = (v ?: return null).trim()
    if (s.isEmpty()) return null
    CLOCK.matchEntire(s)?.let { m ->
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        return n * when (m.groupValues[2]) {
            "ms" -> 0.001; "s" -> 1.0; "m" -> 60.0; "h" -> 3600.0; else -> 1.0
        }
    }
    val parts = s.split(":")
    if (parts.size !in 2..3) return null
    val nums = parts.map { it.toDoubleOrNull() ?: return null }.toMutableList()
    while (nums.size < 3) nums.add(0, 0.0)
    return nums[0] * 3600 + nums[1] * 60 + nums[2]
}

private fun latin(s: String) = s.any { it.code < 128 && it.isLetter() }

private const val OPENS = "«“¿¡([{"
private const val CLOSES = "»”)]}"

/**
 * Whether a space belongs between these two spans whatever the file says.
 *
 * Two spans written back to back are a file saying they spell ONE word --
 * "Couldn't" cut into "Couldn" and "'t". That cannot be true of every pair: an
 * opening quotation mark never sits against the word in front of it. Only the
 * unambiguous marks, and the exclusions are the point -- U+2019 is left out
 * because it is the apostrophe in "don't" far more often than it is a quote,
 * and the CJK brackets because they take no spaces at all.
 */
private fun apart(a: String, b: String) =
    a.isNotEmpty() && b.isNotEmpty() && (b[0] in OPENS || a[a.length - 1] in CLOSES)

private fun Dict.num(key: String): Double? = this[key] as? Double

/**
 * Re-time syllables stamped somewhere the line is not.
 *
 * Community submissions carry the odd syllable stamped 00:00.000 in the middle
 * of a fine line; rendered as-is the fill jumps back to the start of the song.
 * Runs that land outside the LINE get interpolated across the gap their sane
 * neighbours leave -- outside the line, not merely out of turn, because
 * syllables inside a line overlap each other on purpose.
 */
private fun repair(syls: MutableList<Dict>, begin: Double?, end: Double?): MutableList<Dict> {
    val timed = syls.filter { it["StartTime"] is Double }.toMutableList()
    if (timed.size != syls.size) {
        if (timed.isNotEmpty()) repair(timed, begin, end)
        return syls
    }
    val first = begin?.minus(SLACK)
    val last = end?.plus(SLACK)
    val good = mutableListOf<Int>()
    var after: Double? = null
    for ((i, y) in syls.withIndex()) {
        val st = y.num("StartTime")!!
        val en = y.num("EndTime")!!
        if (en < st) continue
        val fits = if (first != null) st >= first && (last == null || st <= last)
                   else after == null || st >= after!!
        if (fits) { good.add(i); after = st }
    }
    if (good.size == syls.size) return syls
    val ok = good.toSet()
    for ((i, y) in syls.withIndex()) {
        if (i in ok) continue
        var lo = (i - 1 downTo 0).firstOrNull { it in ok }?.let { syls[it].num("EndTime") }
        var up = (i + 1 until syls.size).firstOrNull { it in ok }?.let { syls[it].num("StartTime") }
        if (lo == null && up == null) continue
        lo = lo ?: up!!
        up = up ?: lo
        up = maxOf(lo, up)
        var run = syls.indices.filter {
            it !in ok && (it == i || (syls[it].num("StartTime") ?: -1.0) in lo..up)
        }
        run = run.filter { j ->
            (minOf(j, i) until maxOf(j, i)).none { k -> k in ok }
        }
        val k = run.indexOf(i)
        val n = maxOf(run.size, 1)
        y["StartTime"] = lo + (up - lo) * k / n
        y["EndTime"] = lo + (up - lo) * (k + 1) / n
    }
    return syls
}

/**
 * Timed spans into syllables, with word breaks taken from the spacing.
 *
 * TTML has no word flag; a well-formed file puts whitespace between the spans
 * that end a word and none between the spans inside one. Some of amll's older
 * hand-made submissions space nothing at all, which read by that rule spells
 * "Couldn'tbeathersmile" -- so where the file never spaces anything, each span
 * is a word instead. Not for CJK, which genuinely runs together.
 */
private fun syllables(parent: El, spaced: Boolean): MutableList<Dict> {
    val out = mutableListOf<Dict>()
    var spans = parent.children.filter { it.tag == "span" && it.attr("role") == null }
    // A span with no begin is still a syllable -- a file being written carries
    // its words long before it carries a timing. Only where the <p> holds no
    // loose text of its own, though: a paragraph mixing plain words with a
    // span or two is writing a sentence, not spelling one out.
    if (spans.none { secs(it.attr("begin")) != null } && parent.text.trim().isNotEmpty()) {
        spans = emptyList()
    }
    for ((i, sp) in spans.withIndex()) {
        val s = secs(sp.attr("begin"))
        val e = secs(sp.attr("end"))
        var text = sp.itertext()
        val tail = sp.tail
        if (tail.trim().isNotEmpty()) text += tail.trimEnd()
        val nxt = if (i + 1 < spans.size) spans[i + 1].itertext() else ""
        var part = if (spaced) {
            !(tail.isNotEmpty() && tail != tail.trim())
        } else if (!(latin(text) || latin(nxt))) {
            true
        } else {
            text.none { it.isLetterOrDigit() } || (nxt.isNotEmpty() && !nxt[0].isLetterOrDigit())
        }
        if (part && apart(text, nxt)) part = false
        val y: Dict = linkedMapOf("Text" to text, "IsPartOfWord" to part)
        if (s != null) {
            y["StartTime"] = s
            y["EndTime"] = e ?: s
        }
        out.add(y)
    }
    if (out.isNotEmpty()) out[out.size - 1]["IsPartOfWord"] = false
    return repair(out, secs(parent.attr("begin")), secs(parent.attr("end")))
}

/** The same peel as [unwrap], for an ad-lib written as one piece of text. */
fun unbracket(text: String): String {
    val close = PAIRS[text.take(1)]
    if (close != null && text.length > 2 && text.endsWith(close)) {
        return text.substring(1, text.length - 1).trim().ifEmpty { text }
    }
    return text
}

/**
 * Peel the brackets off a backing vocal.
 *
 * Apple writes backing vocals with the parentheses baked into the text: "(For"
 * ... "you)". The player draws them as their own indented line and adds
 * brackets itself, so leaving these in shows one convention's punctuation
 * inside the other's layout. Only stripped where they pair up across the
 * group, so a line that genuinely contains a bracket is left alone.
 */
private fun unwrap(syls: MutableList<Dict>): MutableList<Dict> {
    if (syls.isEmpty()) return syls
    val head = syls.first()["Text"] as? String ?: ""
    val tail = syls.last()["Text"] as? String ?: ""
    val close = PAIRS[head.take(1)] ?: return syls
    if (!tail.endsWith(close)) return syls
    if (syls.size == 1 && head.length < 3) return syls
    syls.first()["Text"] = head.substring(1)
    val last = syls.last()["Text"] as String
    syls.last()["Text"] = last.substring(0, last.length - 1)
    val kept = syls.filter { ((it["Text"] as? String) ?: "").trim().isNotEmpty() }.toMutableList()
    return if (kept.isEmpty()) syls else kept
}

private fun group(el: El, spaced: Boolean, bg: Boolean = false): Dict {
    var syls = syllables(el, spaced)
    if (bg) syls = unwrap(syls)
    val g: Dict = linkedMapOf("Syllables" to syls)
    var s = secs(el.attr("begin"))
    var e = secs(el.attr("end"))
    val stamps = syls.filter { it["StartTime"] is Double }
    if (s == null && stamps.isNotEmpty()) s = stamps.first().num("StartTime")
    val ends = stamps.mapNotNull { it.num("EndTime") }
    if (e == null && ends.isNotEmpty()) e = ends.max()
    if (s != null) g["StartTime"] = s
    if (e != null) g["EndTime"] = e
    return g
}

/**
 * Drop timings that are not really timings.
 *
 * Lyrics+ hands back plain, unsynced lyrics in the same timed shape as
 * everything else, with every line stamped 00:00.000. Taken at face value that
 * is a document where the whole song happens at once.
 */
/** Drop timings that are not really timings. Shared with the providers. */
internal fun destamp(items: MutableList<Dict>): MutableList<Dict> {
    val starts = items.mapNotNull { it.num("StartTime") }
    if (starts.isEmpty()) return items
    if (starts.toSet().size > 1 || starts.size < 2) return items
    val out = items.mapNotNull { i ->
        val kept: Dict = linkedMapOf()
        for ((k, v) in i) if (k !in setOf("StartTime", "EndTime", "Lead", "Background")) kept[k] = v
        if (((kept["Text"] as? String) ?: "").trim().isNotEmpty()) kept else null
    }.toMutableList()
    return if (out.isEmpty()) items else out
}

/** The words a run of syllables spells; the gap comes from IsPartOfWord. */
private fun syllablesText(syls: List<Dict>): String {
    val out = StringBuilder()
    for (s in syls) {
        val text = (s["Text"] as? String) ?: ""
        if (s["IsPartOfWord"] == true) out.append(text) else out.append(trim(text)).append(' ')
    }
    return out.toString().trim()
}

/** The voices the header declares, in the order it declares them. */
private fun agents(root: El): List<String> {
    val head = root.children.firstOrNull { it.tag == "head" } ?: root
    val out = mutableListOf<String>()
    for (el in head.iter()) {
        if (el.tag != "agent") continue
        val got = el.attr("id")
        if (got != null && got !in out) out.add(got)
    }
    return out
}

/** Who wrote the song, who timed this copy, and what song it is. */
private fun credits(root: El): Triple<List<String>, String, Map<String, String>> {
    val head = root.children.firstOrNull { it.tag == "head" } ?: root
    val writers = mutableListOf<String>()
    var maker = ""
    var login = ""
    var uid = ""
    val seen = mutableSetOf<String>()
    val said = linkedMapOf<String, String>()
    for (el in head.iter()) {
        val tag = el.tag
        val text = el.text.trim()
        if (tag == "songwriter" && text.isNotEmpty() && text.lowercase() !in seen) {
            seen.add(text.lowercase())
            writers.add(text)
        } else if (tag == "curator" && text.isNotEmpty()) {
            if (maker.isEmpty()) maker = text
        } else if (tag == "meta") {
            val key = el.attr("key")
            val value = (el.attr("value") ?: "").trim()
            if (key == "ttmlAuthorGithubLogin" || key == "ttmlAuthor") {
                if (maker.isEmpty()) maker = value
                if (key == "ttmlAuthorGithubLogin" && login.isEmpty()) login = value
            } else if (key == "ttmlAuthorGithub" && value.isNotEmpty() && value.all { it.isDigit() }) {
                if (uid.isEmpty()) uid = "github:$value"
            } else if (key != null && AMLL_LABELS.containsKey(key) && value.isNotEmpty()) {
                said.putIfAbsent(AMLL_LABELS[key]!!, value)
            }
        }
    }
    if (maker.isNotEmpty() && uid.isNotEmpty()) said["_maker_id"] = uid
    // amll-ttml-db names its maker by GitHub login: their profile is the
    // credit's link, as Spicy's own `url` is for its contributors.
    if (maker.isNotEmpty() && maker == login && Regex("[A-Za-z0-9-]+").matches(login))
        said["_maker_url"] = "https://github.com/$login"
    return Triple(writers, maker, said)
}

private typealias Said = List<Pair<String, Double?>>

/** Apple's per-syllable readings by line key: the lead's, and each backing voice's. */
private fun translits(root: El): Map<String, Pair<Said, List<Said>>> {
    val out = HashMap<String, Pair<Said, List<Said>>>()
    for (el in root.iter()) {
        if (el.tag != "text") continue
        val key = el.attr("for")?.takeIf { it.isNotEmpty() } ?: continue
        fun said(x: El) = x.itertext().trim() to secs(x.attr("begin"))
        val spans = el.children.filter { it.tag == "span" }
        out.putIfAbsent(key, spans.filter { it.attr("role").isNullOrEmpty() }.map(::said) to
            spans.filter { it.attr("role") == "x-bg" }
                .map { bg -> bg.children.filter { it.tag == "span" && it.attr("role").isNullOrEmpty() }.map(::said) })
    }
    return out
}

/** The reading an amll-ttml-db file gives a whole line or backing run. */
private fun xRoman(el: El): String = el.children.filter { it.tag == "span" && it.attr("role") == "x-roman" }
    .map { it.itertext().trim().split(Regex("\\s+")).joinToString(" ") }.firstOrNull { it.isNotEmpty() } ?: ""

/** Hang readings on syllables: by position when the counts agree, and by start time when they do not. */
private fun pairRoman(syls: List<Dict>, said: Said) {
    if (said.isEmpty() || syls.isEmpty()) return
    if (said.size == syls.size) {
        for ((y, r) in syls.zip(said)) if (r.first.isNotEmpty()) y["TransliteratedText"] = r.first
        return
    }
    val at = HashMap<Long, String>()
    for ((r, t) in said) if (r.isNotEmpty() && t != null) at.putIfAbsent(Math.round(t * 1000), r)
    for (y in syls) y.num("StartTime")?.let { at[Math.round(it * 1000)] }?.let { y["TransliteratedText"] = it }
}

private const val GLUED_LETTERS = 20

/**
 * Whether some line's Latin spans, read unspaced, run into a word too long to
 * be one: the sign of a file that never spaces, not of a few split words.
 */
private fun runsOn(paras: List<El>): Boolean {
    for (p in paras) for (parent in listOf(p) + p.children.filter { it.attr("role") == "x-bg" }) {
        var run = 0
        for (sp in parent.children) {
            if (sp.tag != "span" || !sp.attr("role").isNullOrEmpty()) continue
            val text = sp.itertext()
            run = if (latin(text)) run + text.count { it.isLetter() } else 0
            if (run > GLUED_LETTERS) return true
        }
    }
    return false
}

/** Apple-style TTML into the document shape, or null where it is not one. */
fun parseTtml(xml: String): JsonObject? {
    val root = El.parse(xml) ?: return null

    val paras = root.iter().filter { it.tag == "p" }.toList()
    if (paras.isEmpty()) return null

    val lineAgents = paras.map { it.attr("agent") }
    val used = lineAgents.filterNotNull().toSet()
    val primary = agents(root).firstOrNull { it in used } ?: lineAgents.firstOrNull { it != null }

    // Whether the file spaces anything at all. Some hand-made submissions space
    // nothing, and reading those by the spacing rule glues every word together.
    val spaced = paras.any { p ->
        p.children.any { it.tag == "span" && it.tail != it.tail.trim() }
    } || !runsOn(paras)
    val readings = translits(root)

    val items = mutableListOf<Dict>()
    var cjk = false
    for (p in paras) {
        val ps = secs(p.attr("begin"))
        val pe = secs(p.attr("end"))
        var lead: Dict? = group(p, spaced)
        val (saidLead, saidBg) = readings[p.attr("key") ?: ""] ?: (emptyList<Pair<String, Double?>>() to emptyList())
        @Suppress("UNCHECKED_CAST")
        pairRoman(lead!!["Syllables"] as List<Dict>, saidLead)
        val bg = mutableListOf<Dict>()
        var ahead = p.text.trim().isEmpty()
        for (sp in p.children) {
            val role = if (sp.tag == "span") sp.attr("role") else null
            if (role == "x-bg") {
                val g = group(sp, spaced, bg = true)
                if (ahead && g["StartTime"] !is Double) g["LeadIn"] = true
                // Before the lead in the <p>: kept for the file's own order (asWritten).
                if (ahead) g["WrittenAhead"] = true
                @Suppress("UNCHECKED_CAST")
                if ((g["Syllables"] as MutableList<Dict>).isEmpty()) {
                    // Its own words, without the reading or translation written inside it.
                    g["Text"] = unbracket((sp.text + sp.children.filter { it.attr("role").isNullOrEmpty() }
                        .joinToString("") { it.itertext() + it.tail }).trim())
                }
                @Suppress("UNCHECKED_CAST")
                if (bg.size < saidBg.size) pairRoman(g["Syllables"] as List<Dict>, saidBg[bg.size])
                xRoman(sp).let { if (it.isNotEmpty()) g["TransliteratedText"] = it }
                @Suppress("UNCHECKED_CAST")
                if ((g["Syllables"] as MutableList<Dict>).isNotEmpty() || !(g["Text"] as? String).isNullOrEmpty()) bg.add(g)
            } else if (sp.tag == "span" && role == null) {
                ahead = false
            }
            if (sp.tail.trim().isNotEmpty()) ahead = false
        }

        @Suppress("UNCHECKED_CAST")
        val leadSyls = lead!!["Syllables"] as MutableList<Dict>
        val text: String
        if (leadSyls.isNotEmpty()) {
            text = syllablesText(leadSyls)
        } else {
            lead = null
            val sb = StringBuilder(p.text)
            for (sp in p.children) {
                sb.append(if (sp.attr("role") != null) "" else sp.itertext())
                sb.append(sp.tail)
            }
            text = sb.toString().trim()
        }
        if (text.trim().isEmpty()) {
            for (g in bg) { g.remove("LeadIn"); g.remove("WrittenAhead") }
            if (bg.isEmpty()) continue
        }
        cjk = cjk || CJK.containsMatchIn(text)

        val item: Dict = linkedMapOf("Text" to text)
        xRoman(p).let { if (it.isNotEmpty()) item["TransliteratedText"] = it }
        if (lead != null) {
            if (ps != null) lead.putIfAbsent("StartTime", ps)
            if (pe != null) lead.putIfAbsent("EndTime", pe)
            item["Lead"] = lead
        }
        if (ps != null) item["StartTime"] = ps
        if (pe != null) item["EndTime"] = pe
        if (bg.isNotEmpty()) item["Background"] = bg
        val agent = p.attr("agent")
        if (primary != null && agent != null && agent != primary) item["OppositeAligned"] = true
        items.add(item)
    }

    if (items.isEmpty()) return null
    val settled = destamp(items)

    @Suppress("UNCHECKED_CAST")
    val worded = settled.any { i ->
        ((i["Lead"] as? Dict)?.get("Syllables") as? List<Dict> ?: emptyList())
            .any { it["StartTime"] is Double }
    }
    val typed = if (worded) "Syllable"
                else if (settled.any { it.containsKey("StartTime") }) "Line" else "Static"

    val doc: Dict = linkedMapOf(
        "Type" to typed,
        (if (typed == "Static") "Lines" else "Content") to settled,
        "HasTransliterations" to cjk,
    )
    root.attr("lang")?.takeIf { it.isNotEmpty() }?.let { doc["Language"] = it }
    val (writers, maker, said) = credits(root)
    if (writers.isNotEmpty()) doc["SongWriters"] = writers
    if (maker.isNotEmpty()) doc["_maker"] = maker
    for ((k, v) in said) doc[k] = v
    return toJson(doc) as JsonObject
}

/** The mutable tree the port builds, as JSON. */
private fun toJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Double -> JsonPrimitive(value)
    is Int -> JsonPrimitive(value)
    is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJson(v) })
    is List<*> -> JsonArray(value.map { toJson(it) })
    else -> JsonPrimitive(value.toString())
}


/**
 * [destamp] over items a provider assembled, rather than ones parsed from XML.
 *
 * Same rule: a document whose stamps never advance is not timed, it is plain
 * words handed over in a timed shape.
 */
fun destampJson(items: List<JsonObject>): List<JsonObject> {
    val starts = items.mapNotNull { (it["StartTime"] as? JsonPrimitive)?.doubleOrNull }
    if (starts.isEmpty()) return items
    if (starts.toSet().size > 1 || starts.size < 2) return items
    val out = items.mapNotNull { i ->
        val kept = i.filterKeys { it !in setOf("StartTime", "EndTime", "Lead", "Background") }
        val text = (kept["Text"] as? JsonPrimitive)?.content ?: ""
        if (text.isNotBlank()) JsonObject(kept) else null
    }
    return if (out.isEmpty()) items else out
}
