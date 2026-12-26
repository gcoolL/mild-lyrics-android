package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineEnd
import lyrics.document.lineStart
import lyrics.document.lineText

/**
 * Ad-libs: the second voice, wherever each side happened to file it.
 *
 * Ported from `_peel_bracket`, `_peel_aside`, `_place_dark` and `_lift_strays`
 * in `aligner/lyric_sources.py`, with the helpers they lean on. Apple marks a
 * backing vocal by writing it in brackets inside the lead's own text; QQ and
 * Kugou file the same shout as a line of its own. Read as text, Apple's is
 * sung by the lead voice in the lead voice's place on the screen, and its
 * words fill in whenever the last word of the line does. Somebody else
 * usually knows better.
 */

/** How far from the line a donor's ad-lib may sit and still be its ad-lib. */
const val ASIDE_REACH = 2.0

/** The same, for a stray the base never wrote down at all. */
const val STRAY_REACH = 0.6

/** Past this many words a shout is a lyric, whatever its vocabulary. */
const val CRY_WORDS = 4

/** How far two voices may overlap before they are one voice drawn twice. */
const val DOUBLE_SLACK = 0.15

private const val OPENERS = "([（【"
private const val CLOSERS = ")]）】"
private const val ASIDE_TRIM = " \t,;:.-—–~(（[【"

private val BRACKETED_PEEL =
    Regex("\\s*[(（\\[【]([^)）\\]】]{1,60})[)）\\]】]")
private val ASIDE_IN = Regex("[(\\[（【]([^)\\]）】]*)[)\\]）】]")
private val WORDISH = Regex("[^\\p{L}\\p{N}_'’-]+")
private val MASKED = Regex("\\*\\*+")
private val WORD_MARKS = Regex("^[&+/@]$")
private val SPACES2 = Regex("\\s{2,}")

/** Words that are shouting rather than lyric. */
val CRIES: Set<String> = setOf(
    "yeah", "yea", "yah", "yuh", "ye", "oh", "ooh", "ohh", "oo", "ah",
    "ahh", "aah", "uh", "uhh", "huh", "hey", "ay", "ayy", "aye", "woo",
    "whoo", "hoo", "wow", "damn", "god", "lord", "what", "nah", "na",
    "la", "mm", "mmm", "hmm", "hm", "ha", "haha", "hahaha", "go", "come",
    "on", "let's", "lets", "yo", "ey", "eh", "okay", "ok", "mhm", "brr",
    "skrrt", "uh-huh", "woah", "whoa", "baby", "now", "yes", "no", "one",
    "two", "three", "four",
)

/** The words of [text], as this engine counts words. */
internal fun wordsOf(text: String?): List<String> =
    WORDISH.split(text ?: "").filter { it.isNotEmpty() }

/** Whether a line is nothing but shouting: yeah, ooh, come on, oh God. */
fun aCry(text: String?): Boolean {
    val words = wordsOf(text?.lowercase()).map { it.trim('\'', '’', '-') }
        .filter { it.isNotEmpty() }
    return words.isNotEmpty() && words.all { it in CRIES }
}

/**
 * Whether a syllable is nothing but punctuation.
 *
 * A mask is not, and neither is a symbol that is really a word.
 */
fun markOnly(text: String?): Boolean {
    val s = text ?: ""
    return lineKey(s).isEmpty() && !MASKED.containsMatchIn(s) &&
        !WORD_MARKS.matches(s.trim())
}

/** Whether a punctuation syllable is said, as the dot of "Twitch.tv": `.`, `/` or `:` welded to words on both sides. */
internal fun spokenMark(prev: JsonObject, y: JsonObject, next: JsonObject?): Boolean {
    val said = y.textOf("Text").trim()
    if (next == null || said.isEmpty() || said.any { it !in "./:" }) return false
    val before = prev.textOf("Text").trimEnd('\u200b')
    val after = next.textOf("Text").trimStart('\u200b')
    return (prev.flagOf("IsPartOfWord") || y.flagOf("IsPartOfWord")) &&
        before.lastOrNull()?.isLetterOrDigit() == true && after.firstOrNull()?.isLetterOrDigit() == true
}

/**
 * The line without a bracket the lifted piece left hanging open.
 *
 * QQ writes 'Woo' where Apple writes '(Woo, woo)', so peeling the ad-lib off
 * the tail can cut inside the brackets and leave the line reading
 * "I ain't playin' nice (Woo".
 */
internal fun unclosed(text: String?): String {
    val s = text ?: ""
    var depth = 0
    var at = -1
    for ((i, c) in s.withIndex()) {
        if (c in OPENERS) { if (depth == 0) at = i; depth++ }
        else if (c in CLOSERS && depth > 0) depth--
    }
    return if (depth > 0 && at >= 0) s.substring(0, at).trimEnd { it in ASIDE_TRIM } else s
}

/** The bracketed pieces of a line that carry any letters at all. */
internal fun asidesIn(text: String?): List<String> =
    ASIDE_IN.findAll(text ?: "").map { it.groupValues[1] }
        .filter { lineKey(it).isNotEmpty() }.toList()

/** The syllables of a line or of one of its backing groups. */
internal fun syllablesOf(part: JsonObject): List<JsonObject> {
    val lead = part["Lead"] as? JsonObject
    val from = (lead?.get("Syllables") as? JsonArray)
        ?: (part["Syllables"] as? JsonArray)
    return from?.mapNotNull { it as? JsonObject } ?: emptyList()
}

/** (start, end) of a line or a backing group, from whatever it carries. */
internal fun groupSpan(part: JsonObject, syls: List<JsonObject>): Pair<Double?, Double?> {
    val at = part.numOrNull("StartTime") ?: syls.firstOrNull()?.numOrNull("StartTime")
    val done = part.numOrNull("EndTime") ?: syls.lastOrNull()?.numOrNull("EndTime")
    return at to (done ?: at)
}

/** Every stamp in a group, moved by the same amount. */
internal fun slide(node: JsonObject, by: Double): JsonObject {
    val made = LinkedHashMap<String, JsonElement>(node)
    for (attr in listOf("StartTime", "EndTime"))
        node.numOrNull(attr)?.let { made[attr] = JsonPrimitive(it + by) }
    (node["Syllables"] as? JsonArray)?.let { arr ->
        made["Syllables"] = JsonArray(arr.mapNotNull { it as? JsonObject }
            .map { slide(it, by) })
    }
    return JsonObject(made)
}

/**
 * Whether a borrowed rhythm is the right length for the room it is going into.
 */
internal fun fits(syls: List<JsonObject>, at: Double?, nxt: Double?): Boolean {
    if (syls.isEmpty() || at == null || nxt == null || nxt <= at) return true
    val first = syls.first().numOrNull("StartTime") ?: return true
    val last = syls.last().numOrNull("EndTime") ?: return true
    return (last - first) <= (nxt - at) * BLEND_LONG
}

/** How long a borrowed rhythm may run against the room it is going into. */
const val BLEND_LONG = 1.6

/**
 * Whether the line already writes this ad-lib into its own text.
 *
 * Two shouts at the same moment are one shout, whichever way each side
 * happened to spell it -- Apple's "(Ooh)" against QQ's "Woo".
 */
internal fun spokenFor(text: String, line: JsonObject): Boolean {
    val key = lineKey(text)
    return asidesIn(line.textOf("Text")).any {
        kin(key, lineKey(it)) || (aCry(it) && aCry(text))
    }
}

/** Whether the donor has these words elsewhere over the same seconds. */
private fun echoes(key: String, j: Int, line: JsonObject,
                   said: List<Said>): Boolean {
    val lo = line.numOrNull("StartTime") ?: return false
    val hi = lineEnd(line) ?: lo
    return said.any { it.key.isNotEmpty() && it.key.contains(key) && it.at != j &&
        it.start <= hi && it.end >= lo }
}

/** One of the donor's own lines, reduced to what the tests here ask of it. */
private data class Said(val at: Int, val start: Double, val end: Double,
                        val key: String)

/** Every voice one finished line draws, as (words, start, end). */
private fun spansOf(line: JsonObject): List<Triple<String, Double, Double>> {
    val out = mutableListOf<Triple<String, Double, Double>>()
    val lead = line["Lead"] as? JsonObject
    val at = lineStart(line)
    val done = lineEnd(line)
    if (lead != null && syllablesOf(lead).isNotEmpty() && at != null)
        out.add(Triple(lineKey(lineText(line)), at, done ?: at))
    for (g in (line["Background"] as? JsonArray).orEmpty()) {
        val obj = g as? JsonObject ?: continue
        val syls = (obj["Syllables"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            ?: emptyList()
        val (s, e) = groupSpan(obj, syls)
        if (syls.isNotEmpty() && s != null)
            out.add(Triple(lineKey(syllablesText(syls)), s, e ?: s))
    }
    return out
}

/**
 * Whether the document already sings these words across these seconds.
 *
 * An ad-lib is a SECOND voice. Where the words are on the screen already --
 * as a line's own lyric, or as an ad-lib another donor has lent it -- adding
 * them again does not add a voice, it draws the one that is there twice.
 */
private fun doubled(out: List<JsonObject>, key: String, at: Double,
                    until: Double): Boolean {
    for (line in out) for ((k, s, e) in spansOf(line)) {
        if (k.isEmpty() || !(kin(key, k) || k.contains(key))) continue
        if (minOf(until, e) - maxOf(at, s) > -DOUBLE_SLACK) return true
    }
    return false
}

/**
 * The base's own words for an ad-lib, on the donor's clock.
 *
 * The two write the same shout differently often enough that the letters will
 * not always line up -- "(Ooh)" against "Woo", "(Woo, woo)" against a single
 * "Woo". What is on the screen should still be what the lyric says, so the
 * words are the base's in every case and only the timing is borrowed.
 */
internal fun ourWords(inner: String, syls: List<JsonObject>): List<JsonObject> {
    if (syls.isEmpty()) return emptyList()
    relay(inner, syls)?.let { return it.map { p -> p.toJson() } }
    val key = lineKey(inner)
    val keys = syls.map { lineKey(it.textOf("Text")) }
    for (i in syls.indices) {
        val run = StringBuilder()
        for (j in i until syls.size) {
            run.append(keys[j])
            if (run.toString() == key)
                relay(inner, syls.subList(i, j + 1))
                    ?.let { return it.map { p -> p.toJson() } }
            if (run.length >= key.length) break
        }
    }
    // The keys go on whether or not the donor filled them: a group with no
    // stamp is what the caller downstream already knows how to leave alone,
    // and dropping the field instead would hide that it asked.
    return listOf(buildJsonObject {
        put("Text", inner.trim())
        put("StartTime", syls.first().numOrNull("StartTime"))
        put("EndTime", syls.last().numOrNull("EndTime"))
    })
}

/**
 * A set keyed on object identity, the way Python's `id()`-keyed sets are.
 *
 * Equality will not do: two of a donor's lines can be the same shout written
 * the same way, and marking one spoken for must not mark the other.
 */
internal class Ids {
    private val seen: MutableSet<Any> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    fun add(x: Any): Boolean = seen.add(x)
    operator fun contains(x: Any): Boolean = x in seen
    val size: Int get() = seen.size
}

/** The lead group's syllables, which is what a donor line lends. */
internal fun leadSyls(item: JsonObject?): List<JsonObject> {
    val lead = item?.get("Lead") as? JsonObject ?: return emptyList()
    return (lead["Syllables"] as? JsonArray)?.mapNotNull { it as? JsonObject }
        ?: emptyList()
}

/** One candidate ad-lib the donors have timed, ready to be matched loosely. */
internal data class Aside(
    val part: JsonObject, val start: Double, val end: Double?,
    val key: String, val syls: List<JsonObject>,
)

/**
 * Ad-libs the base writes into the line, given the timing a donor has.
 *
 * [peelAside] does this from the other side -- OUR line runs past where the
 * donor's stops -- and only where the donor's text matches the leftover
 * exactly. Neither holds here. The line is identical to the donor's own,
 * brackets and all, in the three-way where the lines come from NetEase; and
 * the two sides rarely write a shout the same number of times, Apple's
 * "(Woo, woo)" against QQ's "Woo". So this one takes the bracket as the
 * signal, which for a document that uses brackets this way it is, and matches
 * the shout loosely.
 *
 * Returns the lifted groups, and rewrites [new]'s text; the caller's map is
 * the one mutated, so a donor line is only ever lifted once.
 */
internal fun peelBracket(new: MutableMap<String, JsonElement>, pool: List<Aside>,
                         start: Double?, end: Double?,
                         spoken: Ids): List<JsonObject> {
    val text = (new["Text"] as? JsonPrimitive)?.contentOrNull ?: ""
    if (text.isEmpty() || OPENERS.none { text.contains(it) }) return emptyList()
    val lo = start ?: return emptyList()
    val hi = end ?: lo
    val got = mutableListOf<JsonObject>()

    val left = BRACKETED_PEEL.replace(text) { m ->
        val inner = m.groupValues[1]
        val key = lineKey(inner)
        if (key.isEmpty()) return@replace m.value
        val cry = aCry(inner)
        var best: Triple<Triple<Int, Int, Double>, JsonObject, List<JsonObject>>? = null
        for (a in pool) {
            if (a.part in spoken) continue
            val said = lineText(buildJsonObject { put("Lead", a.part) })
            if (!(kin(key, a.key) || (cry && aCry(said)))) continue
            if (a.start < lo - ASIDE_REACH || a.start > hi + ASIDE_REACH) continue
            val near = Triple(if (kin(key, a.key)) 0 else 1,
                              Math.abs(a.key.length - key.length),
                              Math.abs(a.start - lo))
            if (best == null || lessThan(near, best!!.first))
                best = Triple(near, a.part, a.syls)
        }
        val pick = best ?: return@replace m.value
        val said = ourWords(inner, pick.third)
        got.add(buildJsonObject {
            put("Syllables", JsonArray(said))
            put("StartTime", said.first().numOrNull("StartTime"))
            put("EndTime", said.last().numOrNull("EndTime"))
        })
        spoken.add(pick.second)
        ""
    }.let { SPACES2.replace(it, " ").trim() }

    if (got.isEmpty()) return emptyList()
    // Nothing but brackets: the "ad-libs" were the whole line, so it is a
    // line, and taking them out would leave the screen blank where it sang.
    if (lineKey(left).isEmpty()) return emptyList()
    new["Text"] = JsonPrimitive(left)
    return got
}

/** Python's tuple ordering, which Kotlin's Triple does not give for free. */
private fun lessThan(a: Triple<Int, Int, Double>, b: Triple<Int, Int, Double>): Boolean {
    if (a.first != b.first) return a.first < b.first
    if (a.second != b.second) return a.second < b.second
    return a.third < b.third
}

/**
 * Lift a trailing ad-lib out of a line the donor times without it.
 *
 * Apple writes one line where the donor writes two, and relaying one onto the
 * other leaves everything past the donor's last word stuck to a single
 * syllable -- filling in one lump while the donor's timing for it sits unused
 * in the next line down.
 *
 * The brackets are not the signal and never were. What says so is that the
 * donor's line for this line is a PREFIX of it: the donor split where we did
 * not. Both conditions are required, and it declines wherever either is in
 * doubt.
 */
internal fun peelAside(new: MutableMap<String, JsonElement>, q: JsonObject,
                       qit: List<JsonObject>, start: Double?,
                       end: Double?): Pair<JsonObject, Int>? {
    val text = (new["Text"] as? JsonPrimitive)?.contentOrNull ?: ""
    val ours = lineKey(text)
    val theirs = lineKey(lineText(q))
    if (theirs.isEmpty() || !ours.startsWith(theirs) || ours.length <= theirs.length)
        return null
    val want = ours.substring(theirs.length)
    val idx = text.indices.filter { text[it].isLetterOrDigit() }
    if (idx.size != ours.length || theirs.length >= idx.size) return null
    val cut = idx[theirs.length]
    val core = unclosed(text.substring(0, cut).trimEnd { it in ASIDE_TRIM })
    if (core.isEmpty()) return null
    val lo = start
    val hi = end ?: lo
    for ((j, other) in qit.withIndex()) {
        if (other === q || lineKey(lineText(other)) != want) continue
        val syls = leadSyls(other)
        val s2 = lineStart(other) ?: continue
        if (syls.isEmpty()) continue
        if (lo != null && (s2 < lo - ASIDE_REACH || s2 > (hi ?: lo) + ASIDE_REACH))
            continue
        val e2 = lineEnd(other)
        new["Text"] = JsonPrimitive(core)
        return buildJsonObject {
            put("Syllables", JsonArray(syls))
            put("StartTime", s2)
            put("EndTime", e2 ?: s2)
        } to j
    }
    return null
}

/**
 * A line nobody could match by its letters, given the stamp of the donor line
 * left standing where it belongs.
 *
 * A donor that mishears a line writes a different line. On slayr's "Eyesight"
 * Apple has "In your life (In your life)" where NetEase and QQ Music both
 * heard "And you'll learn (And you'll learn)" -- the same second and a half of
 * the same recording, 0.52 alike by their letters, so the pairing and the
 * re-stream's cut all walk past it.
 *
 * So it asks the one question the letters cannot: our line has a lit line
 * either side of it, and exactly one line of the donor's is still standing
 * free in the hole between them -- then they are the same line, whatever
 * either side heard. One line and no choice to make is the whole of the test;
 * two, and it declines, because picking between them is the guessing this is
 * here to avoid.
 *
 * Only the timing is taken. The words stay the base's -- the donor misheard
 * this line, and that is the reason it is here at all.
 */
internal fun placeDark(out: MutableList<MutableMap<String, JsonElement>>,
                       qit: List<JsonObject>, spoken: Ids) {
    val lit = out.indices.filter { JsonObject(out[it]).numOrNull("StartTime") != null }
    if (lit.size < 2) return
    val free = mutableListOf<Triple<JsonObject, Double, Double>>()
    for (q in qit) {
        val at = lineStart(q) ?: continue
        val text = lineText(q)
        if (lineKey(text).isEmpty() || aCry(text)) continue
        free.add(Triple(q, at, lineEnd(q) ?: at))
    }
    if (free.isEmpty()) return
    for ((a, b) in lit.zipWithNext()) {
        // Exactly one line between two lit ones: any more and there is a
        // choice to make, which is what this declines to do.
        if (b - a != 2) continue
        val lo = lineEnd(JsonObject(out[a])) ?: continue
        val hi = JsonObject(out[b]).numOrNull("StartTime") ?: continue
        if (lo >= hi) continue
        val said = free.filter { (q, at, _) ->
            q !in spoken && at >= lo - STRAY_REACH && at < hi
        }
        if (said.size != 1) continue
        val (q, at, done) = said[0]
        val ln = out[a + 1]
        if (spokenFor(lineText(q), JsonObject(ln))) continue
        val start = maxOf(at, lo)
        ln["StartTime"] = JsonPrimitive(start)
        ln["EndTime"] = JsonPrimitive(maxOf(minOf(done, hi), start + 0.05))
        spoken.add(q)
    }
}

/**
 * The donor's ad-libs that our lines have no place for, lifted onto them.
 *
 * QQ Music and Kugou file an ad-lib as a line of its own far more often than
 * Apple does, and where Apple has not written it at all there is nothing for
 * the line-by-line pairing to attach it to -- so it was dropped, timing and
 * all.
 *
 * Only two kinds are lifted, because the cost of being wrong is a real lyric
 * drawn as an afterthought: the shouting, every word of it in [CRIES]; and an
 * echo -- words another of the donor's OWN lines is singing across this
 * stretch of the song, which is what a backing vocal repeating the hook is.
 *
 * That second test asks the donor rather than the base on purpose. Where the
 * base writes one line and the donor writes two, the donor's second line is
 * the rest of the lyric, not an ad-lib.
 */
internal fun liftStrays(out: MutableList<MutableMap<String, JsonElement>>,
                        qit: List<JsonObject>, spoken: Ids,
                        slid: Map<Int, Double>) {
    val starts = out.indices.mapNotNull { i ->
        JsonObject(out[i]).numOrNull("StartTime")?.let { i to it }
    }
    if (starts.isEmpty()) return
    val said = mutableListOf<Said>()
    for ((j, q) in qit.withIndex()) {
        val s = lineStart(q) ?: continue
        said.add(Said(j, s, lineEnd(q) ?: s, lineKey(lineText(q))))
    }
    for ((j, q) in qit.withIndex()) {
        if (q in spoken) continue
        val text = lineText(q)
        val key = lineKey(text)
        val syls = leadSyls(q)
        val begin = lineStart(q)
        if (key.isEmpty() || syls.isEmpty() || begin == null) continue
        if (wordsOf(text).size > CRY_WORDS) continue
        var host: Int? = null
        for ((i, at) in starts) { if (at <= begin) host = i else break }
        val at = host ?: continue
        val ln = out[at]
        val stop = JsonObject(ln).numOrNull("EndTime")
        if (stop != null && begin > stop + STRAY_REACH) continue
        if (kin(key, lineKey((ln["Text"] as? JsonPrimitive)?.contentOrNull ?: "")))
            continue
        if (!(aCry(text) || echoes(key, j, JsonObject(ln), said))) continue
        if (spokenFor(text, JsonObject(ln)) ||
            (at + 1 < out.size && spokenFor(text, JsonObject(out[at + 1])))) continue
        // Python reaches the line's own list through setdefault, so a line
        // that gets this far and is then turned down keeps an empty
        // Background it did not have before. That shows up in the document,
        // so it is not a detail to tidy away.
        if (ln["Background"] !is JsonArray) ln["Background"] = JsonArray(emptyList())
        val groups = (ln["Background"] as JsonArray)
            .mapNotNull { it as? JsonObject }.toMutableList()
        if (groups.any { kin(key, lineKey(lineText(buildJsonObject { put("Lead", it) }))) })
            continue
        val end = lineEnd(q)
        val group = slide(buildJsonObject {
            put("Syllables", JsonArray(syls))
            put("StartTime", begin)
            put("EndTime", end ?: begin)
        }, slid[at] ?: 0.0)
        val gs = group.numOrNull("StartTime") ?: continue
        val ge = group.numOrNull("EndTime") ?: gs
        if (doubled(out.map { JsonObject(it) }, key, gs, ge)) continue
        groups.add(group)
        groups.sortBy { it.numOrNull("StartTime") ?: 0.0 }
        ln["Background"] = JsonArray(groups)
        JsonObject(ln).numOrNull("EndTime")?.let {
            // An ad-lib may run on as a background, not stretch its host over the next line.
            val nxt = out.getOrNull(at + 1)?.let { n -> lineStart(JsonObject(n)) }
            ln["EndTime"] = JsonPrimitive(maxOf(it, if (nxt != null) minOf(ge, maxOf(it, nxt)) else ge))
        }
        // Deliberately not marked spoken for: the donor's list is walked once
        // here, and the caller runs this over a second donor whose lines are
        // different objects anyway.
    }
}
