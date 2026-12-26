package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineText

/**
 * The pieces more than one provider needs.
 *
 * Ported from `aligner/lyric_sources.py`. Mostly this is about telling one
 * recording from another when a search will answer for anything, and about
 * getting a backing vocal out of a line that wrote it inline.
 */

private const val WS = " \\t\\n\\u000b\\u000c\\r\\u00a0\\u2000-\\u200a\\u3000"

/** How a credit line separates the people in it. */
private val NAMES_APART = Regex("[$WS]*[/、，,&;·・][$WS]*|" +
    "[$WS]+feat\\.?[$WS]+|[$WS]+x[$WS]+", RegexOption.IGNORE_CASE)

private val LEADING_THE = Regex("^\\s*the\\s+(?=\\S)", RegexOption.IGNORE_CASE)

/** How far two durations may differ and still be the same recording. */
const val NEAR = 6.0

val PAIRS = mapOf('(' to ')', '[' to ']', '（' to '）',
                  '「' to '」', '【' to '】')

/** A note saying the track has no words in it. */
private val NO_WORDS = Regex(
    "纯音乐|純音樂|请欣赏|請欣賞|" +
    "此歌曲为没有填词|沒有填詞|" +
    "无歌词|暫無歌詞|暂无歌词|" +
    "^\\W*instrumental\\W*$|^\\W*no lyrics\\W*$", RegexOption.IGNORE_CASE)

/**
 * A credit line as the names in it, lead first. A leading "The" is dropped:
 * Deezer credits TRANSLATION-era tracks to "The Black Eyed Peas", Apple to
 * "Black Eyed Peas" (the desktop's `_who`).
 */
fun who(text: String?): List<String> =
    NAMES_APART.split(text ?: "").map { norm(LEADING_THE.replace(it, "")) }.filter { it.isNotEmpty() }

/** The scripts a name is written in: cjk, hangul, latin. */
fun kinds(text: String?): Set<String> {
    val out = HashSet<String>()
    for (ch in text ?: "") when {
        ch in '\u3040'..'\u30ff' || ch in '\u4e00'..'\u9fff' -> out.add("cjk")
        ch in '\uac00'..'\ud7af' -> out.add("hangul")
        ch.isLetter() && ch.code < 128 -> out.add("latin")
    }
    return out
}

/**
 * An exact title within [KRC_SLACK], where the two bylines are written in
 * different scripts ("TK from Ling tosite sigure" / "TK from 凛として時雨").
 */
fun billedApart(name: String, title: String, dur: Double, want: Double, singer: String, artist: String): Boolean {
    val a = kinds(singer)
    val b = kinds(artist)
    return a.isNotEmpty() && b.isNotEmpty() && a != b && norm(title).isNotEmpty() &&
        norm(name) == norm(title) && want > 0 && dur > 0 && near(dur, want, KRC_SLACK)
}

private val FEATURING = Regex("[(\\[]\\s*(?:feat|ft|featuring|with)\\b\\.?\\s*([^)\\]]+)[)\\]]" +
    "|\\s(?:feat|ft|featuring)\\b\\.?\\s+(.+)$", RegexOption.IGNORE_CASE)

/** The names a title's "(feat. X)" or "ft. X" credits. */
private fun featured(title: String?): Set<String> =
    FEATURING.findAll(title ?: "").flatMap { m -> who(m.groupValues[1].ifEmpty { m.groupValues[2] }) }.toSet()

/** Everyone a credit names past the lead, in the byline or a "(feat. X)". */
private fun guests(title: String?, artist: String?): Set<String> {
    val names = who(artist)
    return (names.drop(1).toSet() + featured(title)) - names.take(1).toSet()
}

/**
 * (the hit credits a guest we do not, it lacks one our title names). Rankings
 * put the first above length and the second just below it, as a tie-break --
 * the desktop's `_guest_halves` ("a featured cut is another recording", "a
 * missing guest only breaks a length tie").
 */
fun guestHalves(name: String?, singer: String?, title: String?, artist: String?): Pair<Boolean, Boolean> {
    if (who(artist).isEmpty() && featured(title).isEmpty()) return false to false
    val theirs = guests(name, singer)
    val ours = guests(title, artist)
    val asked = featured(title) - who(artist).take(1).toSet()
    fun unmatched(these: Set<String>, those: Set<String>): Boolean {
        if (those.isEmpty()) return these.isNotEmpty()
        val all = those.joinToString(" ")
        return these.any { a -> comparable(a, all) && those.none { b -> a in b || b in a } }
    }
    return unmatched(theirs, ours) to unmatched(asked, theirs)
}

/**
 * Is the lead the same person, and is anybody?
 *
 * Two answers because they are worth different amounts. A shared LEAD tells
 * S.L.I.D.E by Tory Lanez from Slide by Packy featuring him: the titles
 * normalise to the same five letters and the durations are six seconds apart,
 * so the lead credit is the only thing left that differs. Anybody in common is
 * weaker but still worth having, because sources disagree about who leads a
 * collaboration often enough that demanding the lead throws away real hits.
 *
 * Both true where either side has no credit at all: an unnamed artist is not
 * evidence of anything, and Kugou leaves the field empty often enough.
 */
fun sameArtist(theirs: String?, ours: String?): Pair<Boolean, Boolean> {
    val a = who(theirs)
    val b = who(ours)
    if (a.isEmpty() || b.isEmpty()) return true to true
    return (a[0] == b[0]) to (a.toSet() intersect b.toSet()).isNotEmpty()
}

/** Whether two durations are the same recording's, when both are known. */
fun near(theirs: Double, want: Double, slack: Double = NEAR): Boolean =
    !(want > 0 && theirs > 0) || Math.abs(theirs - want) <= slack

/**
 * Whether this document is a note saying the track has no words in it.
 *
 * Kugou and NetEase both answer for an instrumental with a single line reading
 * "instrumental, please enjoy", stamped across the whole song. Taken at face
 * value that is a word-timed document, and a word-timed document beats every
 * real lyric further down the chain.
 *
 * Only ever a note: three lines at most, and one of them has to say it.
 */
fun instrumental(items: List<JsonObject>): Boolean {
    if (items.isEmpty() || items.size > 3) return false
    val text = items.joinToString(" ") { lineText(it) }.trim()
    return text.isNotEmpty() && NO_WORDS.containsMatchIn(text)
}

/** A timed syllable, while a provider is still assembling one. */
data class Syl(
    var text: String,
    var start: Double,
    var end: Double,
    var part: Boolean,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("Text", text); put("StartTime", start)
        put("EndTime", end); put("IsPartOfWord", part)
    }
}

/**
 * One syllable split in two at a character, sharing its time by length.
 *
 * A bracket does not have to fall on a syllable boundary -- "(hey)" arrives as
 * one token, and so does "said (hey) to" -- so the split has to be able to
 * happen inside one. The time is divided by character count, which is wrong in
 * the way every interpolation is wrong and right in the way that matters: the
 * two halves still run end to end over the same span.
 */
fun cut(y: Syl, at: Int): Pair<Syl?, Syl?> {
    val text = y.text
    if (at <= 0) return null to y
    if (at >= text.length) return y to null
    val mid = y.start + (y.end - y.start) * (at.toDouble() / text.length)
    return Syl(text.substring(0, at), y.start, mid, false) to
        Syl(text.substring(at), mid, y.end, y.part)
}

/**
 * Close the gap a lifted bracket leaves behind.
 *
 * "Do (hey) anybody" is cut into "Do " and " anybody" with the ad-lib taken out
 * from between them, and the two spaces are now next to each other.
 */
private fun despace(rows: List<Syl>): List<Syl> {
    val out = mutableListOf<Syl>()
    for (y in rows) {
        var text = y.text
        if (out.isNotEmpty() && text.firstOrNull()?.isWhitespace() == true &&
            out.last().text.lastOrNull()?.isWhitespace() == true
        ) {
            text = text.trimStart()
            if (text.isEmpty()) continue
            out.add(y.copy(text = text))
            continue
        }
        out.add(y)
    }
    return out
}

/** Capitalise the first letter, leaving any punctuation before it alone. */
private fun leadCap(text: String): String {
    for ((i, c) in text.withIndex()) {
        if (c.isLetter()) return text.substring(0, i) + c.uppercase() + text.substring(i + 1)
    }
    return text
}

/**
 * A line's syllables split into the lead and its backing vocals.
 *
 * NetEase writes backing vocals inline and in brackets -- "best (Hahahaha)" --
 * with the brackets timed as words of their own, and Kugou's KRC does the same.
 * The view draws a backing vocal as its own voice, so they have to leave the
 * lead and become groups in their own right.
 *
 * Brackets are looked for INSIDE the syllables, not only at their edges. Once
 * a group was only recognised where a token began with one and a later token
 * ended with one, which is true of fullwidth NetEase lines and false of nearly
 * every English one: "(hey) " carries a trailing space, so it opened a group it
 * could not close, and the group ran on until some later token happened to end
 * in a bracket -- swallowing the rest of the line into a voice that never sang
 * it.
 *
 * A group that never closes is not a group: its text goes back to the lead with
 * its bracket restored, rather than being silently dropped. 「」 quote a word
 * the lead sings, so inline they are never a backing vocal. [cap] is NetEase's
 * own lowercase put right; a file opened from the phone keeps what it says.
 */
fun splitBacking(syls: List<Syl>, cap: Boolean = true): Pair<List<Syl>, List<JsonObject>> {
    val lead = mutableListOf<Syl>()
    val groups = mutableListOf<MutableList<Syl>>()
    var cur: MutableList<Syl>? = null
    var want: Char? = null
    var opened = ""
    val rest = ArrayDeque(syls.map { it.copy() })

    while (rest.isNotEmpty()) {
        val y = rest.removeFirst()
        val text = y.text
        if (cur == null) {
            val at = text.indexOfFirst { it in PAIRS && it != '「' }
            if (at < 0) { lead.add(y); continue }
            val (before, after0) = cut(y, at)
            if (before != null && before.text.isNotBlank()) lead.add(before)
            var after = after0 ?: continue
            opened = after.text.take(1)
            want = PAIRS[after.text[0]]
            cur = mutableListOf()
            cut(after, 1).second?.let { rest.addFirst(it) }
            continue
        }
        val at = text.indexOf(want!!)
        if (at < 0) {
            if (text.isNotEmpty()) cur.add(y)
            continue
        }
        val (before, after0) = cut(y, at)
        if (before != null && before.text.isNotBlank()) cur.add(before)
        if (cur.isNotEmpty()) groups.add(cur)
        cur = null
        want = null
        after0?.let { a -> cut(a, 1).second?.let { rest.addFirst(it) } }
    }

    var leadOut = lead.toList()
    if (cur != null && cur.isNotEmpty()) {
        cur[0] = cur[0].copy(text = opened + cur[0].text)
        leadOut = leadOut + cur
    }
    leadOut = despace(leadOut)

    val out = mutableListOf<JsonObject>()
    for (g in groups) {
        var run = despace(g).filter { it.text.isNotBlank() }
        if (run.isEmpty()) continue
        run = run.toMutableList().also {
            if (cap) it[0] = it[0].copy(text = leadCap(it[0].text))
            it[it.size - 1] = it.last().copy(part = false)
        }
        out.add(buildJsonObject {
            put("Syllables", JsonArray(run.map { it.toJson() }))
            put("StartTime", run.first().start)
            put("EndTime", run.maxOf { it.end })
        })
    }
    return leadOut to out
}


/** A line that is a credit rather than a lyric. Kugou writes them as lines. */
private val CREDIT = Regex(
    "^[$WS]*(?:" +
    "[一-鿿]{0,6}?(?:作词|作曲|编曲|制作|" +
    "出品|监制|录音|混音|母带|吉他|" +
    "贝斯|鼓|键盘|和声|弦乐|人声|" +
    "策划|统筹|发行|工程师|演奏|" +
    "词|曲)[一-鿿]{0,2}?" +
    "|lyric(?:s|ist)?|compos(?:ed|er|ition)|writ(?:ten|er)|music" +
    "|arrang(?:ed|er|ement)|produc(?:ed|er|tion)|mix(?:ed|ing)?|talkbox|rap" +
    "|master(?:ed|ing)?|record(?:ed|ing)?|vocals?|performed|engineer(?:ed)?" +
    "|backing vocals?|guitars?|bass|drums|keyboards?|strings?|piano" +
    ")[$WS]*(?:by)?[$WS]*[:：]" +
    // NetEase writes credits as "Role : Name"; matched by that shape, and the
    // studio line that closes such a run (the desktop's NE_CREDIT).
    "|^\\s*\\p{L}[\\p{L}\\p{N}_&/'’.\\- ]{0,38}?\\s[:：]\\s*\\S" +
    "|^\\s*(?:recorded|mixed|mastered|engineered|published|administered)\\s+(?:at|by|in)\\b|^\\s*[℗©]",
    RegexOption.IGNORE_CASE)

/** A credit line that names who WROTE the song, and who they were. */
private val WROTE = Regex(
    "^[$WS]*(作词|作曲|词|曲|lyric(?:s|ist)?|" +
    "compos(?:ed|er|ition)|writ(?:ten|er)|music)[$WS]*(?:by)?[$WS]*[:：][$WS]*(.+)$",
    RegexOption.IGNORE_CASE)


private val CREDIT_APART = Regex("[$WS]*[/\u3001,\uff0c&][$WS]*")

/**
 * Whether a line is a credit rather than a lyric.
 *
 * NetEase and Kugou both write the credits as lyric lines, stamped like the
 * rest of the song, so they have to be recognised or they scroll past as
 * verse one.
 */
fun neCredit(body: String): Boolean = CREDIT.containsMatchIn(body)

/** Whoever a credit line said WROTE the song, or null if it did not say. */
fun neWrote(body: String): String? = WROTE.find(body)?.groupValues?.get(2)

/** A credit's names, however that line separated them. */
fun creditNames(said: String): List<String> = CREDIT_APART.split(said)


/**
 * Reading a field off a document, in the two shapes every provider wants.
 *
 * Kept here rather than repeated per file: a private copy in each was fine
 * until one of them needed to be visible, and then the two resolutions
 * collided.
 */
internal fun JsonObject.textOf(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content ?: ""

internal fun JsonObject.numOf(key: String): Double =
    (this[key] as? JsonPrimitive)?.doubleOrNull ?: 0.0

internal fun JsonObject.flagOf(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
