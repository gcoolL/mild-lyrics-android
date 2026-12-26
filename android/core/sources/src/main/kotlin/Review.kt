package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload
import java.text.Normalizer

/**
 * Reading a timed lyric back for the things that are wrong with it -- the
 * heart of the desktop's `review.py`: what somebody going through the file
 * line by line would stop at, that the player itself hides.
 *
 * The checks carried over are the ones about the FILE rather than about a
 * word's spelling: invisible and look-alike characters, spaces that are not
 * spaces, the punctuation a page writes and nobody sings, a hyphen with
 * nothing to join or on the wrong side of a seam, the arithmetic of times
 * (backwards, zero-length, out of order, running into each other, a hole in
 * a word, a word outside its own line, lines out of order), a line whose Text
 * does not say what its syllables say, and a bracket opened and never closed.
 *
 * And the seams inside words, held to the sung rule alone as the desktop
 * holds them (`_check_splits`): a cut the rule would not make, one through a
 * digraph, a piece with no vowel, and a word spelled out loud cut halfway.
 */
data class Mark(
    /** Which line of the document, 0-based. */
    val line: Int,
    /** "error", "warn" or "note". */
    val level: String,
    val kind: String,
    val says: String,
    /** When, where there is a when -- for "take me there". */
    val at: Double? = null,
)

object Review {
    private const val EPS = 0.0005
    private const val CLIP_SLIP = 0.050
    private val INVISIBLE = mapOf('\u200c' to "zero-width non-joiner", '\u200d' to "zero-width joiner",
        '\u2060' to "word joiner", '\ufeff' to "byte-order mark", '\u00ad' to "soft hyphen",
        '\u180e' to "Mongolian vowel separator", '\u200b' to "zero-width space")
    private val SPACES = mapOf('\u00a0' to "no-break space", '\u202f' to "narrow no-break space",
        '\u2007' to "figure space", '\u2009' to "thin space", '\u200a' to "hair space",
        '\u2002' to "en space", '\u2003' to "em space", '\u3000' to "ideographic space", '\t' to "tab")
    private val BIDI = setOf('\u200e', '\u200f', '\u202a', '\u202b', '\u202c', '\u202d', '\u202e',
        '\u2066', '\u2067', '\u2068', '\u2069')
    private val APOSTROPHES = setOf('\u2019', '\u2018', '\u02bc', '\u02b9', '\u00b4', '`', '\u2032', '\uff07', '\u201b')
    private val QUOTES = setOf('\u201c', '\u201d', '\u201e', '\u2033', '\uff02')
    private val ELLIPSIS = Regex("\\.{2,}|\u2026+")
    private const val JOINERS = "-\u2010\u2011"
    private val BRACKETS = mapOf('(' to ')', '[' to ']', '{' to '}', '\u201c' to '\u201d')

    private data class Chip(val text: String, val start: Double?, val end: Double?, val part: Boolean)

    private fun script(c: Char): String = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.LATIN -> "LATIN"
        Character.UnicodeScript.CYRILLIC -> "CYRILLIC"
        Character.UnicodeScript.GREEK -> "GREEK"
        else -> ""
    }

    private fun fmt(t: Double?): String {
        if (t == null) return "?"
        val m = (t / 60).toInt()
        return "%d:%05.2f".format(m, t - m * 60)
    }

    private fun ms(x: Double) = if (x < 1) "${(x * 1000).toInt()} ms" else "%.2f s".format(x)

    private fun chipsOf(group: JsonObject): List<Chip> =
        (group["Syllables"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map {
            Chip((it["Text"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (it["StartTime"] as? JsonPrimitive)?.doubleOrNull,
                (it["EndTime"] as? JsonPrimitive)?.doubleOrNull,
                (it["IsPartOfWord"] as? JsonPrimitive)?.booleanOrNull ?: false)
        }

    private fun spelled(chips: List<Chip>) =
        chips.joinToString("") { it.text + if (it.part) "" else " " }.replace(Regex("\\s+"), " ").trim()

    /** Every mark in [body], in document order. */
    fun of(body: JsonObject?): List<Mark> {
        val out = mutableListOf<Mark>()
        val its = items(payload(body))
        var prevStart: Double? = null
        val tag = payload(body).let { (it?.get("LanguageISO2") ?: it?.get("Language")) as? JsonPrimitive }?.contentOrNull
        val lang = lyrics.document.languageOf(tag, its.take(80).joinToString(" ") { lyrics.document.lineText(it) })
        for ((i, it) in its.withIndex()) {
            val lead = it["Lead"] as? JsonObject
            val groups = listOfNotNull(lead) + (it["Background"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val lineStart = (it["StartTime"] as? JsonPrimitive)?.doubleOrNull
            val lineEnd = (it["EndTime"] as? JsonPrimitive)?.doubleOrNull
            if (lineStart != null && prevStart != null && lineStart < prevStart - EPS)
                out.add(Mark(i, "warn", "lines-out-of-order", "this line starts before the one above it", lineStart))
            if (lineStart != null) prevStart = lineStart
            for ((g, group) in groups.withIndex()) {
                val chips = chipsOf(group)
                val isLead = g == 0 && lead != null
                text(out, i, chips)
                times(out, i, chips, if (isLead) lineStart else null, if (isLead) lineEnd else null, isLead)
                val before = out.size
                hyphens(out, i, chips)
                // A word already marked for its hyphen is not raised twice.
                val hyphened = out.subList(before, out.size).mapNotNull { it.at }.toSet()
                splits(out, i, chips, hyphened, lang)
            }
            if (lead != null) {
                val own = (it["Text"] as? JsonPrimitive)?.contentOrNull
                val chips = chipsOf(lead)
                if (!own.isNullOrBlank() && chips.size > 1) {
                    val a = lyrics.document.unzwsp(own, true).replace(Regex("\\s+"), " ").trim()
                    val b = spelled(chips)
                    if (a != b) out.add(Mark(i, "warn", "text-mismatch", "line text “$a” ≠ syllables “$b”", lineStart))
                }
            }
        }
        pairs(out, its)
        return out.sortedWith(compareBy({ it.line }, { -rank(it.level) }))
    }

    fun rank(level: String) = when (level) { "error" -> 3; "warn" -> 2; else -> 1 }

    private fun text(out: MutableList<Mark>, i: Int, chips: List<Chip>) {
        for (c in chips) {
            val t = c.text
            if (t.isEmpty()) { out.add(Mark(i, "error", "empty-chip", "empty timed piece at ${fmt(c.start)}", c.start)); continue }
            if (t.isBlank()) { out.add(Mark(i, "warn", "blank-chip", "whitespace-only piece at ${fmt(c.start)}", c.start)); continue }
            val scripts = t.map { script(it) }.filter { it.isNotEmpty() }.toSet()
            val latin = "LATIN" in scripts
            for (ch in t) {
                val said = when {
                    ch in INVISIBLE -> "invisible ${INVISIBLE[ch]} (U+%04X)".format(ch.code) to "error"
                    ch in BIDI -> "direction mark (U+%04X)".format(ch.code) to "error"
                    ch in SPACES -> "${SPACES[ch]} (U+%04X), not a plain space".format(ch.code) to "error"
                    ch in APOSTROPHES -> "U+%04X as an apostrophe, not '".format(ch.code) to "warn"
                    ch in QUOTES -> "typographic quotation mark (U+%04X)".format(ch.code) to "note"
                    ch.code < 0x20 || ch.code == 0x7f -> "control character U+%04X".format(ch.code) to "error"
                    latin && script(ch) in setOf("CYRILLIC", "GREEK") ->
                        "${script(ch).lowercase().replaceFirstChar { it.uppercase() }} $ch from another alphabet" to "error"
                    else -> null
                } ?: continue
                out.add(Mark(i, said.second, "character", "${said.first}, in “$t”", c.start))
            }
            if (ELLIPSIS.containsMatchIn(t)) out.add(Mark(i, "warn", "ellipsis", "an ellipsis in “$t” — nothing is sung there", c.start))
            if ("\u2014," in t) out.add(Mark(i, "error", "dash-comma", "a comma after an em dash in “$t”", c.start))
            if (t.any { it == '/' || it == '\\' }) out.add(Mark(i, "warn", "slash", "a slash in “$t”", c.start))
            if (t != Normalizer.normalize(t, Normalizer.Form.NFC))
                out.add(Mark(i, "warn", "nfc", "“$t” uses combining marks (not NFC)", c.start))
        }
    }

    private fun times(out: MutableList<Mark>, i: Int, chips: List<Chip>, rowStart: Double?, rowEnd: Double?, lead: Boolean) {
        val timed = chips.filter { it.start != null && it.end != null }
        for (c in chips) {
            if (c.start == null || c.end == null) {
                if (timed.isNotEmpty()) out.add(Mark(i, "error", "untimed", "“${c.text}” is untimed", rowStart))
                continue
            }
            val len = c.end - c.start
            when {
                c.end < c.start - EPS -> out.add(Mark(i, "error", "backwards",
                    "“${c.text}” ends ${ms(c.start - c.end)} before it starts", c.start))
                Math.abs(len) <= EPS -> out.add(Mark(i, "warn", "zero-length", "“${c.text}” has no length (${fmt(c.start)})", c.start))
                len < 0.04 -> out.add(Mark(i, "note", "very-short", "“${c.text}” lasts ${ms(len)}", c.start))
                len > 10.0 -> out.add(Mark(i, "note", "very-long", "“${c.text}” lasts %.1f s".format(len), c.start))
            }
            if (c.start < -EPS) out.add(Mark(i, "error", "negative", "“${c.text}” starts before 0:00", c.start))
        }
        val weight = if (lead) "error" else "warn"
        for (k in 0 until chips.size - 1) {
            val a = chips[k]
            val b = chips[k + 1]
            if (a.end == null || b.start == null) continue
            if (a.start != null && b.start < a.start - EPS) {
                out.add(Mark(i, weight, "out-of-order", "“${b.text}” starts before “${a.text}”", b.start))
                continue
            }
            val over = a.end - b.start
            if (over > EPS) {
                val heavy = if (over <= CLIP_SLIP) weight else "warn"
                out.add(Mark(i, heavy, if (a.part) "syl-overlap" else "word-overlap",
                    "“${a.text}” runs ${ms(over)} into “${b.text}”" + (if (over > CLIP_SLIP) " (held note?)" else ""), b.start))
            } else if (a.part && -over > 0.12) {
                out.add(Mark(i, "note", "hole", "${ms(-over)} gap inside “${a.text}${b.text}”", a.end))
            }
        }
        if (rowStart != null && timed.isNotEmpty()) {
            val first = timed.minOf { it.start!! }
            val last = timed.maxOf { it.end!! }
            if (first < rowStart - EPS) out.add(Mark(i, "warn", "outside", "first word starts ${ms(rowStart - first)} before the line", first))
            if (rowEnd != null && last > rowEnd + EPS)
                out.add(Mark(i, "note", "line-end-short", "last word ends ${ms(last - rowEnd)} after the line", rowEnd))
        }
    }

    private fun hyphens(out: MutableList<Mark>, i: Int, chips: List<Chip>) {
        val last = chips.size - 1
        for ((k, c) in chips.withIndex()) {
            if (k > 0 && chips[k - 1].part && c.text.trimStart().firstOrNull()?.let { it in JOINERS } == true)
                out.add(Mark(i, "error", "hyphen-side", "“${chips[k - 1].text}|${c.text}”: the hyphen goes before the cut", c.start))
            for ((p, ch) in c.text.withIndex()) {
                if (ch !in JOINERS) continue
                val tail = c.text.substring(p + 1)
                if (tail.isNotBlank()) {
                    if (tail[0].isWhitespace()) out.add(Mark(i, "error", "hyphen-gap", "a hyphen then a space in “${c.text}”", c.start))
                    continue
                }
                if (k == last) { out.add(Mark(i, "error", "hyphen-gap", "the line ends on a hyphen: “${c.text}”", c.start)); continue }
                if (c.part) continue
                out.add(Mark(i, "error", "hyphen-gap", "“${c.text} ${chips[k + 1].text}”: a gap after a hyphen", c.start))
            }
        }
    }

    private val VOWELS = "aeiouyàáâäãåèéêëìíîïòóôöõøùúûüæœаеёиоуыэюя".toSet()
    private val DIGRAPHS = listOf("sch", "th", "ch", "sh", "ph", "wh", "gh", "ck", "qu", "ij")
    private const val DASHES = "-‐‑‒–—"

    private fun bareOf(p: String) = p.trim().trim { it in ".,!?;:'\u2019\"" || it in DASHES }

    private fun tailOf(core: String): Pair<String, String> {
        val letters = core.filter { it.isLetter() }
        var end = 0
        while (end < letters.length && letters[letters.length - 1 - end].isLowerCase()) end++
        val head = letters.dropLast(end)
        return if (head.length >= 2 && end in 1..2 && head.all { it.isUpperCase() }) head to letters.takeLast(end) else "" to ""
    }

    private fun spelledShape(core: String) =
        (core.any { it.isLetter() } && core.none { it.isLowerCase() }) || tailOf(core).first.isNotEmpty()

    private fun initialism(core: String, pieces: List<String>): Boolean {
        var ps = pieces
        val (head, tail) = tailOf(core)
        if (head.isNotEmpty() && ps.isNotEmpty() && ps.last().endsWith(tail)) ps = ps.dropLast(1) + ps.last().dropLast(tail.length)
        return ps.isNotEmpty() && ps.all { bareOf(it).length <= 1 }
    }

    private fun digraphAt(word: String, cut: Int): String {
        val low = word.lowercase()
        for (d in DIGRAPHS) for (at in maxOf(0, cut - d.length + 1)..cut) {
            if (low.regionMatches(at, d, 0, d.length) && at < cut && cut < at + d.length) return d
        }
        return ""
    }

    private fun cutsOf(pieces: List<String>): Set<Int> {
        var at = 0
        return pieces.dropLast(1).map { at += it.length; at }.toSet()
    }

    /** The document's own seams inside each word, against the sung rule. */
    private fun splits(out: MutableList<Mark>, i: Int, chips: List<Chip>, skip: Set<Double>, lang: String) {
        var first = 0
        for ((k, c) in chips.withIndex()) {
            if (c.part && k < chips.size - 1) continue
            val word = chips.subList(first, k + 1)
            first = k + 1
            if (word.size < 2) continue
            val text = word.joinToString("") { it.text }
            val core = lyrics.document.unzwsp(text).trim()
            if (core.isEmpty() || core.none { it.code < 128 && it.isLetter() }) continue
            if (core.any { it.isDigit() } || word.any { it.start in skip }) continue
            val pieces = word.map { lyrics.document.unzwsp(it.text).trim() }
            if (initialism(core, pieces)) continue
            val shown = pieces.joinToString("|")
            val sung = lyrics.document.sungSplit(text, lang)
            if (sung.joinToString("") != text) continue
            val right = sung.joinToString("|") { it.trim() }
            val mine = cutsOf(word.map { it.text })
            if (mine == cutsOf(sung)) continue
            val bare = pieces.withIndex().filter { (_, p) ->
                p.isNotEmpty() && p.any { it.isLetter() } && p.none { it.lowercaseChar() in VOWELS } &&
                    '\'' !in p && '\u2019' !in p && p.last() !in DASHES && core.any { it.lowercaseChar() in VOWELS }
            }
            val at = word.first().start
            if (bare.isNotEmpty()) {
                val which = bare.joinToString("”, “") { it.value }
                if (spelledShape(core)) out.add(Mark(i, "error", "half-spelled",
                    "“$core” is split as $shown: said letter by letter it is ${core.filter { !it.isWhitespace() }.toList().joinToString("|")}, sung it is $right", at))
                else out.add(Mark(i, "error", "no-vowel", "“$core” is split as $shown (no vowel in “$which”). Sung: $right", at))
                continue
            }
            val theirs = cutsOf(sung)
            val bad = mine.filter { it !in theirs }
            if (bad.isEmpty()) continue
            val through = bad.map { digraphAt(text, it) }.firstOrNull { it.isNotEmpty() }.orEmpty()
            when {
                through.isNotEmpty() -> out.add(Mark(i, "error", "split-digraph", "“$core” is split as $shown, through “$through”. Sung: $right", at))
                sung.size == 1 -> out.add(Mark(i, "note", "split-whole", "“$core” is split as $shown; the sung rule keeps it whole", at))
                else -> out.add(Mark(i, "warn", "split", "“$core” is split as $shown. Sung: $right", at))
            }
        }
    }

    /** Brackets and quotation marks, carried down the lead lines -- a quotation may close two lines later. */
    private fun pairs(out: MutableList<Mark>, its: List<JsonObject>) {
        val stack = ArrayDeque<Pair<Char, Int>>()
        var quote: Int? = null
        for ((i, it) in its.withIndex()) {
            val lead = it["Lead"] as? JsonObject
            val text = if (lead != null) spelled(chipsOf(lead)) else (it["Text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            for (ch in text) {
                when {
                    ch in BRACKETS -> stack.addLast(ch to i)
                    ch in BRACKETS.values -> if (stack.isNotEmpty() && BRACKETS[stack.last().first] == ch) stack.removeLast()
                        else out.add(Mark(i, "note", "brackets", "a closing $ch with nothing open before it"))
                    ch == '"' -> quote = if (quote != null) null else i
                }
            }
        }
        for ((ch, i) in stack) out.add(Mark(i, "note", "brackets", "$ch is opened here and never closed"))
        quote?.let { out.add(Mark(it, "note", "brackets", "a \" is opened here and never closed")) }
    }
}
