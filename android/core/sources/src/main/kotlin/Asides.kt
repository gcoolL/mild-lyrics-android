package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.items
import lyrics.document.lineEnd
import lyrics.document.lineText
import lyrics.document.payload

/**
 * `split_asides` and its helpers: ad-libs a document writes into the lyric,
 * made backing groups of it.
 *
 * Apple marks a backing vocal by putting it in brackets inside the line's own
 * text -- "Life's got me by the neck with a blade against it (What?)". Left in
 * the text it is drawn as part of the lead, in the lead's size, and its words
 * light when the last word of the line does. The words are in the line, so
 * the line's own syllables already say when they are sung: they are lifted
 * out, and the lyric keeps everything else.
 *
 * A line that is nothing but the bracket goes onto the line before it, the
 * way `fold_cries` moves a shout -- but only where it stands ALONE: a run of
 * bracketed lines is a passage sung by the second voice, unless every one of
 * them is a plain shout.
 */
const val ASIDE_WORDS = 6

private const val UNBRACKET = "()[]（）【】"
private const val OPENS_A = "([（【"
private const val CLOSES_A = ")]）】"
private const val ZWSP = "​"
private val WHOLLY = Regex("^\\s*[(（\\[【]([^)）\\]】]+)[)）\\]】]\\s*$")
private val BRACKETED_A = Regex("\\s*[(（\\[【]([^)）\\]】]{1,60})[)）\\]】]")
private val SPACES = Regex("\\s{2,}")

/** A line reduced to the letters and digits in it -- the desktop's `_key`. */
internal fun keyOf(s: String?): String = (s ?: "").lowercase().filter { it.isLetterOrDigit() }

private fun String.stripChars(chars: String) = trim { it in chars }
private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull ?: ""
private fun JsonObject.with(k: String, v: JsonElement?): JsonObject =
    JsonObject(LinkedHashMap(this).also { if (v == null) it.remove(k) else it[k] = v })

fun splitAsides(doc: JsonObject?): JsonObject? {
    val body = payload(doc)
    val its = items(body)
    if (its.isEmpty()) return doc
    val aside = its.map { WHOLLY.containsMatchIn(lineText(it)) }
    val out = mutableListOf<JsonObject>()
    var touched = false
    for ((i, it) in its.withIndex()) {
        if (out.isNotEmpty() && aside[i]) {
            val host = foldOnto(out.last(), it, alone(aside, i))
            if (host != null) {
                out[out.size - 1] = host
                touched = true
                continue
            }
        }
        val got = splitAside(it)
        touched = touched || got != null
        out.add(got ?: it)
    }
    if (!touched) return doc
    val fresh = LinkedHashMap<String, JsonElement>()
    for ((k, v) in body) if (k != "Content" && k != "Lines") fresh[k] = v
    fresh["Content"] = JsonArray(out)
    return JsonObject(fresh)
}

private fun alone(aside: List<Boolean>, i: Int): Boolean =
    !((i > 0 && aside[i - 1]) || (i + 1 < aside.size && aside[i + 1]))

private fun byStart(g: JsonObject) = g.numOrNull("StartTime") ?: 0.0

/** Put a wholly-bracketed line onto [host]; the new host, or null if it did not go. */
private fun foldOnto(host: JsonObject, it: JsonObject, alone: Boolean): JsonObject? {
    val syls = syllablesOf(it)
    val (begin, end) = groupSpan(it, syls)
    val was = lineEnd(host)
    if (syls.isEmpty() || begin == null) return null
    val saidText = lineText(buildJsonObject { put("Lead", buildJsonObject { put("Syllables", JsonArray(syls)) }) })
    val cap = if (alone) ASIDE_WORDS else CRY_WORDS
    if (saidText.trim().stripChars("$UNBRACKET ").split(Regex("\\s+")).count { keyOf(it).isNotEmpty() } > cap) return null
    if (keyOf(saidText) == keyOf(lineText(host))) return null
    if (was != null && !(was - ASIDE_REACH <= begin && begin <= was + ASIDE_REACH)) return null
    val said = unlumpSyls(syls).map { y -> y.with("Text", JsonPrimitive(y.str("Text").stripChars("$UNBRACKET "))) }
        .filter { it.str("Text").isNotEmpty() }
    if (said.none { keyOf(it.str("Text")).isNotEmpty() }) return null
    val group = buildJsonObject {
        put("Syllables", JsonArray(said))
        put("StartTime", said.first()["StartTime"] ?: JsonNull)
        put("EndTime", said.last()["EndTime"] ?: JsonNull)
    }
    val bg = (host["Background"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.toMutableList()
    bg.add(group)
    for (g in (it["Background"] as? JsonArray).orEmpty()) if (g is JsonObject) bg.add(g)
    val sorted = bg.sortedBy { byStart(it) }
    var out = host.with("Background", JsonArray(sorted))
    val hostEnd = host.numOrNull("EndTime")
    if (hostEnd != null && end != null) out = out.with("EndTime", JsonPrimitive(maxOf(hostEnd, end)))
    return out
}

/** Take the brackets off what an ad-lib leaves behind, one neighbour each side. */
private fun unbracketEdges(syls: List<JsonObject>, run: List<Int>, drop: Set<Int>, edits: MutableMap<Int, String>) {
    for ((i, chars, atEnd) in listOf(Triple(run.first() - 1, OPENS_A, true), Triple(run.last() + 1, CLOSES_A, false))) {
        if (i !in syls.indices || i in drop) continue
        val was = edits[i] ?: syls[i].str("Text")
        val cut = "$chars \t$ZWSP"
        val got = if (atEnd) was.trimEnd { it in cut } else was.trimStart { it in cut }
        if (got != was) edits[i] = got.trim()
    }
}

/** Let a word end where the ad-lib that was finishing it went. */
private fun reglue(syls: List<JsonObject>, kept: MutableList<JsonObject>, live: List<Int>) {
    for ((pos, i) in live.withIndex()) {
        val nxt = if (pos + 1 < live.size) live[pos + 1] else syls.size
        if (nxt == i + 1) continue
        val glue = syls[nxt - 1].flagOf("IsPartOfWord")
        if (kept[pos].flagOf("IsPartOfWord") != glue) kept[pos] = kept[pos].with("IsPartOfWord", JsonPrimitive(glue))
    }
}

/** One line with its bracketed ad-libs moved into Background, or null where there was nothing to move. */
private fun splitAside(it: JsonObject): JsonObject? {
    val lead = it["Lead"] as? JsonObject
    var syls = (lead?.get("Syllables") as? JsonArray).orEmpty().mapNotNull { y -> y as? JsonObject }
    val text = lineText(it)
    if (syls.isEmpty() || !BRACKETED_A.containsMatchIn(text)) return null
    syls = unlumpSyls(syls)
    val spans = mutableListOf<Pair<Int, Int>>()
    var at = 0
    for (y in syls) {
        val n = keyOf(y.str("Text")).length
        spans.add(at to at + n)
        at += n
    }
    val drop = mutableSetOf<Int>()
    val groups = mutableListOf<JsonObject>()
    val cuts = mutableListOf<IntRange>()
    val edits = mutableMapOf<Int, String>()
    for (m in BRACKETED_A.findAll(text)) {
        val key = keyOf(m.groupValues[1])
        if (key.isEmpty()) continue
        val lo = keyOf(text.substring(0, m.range.first)).length
        val hi = lo + key.length
        val run = spans.indices.filter { k -> val (a, b) = spans[k]; a >= lo && b <= hi && b > a }
        if (run.isEmpty() || run.last() - run.first() + 1 != run.size || run.any { it in drop }) continue
        if (run.joinToString("") { keyOf(syls[it].str("Text")) } != key) continue
        if (run.size == spans.count { (a, b) -> b > a }) continue
        val said = mutableListOf<JsonObject>()
        var spill = ""
        for ((pos, i) in run.withIndex()) {
            var txt = syls[i].str("Text")
            if (pos == 0) {
                val o = OPENS_A.mapNotNull { c -> txt.indexOf(c).takeIf { it >= 0 } }.minOrNull() ?: -1
                if (o >= 0) { spill += txt.substring(0, o); txt = txt.substring(o + 1) }
            }
            if (pos == run.size - 1) {
                val c = CLOSES_A.mapNotNull { ch -> txt.lastIndexOf(ch).takeIf { it >= 0 } }.maxOrNull() ?: -1
                if (c >= 0) { spill += txt.substring(c + 1); txt = txt.substring(0, c) }
            }
            said.add(syls[i].with("Text", JsonPrimitive(txt.stripChars("$UNBRACKET "))))
        }
        if (said.isEmpty() || said.none { keyOf(it.str("Text")).isNotEmpty() }) continue
        drop.addAll(run)
        unbracketEdges(syls, run, drop, edits)
        if (spill.isNotBlank()) {
            val side = listOf(run.first() - 1, run.last() + 1).filter { it in syls.indices && it !in drop }
            if (side.isNotEmpty()) {
                val i = side[0]
                val was = edits[i] ?: syls[i].str("Text")
                edits[i] = (if (i < run.first()) was + spill.trim() else spill.trim() + was).trim()
            }
        }
        cuts.add(m.range)
        groups.add(buildJsonObject {
            put("Syllables", JsonArray(said))
            put("StartTime", said.first()["StartTime"] ?: JsonNull)
            put("EndTime", said.last()["EndTime"] ?: JsonNull)
        })
    }
    val kept = mutableListOf<JsonObject>()
    val live = mutableListOf<Int>()
    for ((i, y0) in syls.withIndex()) {
        if (i in drop) continue
        var y = y0
        if (i in edits) {
            val e = edits.getValue(i)
            if (e.isEmpty()) continue
            y = y.with("Text", JsonPrimitive(e))
        }
        live.add(i)
        kept.add(y)
    }
    reglue(syls, kept, live)
    if (groups.isEmpty() || kept.isEmpty()) return null
    var left = text
    for (r in cuts.reversed()) left = left.substring(0, r.first) + left.substring(r.last + 1)
    left = SPACES.replace(left, " ").trim()
    var got = it
    if ((it["Text"] as? JsonPrimitive)?.isString == true) got = got.with("Text", JsonPrimitive(left))
    var newLead = (lead ?: JsonObject(emptyMap())).with("Syllables", JsonArray(kept))
    newLead.numOrNull("EndTime")?.let { le ->
        val ends = kept.mapNotNull { y -> y.numOrNull("EndTime") }
        newLead = newLead.with("EndTime", JsonPrimitive(if (ends.isEmpty()) le else ends.max()))
    }
    got = got.with("Lead", newLead)
    val bg = ((it["Background"] as? JsonArray).orEmpty().mapNotNull { g -> g as? JsonObject } + groups)
        .sortedBy { byStart(it) }
    return got.with("Background", JsonArray(bg))
}
