package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.*
import java.util.Base64
import java.util.Locale

/**
 * Lyric formats other than TTML (LRC, ELRC, SRT, ASS, KRC, QRC, YRC, LYS, TXT),
 * read and written as the document the rest passes around: the desktop's
 * `lyric_formats.py`. Backing vocals go inline in brackets where a format has
 * no place of its own for them (all but ASS and LYS). A line with no times has
 * nowhere to go in a format that is nothing but times; it is left out and counted.
 */
object Formats {
    /** [key], what the menu calls it, the file's ending, and what it is. */
    data class Format(val key: String, val label: String, val suffix: String, val what: String)

    val all = listOf(
        Format("lrc", "LRC", ".lrc", "Line-timed, read by almost every player."),
        Format("elrc", "Enhanced LRC", ".lrc", "LRC with a time on every word (A2)."),
        Format("ass", "ASS", ".ass", "Karaoke subtitles: \\k per syllable, for Aegisub, mpv and ffmpeg."),
        Format("krc", "KRC", ".krc", "Kugou's word-timed lyric, as plain text."),
        Format("qrc", "QRC", ".qrc", "QQ Music's word-timed lyric, as plain text."),
        Format("yrc", "YRC", ".yrc", "NetEase's word-timed lyric."),
        Format("lys", "LYS", ".lys", "Lyricify Syllable: word-timed, with backing vocals and duet sides."),
        Format("srt", "SRT", ".srt", "Line-timed subtitles."),
        Format("txt", "Plain text", ".txt", "The words alone."),
    )

    /** What can be opened. */
    val READS = listOf(".ttml", ".xml", ".lrc", ".elrc", ".ass", ".ssa", ".krc", ".qrc", ".yrc", ".lys", ".srt", ".txt")

    private val HEADS = listOf("Title" to "ti", "Artist" to "ar", "Album" to "al", "SyncedBy" to "by")

    // ------------------------------------------------------------ the document
    private data class Tok(val text: String, val start: Double, val end: Double)

    private fun JsonObject.num(k: String): Double? = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    private fun JsonObject.said(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull ?: ""
    private fun JsonObject.flag(k: String): Boolean = (this[k] as? JsonPrimitive)?.booleanOrNull == true
    private fun syls(g: JsonObject?): List<JsonObject> = (g?.get("Syllables") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    private fun span(syls: List<JsonObject>, g: JsonObject?): Pair<Double?, Double?> {
        val starts = syls.mapNotNull { it.num("StartTime") }
        val ends = syls.mapNotNull { y -> y.num("EndTime")?.takeIf { it != 0.0 } ?: y.num("StartTime") }
        if (starts.isNotEmpty()) return starts.min() to ends.max()
        return g?.num("StartTime") to g?.num("EndTime")
    }

    /**
     * A voice as (text, start, end) pieces, the space after a word kept on it;
     * null where it has no times. A syllable never gets a time it was not given.
     */
    private fun tokens(g: JsonObject?, text: String, at: Pair<Double?, Double?> = null to null): List<Tok>? {
        val ys = syls(g)
        if (ys.isNotEmpty() && ys.all { it.num("StartTime") != null }) return ys.mapIndexed { i, y ->
            var word = trim(y.said("Text"))
            if (!y.flag("IsPartOfWord") && i < ys.size - 1) word += " "
            val s = y.num("StartTime")!!
            val e = y.num("EndTime")
            Tok(word, s, if (e != null && e >= s) e else s)
        }
        val words = if (ys.isNotEmpty()) syllablesText(JsonArray(ys)) else trim(text)
        var (s, e) = span(ys, g)
        if (s == null) { s = at.first; e = at.second }
        if (s == null || words.isEmpty()) return null
        return listOf(Tok(words, s, if (e != null && e >= s) e else s))
    }

    private fun bracketed(toks: List<Tok>): List<Tok> {
        if (toks.isEmpty()) return toks
        val out = toks.toMutableList()
        out[0] = out[0].copy(text = "(" + out[0].text)
        out[out.size - 1] = out.last().let { it.copy(text = it.text.trimEnd() + ")") }
        return out
    }

    private class Voice(val toks: List<Tok>?, val text: String, val first: Boolean)

    /** One item, read the same way by every writer. */
    private class Row(item: JsonObject) {
        val text = lineText(item)
        val v2 = item.flag("OppositeAligned")
        val lead: List<Tok>? = (item["Lead"] as? JsonObject).let { g ->
            if (!g.isNullOrEmpty() || text.isNotEmpty()) tokens(g, text, item.num("StartTime") to item.num("EndTime")) else null
        }
        val bg: List<Voice> = groupsOf(item["Background"]).mapNotNull { g ->
            val words = if (syls(g).isNotEmpty()) syllablesText(JsonArray(syls(g))) else trim(g.said("Text"))
            if (words.isEmpty()) return@mapNotNull null
            val toks = tokens(g, words)
            val from = toks?.first()?.start
            val leadAt = lead?.first()?.start
            Voice(toks, words, g.flag("LeadIn") || (from != null && leadAt != null && from < leadAt - BG_LEAD))
        }
        val timed get() = !lead.isNullOrEmpty() || bg.any { !it.toks.isNullOrEmpty() }

        /** Lead and backing vocals as one run of pieces, the backing ones in brackets, each where it sounds. */
        val inline: List<Tok>? by lazy {
            if (!timed) return@lazy null
            val parts = bg.filter { it.first && it.toks != null }.map { bracketed(it.toks!!) } + listOf(lead.orEmpty()) +
                bg.filter { !it.first && it.toks != null }.map { bracketed(it.toks!!) }
            val out = mutableListOf<Tok>()
            for (p in parts) {
                if (p.isEmpty()) continue
                if (out.isNotEmpty() && !out.last().text.endsWith(" ")) out[out.size - 1] = out.last().let { it.copy(text = it.text + " ") }
                out += p
            }
            out
        }
        val inlineText get() = (bg.filter { it.first }.map { "(${it.text})" } + text + bg.filter { !it.first }.map { "(${it.text})" })
            .filter { it.isNotEmpty() }.joinToString(" ")
        val from get() = inline?.minOfOrNull { it.start }
        val to get() = inline?.maxOfOrNull { it.end }
    }

    private fun rows(body: JsonObject?) = items(payload(body)).map { Row(it) }
    private fun ms(sec: Double): Long = maxOf(0L, Math.rint(sec * 1000).toLong())
    private fun cs(sec: Double): Long = Math.rint(sec * 100).toLong()
    private fun two(n: Long) = String.format(Locale.ROOT, "%02d", n)
    private fun three(n: Long) = String.format(Locale.ROOT, "%03d", n)

    private fun head(body: JsonObject?, extra: String = ""): MutableList<String> {
        val doc = payload(body)
        val out = HEADS.mapNotNull { (key, tag) ->
            val v = when (val x = doc[key]) {
                is JsonArray -> x.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { it.isNotEmpty() }.joinToString(", ")
                is JsonPrimitive -> x.contentOrNull.orEmpty()
                else -> ""
            }
            if (v.isEmpty()) null else "[$tag:${trim(v)}]"
        }.toMutableList()
        if (extra.isNotEmpty()) out += extra
        return out
    }

    // --------------------------------------------------------------- writers
    /** What a format had no place for: lines with no times, and backing vocals with none on lines that were written. */
    data class Left(val lines: Int, val adlibs: Int) {
        /** Said in a few words; "" for nothing. */
        val said: String get() = listOfNotNull(
            "$lines untimed line${if (lines == 1) "" else "s"}".takeIf { lines > 0 },
            "$adlibs untimed ad-lib${if (adlibs == 1) "" else "s"}".takeIf { adlibs > 0 }).joinToString(" and ")
    }

    /** TTML; with the brackets Apple writes round a backing vocal ([parens]) and on one line ([compact]). */
    fun ttml(body: JsonObject?, compact: Boolean = false, parens: Boolean = false): String {
        val xml = renderTtml(if (parens) withParens(body) else body, true)
        return if (compact) xml.replace(Regex(">\\s*\\n\\s*<"), "><") else xml
    }

    private fun withParens(body: JsonObject?): JsonObject {
        val doc = payload(body)
        fun JsonObject.with(k: String, v: JsonElement) = JsonObject(this + (k to v))
        fun inParens(g: JsonObject): JsonObject {
            val ys = syls(g).toMutableList()
            if (ys.isNotEmpty()) {
                ys[0] = ys[0].with("Text", JsonPrimitive("(" + trim(ys[0].said("Text"))))
                ys[ys.size - 1] = ys.last().let { it.with("Text", JsonPrimitive(trim(it.said("Text")) + ")")) }
                return g.with("Syllables", JsonArray(ys))
            }
            val own = g.said("Text").trim()
            return if (own.isEmpty()) g else g.with("Text", JsonPrimitive("($own)"))
        }
        for (k in listOf("Content", "Lines")) {
            val list = doc[k] as? JsonArray ?: continue
            return doc.with(k, JsonArray(list.map { i ->
                val bg = (i as? JsonObject)?.get("Background") ?: return@map i
                i.with("Background", if (bg is JsonObject) inParens(bg) else JsonArray(groupsOf(bg).map(::inParens)))
            }))
        }
        return doc
    }

    fun write(body: JsonObject?, fmt: String, parens: Boolean = false): Pair<String, Left> {
        val rows = rows(body)
        val (text, lines) = when (fmt) {
            "lrc" -> lrc(body, rows) to 0
            "elrc" -> elrc(body, rows) to 0
            "srt" -> srt(rows)
            "txt" -> rows.joinToString("\n") { it.inlineText } + "\n" to 0
            "ass" -> ass(body, rows, parens)
            "krc" -> stamped(rows, head(body, "[offset:0]")) { t, line ->
                "<${ms(t.start) - line},${ms(t.end) - ms(t.start)},0>${t.text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")}" }
            "qrc" -> stamped(rows, head(body, "[offset:0]")) { t, _ -> "${t.text}(${ms(t.start)},${ms(t.end) - ms(t.start)})" }
            "yrc" -> stamped(rows, mutableListOf()) { t, _ -> "(${ms(t.start)},${ms(t.end) - ms(t.start)},0)${t.text}" }
            "lys" -> lys(body, rows, parens)
            else -> error("no such format: $fmt")
        }
        val adlibs = if (fmt in setOf("lrc", "srt", "txt")) 0 else rows.filter { it.timed }.sumOf { r -> r.bg.count { it.toks == null } }
        return text to Left(lines, adlibs)
    }

    /** [mm:ss.xx], to the NEAREST hundredth: dropping the rest puts every time up to 10 ms early. */
    private fun ts(sec: Double, brackets: String = "[]"): String {
        val c = maxOf(0L, cs(sec))
        return "${brackets[0]}${two(c / 6000)}:${two(c / 100 % 60)}.${two(c % 100)}${brackets[1]}"
    }

    private fun lrc(body: JsonObject?, rows: List<Row>): String {
        val out = head(body)
        for ((n, r) in rows.withIndex()) {
            val s = r.from
            if (s == null) { out += r.inlineText; continue }
            out += ts(s) + r.inlineText
            val next = rows.drop(n + 1).firstNotNullOfOrNull { it.from }
            // An empty stamp where the line stops and the next is a while off, so a player clears it.
            val e = r.to
            if (e != null && (next == null || next - e >= 1.0)) out += ts(e)
        }
        return out.joinToString("\n") + "\n"
    }

    private fun elrc(body: JsonObject?, rows: List<Row>): String {
        val out = head(body)
        for (r in rows) {
            val toks = r.inline
            if (toks.isNullOrEmpty()) { out += r.inlineText; continue }
            out += buildString {
                append(ts(toks[0].start))
                for ((i, t) in toks.withIndex()) {
                    append(ts(t.start, "<>")).append(t.text)
                    val next = toks.getOrNull(i + 1)?.start
                    if (next == null || Math.abs(next - t.end) > 0.005) append(ts(t.end, "<>"))
                }
            }
        }
        return out.joinToString("\n") + "\n"
    }

    private fun srt(rows: List<Row>): Pair<String, Int> {
        fun at(sec: Double) = ms(sec).let { "${two(it / 3600000)}:${two(it / 60000 % 60)}:${two(it / 1000 % 60)},${three(it % 1000)}" }
        val said = rows.filter { it.from != null }
        return said.mapIndexed { n, r -> "${n + 1}\n${at(r.from!!)} --> ${at(maxOf(r.to!!, r.from!! + 0.5))}\n${r.inlineText}\n" }
            .joinToString("\n") to rows.size - said.size
    }

    /** {\k} per piece, in hundredths from the line's start, the gaps as {\k} of nothing; from absolute times, so nothing drifts. */
    private fun karaoke(toks: List<Tok>): String = buildString {
        var at = cs(toks[0].start)
        for (t in toks) {
            val s = cs(t.start); val e = cs(t.end)
            if (s > at) { append("{\\k${s - at}}"); at = s }
            append("{\\k${maxOf(0, e - at)}}").append(t.text.replace("{", "(").replace("}", ")").replace("\n", " "))
            at = maxOf(at, e)
        }
    }

    private fun ass(body: JsonObject?, rows: List<Row>, parens: Boolean): Pair<String, Int> {
        fun at(sec: Double) = maxOf(0L, cs(sec)).let { "${it / 360000}:${two(it / 6000 % 60)}:${two(it / 100 % 60)}.${two(it % 100)}" }
        val named = payload(body).said("Title")
        val out = mutableListOf<String>()
        for (r in rows) {
            if (!r.timed) continue
            val who = if (r.v2) "v2" else "v1"
            val voices = mutableListOf<Triple<String, String, List<Tok>>>()
            if (!r.lead.isNullOrEmpty()) voices += Triple(if (r.v2) "Duet" else "Lead", who, r.lead)
            for (b in r.bg) if (!b.toks.isNullOrEmpty())
                voices += Triple(if (r.v2) "Background Duet" else "Background", "$who-bg", if (parens) bracketed(b.toks) else b.toks)
            for ((style, name, toks) in voices) {
                val s = toks.minOf { it.start }
                out += "Dialogue: 0,${at(s)},${at(maxOf(toks.maxOf { it.end }, s + 0.01))},$style,$name,0,0,0,,${karaoke(toks)}"
            }
        }
        return ASS_HEAD.replace("{title}", if (named.isEmpty()) "" else "Title: ${trim(named)}\n") + out.joinToString("\n") + "\n" to
            rows.count { !it.timed }
    }

    private const val ASS_HEAD = """[Script Info]
; Written by the Mild Lyrics TTML Editor
ScriptType: v4.00+
WrapStyle: 0
ScaledBorderAndShadow: yes
PlayResX: 1920
PlayResY: 1080
{title}
[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Lead,Arial,64,&H00FFFFFF,&H80FFFFFF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,3,0,1,80,80,140,1
Style: Duet,Arial,64,&H00FFFFFF,&H80FFFFFF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,3,0,3,80,80,140,1
Style: Background,Arial,46,&H00FFFFFF,&H80FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,1,80,80,70,1
Style: Background Duet,Arial,46,&H00FFFFFF,&H80FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,3,80,80,70,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""

    /** KRC, QRC and YRC: [line start, length] and a stamp on every piece. */
    private fun stamped(rows: List<Row>, out: MutableList<String>, stamp: (Tok, Long) -> String): Pair<String, Int> {
        for (r in rows) {
            val toks = r.inline?.takeIf { it.isNotEmpty() } ?: continue
            val s = ms(r.from!!)
            out += "[$s,${ms(r.to!!) - s}]" + toks.joinToString("") { stamp(it, s) }
        }
        return out.joinToString("\n") + "\n" to rows.count { it.inline.isNullOrEmpty() }
    }

    /**
     * Lyricify Syllable. The property says whether the line is a backing vocal
     * (3-5 no, 6-8 yes) and its side (not set where the song has no duet).
     * Every backing line comes after the line it belongs to: the only order a
     * reader can pair them up by.
     */
    private fun lys(body: JsonObject?, rows: List<Row>, parens: Boolean): Pair<String, Int> {
        val duet = rows.any { it.v2 }
        val out = head(body)
        fun side(r: Row, base: Int) = base + (if (!duet) 0 else if (r.v2) 2 else 1)
        fun say(toks: List<Tok>) = toks.joinToString("") { "${it.text}(${ms(it.start)},${ms(it.end) - ms(it.start)})" }
        for (r in rows) {
            if (!r.timed) continue
            if (!r.lead.isNullOrEmpty()) out += "[${side(r, 3)}]" + say(r.lead)
            for (b in r.bg) if (!b.toks.isNullOrEmpty()) out += "[${side(r, 6)}]" + say(if (parens) bracketed(b.toks) else b.toks)
        }
        return out.joinToString("\n") + "\n" to rows.count { !it.timed }
    }

    // --------------------------------------------------------------- readers
    /** A lyric file as a document, whichever of these it is: by [suffix] (".krc"), or by what is in it. */
    fun read(raw: ByteArray, suffix: String = ""): JsonObject? {
        if (raw.size >= 4 && String(raw, 0, 4, Charsets.ISO_8859_1) == "krc1")
            return krc(Base64.getEncoder().encodeToString(raw))?.let { readStamped(it, KRC) }
        val text = raw.decodeToString().removePrefix("\ufeff")
        return when (kind(text, suffix.lowercase(Locale.ROOT))) {
            "ttml" -> parseTtml(text)
            "krc" -> readStamped(text, KRC)
            "yrc" -> readStamped(text, YRC)
            "qrc" -> readStamped(qrcText(text), QRC, text)
            "lys" -> readLys(text)
            "ass" -> readAss(text)
            "srt" -> readSrt(text)
            "lrc" -> readLrc(text)
            else -> readTxt(text)
        }
    }

    private val LRC_TAG = Regex("\\[(\\d+):(\\d+(?:[.:]\\d+)?)]")
    private val STAMP_LINE = Regex("^\\[(\\d+),(\\d+)]", RegexOption.MULTILINE)
    private val DIALOGUE = Regex("^Dialogue:", RegexOption.MULTILINE)
    private val LYS_SEEN = Regex("^\\[\\d][^\\]\\n]*\\(\\d+,\\d+\\)", RegexOption.MULTILINE)
    private val SRT_SEEN = Regex("^\\d+\\s*\\n\\d+:\\d+:\\d+[,.]\\d+\\s*-->", RegexOption.MULTILINE)

    internal fun kind(text: String, suffix: String): String {
        val s = text.trimStart()
        if (suffix in setOf(".ttml", ".xml") || s.startsWith("<?xml") && "<tt" in s.take(400) || s.startsWith("<tt"))
            return if ("QrcInfos" !in s.take(400)) "ttml" else "qrc"
        if (suffix in setOf(".ass", ".ssa") || "[Script Info]" in s.take(200) || DIALOGUE.containsMatchIn(s)) return "ass"
        if (suffix in setOf(".krc", ".qrc", ".yrc", ".lys", ".srt")) return suffix.drop(1)
        if (suffix == ".elrc") return "lrc"
        if (STAMP_LINE.containsMatchIn(s)) return when {
            KRC.stamp.containsMatchIn(s) -> "krc"
            YRC.stamp.containsMatchIn(s) -> "yrc"
            else -> "qrc"
        }
        if (LYS_SEEN.containsMatchIn(s)) return "lys"
        if (SRT_SEEN.containsMatchIn(s)) return "srt"
        return if (LRC_TAG.containsMatchIn(s)) "lrc" else "txt"
    }

    private val HEAD_LINES = HEADS.map { (key, tag) -> key to Regex("^\\[$tag:(.*?)]\\s*$", RegexOption.MULTILINE) }

    private fun meta(text: String): Map<String, JsonElement> = HEAD_LINES.mapNotNull { (key, re) ->
        re.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { key to JsonPrimitive(it) }
    }.toMap()

    private fun doc(type: String, items: List<JsonObject>, meta: Map<String, JsonElement> = emptyMap()) =
        if (items.isEmpty()) null else JsonObject(meta + mapOf("Type" to JsonPrimitive(type), "Content" to JsonArray(items)))

    private fun syl(text: String, s: Double, e: Double) = text.trimEnd().let { Syl(it, s, maxOf(e, s), text == it) }

    /** (text, start, end) pieces as syllables, each word ended by a space of its own or of its neighbour's. */
    private fun sylsOf(pieces: List<Triple<String, Double, Double>>, spaced: Boolean = true): List<Syl> {
        val out = mutableListOf<Syl>()
        fun ended() { if (out.isNotEmpty()) out[out.size - 1] = out.last().copy(part = false) }
        for ((text, s, e) in pieces) {
            if (text.isBlank()) { ended(); continue }
            if (spaced && text != text.trimStart()) ended()
            out += syl(if (spaced) text.trimStart() else text, s, e)
        }
        return out
    }

    private fun json(syls: List<Syl>) = JsonArray(syls.map { it.toJson() })

    /** One line, its bracketed pieces lifted out into backing vocals the way the sources lift them. */
    private fun item(pieces: List<Triple<String, Double, Double>>, lineAt: Double? = null, lineEnd: Double? = null): JsonObject? {
        val syls = sylsOf(pieces)
        if (syls.isEmpty()) return null
        var (lead, bg) = splitBacking(syls, cap = false)
        if (lead.isEmpty()) { lead = syls; bg = emptyList() }
        val run = lead.toMutableList().also { it[it.size - 1] = it.last().copy(part = false) }
        val ls = run.minOf { it.start }; val le = run.maxOf { it.end }
        return buildJsonObject {
            put("Text", syllablesText(json(run)))
            put("StartTime", (listOfNotNull(ls, lineAt) + bg.mapNotNull { it.num("StartTime") }).min())
            put("EndTime", (listOfNotNull(le, lineEnd) + bg.mapNotNull { it.num("EndTime") }).max())
            put("Lead", buildJsonObject { put("StartTime", ls); put("EndTime", le); put("Syllables", json(run)) })
            if (bg.isNotEmpty()) put("Background", JsonArray(bg))
        }
    }

    private fun readStamped(body: String, how: Stamp, text: String = body): JsonObject? =
        doc("Syllable", stampedRows(body, how).mapNotNull { item(it.words, it.start, it.end) }, meta(text))

    private val CONTENT = Regex("LyricContent=\"(.*?)\"\\s*/>", RegexOption.DOT_MATCHES_ALL)

    /** QRC as it is found on disk: bare lines, the same inside QQ's XML envelope, or that envelope's hex payload. */
    private fun qrcText(text: String): String {
        CONTENT.find(text)?.let { return plainHtml(it.groupValues[1]) }
        val s = text.trim()
        if (s.length > 32 && s.all { it.isWhitespace() || it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            val got = qrc(s.filterNot { it.isWhitespace() }).orEmpty()
            return CONTENT.find(got)?.let { plainHtml(it.groupValues[1]) } ?: got
        }
        return text
    }

    /** A line being put together: its lead, and the backing vocals found for it since. */
    private class Host(val text: String, var start: Double, var end: Double?, val lead: Pair<Double, Double>?,
                       val syls: List<Syl>, val v2: Boolean, val bg: MutableList<JsonObject> = mutableListOf()) {
        fun json() = buildJsonObject {
            put("Text", text); put("StartTime", start)
            put("EndTime", end?.let { JsonPrimitive(it) } ?: JsonNull)
            if (lead != null) put("Lead", buildJsonObject { put("StartTime", lead.first); put("EndTime", lead.second); put("Syllables", json(syls)) })
            if (v2) put("OppositeAligned", true)
            if (bg.isNotEmpty()) put("Background", JsonArray(bg))
        }
    }

    private fun host(syls: List<Syl>, v2: Boolean): Host {
        val s = syls.minOf { it.start }; val e = syls.maxOf { it.end }
        return Host(syllablesText(json(syls)), s, e, s to e, syls, v2)
    }

    private fun bgGroup(syls: List<Syl>, host: Host?): JsonObject {
        val run = unwrap(syls)
        val s = run.minOf { it.start }
        return buildJsonObject {
            put("Syllables", json(run)); put("StartTime", s); put("EndTime", run.maxOf { it.end })
            if (host?.lead != null && s < host.lead.first - BG_LEAD) put("LeadIn", true)
        }
    }

    /** Brackets baked into a backing vocal's text peeled off, only where they pair up across it. */
    private fun unwrap(syls: List<Syl>): List<Syl> {
        val head = syls.first().text
        val close = PAIRS[head.firstOrNull() ?: return syls] ?: return syls
        if (!syls.last().text.endsWith(close) || (syls.size == 1 && head.length < 3)) return syls
        val out = syls.toMutableList()
        out[0] = out[0].copy(text = head.drop(1))
        out[out.size - 1] = out.last().let { it.copy(text = it.text.dropLast(1)) }
        return out.filter { it.text.isNotBlank() }.ifEmpty { out }
    }

    private fun lastEnds(syls: List<Syl>) = syls.toMutableList().also { it[it.size - 1] = it.last().copy(part = false) }

    private val LYS_LINE = Regex("^\\[(\\d)]")

    private fun readLys(text: String): JsonObject? {
        val out = mutableListOf<Host>()
        for (raw in text.lines()) {
            val m = LYS_LINE.find(raw) ?: continue
            val prop = m.groupValues[1].toInt()
            var syls = sylsOf(wordsBetween(raw, m.range.last + 1, QRC.stamp, true).map { (w, s) ->
                val at = s.groupValues[1].toLong()
                Triple(w, at / 1000.0, (at + s.groupValues[2].toLong()) / 1000.0)
            }, spaced = false)
            if (syls.isEmpty()) continue
            syls = lastEnds(syls)
            val v2 = prop in setOf(2, 5, 8)
            val on = out.lastOrNull()
            // A backing line belongs to the line above it.
            if (prop >= 6 && on != null) on.bg += bgGroup(syls, on)
            else out += host(syls, v2)
        }
        for (h in out) if (h.bg.isNotEmpty()) {
            h.start = minOf(h.start, h.bg.minOf { it.num("StartTime")!! })
            h.end = maxOf(h.end!!, h.bg.maxOf { it.num("EndTime")!! })
        }
        return doc("Syllable", out.map { it.json() }, meta(text))
    }

    private val ASS_TIME = Regex("^(\\d+):(\\d+):(\\d+)[.:](\\d+)")
    private val ASS_K = Regex("\\\\[kK][fo]?(\\d+)")
    private val ASS_RUN = Regex("\\{([^}]*)\\}([^{]*)")
    private val ASS_TITLE = Regex("^Title:\\s*(.+)$", RegexOption.MULTILINE)
    private val ASS_FIELDS = listOf("Layer", "Start", "End", "Style", "Name", "MarginL", "MarginR", "MarginV", "Effect", "Text")

    private fun assSecs(t: String): Double? {
        val (h, mi, s, frac) = ASS_TIME.find(t.trim())?.destructured ?: return null
        return h.toLong() * 3600 + mi.toLong() * 60 + s.toLong() + frac.toDouble() / Math.pow(10.0, frac.length.toDouble())
    }

    private fun readAss(text: String): JsonObject? {
        var fields: List<String>? = null
        val events = mutableListOf<Map<String, String>>()
        for (raw in text.lines()) {
            if (raw.startsWith("Format:") && fields == null && "Text" in raw && "Start" in raw)
                fields = raw.drop(7).split(",").map { it.trim() }
            else if (raw.startsWith("Dialogue:")) {
                val f = fields ?: ASS_FIELDS.also { fields = it }
                val vals = raw.drop(9).split(",", limit = f.size)
                if (vals.size == f.size) events += f.zip(vals).associate { (k, v) -> k to if (k == "Text") v else v.trim() }
            }
        }
        val out = mutableListOf<Host>()
        for (ev in events) {
            val s = assSecs(ev["Start"].orEmpty()) ?: continue
            val e = assSecs(ev["End"].orEmpty())
            val style = ev["Style"].orEmpty().lowercase()
            val name = (ev["Name"] ?: ev["Actor"]).orEmpty().lowercase()
            val bg = "bg" in name || "background" in style || "back" in name
            val v2 = name.startsWith("v2") || "duet" in style || "right" in style
            val body = ev["Text"].orEmpty().replace("\\N", " ").replace("\\n", " ").replace("\\h", " ")
            val pieces = mutableListOf<Triple<String, Double, Double>>()
            var at = s
            var sung = false
            for (m in ASS_RUN.findAll(if (body.startsWith("{")) body else "{}$body")) {
                val k = ASS_K.find(m.groupValues[1])
                val word = m.groupValues[2]
                if (k != null) {
                    sung = true
                    val dur = k.groupValues[1].toDouble() / 100
                    if (word.isNotEmpty()) pieces += Triple(word, at, at + dur)
                    at += dur
                } else if (word.isNotEmpty()) pieces += Triple(word, at, at)
            }
            if (!sung) {
                val words = body.replace(Regex("\\{[^}]*\\}"), "").trim()
                if (words.isEmpty()) continue
                if (bg && out.isNotEmpty()) out.last().bg += buildJsonObject {
                    put("Text", unbracket(words)); put("StartTime", s); put("EndTime", e?.let { JsonPrimitive(it) } ?: JsonNull)
                } else out += Host(words, s, e?.takeIf { it != 0.0 } ?: s, null, emptyList(), v2)
                continue
            }
            var syls = sylsOf(pieces)
            if (syls.isEmpty()) continue
            syls = lastEnds(syls)
            if (!bg) { out += host(syls, v2).also { it.end = maxOf(it.end!!, e ?: 0.0) }; continue }
            // The line above it, as these files are written; a file whose backing lines are elsewhere
            // gets them on the nearest line.
            var on = out.lastOrNull() ?: continue
            val from = unwrap(syls).minOf { it.start }
            if (from > (on.end ?: 0.0) + 2.0) on = out.minBy { Math.abs(it.start - from) }
            val g = bgGroup(syls, on)
            on.bg += g
            on.start = minOf(on.start, from)
            on.end = maxOf(on.end!!, g.num("EndTime")!!)
        }
        // In the file's order, not re-sorted: overlapping lines are in the order they were written.
        val title = ASS_TITLE.find(text)?.groupValues?.get(1)?.trim()
        return doc(if (out.any { it.lead != null }) "Syllable" else "Line", out.map { it.json() },
                   if (title == null) emptyMap() else mapOf("Title" to JsonPrimitive(title)))
    }

    private val SRT_STAMP = Regex("(\\d+):(\\d+):(\\d+)[,.](\\d+)\\s*-->\\s*(\\d+):(\\d+):(\\d+)[,.](\\d+)")

    private fun line(text: String, s: Double, e: Double) = buildJsonObject { put("Text", text); put("StartTime", s); put("EndTime", e) }

    private fun readSrt(text: String): JsonObject? = doc("Line", text.replace("\r\n", "\n").split(Regex("\\n\\s*\\n")).mapNotNull { block ->
        val rows = block.trim().split("\n").filter { it.isNotBlank() }
        val k = rows.indexOfFirst { SRT_STAMP.containsMatchIn(it) }
        if (k < 0) return@mapNotNull null
        val g = SRT_STAMP.find(rows[k])!!.groupValues.drop(1).map { it.toLong() }
        val words = rows.drop(k + 1).joinToString(" ") { it.replace(Regex("<[^>]+>"), "").trim() }
        if (words.isEmpty()) null
        else line(words, g[0] * 3600 + g[1] * 60 + g[2] + g[3] / 1000.0, g[4] * 3600 + g[5] * 60 + g[6] + g[7] / 1000.0)
    })

    private val LRC_WORD = Regex("<(\\d+):(\\d+(?:[.:]\\d+)?)>")
    private fun lrcSecs(m: MatchResult) = m.groupValues[1].toDouble() * 60 + m.groupValues[2].replace(":", ".").toDouble()

    private class LrcRow(val kind: Char, val at: Double, val text: String = "", val pieces: List<Triple<String, Double, Double>> = emptyList())

    /**
     * LRC, and enhanced LRC: a word-timed line is read word by word, its
     * bracketed words lifted out as backing vocals; a line-timed one is
     * [parseLrc]'s, as it always was.
     */
    private fun readLrc(text: String): JsonObject? {
        if (!LRC_WORD.containsMatchIn(text)) return parseLrc(text)?.let { JsonObject(it + meta(text)) }
        val rows = mutableListOf<LrcRow>()
        for (raw in text.lines()) {
            val heads = LRC_TAG.findAll(raw).toList()
            if (heads.isEmpty() || heads[0].range.first != 0) continue
            val rest = raw.substring(heads.last().range.last + 1)
            val at = lrcSecs(heads[0])
            val words = LRC_WORD.findAll(rest).toList()
            if (words.isEmpty()) {
                rows += if (rest.isNotBlank()) LrcRow('l', at, rest.trim()) else LrcRow('s', at)
                continue
            }
            val pieces = mutableListOf<Triple<String, Double, Double>>()
            val lead = rest.substring(0, words[0].range.first)
            if (lead.isNotBlank()) pieces += Triple(lead, at, lrcSecs(words[0]))
            for ((k, m) in words.withIndex()) {
                val next = words.getOrNull(k + 1)
                val word = rest.substring(m.range.last + 1, next?.range?.first ?: rest.length)
                if (word.isNotEmpty()) pieces += Triple(word, lrcSecs(m), next?.let(::lrcSecs) ?: lrcSecs(m))
            }
            rows += LrcRow('w', at, pieces = pieces)
        }
        val items = rows.mapIndexedNotNull { n, r ->
            val next = rows.getOrNull(n + 1)?.at
            when (r.kind) {
                'w' -> {
                    val pieces = r.pieces.toMutableList()
                    pieces.lastOrNull()?.let { (t, s, e) ->
                        if (e <= s) pieces[pieces.size - 1] = Triple(t, s, if (next != null && next != 0.0) minOf(next, s + 1.0) else s + 1.0)
                    }
                    item(pieces, r.at)
                }
                'l' -> line(r.text, r.at, if (next != null) minOf(next, r.at + 10.0) else r.at + 6.0)
                else -> null
            }
        }
        return doc(if (items.any { "Lead" in it }) "Syllable" else "Line", items, meta(text))
    }

    private fun readTxt(text: String): JsonObject? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        return buildJsonObject {
            put("Type", "Static")
            put("Lines", JsonArray(lines.map { buildJsonObject { put("Text", it) } }))
        }
    }
}
