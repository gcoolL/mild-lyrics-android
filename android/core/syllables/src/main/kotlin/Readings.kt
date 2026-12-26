package lyrics.syllables

import lyrics.document.LETTERWISE
import lyrics.document.scriptOf
import lyrics.sources.hangulPieces

/**
 * Which romanisation a piece of text wants, and what it reads as.
 *
 * Ported from `script_of`, `_runs`, `readings`, `can_read`, `_ko_spans`,
 * `foreign` and `geminate` in `aligner/spicy_lyrics.py`. The three scripts
 * each have their own reader already -- Kuromoji for Japanese, the pinyin
 * table for Chinese, the rules for Hangul -- and this is what picks between
 * them.
 */

internal val HANGUL_RE = Regex("[ᄀ-ᇿㄱ-ㆎ가-힣ힰ-ퟻ]")
internal val KANA_RE = Regex("[぀-ゟ゠-ヿ]")
internal val HAN_RE = Regex("[㐀-䶿一-鿿]")

/** Anything in a script a romanisation exists for. */
internal val SCRIPTED_RE = lyrics.document.SCRIPTED_LETTERS

/** A small tsu at the end of a syllable: a gemination mark, not "tsu". */
internal val SOKUON_RE = Regex("[っッ]\\s*$")

/**
 * Which romanisation this text wants: "ja", "zh", "ko", an alphabet read a
 * letter at a time ([LETTERWISE]), or "".
 *
 * Hangul and kana say whose script they are outright. Han characters do not --
 * they are shared -- so [japanese] carries what the document as a whole said,
 * which is the only place that question can be answered: a Japanese lyric has
 * lines that are all kanji, and one of those is not a Chinese song.
 */
fun scriptWanted(text: String?, japanese: Boolean = false): String {
    val s = text ?: ""
    if (HANGUL_RE.containsMatchIn(s)) return "ko"
    if (KANA_RE.containsMatchIn(s)) return "ja"
    if (HAN_RE.containsMatchIn(s)) return if (japanese) "ja" else "zh"
    return scriptOf(s, japanese)
}

/**
 * Whether anything here is written in a script a romanisation is for.
 *
 * Wider than CJK on purpose -- Cyrillic, Greek, Hangul, Thai, Arabic and the
 * rest all have romanisations and none of them are in that pattern -- and
 * asked by script rather than by code point, because a range wide enough to
 * catch Vietnamese's diacritics catches Vietnamese, which is written in the
 * Latin alphabet and needs nothing done to it.
 */
fun foreign(text: String?): Boolean {
    val s = text ?: ""
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        if (cp < 0x0100 || !Character.isLetter(cp)) continue
        val name = Character.getName(cp) ?: continue
        if (!name.startsWith("LATIN")) return true
    }
    return false
}

/**
 * The pieces of a line grouped into runs of one script, in order.
 *
 * Songs that put an English chorus on a Korean verse are ordinary, and so are
 * Japanese lines with a Chinese place name in them; asking the LINE what
 * language it is gets one of them wrong. A piece with no script of its own --
 * a comma, a space, "baby" -- joins the run it is inside rather than breaking
 * it in two.
 */
internal fun runsOf(texts: List<String>, japanese: Boolean = false):
        List<Pair<String, List<Int>>> {
    val out = mutableListOf<Pair<String, MutableList<Int>>>()
    for ((i, t) in texts.withIndex()) {
        val kind = scriptWanted(t, japanese)
        val last = out.lastOrNull()
        if (last != null && (kind == last.first || (kind.isEmpty() && last.first.isNotEmpty())))
            last.second.add(i)
        else out.add(kind to mutableListOf(i))
    }
    return out.map { it.first to it.second.toList() }
}

/** One reading per Hangul block, the whole piece read for context. */
internal fun koSpans(text: String): List<Triple<Int, Int, String>> =
    hangulPieces(text).mapIndexedNotNull { k, r ->
        if (r.isNotEmpty() && k < text.length && HANGUL_RE.matches(text[k].toString()))
            Triple(k, k + 1, r) else null
    }

/**
 * Romanisation per piece for a line in any script this can read.
 *
 * The same shape `lineReadingsOwned` returns -- (readings, owner) -- because
 * it IS that where the line is Japanese. Korean and Chinese have no equivalent
 * of its owner index: a reading there belongs to the character, so every piece
 * answers for itself and owner stays -1, which is what tells the caller there
 * is no word grouping to carry over. [joined] says which pieces run on from
 * the one before, so a letter read by its neighbours sees them.
 */
fun readings(texts: List<String>, japanese: Boolean = false, joined: List<Boolean>? = null):
        Pair<List<String>, List<Int>> {
    val n = texts.size
    if (n == 0) return emptyList<String>() to emptyList()
    val kinds = texts.filter { it.isNotBlank() }.map { scriptWanted(it, japanese) }.toSet()
    if (kinds.all { it == "ja" || it.isEmpty() } && "ja" in kinds)
        return lineReadingsOwned(texts)

    val out = MutableList(n) { "" }
    val owner = MutableList(n) { -1 }
    for ((kind, run) in runsOf(texts, japanese)) {
        if (kind.isEmpty()) continue
        if (kind == "ja") {
            val (got, _own) = lineReadingsOwned(run.map { texts[it] })
            for ((k, i) in run.withIndex()) out[i] = got[k]
            continue
        }
        val read = LETTERWISE[kind]
        if (read != null) {
            var word = ""
            for (i in run) {
                word = if (joined?.get(i) == true && word.isNotEmpty()) word + texts[i] else texts[i]
                val head = read(word.dropLast(texts[i].length))
                val full = read(word)
                out[i] = if (head.isNotEmpty() && full.startsWith(head)) full.substring(head.length) else read(texts[i])
            }
            continue
        }
        val joined = run.joinToString("") { canon(texts[it]) }
        val marks = if (kind == "ko") koSpans(joined)
            else pinyinPieces(joined).mapIndexedNotNull { k, r ->
                if (r.isNotEmpty() && k < joined.length &&
                    HAN_RE.matches(joined[k].toString())) Triple(k, k + 1, r) else null
            }
        var at = 0
        for (i in run) {
            val here = canon(texts[i]).length
            val got = marks.filter { it.first in at until (at + here) }.map { it.third }
            out[i] = if (kind == "zh") got.joinToString(" ") else got.joinToString("")
            at += here
        }
    }
    return out to owner
}

private val LAST_MARKS = Regex("[^\\p{L}\\p{N}_]*$")

/** A whole line's romanisation from its text, a word at a time, or "" -- `read_line`. */
fun readLine(text: String?, japanese: Boolean = false): String {
    val words = canon(text ?: "").split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty() || !canRead(words, japanese)) return ""
    val got = words.zip(readings(words, japanese).first).joinToString(" ") { (w, r) ->
        val said = r.trim()
        if (said.isEmpty()) w else if (LAST_MARKS.find(said)!!.value.isEmpty()) said + LAST_MARKS.find(w)!!.value else said
    }.replace(Regex("\\s+"), " ").trim()
    return if (SCRIPTED_RE.containsMatchIn(got)) "" else got
}

/**
 * Whether anything in [texts] can be given a reading here.
 *
 * All three readers ship in the APK, so unlike the desktop -- where Japanese
 * and Chinese each depend on a package that may not be installed -- the answer
 * is simply whether there is a script to read.
 */
fun canRead(texts: List<String>, japanese: Boolean = false): Boolean =
    runsOf(texts, japanese).any { it.first.isNotEmpty() }

/**
 * っ is a gemination mark, not the syllable "tsu".
 *
 * Returns the corrected pair, because the doubling may already be there: where
 * a source spells one syllable なっ instead of な + っ, the reading is cut into
 * "nat" / "tte" and BOTH halves carry the consonant, and adding a third spells
 * "nattte". So this normalises to exactly one, wherever it sits.
 */
fun geminate(cur: String, nxt: String): Pair<String, String>? {
    val base = cur.replace(Regex("(tsu|tu)\\s*$"), "").trimEnd()
    if (base.isEmpty() || nxt.isEmpty()) return null
    var head = nxt.trimStart()
    if (head.isEmpty() || !head[0].isLetter() || head[0].lowercaseChar() in "aeiou") return null
    // Hepburn doubles ch as t, so まっちゃ is "matcha".
    val dbl = if (head.take(2).lowercase() == "ch") 't' else head[0].lowercaseChar()
    if (head.take(2).lowercase() == "$dbl$dbl") head = head.substring(1)
    var out = base
    if (base.lastOrNull()?.lowercaseChar() != dbl) out += dbl
    return out to head
}
