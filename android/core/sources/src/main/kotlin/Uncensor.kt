package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.payload

/**
 * Putting back the words a source masked -- `uncensor`, `_unmask_with` and
 * their helpers from the desktop's `lyric_sources.py`.
 *
 * Costs nothing on a document with no masks: they are counted first. Where
 * there are some, each donor (LRCLIB, then Genius -- they do not mask the
 * same words) is aligned against the document as one long stream of words, and
 * a mask is filled from what the donor sings in the gap where it falls.
 *
 * Left alone: a document timed by hand or credited to a person (its masks are
 * that person's reading), and a recording whose title or album says it is the
 * clean edit -- filling a mask there writes a word over a silence.
 */
private const val MASK = '*'
private const val UNMASK_EDGE = "\"'`“”‘’(){}[]<>,.!?;:…-–—"
private const val UNMASK_SHARE = 0.5
private const val UNMASK_REACH = 4
private val CLEAN_MARK = Regex(
    "[\\(\\[]\\s*(?:clean|censored|edited)(?:\\s+(?:version|edit))?\\s*[\\)\\]]" +
        "|[-–—]\\s*(?:clean|censored|edited)(?:\\s+(?:version|edit))?\\s*$",
    RegexOption.IGNORE_CASE)

/** Why this document's masks are to be left alone, or "" if they are not. */
fun cleanEdit(doc: JsonObject?, title: String, album: String): String {
    val hand = (payload(doc)["_hand"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (hand.isNotEmpty()) return "timed by hand · $hand"
    val who = creditsOf(doc).map { it.name }.filter { it.isNotEmpty() }
    if (who.isNotEmpty()) return "a community sync · " + who.take(2).joinToString(", ")
    for ((field, text) in listOf("title" to title, "album" to album))
        if (text.isNotEmpty() && CLEAN_MARK.containsMatchIn(text)) return "the $field says so"
    return ""
}

/** [doc] with the masks the donors could fill filled in, and how many; the same object when none. */
fun uncensor(doc: JsonObject?, donors: List<JsonObject>, title: String = "", album: String = ""): Pair<JsonObject?, Int> {
    if (doc == null || maskedWords(doc) == 0) return doc to 0
    if (cleanEdit(doc, title, album).isNotEmpty()) return doc to 0
    var out: JsonObject = doc
    var total = 0
    for (donor in donors) {
        val (got, mends) = unmaskWith(out, donor)
        if (mends > 0) {
            // Spicy's words may be among them now (the explicit pressing's): marked as its own, so they are not saved.
            out = (unlump(got) ?: got).edit(*spicyStamp(donor))
            total += mends
            if (maskedWords(out) == 0) break
        }
    }
    return (if (total > 0) out else doc) to total
}

// ------------------------------------------------------------------ words

private fun bare(word: String): Triple<String, String, String> {
    var i = 0
    var j = word.length
    while (i < j && word[i] in UNMASK_EDGE) i++
    while (j > i && word[j - 1] in UNMASK_EDGE) j--
    return Triple(word.substring(0, i), word.substring(i, j), word.substring(j))
}

private fun hidden(word: String): Boolean {
    val core = bare(word).second
    if (MASK !in core || core.length < 2) return false
    val lead = core.first() == MASK
    val tail = core.last() == MASK
    return !(lead && tail && core.trim(MASK).isNotEmpty())
}

private fun blank(mask: String) = bare(mask).second.trim(MASK).isEmpty()

private fun fill(mask: String, word: String): String {
    val (lo, core, hi) = bare(mask)
    val said = bare(word).second
    if (core.length != said.length || MASK !in core || MASK in said || blank(mask)) return ""
    val out = StringBuilder()
    for ((m, s) in core.zip(said)) {
        if (m != MASK) {
            if (m.lowercaseChar() != s.lowercaseChar()) return ""
            out.append(m)
        } else if (s.isLetterOrDigit() || s in "'’-") out.append(s)
        else return ""
    }
    return lo + out + hi
}

/** Where a word lives: (syllable, from, to) pieces, or a word index in a line with no syllables. */
private data class Slot(val where: List<Any>, val which: Any, val text: String)

private fun sylWords(syls: List<JsonObject>): List<Pair<List<Triple<Int, Int, Int>>, String>> {
    val out = mutableListOf<Pair<List<Triple<Int, Int, Int>>, String>>()
    var run = mutableListOf<Triple<Int, Int, Int>>()
    var word = ""
    for ((k, y) in syls.withIndex()) {
        val text = (y["Text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        var at = 0
        for (piece in splitKeep(text)) {
            if (piece.isEmpty()) continue
            if (piece.isNotBlank()) {
                run.add(Triple(k, at, at + piece.length))
                word += piece
            } else if (word.isNotEmpty()) {
                out.add(run.toList() to word); run = mutableListOf(); word = ""
            }
            at += piece.length
        }
        val part = (y["IsPartOfWord"] as? JsonPrimitive)?.booleanOrNull ?: false
        if (word.isNotEmpty() && !part) {
            out.add(run.toList() to word); run = mutableListOf(); word = ""
        }
    }
    if (word.isNotEmpty()) out.add(run.toList() to word)
    return out
}

/** `re.split(r"(\s+)", text)`: words and the whitespace between them, in order. */
private fun splitKeep(text: String): List<String> {
    val out = mutableListOf<String>()
    var i = 0
    while (i < text.length) {
        val ws = text[i].isWhitespace()
        var j = i
        while (j < text.length && text[j].isWhitespace() == ws) j++
        out.add(text.substring(i, j))
        i = j
    }
    return out
}

private fun groupsOf(it: JsonObject, i: Int): List<Pair<List<Any>, JsonObject>> {
    val lead = it["Lead"] as? JsonObject
    val syls = lead?.get("Syllables") as? JsonArray
    val out = mutableListOf<Pair<List<Any>, JsonObject>>(
        listOf("lead", i) to (if (syls != null && syls.isNotEmpty()) lead else it))
    (it["Background"] as? JsonArray)?.forEachIndexed { k, g -> if (g is JsonObject) out.add(listOf("bg", i, k) to g) }
    return out
}

private fun wordSlots(items: List<JsonObject>): List<Slot> {
    val out = mutableListOf<Slot>()
    for ((i, it) in items.withIndex()) {
        for ((where, group) in groupsOf(it, i)) {
            val syls = (group["Syllables"] as? JsonArray)?.filterIsInstance<JsonObject>()
            if (!syls.isNullOrEmpty()) {
                for ((idx, text) in sylWords(syls)) out.add(Slot(where, idx, text))
                continue
            }
            val text = (group["Text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            text.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEachIndexed { w, word -> out.add(Slot(where, w, word)) }
        }
    }
    return out
}

fun maskedWords(doc: JsonObject?): Int = wordSlots(items(payload(doc))).count { hidden(it.text) }

private fun slotKey(at: Int, text: String): String {
    val k = keyOf(text)
    return if (k.isNotEmpty() && !hidden(text)) k else "\u0000$at"
}

private fun standIn(mask: String, word: String): String {
    val (lo, _, hi) = bare(mask)
    val said = bare(word).second
    if (said.length < 2 || MASK in said || said.none { it.isLetterOrDigit() }) return ""
    return lo + said + hi
}

/** Anchor pairs for two tellings of one song: patience diff over the words each side has once, difflib between. */
private fun spine(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
    val ca = a.groupingBy { it }.eachCount()
    val cb = b.groupingBy { it }.eachCount()
    val where = HashMap<String, Int>()
    for ((j, x) in b.withIndex()) if (cb[x] == 1 && ca[x] == 1) where[x] = j
    val once = a.withIndex().filter { it.value in where }.map { it.index to where.getValue(it.value) }
    val tails = mutableListOf<Int>()
    val at = mutableListOf<Int>()
    val back = arrayOfNulls<Int>(once.size)
    for ((n, pair) in once.withIndex()) {
        val j = pair.second
        // bisect_left: the first index whose value is >= j.
        var k = 0
        while (k < tails.size && tails[k] < j) k++
        if (k == tails.size) { tails.add(j); at.add(n) } else { tails[k] = j; at[k] = n }
        back[n] = if (k > 0) at[k - 1] else null
    }
    val sp = mutableListOf<Pair<Int, Int>>()
    var n: Int? = at.lastOrNull()
    while (n != null) { sp.add(once[n]); n = back[n] }
    sp.reverse()
    val out = mutableListOf<Pair<Int, Int>>()
    var i0 = -1
    var j0 = -1
    for ((i1, j1) in sp + (a.size to b.size)) {
        if (i1 > i0 + 1 && j1 > j0 + 1) {
            val sm = SeqMatch(a.subList(i0 + 1, i1), b.subList(j0 + 1, j1))
            for ((i, j, len) in sm.matchingBlocks()) for (t in 0 until len) out.add(i0 + 1 + i + t to j0 + 1 + j + t)
        }
        if (i1 < a.size) out.add(i1 to j1)
        i0 = i1; j0 = j1
    }
    return out
}

private fun unglue(mask: String, theirs: List<String>, at: Int): String {
    val (lo, core, hi) = bare(mask)
    val lead = core.length - core.trimStart(MASK).length
    val tail = core.length - core.trimEnd(MASK).length
    if ((lead > 0) == (tail > 0)) return ""
    val (said, run) = if (tail > 0) core.dropLast(tail) to core.takeLast(tail) else core.drop(lead) to core.take(lead)
    if (said.none { it.isLetterOrDigit() }) return ""
    val j = if (tail > 0) at else at + 1
    val k = if (tail > 0) at + 1 else at
    if (j !in theirs.indices || k !in theirs.indices) return ""
    val got = if (MASK in said) fill(said, theirs[j])
        else if (keyOf(said).isNotEmpty() && keyOf(said) == keyOf(theirs[j])) said else ""
    if (got.isEmpty()) return ""
    val hid = if (blank(run)) standIn(run, theirs[k]) else fill(run, theirs[k])
    if (hid.isEmpty()) return ""
    return if (tail > 0) "$lo$got $hid$hi" else "$lo$hid $got$hi"
}

private fun like(mask: String, word: String): Boolean {
    val said = bare(word).second.lowercase()
    val core = bare(mask).second.lowercase()
    if (said.isEmpty() || MASK in said || core.trim(MASK).isEmpty()) return false
    var at = 0
    for (c in core) {
        if (c == MASK) continue
        at = said.indexOf(c, at) + 1
        if (at <= 0) return false
    }
    return true
}

private fun opens(slots: List<Slot>, at: Int): Boolean {
    if (at <= 0 || slots[at - 1].where != slots[at].where) return true
    return bare(slots[at - 1].text).third.any { it in ".!?…" }
}

private fun uncapped(mask: String, got: String, opens: Boolean, theyOpen: Boolean): String {
    if (opens || !theyOpen) return got
    if (bare(mask).second.any { it != MASK }) return got
    val (lo, said, hi) = bare(got)
    if (!said.take(1).any { it.isUpperCase() } || said.drop(1).any { it.isUpperCase() }) return got
    return lo + said.take(1).lowercase() + said.drop(1) + hi
}

private fun recase(mask: String, word: String): String {
    val first = bare(mask).second.firstOrNull { it != MASK } ?: return word
    if (word.isEmpty()) return word
    if (first.isUpperCase() && word[0].isLowerCase()) return word[0].uppercase() + word.drop(1)
    if (first.isLowerCase() && word[0].isUpperCase()) return word[0].lowercase() + word.drop(1)
    return word
}

private fun onlyFit(mask: String, theirs: List<String>, memo: MutableMap<String, String>): String =
    memo.getOrPut(mask) {
        val said = LinkedHashMap<String, String>()
        for (w in theirs) {
            val got = fill(mask, w)
            if (got.isNotEmpty()) {
                said[got.lowercase()] = got
                if (said.size > 1) break
            }
        }
        if (said.size == 1) said.values.first() else ""
    }

internal fun unmaskWith(doc: JsonObject, donor: JsonObject): Pair<JsonObject, Int> {
    val body = payload(doc)
    val its = items(body)
    val mine = wordSlots(its)
    val holes = mine.indices.filter { hidden(mine[it].text) }
    val yours = wordSlots(items(payload(donor)))
    val theirs = yours.map { it.text }
    if (holes.isEmpty() || theirs.isEmpty()) return doc to 0

    val a = mine.mapIndexed { k, s -> slotKey(k, s.text) }
    val b = theirs.mapIndexed { k, w -> keyOf(w).ifEmpty { "\u0001$k" } }
    val anchors = spine(a, b)
    val real = a.count { !it.startsWith("\u0000") }
    if (real == 0 || anchors.size < UNMASK_SHARE * real) return doc to 0

    val fixes = HashMap<Pair<List<Any>, Any>, String>()
    var mends = 0
    val only = HashMap<String, String>()
    for (k in holes) {
        val mask = mine[k].text
        val at = anchors.indexOfFirst { (i, _) -> i >= k }.let { if (it < 0) anchors.size else it }
        val (i0, j0) = if (at > 0) anchors[at - 1] else (-1 to -1)
        val (i1, j1) = if (at < anchors.size) anchors[at] else (a.size to b.size)
        val want = j0 + (k - i0)
        var lo = 0
        var hi = 0
        if (want in (j0 + 1) until j1) {
            lo = maxOf(j0 + 1, want - UNMASK_REACH)
            hi = minOf(j1, want + UNMASK_REACH + 1)
        }
        var got = ""
        var src: Int? = null
        if (blank(mask)) {
            if (k in (i0 + 1) until i1 && want in (j0 + 1) until j1 && i1 - i0 == j1 - j0) {
                got = standIn(mask, theirs[want]); src = want
            }
        } else {
            for (j in (lo until hi).sortedWith(compareBy({ Math.abs(it - want) }, { it }))) {
                got = fill(mask, theirs[j])
                if (got.isNotEmpty()) { src = j; break }
            }
        }
        if (got.isEmpty() && j0 < want && want + 1 < j1) got = unglue(mask, theirs, want)
        if (got.isEmpty() && !blank(mask)) got = onlyFit(mask, theirs, only)
        if (got.isEmpty() && !blank(mask) && i1 - i0 == 2 && j1 - j0 == 2 && want in theirs.indices &&
            like(mask, theirs[want])) {
            got = recase(mask, standIn(mask, theirs[want])); src = want
        }
        if (got.isNotEmpty()) {
            if (src != null) got = uncapped(mask, got, opens(mine, k), opens(yours, src))
            fixes[mine[k].where to mine[k].which] = got
            mends++
        }
    }
    if (mends == 0) return doc to 0
    val fresh = LinkedHashMap<String, JsonElement>()
    for ((k, v) in body) if (k != "Content" && k != "Lines") fresh[k] = v
    fresh["Content"] = JsonArray(unmaskWrite(its, fixes))
    return JsonObject(fresh) to mends
}

private fun spreadWord(word: String, widths: List<Int>): List<String> {
    if (widths.size < 2) return listOf(word)
    if (word.length <= widths.size) return widths.indices.map { if (it < word.length) word.substring(it, it + 1) else "" }
    val total = widths.sum().takeIf { it > 0 } ?: widths.size
    val out = mutableListOf<String>()
    var at = 0
    var done = 0
    for ((n, w) in widths.withIndex()) {
        done += w
        var upto = if (n == widths.size - 1) word.length else Math.round(word.length.toDouble() * done / total).toInt()
        upto = upto.coerceIn(at, word.length)
        out.add(word.substring(at, upto))
        at = upto
    }
    return out
}

private fun retext(text: String, swaps: List<Pair<String, String>>): String {
    var t = text
    for ((mask, filled) in swaps) {
        val at = t.indexOf(mask)
        if (at >= 0) t = t.substring(0, at) + filled + t.substring(at + mask.length)
    }
    return t
}

private fun JsonObject.with(k: String, v: JsonElement): JsonObject = JsonObject(LinkedHashMap(this).also { it[k] = v })

private fun unmaskGroup(where: List<Any>, group: JsonObject, fixes: Map<Pair<List<Any>, Any>, String>):
    Pair<JsonObject, List<Pair<String, String>>> {
    val swaps = mutableListOf<Pair<String, String>>()
    var g = group
    val syls = (group["Syllables"] as? JsonArray)?.filterIsInstance<JsonObject>()
    if (!syls.isNullOrEmpty()) {
        val said = syls.toMutableList()
        val edits = HashMap<Int, MutableList<Triple<Int, Int, String>>>()
        for ((idx, text) in sylWords(said)) {
            val got = fixes[where to idx] ?: continue
            swaps.add(text to got)
            val bits = spreadWord(got, idx.map { it.third - it.second })
            for ((piece, bit) in idx.zip(bits)) edits.getOrPut(piece.first) { mutableListOf() }.add(Triple(piece.second, piece.third, bit))
        }
        if (swaps.isEmpty()) return group to swaps
        for ((k, rows) in edits) {
            var was = (said[k]["Text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            for ((lo, hi, bit) in rows.sortedByDescending { it.first }) was = was.substring(0, lo) + bit + was.substring(hi)
            said[k] = said[k].with("Text", JsonPrimitive(was))
        }
        g = g.with("Syllables", JsonArray(said))
    } else {
        val text = (group["Text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        text.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEachIndexed { w, word ->
            fixes[where to w]?.let { swaps.add(word to it) }
        }
        if (swaps.isEmpty()) return group to swaps
    }
    val t = (g["Text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (t != null) g = g.with("Text", JsonPrimitive(retext(t, swaps)))
    return g to swaps
}

private fun unmaskWrite(its: List<JsonObject>, fixes: Map<Pair<List<Any>, Any>, String>): List<JsonObject> {
    val out = mutableListOf<JsonObject>()
    for ((i, it) in its.withIndex()) {
        var fresh = it
        val bg = (it["Background"] as? JsonArray)?.toMutableList()
        for ((where, group) in groupsOf(it, i)) {
            val (got, said) = unmaskGroup(where, group, fixes)
            if (said.isEmpty()) continue
            if (where[0] == "bg") bg?.set(where[2] as Int, got)
            else if (group === it) fresh = got
            else {
                fresh = fresh.with("Lead", got)
                (fresh["Text"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.let { p ->
                    fresh = fresh.with("Text", JsonPrimitive(retext(p.content, said)))
                }
            }
        }
        if (bg != null) fresh = fresh.with("Background", JsonArray(bg))
        out.add(fresh)
    }
    return out
}
