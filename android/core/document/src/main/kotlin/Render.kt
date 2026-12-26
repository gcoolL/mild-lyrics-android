package lyrics.document

import kotlinx.serialization.json.*

/**
 * A document written back out, as TTML or as one of the plain formats.
 *
 * Ported from `render_ttml` and `render` in `aligner/spicy_lyrics.py`. String
 * concatenation there and string concatenation here, deliberately: the output
 * is compared byte for byte against the desktop's, and a serialiser that
 * tidied the attribute order or the self-closing tags would be a different
 * file that happened to parse the same.
 */

private val TTML_NS = linkedMapOf(
    "xmlns" to "http://www.w3.org/ns/ttml",
    "xmlns:ttm" to "http://www.w3.org/ns/ttml#metadata",
    "xmlns:itunes" to "http://music.apple.com/lyric-ttml-internal",
)
private const val ITUNES_NS = "http://music.apple.com/lyric-ttml-internal"
private const val AMLL_NS = "http://www.example.com/ns/amll"

private val LABELS = listOf(
    "Title" to "musicName", "Artist" to "artists",
    "Album" to "album", "SyncedBy" to "ttmlAuthor",
)

/** Python's `xml.sax.saxutils.escape`: the three that must go, and no more. */
internal fun escape(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * Python's `xml.sax.saxutils.quoteattr`, quotes included.
 *
 * It picks the quote character to suit the value and spells out the three
 * whitespace characters an attribute would otherwise lose.
 */
internal fun quoteattr(data: String): String {
    val s = escape(data).replace("\n", "&#10;").replace("\r", "&#13;")
        .replace("\t", "&#9;")
    return when {
        !s.contains('"') -> "\"$s\""
        !s.contains('\'') -> "'$s'"
        else -> "\"" + s.replace("\"", "&quot;") + "\""
    }
}

/** Seconds -> MM:SS.mmm, or H:MM:SS.mmm past the hour. */
fun ttmlTs(sec: Double): String {
    // Floored as the desktop's are: a line moved before 0:00 is "-1:59:59.949", which both read back.
    val ms = pyRoundDoc(sec * 1000.0)
    val h = Math.floorDiv(ms, 3_600_000L)
    var rem = Math.floorMod(ms, 3_600_000L)
    val m = rem / 60_000
    rem %= 60_000
    val s = rem / 1000
    val msec = rem % 1000
    return if (h != 0L) "%d:%02d:%02d.%03d".format(h, m, s, msec)
           else "%02d:%02d.%03d".format(m, s, msec)
}

/** Seconds -> [mm:ss.xx] (line tag) or <mm:ss.xx> (word tag). */
fun ts(sec: Double, brackets: String = "[]"): String {
    val ms = pyRoundDoc(sec * 1000.0)
    return "%c%02d:%02d.%02d%c".format(
        brackets[0], Math.floorDiv(ms, 60000L), Math.floorMod(Math.floorDiv(ms, 1000L), 60L), Math.floorMod(ms, 1000L) / 10, brackets[1])
}

/** Python's `round`: a half goes to the even neighbour. */
internal fun pyRoundDoc(x: Double): Long = Math.rint(x).toLong()

/**
 * A line's times, widened to hold every voice actually drawn inside it.
 *
 * The <p> used to be timed from the Lead alone. That was right while an ad-lib
 * could only be placed inside the lead's own frames, and wrong the moment one
 * could be placed after the line it answers: over 278 songs, 3135 ad-libs
 * ended up sounding after the <p> containing them had declared itself
 * finished, by a median of 1.53s. A player lights a line and then sweeps its
 * syllables; a syllable outside the line it belongs to has no reading.
 */
internal fun covering(item: JsonObject, lead: JsonObject?, background: Boolean,
                      until: Double?): Pair<Double?, Double?> {
    var b = lead?.number("StartTime") ?: item.number("StartTime")
    var e = lead?.number("EndTime") ?: item.number("EndTime")
    if (!background) return b to e
    val own = e
    for (g in groupsOf(item["Background"])) {
        if ((g["Syllables"] as? JsonArray).isNullOrEmpty()) continue
        val gs = g.number("StartTime")
        val ge = g.number("EndTime")
        if (gs != null && (b == null || gs < b!!)) b = gs
        if (ge != null && (e == null || ge > e!!)) e = ge
    }
    if (until != null && e != null && b != null && until > b!! && e!! > until)
        e = if (own == null) until else maxOf(until, own)
    return b to e
}

private fun tattrs(start: Double?, end: Double?): String {
    var out = ""
    if (start != null) out += " begin=\"${ttmlTs(start)}\""
    if (end != null) out += " end=\"${ttmlTs(end)}\""
    return out
}

private fun tattrs(obj: JsonObject?): String =
    tattrs(obj?.number("StartTime"), obj?.number("EndTime"))

private fun sylsOf(group: JsonObject?): List<JsonObject> =
    (group?.get("Syllables") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

/**
 * Syllables -> <span> run, spaced per IsPartOfWord.
 *
 * The text is written trimmed, because a syllable's own padding would draw
 * twice over the gap the flag already asks for. [wordEnds] reads the break out
 * of the padding first, so a source that spells the gap in the text instead of
 * the flag still exports with its words apart.
 */
private fun spans(group: JsonObject?): String {
    val syls = sylsOf(group)
    val out = StringBuilder()
    for ((i, s) in syls.withIndex()) {
        val raw = (s["Text"] as? JsonPrimitive)?.content ?: ""
        val nxt = if (i + 1 < syls.size)
            (syls[i + 1]["Text"] as? JsonPrimitive)?.content ?: "" else ""
        out.append("<span${tattrs(s)}>${escape(trim(raw))}</span>")
        if (i < syls.size - 1 &&
            (!(s["IsPartOfWord"] as? JsonPrimitive).truthy() || wordEnds(raw, nxt)))
            out.append(" ")
    }
    return out.toString()
}

private fun JsonObject.reading(): String = trim((this["TransliteratedText"] as? JsonPrimitive)?.contentOrNull ?: "").trim()

/** The [spans] run carrying each syllable's reading, one span per syllable, empty where there is none. */
private fun romanSpans(group: JsonObject?): String {
    val syls = sylsOf(group)
    val out = StringBuilder()
    for ((i, s) in syls.withIndex()) {
        val raw = (s["Text"] as? JsonPrimitive)?.content ?: ""
        val nxt = (syls.getOrNull(i + 1)?.get("Text") as? JsonPrimitive)?.content ?: ""
        out.append("<span${tattrs(s)}>${escape(s.reading())}</span>")
        if (i < syls.size - 1 && (!(s["IsPartOfWord"] as? JsonPrimitive).truthy() || wordEnds(raw, nxt))) out.append(" ")
    }
    return out.toString()
}

private fun hasRoman(group: JsonObject?): Boolean = sylsOf(group).any { it.reading().isNotEmpty() }

/** A group's reading as one line of text: its own, or its syllables' where every one that needs one has it. */
private fun lineRoman(group: JsonObject?, item: JsonObject? = null): String {
    for (src in listOf(group, item)) src?.reading()?.let { if (it.isNotEmpty()) return it }
    val syls = sylsOf(group)
    fun text(y: JsonObject) = (y["Text"] as? JsonPrimitive)?.content ?: ""
    if (!hasRoman(group) || syls.any { SCRIPTED_LETTERS.containsMatchIn(text(it)) && it.reading().isEmpty() }) return ""
    return joinReadings(syls.map(::text), syls.map { it.reading() }, syls.map { (it["IsPartOfWord"] as? JsonPrimitive).truthy() })
}

private fun JsonPrimitive?.truthy(): Boolean =
    this != null && this !is JsonNull && this.booleanOrNull != false &&
        this.content !in setOf("", "0", "null", "false")

/**
 * Whether this group has anything the flat line text cannot say.
 *
 * A timing, or a word cut into pieces. Without either, spans would only be the
 * whitespace between the words written a second way -- and a line-timed
 * document that spelled every line out in untimed spans would no longer look
 * like the line-timed document it is.
 */
private fun worthSpans(group: JsonObject?): Boolean = sylsOf(group).any {
    it.number("StartTime") != null || (it["IsPartOfWord"] as? JsonPrimitive).truthy()
}

/** The lines of a document, under whichever key it keyed them. */
private fun linesOf(doc: JsonObject): List<JsonObject>? {
    for (k in listOf("Content", "Lines")) {
        val arr = doc[k] as? JsonArray ?: continue
        if (arr.isNotEmpty()) return arr.filterIsInstance<JsonObject>()
    }
    return null
}

/** One document as Apple Music / AMLL-shaped TTML. */
fun renderTtml(body: JsonObject?, background: Boolean = true): String {
    val doc = payload(body)
    val items = linesOf(doc)
        ?: throw IllegalArgumentException(
            "no lines in cache entry (Type=${doc["Type"]}, keys=${doc.keys.sorted()})")
    val typ = (doc["Type"] as? JsonPrimitive)?.content
    val timing = when (typ) {
        "Syllable" -> "Word"; "Line" -> "Line"; "Static" -> "None"; else -> "Line"
    }
    val dual = items.any { (it["OppositeAligned"] as? JsonPrimitive).truthy() }

    val rows = mutableListOf<String>()
    val covers = mutableListOf<Pair<Double?, Double?>>()
    val translit = mutableListOf<String>()
    for ((idx, item) in items.withIndex()) {
        val n = idx + 1
        val agent = if ((item["OppositeAligned"] as? JsonPrimitive).truthy()) "v2" else "v1"
        val attrs = " ttm:agent=\"$agent\" itunes:key=\"L$n\""
        val lead = item["Lead"] as? JsonObject
        val bg = (if (background) groupsOf(item["Background"]) else emptyList()).filter {
            !(it["Syllables"] as? JsonArray).isNullOrEmpty() ||
                ((it["Text"] as? JsonPrimitive)?.content ?: "").isNotBlank()
        }
        val nxt = items.getOrNull(n)
        val until = nxt?.let {
            (it["Lead"] as? JsonObject)?.number("StartTime") ?: it.number("StartTime")
        }
        val cover = covering(item, lead, background && timing == "Word", until)
        covers.add(cover)
        val times = if (timing == "None") "" else tattrs(cover.first, cover.second)
        var inner = if (worthSpans(lead)) spans(lead) else escape(lineText(item))
        fun xRoman(said: String) = if (said.isEmpty()) "" else "<span ttm:role=\"x-roman\">${escape(said)}</span>"
        inner += xRoman(lineRoman(lead, item))
        val per = StringBuilder(if (lead != null) romanSpans(lead) else "")
        for (g in bg) {
            per.append("<span ttm:role=\"x-bg\"${tattrs(g)}>${romanSpans(g)}</span>")
            val inside = (if (!(g["Syllables"] as? JsonArray).isNullOrEmpty()) spans(g)
                else escape(trim((g["Text"] as? JsonPrimitive)?.content ?: ""))) + xRoman(lineRoman(g))
            val piece = "<span ttm:role=\"x-bg\"${tattrs(g)}>$inside</span>"
            // A lead-in with no stamp of its own is sung BEFORE the line, so it
            // is written before it; anything else follows.
            inner = if ((g["LeadIn"] as? JsonPrimitive).truthy() &&
                        g.number("StartTime") == null) piece + inner
                    else inner + piece
        }
        rows.add("<p$times$attrs>$inner</p>")
        if (hasRoman(lead) || bg.any(::hasRoman)) translit.add("<text for=\"L$n\">$per</text>")
    }

    // A declared language is checked against the words rather than trusted:
    // four of the files on this machine say `pcm` over plain English. See
    // [checkLanguage].
    var lang = ((doc["LanguageISO2"] ?: doc["Language"]) as? JsonPrimitive)
        ?.content?.takeIf { it.isNotEmpty() }
    if (lang != null && !(doc["_lang_settled"] as? JsonPrimitive).truthy()) {       // typed in the editor's Song info
        val said = items.take(80).joinToString(" ") { lineText(it) }
        lang = checkLanguage(lang, said).first.ifEmpty { lang }
    }
    val labels = LABELS.mapNotNull { (key, at) ->
        val v = trim((doc[key] as? JsonPrimitive)?.content)
        if (v.isEmpty()) null else "<amll:meta key=\"$at\" value=${quoteattr(v)}/>"
    }.joinToString("")
    var root = TTML_NS.entries.joinToString(" ") { "${it.key}=\"${it.value}\"" }
    if (labels.isNotEmpty()) root += " xmlns:amll=\"$AMLL_NS\""
    root += " itunes:timing=\"$timing\""
    if (lang != null) root += " xml:lang=${quoteattr(lang)}"

    var agents = "<ttm:agent type=\"person\" xml:id=\"v1\"/>"
    if (dual) agents += "<ttm:agent type=\"person\" xml:id=\"v2\"/>"
    val writers = (doc["SongWriters"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content }
        .map { trim(it) }.filter { it.isNotEmpty() }
        .joinToString("") { "<songwriter>${escape(it)}</songwriter>" }
    var meta = "<iTunesMetadata xmlns=\"$ITUNES_NS\">"
    if (writers.isNotEmpty()) meta += "<songwriters>$writers</songwriters>"
    if (translit.isNotEmpty()) meta += "<transliterations><transliteration xml:lang=" +
        quoteattr(romanLang(lang) { items.take(40).joinToString(" ") { lineText(it) } }) +
        ">${translit.joinToString("")}</transliteration></transliterations>"
    meta += "</iTunesMetadata>$labels"

    // The div spans what its <p>s span, backing vocals included.
    val starts = covers.mapNotNull { it.first }
    val ends = covers.mapNotNull { it.second }
    val dur = doc.number("EndTime") ?: ends.maxOrNull()
    val bodyAttr = if (dur != null) " dur=\"${ttmlTs(dur)}\"" else ""
    val divAttr = if (starts.isNotEmpty() && ends.isNotEmpty())
        " begin=\"${ttmlTs(starts.min())}\" end=\"${ttmlTs(ends.max())}\"" else ""

    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
        "<tt $root>" +
        "<head><metadata>$agents$meta</metadata></head>\n" +
        "<body$bodyAttr><div$divAttr>\n${rows.joinToString("\n")}\n</div></body></tt>"
}

/** Render one Lead/Background group as inline <ts>-tagged syllables (A2). */
private fun syllableGroup(group: JsonObject?): String {
    val syls = sylsOf(group)
    val out = StringBuilder()
    for ((i, s) in syls.withIndex()) {
        val start = s.number("StartTime")
        val tag = if (start != null) ts(start, "<>") else ""
        val raw = (s["Text"] as? JsonPrimitive)?.content ?: ""
        val nxt = if (i + 1 < syls.size)
            (syls[i + 1]["Text"] as? JsonPrimitive)?.content ?: "" else ""
        val ends = !(s["IsPartOfWord"] as? JsonPrimitive).truthy() || wordEnds(raw, nxt)
        out.append(tag).append(trim(raw)).append(if (ends) " " else "")
    }
    val body = out.toString().trimEnd()
    val end = group?.number("EndTime")
    return body + (if (end != null) ts(end, "<>") else "")
}

/** Enhanced LRC (A2): [line]<syl>text<syl>text... Falls back to line-level. */
fun elrcLine(item: JsonObject, background: Boolean = false): String {
    val start = lineStart(item)
    val head = if (start != null) ts(start) else ""
    val lead = item["Lead"] as? JsonObject
    var body = if (lead != null && !(lead["Syllables"] as? JsonArray).isNullOrEmpty())
        syllableGroup(lead) else lineText(item)
    if (background) {
        val extra = groupsOf(item["Background"]).map { g ->
            if (!(g["Syllables"] as? JsonArray).isNullOrEmpty()) syllableGroup(g)
            else (g["Text"] as? JsonPrimitive)?.content ?: ""
        }.filter { it.isNotEmpty() }
        if (extra.isNotEmpty()) body = body + " " + extra.joinToString(" ") { "($it)" }
    }
    return head + body
}

/** One document in [fmt]: ttml, elrc, lrc, json or text. */
fun render(body: JsonObject?, fmt: String, background: Boolean = false): String {
    if (fmt == "json") return PRETTY.encodeToString(JsonObject.serializer(), body ?: JsonObject(emptyMap()))
    if (fmt == "ttml") return renderTtml(body, true)
    val doc = payload(body)
    val items = linesOf(doc)
        ?: throw IllegalArgumentException(
            "no lines in cache entry (Type=${doc["Type"]}, " +
                "keys=${doc.keys.sorted()}); use --format json to inspect")
    if (fmt == "text") return items.joinToString("\n") { lineText(it, background) }
    if (fmt == "lrc" || fmt == "elrc") {
        val rows = mutableListOf<String>()
        for ((key, tag) in listOf("id" to "id", "Language" to "la", "source" to "re")) {
            val v = (doc[key] as? JsonPrimitive)?.content
            if (!v.isNullOrEmpty()) rows.add("[$tag:$v]")
        }
        for (i in items) {
            if (fmt == "elrc") rows.add(elrcLine(i, background))
            else {
                val sec = lineStart(i)
                val txt = lineText(i, background)
                rows.add(if (sec == null) txt else ts(sec) + txt)
            }
        }
        return rows.joinToString("\n")
    }
    throw IllegalArgumentException(fmt)
}

private val PRETTY = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}
