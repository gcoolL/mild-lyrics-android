package lyrics.sources

/**
 * Whether a hit is about the recording that was asked for.
 *
 * Ported from `aligner/lyric_sources.py`. This is what stands between a search
 * and the wrong cut of a song: asking LRCLIB for Protostar's instrumental
 * "Galaxies" once returned "Galaxies (Rogue Remix)", four minutes flat against
 * four minutes five, sorted to the top for being the only hit anybody had
 * synced.
 *
 * Written with explicit character classes rather than `\w` and `\b` where the
 * meaning has to be Unicode-aware -- Android's regex engine is ICU and does not
 * take the JDK's flag for it.
 */

/** Words that say a title names a DIFFERENT recording, not a longer name. */
private val ALT_CUT = Regex(
    "\\b(live|acoustic|cover|remix|instrumental|karaoke|nightcore|demo|" +
        "tribute|rehearsal|session|mashup|parody|sped[\\s-]?up|slowed|" +
        "a[\\s-]?capp?ella|bootleg|re-?work|flip|vip|mixed)\\b",
    RegexOption.IGNORE_CASE)

private val NOISE = Regex(
    "\\s*[(\\[](?:feat|ft|with|remaster|remix|explicit|deluxe)[^)\\]]*[)\\]]",
    RegexOption.IGNORE_CASE)

private val TRAILING = Regex(
    "\\s*-\\s*(single|ep|remaster(ed)?.*|feat\\..*)$", RegexOption.IGNORE_CASE)

private val CAMEL = Regex("(?<=[a-z0-9])(?=[A-Z])")
private val NOT_LETTER = Regex("[^a-z]")

/**
 * The version markers a title carries, spelling flattened.
 *
 * Run over a title with its camel case pulled apart, because Kugou files the
 * one this was written for as "Galaxies (RogueRemix)" -- no space, and so no
 * word boundary for `\bremix\b` to find. The capital is the boundary there,
 * and it is the only place the missing space can be read from.
 */
fun cutWords(text: String?): Set<String> {
    val spaced = CAMEL.replace(text ?: "", " ")
    return ALT_CUT.findAll(spaced)
        .map { NOT_LETTER.replace(it.groupValues[1].lowercase(), "") }
        .toSet()
}

/**
 * Whether a hit's title is about the recording that was asked for.
 *
 * False only when the hit claims a version that was not asked for. A title
 * that says LESS than ours says nothing against itself -- half these
 * catalogues drop the parenthetical -- so the test runs one way.
 */
fun sameCut(theirs: String?, ours: String?): Boolean =
    (cutWords(theirs) - cutWords(ours)).isEmpty()

/** Loose title/artist key: case, spacing and punctuation all thrown away. */
fun norm(s: String?): String {
    var out = NOISE.replace(s ?: "", "")
    out = TRAILING.replace(out, "")
    return out.lowercase().filter { it.isLetterOrDigit() }
}

/** A bracketed tag: "(Radio Edit)", "（ウタ from ONE PIECE FILM RED）" -- the desktop's `BRACKETED`. */
internal val TAG_BRACKET = Regex("\\s*[(（\\[【]([^)）\\]】]{1,60})[)）\\]】]")

private val TAG_TAIL = Regex("\\s+[-–—~～/|]\\s.*$|\\s+(?:feat|ft|featuring)\\.?\\s.*$", RegexOption.IGNORE_CASE)
private val LATIN_OR_DIGIT = Regex("[a-z0-9]")

/**
 * Whether [longer] is [shorter] plus a tag: "Stronger (Radio Edit)", "Song -
 * From X". Bare extra words are another song ("LOST IN THE ECHO" is not
 * "Lost"); where the extra holds no Latin letters or digits (感電 and its
 * kana), containment is enough. The desktop's `_tagged`.
 */
fun tagged(longer: String?, shorter: String?): Boolean {
    val s = norm(shorter)
    val whole = norm(longer)
    if (s.length < 4 || s !in whole) return false
    fun core(t: String?) = norm(TAG_TAIL.replace(TAG_BRACKET.replace(t ?: "", ""), ""))
    if (core(longer) == core(shorter)) return true
    return !LATIN_OR_DIGIT.containsMatchIn(whole.replaceFirst(s, ""))
}

/**
 * Whether two titles name the same song, allowing for a longer one -- the
 * desktop's `_same_song`.
 *
 * A source may have "Stronger (Radio Edit)" where "Stronger" was asked for,
 * because that is the same recording described at more length. It may not
 * answer for something that merely contains our words, and not for something
 * whose extra words say it is a different cut. A short title with a tag is
 * the same once the tag is gone: 新時代 (ウタ from …).
 */
fun sameSong(theirs: String?, ours: String?): Boolean {
    val a = norm(theirs)
    val b = norm(ours)
    if (a.isEmpty() || b.isEmpty()) return false
    if (!sameCut(theirs, ours)) return false
    if (a == b || tagged(theirs, ours) || tagged(ours, theirs)) return true
    return b == norm(TAG_BRACKET.replace(theirs ?: "", "")) || a == norm(TAG_BRACKET.replace(ours ?: "", ""))
}

/**
 * [norm], with any version marker kept out of the words it swallowed.
 *
 * For the one lookup that is a map and not a list of hits to examine: there
 * the question has to be asked of the key itself, or "Galaxies (Remix)" and
 * "Galaxies" are the same string and the index cannot tell them apart.
 *
 * A title carrying no marker keys exactly as [norm] alone did, which is almost
 * all of them, and is what lets an index cached before this existed go on
 * answering for them.
 */
fun songKeyOf(name: String?): String {
    val cut = cutWords(name)
    return norm(name) + if (cut.isNotEmpty()) "\u0001" + cut.sorted().joinToString(",") else ""
}
