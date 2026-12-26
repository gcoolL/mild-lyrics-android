package lyrics.sources

import kotlinx.serialization.json.*
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Genius' words, with nothing timed.
 *
 * Ported from `from_genius` (`lyric_sources.py`), `genius_doc`
 * (`local_align.py`) and the fetching half of `genius_roman.py`.
 *
 * The only source here that can never answer better than "static", which
 * settles where it goes and most of what it does: it cannot take a song off
 * anything that came back timed, and it loses a tie with another untimed
 * document to whoever is above it -- which is everybody. What is left is the
 * songs the rest of them have never heard of, and Genius is very good at
 * those: it is edited by people who are listening to the song, rather than
 * filed from a label's delivery.
 *
 * The search needs the reader's own token and there is no anonymous door, so
 * with none typed in this answers nothing rather than spending four queries
 * and three retries each on a 401.
 */

const val GENIUS_API = "https://api.genius.com"

private const val GENIUS_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/126.0.0.0 Safari/537.36"

private val GENIUS_HEAD = mapOf(
    "User-Agent" to GENIUS_UA,
    "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
)

private const val GENIUS_TRIES = 3
private const val TITLE_MIN = 0.55
private const val ARTIST_MIN = 0.55

private val STYLE_TAGS = mapOf("i" to "i", "em" to "i", "b" to "b", "strong" to "b")
private val TAG = Regex("<(/?)(\\w+)[^>]*>")
private val ANY_TAG = Regex("<[^>]+>")
private val BOILER_FIRST = Regex("^\\s*songtekst\\s+van\\b", RegexOption.IGNORE_CASE)
private val COUNTER = Regex("\\d+\\s*(embed|contributors?).*", RegexOption.IGNORE_CASE)
private val EMBED_TAIL = Regex("\\d*embed$", RegexOption.IGNORE_CASE)
private val BRACKETED = Regex("\\s*[\\(\\[{][^\\)\\]}]*[\\)\\]}]\\s*")
private val VERSION_TAIL = Regex(
    "\\s+-\\s+(remaster|remastered|single|radio|album)\\b.*$", RegexOption.IGNORE_CASE)
private val CREDIT_APART = Regex("\\s*[,&]\\s*|\\s+(?:feat|ft|with)\\.?\\s+",
                                 RegexOption.IGNORE_CASE)
private val STARRED = Regex("\\s*\\*[^*]+\\*\\s*")
private val TRAILING_PAREN = Regex("\\s*\\([^)]*\\)\\s*$")

private fun esc(s: String) = URLEncoder.encode(s, "UTF-8")

/** Comparison form: letters only, accents folded, case dropped. */
fun geniusKey(s: String?): String {
    val n = Normalizer.normalize(s ?: "", Normalizer.Form.NFKD)
    val stripped = n.filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
    return stripped.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
}

/** How alike two names are, 0 to 1, on their comparison forms. */
fun similar(a: String?, b: String?): Double {
    val ka = geniusKey(a)
    val kb = geniusKey(b)
    if (ka.isEmpty() || kb.isEmpty()) return 0.0
    return ratio(ka, kb)
}

/**
 * Python's `SequenceMatcher.ratio`, which is not edit distance.
 *
 * It counts MATCHING characters found by recursively taking the longest common
 * block and recursing either side of it, then doubles that over the combined
 * length. An edit-distance ratio gives different numbers, and the thresholds
 * here were chosen against these ones.
 */
internal fun ratio(a: String, b: String): Double {
    if (a.isEmpty() && b.isEmpty()) return 1.0
    val matches = matching(a, 0, a.length, b, 0, b.length)
    return 2.0 * matches / (a.length + b.length)
}

private fun matching(a: String, alo: Int, ahi: Int, b: String, blo: Int, bhi: Int): Int {
    if (alo >= ahi || blo >= bhi) return 0
    var bestI = alo
    var bestJ = blo
    var bestSize = 0
    // Longest common block between the two windows.
    val j2len = HashMap<Int, Int>()
    for (i in alo until ahi) {
        val next = HashMap<Int, Int>()
        for (j in blo until bhi) {
            if (a[i] != b[j]) continue
            val k = (j2len[j - 1] ?: 0) + 1
            next[j] = k
            if (k > bestSize) { bestI = i - k + 1; bestJ = j - k + 1; bestSize = k }
        }
        j2len.clear(); j2len.putAll(next)
    }
    if (bestSize == 0) return 0
    return bestSize +
        matching(a, alo, bestI, b, blo, bestJ) +
        matching(a, bestI + bestSize, ahi, b, bestJ + bestSize, bhi)
}

/** A name with its packaging off, for a search box. */
internal fun bare(name: String?): String {
    var out = BRACKETED.replace(name ?: "", " ")
    out = VERSION_TAIL.replace(out, "")
    return out.trim().ifEmpty { (name ?: "").trim() }
}

/**
 * (the words, which style carries most of them).
 *
 * [openNow] is the styling still open where this line begins, and it is left
 * holding the styling still open where it ends -- so a caller reading a whole
 * lyric threads one list through every line. Genius wraps a RUN of lines in
 * one tag, opening it on the first and closing it on the last; read a line at
 * a time and the second comes back unstyled, which puts two halves of one
 * couplet on two different singers.
 */
internal fun styled(line: String, openNow: MutableList<String>): Pair<String, String> {
    val spend = mutableMapOf<String, Int>()
    val plain = StringBuilder()
    var at = 0
    fun spent(chunk: String) {
        val key = openNow.toSortedSet().joinToString("")
        spend[key] = (spend[key] ?: 0) + chunk.trim().length
    }
    for (m in TAG.findAll(line)) {
        val chunk = line.substring(at, m.range.first)
        if (chunk.isNotEmpty()) { plain.append(chunk); spent(chunk) }
        at = m.range.last + 1
        val tag = STYLE_TAGS[m.groupValues[2].lowercase()] ?: continue
        if (m.groupValues[1].isNotEmpty()) openNow.remove(tag) else openNow.add(tag)
    }
    val rest = line.substring(at)
    if (rest.isNotEmpty()) { plain.append(rest); spent(rest) }
    var words = plain.toString()
    var style = spend.maxByOrNull { it.value }?.key ?: ""
    if (style.isEmpty() && STARRED.matchEntire(words) != null) {
        style = "star"
        words = words.trim().trim('*')
    }
    return words to style
}

/** A fragment split into (words, style) at every change of styling. */
private fun runs(part: String): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    val openNow = mutableListOf<String>()
    var at = 0
    fun add(text: String) {
        val style = openNow.toSortedSet().joinToString("")
        val words = text.trim().trim('&', ',').trim()
        if (words.isNotEmpty()) out.add(words to style)
    }
    for (m in TAG.findAll(part)) {
        add(part.substring(at, m.range.first))
        at = m.range.last + 1
        val tag = STYLE_TAGS[m.groupValues[2].lowercase()] ?: continue
        if (m.groupValues[1].isNotEmpty()) openNow.remove(tag) else openNow.add(tag)
    }
    add(part.substring(at))
    return out
}

/** {style: who} from a section header's artist list, empty if it has none. */
internal fun legend(head0: String): Map<String, String> {
    var head = head0.trim()
    if (head.startsWith("[")) head = head.substring(1)
    if (head.endsWith("]")) head = head.dropLast(1)
    if (":" !in head) return emptyMap()
    val out = linkedMapOf<String, String>()
    val body = head.substringAfter(":")
    // Split on commas outside any tag.
    val parts = mutableListOf<String>()
    var depth = 0
    var at = 0
    for ((n, ch) in body.withIndex()) {
        when {
            ch == '<' -> depth++
            ch == '>' -> depth = maxOf(0, depth - 1)
            ch == ',' && depth == 0 -> { parts.add(body.substring(at, n)); at = n + 1 }
        }
    }
    parts.add(body.substring(at))
    for (part in parts) {
        for ((who0, style0) in runs(part)) {
            var who = TRAILING_PAREN.replace(who0, "").trim()
            var style = style0
            if (who.startsWith("*") && who.endsWith("*")) {
                who = who.trim('*').trim(); style = "star"
            }
            if (who.isNotEmpty() && style !in out) out[style] = who
        }
    }
    return out
}

/**
 * Who a line in this style belongs to, or "" where the song never said.
 *
 * A header naming ONE artist names them for the whole section, whatever the
 * styling does inside it -- italics there are emphasis, not a second singer.
 * Where it names two, an unlisted style is still nobody: telling them apart is
 * the whole of what the mapping is for.
 */
private fun whoOf(mapping: Map<String, String>, style: String): String {
    mapping[style]?.let { return it }
    val named = mapping.values.toSet()
    return if (named.size == 1) named.first() else ""
}

/** Is the whole line one bracketed run -- "(Ooh, ooh)" and nothing else? */
internal fun wrapped(line0: String?): Boolean {
    val line = (line0 ?: "").trim()
    if (!line.startsWith("(")) return false
    var depth = 0
    for ((i, ch) in line.withIndex()) {
        if (ch == '(') depth++
        else if (ch == ')') {
            depth--
            if (depth == 0) return i == line.length - 1
        }
    }
    return false
}

/** A bracketed run short enough to be a note rather than a lyric. */
private fun annotation(line: String) = wrapped(line) && line.trim().length <= 12

private fun boilerplate(line: String?) =
    BOILER_FIRST.containsMatchIn(ANY_TAG.replace(line ?: "", ""))

/** Lyric lines only -- no headers, no blanks, no boilerplate. */
internal fun cleanLines(text: String?): List<String> {
    val out = mutableListOf<String>()
    for (raw in (text ?: "").lines()) {
        var line = raw.trim()
        if (out.isEmpty() && boilerplate(line)) continue
        if (line.isEmpty() || line.startsWith("[") || annotation(line)) continue
        if (COUNTER.matchEntire(line) != null) continue
        line = EMBED_TAIL.replace(line, "").trim()
        if (line.isNotEmpty()) out.add(line)
    }
    return out
}

data class Voiced(val text: String, val who: String, val style: String)

/** Lyric lines with who sings each, read from the styling and the headers. */
internal fun voicedLines(text: String?): List<Voiced> {
    val out = mutableListOf<Voiced>()
    var mapping: Map<String, String> = emptyMap()
    val openNow = mutableListOf<String>()
    for (raw in (text ?: "").lines()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val plain = ANY_TAG.replace(line, "").trim()
        if (out.isEmpty() && boilerplate(plain)) continue
        if (annotation(plain)) continue
        if (plain.startsWith("[")) {
            legend(line).takeIf { it.isNotEmpty() }?.let { mapping = it }
            // A tag left open across a header is a slip in the markup;
            // bounded to its section it costs a stanza, not the rest of the song.
            openNow.clear()
            continue
        }
        if (COUNTER.matchEntire(plain) != null) continue
        var (words, style) = styled(line, openNow)
        words = EMBED_TAIL.replace(words, "").trim()
        if (words.isNotEmpty()) out.add(Voiced(words, whoOf(mapping, style), style))
    }
    return out
}

private fun shares(name: String, other: String): Boolean {
    if (other.isEmpty()) return false
    return CREDIT_APART.split(other).any { geniusKey(it) == geniusKey(name) && it.isNotBlank() }
}

/**
 * True where a line belongs to the second voice.
 *
 * The most-sung artist takes the first voice and the second-most the other.
 * Anyone else alternates. If that cannot be held -- if an artist would have to
 * appear on both sides -- the whole song falls back to alternating on every
 * change of singer, which at least stays legible.
 */
internal fun sides(lines: List<Voiced>): List<Boolean> {
    val who = lines.map { it.who }
    val counts = who.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
    if (counts.isEmpty()) return List(lines.size) { false }
    val order = counts.keys.sortedWith(compareBy({ -counts[it]!! }, { it }))
    val first = order[0]
    val second = order.getOrNull(1) ?: ""

    val seen = mutableMapOf<String, Boolean>()
    val out = mutableListOf<Boolean>()
    var last = false
    var steady = true
    for (name in who) {
        val side = when {
            name.isEmpty() -> last
            name == first -> false
            name == second -> true
            shares(name, first) -> false
            else -> !last
        }
        if (name.isNotEmpty()) {
            if (seen.containsKey(name) && seen[name] != side) steady = false
            seen[name] = side
        }
        out.add(side)
        last = side
    }
    if (steady) return out

    val fallback = mutableListOf<Boolean>()
    var flip = false
    var prev: String? = null
    for (name in who) {
        if (name.isNotEmpty() && prev != null && name != prev) flip = !flip
        if (name.isNotEmpty()) prev = name
        fallback.add(flip)
    }
    return fallback
}

private fun userName(one: JsonObject?): String =
    (one?.textOf("name")?.ifEmpty { one.textOf("login") } ?: "").trim()

/** Who vouched for this Genius lyric, as one line -- or "". */
internal fun creditOf(song: JsonObject?): String {
    if (song == null) return ""
    val bits = mutableListOf<String>()
    userName(song["lyrics_marked_complete_by"] as? JsonObject)
        .takeIf { it.isNotEmpty() }?.let { bits.add("Marked complete by $it") }
    userName(song["lyrics_marked_staff_approved_by"] as? JsonObject)
        .takeIf { it.isNotEmpty() }?.let { bits.add("Staff approved by $it") }

    val seen = mutableSetOf<String>()
    val verified = mutableListOf<String>()
    for (one in (song["verified_lyrics_by"] as? JsonArray)?.filterIsInstance<JsonObject>()
        ?: emptyList()) {
        val name = userName(one)
        if (name.isEmpty() || !seen.add(name.lowercase())) continue
        val role = one.textOf("human_readable_role_for_display").trim()
        verified.add(if (role.isNotEmpty() && "verified" !in role.lowercase())
            "$name ($role)" else name)
    }
    if (verified.isNotEmpty()) bits.add("Verified by " + verified.joinToString(", "))
    return bits.joinToString(" · ")
}

private fun userUrl(one: JsonObject?): String =
    (one?.textOf("url") ?: "").trim().takeIf { it.startsWith("https://genius.com/") } ?: ""

/** The names [creditOf] prints, each beside its profile page, in the order the line prints them. */
private fun creditLinks(song: JsonObject?): List<Pair<String, String>> {
    if (song == null) return emptyList()
    val seen = mutableSetOf<String>()
    val people = listOf("lyrics_marked_complete_by", "lyrics_marked_staff_approved_by").map { song[it] as? JsonObject } +
        (song["verified_lyrics_by"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { val n = userName(it); n.isNotEmpty() && seen.add(n.lowercase()) }
    return people.map { userName(it) to userUrl(it) }.filter { (n, u) -> n.isNotEmpty() && u.isNotEmpty() }
}

/** Every name Genius credits on a hit, however it files them. */
private fun namesOn(hit: JsonObject): List<String> {
    val out = mutableListOf<String>()
    out.add((hit["primary_artist"] as? JsonObject)?.textOf("name") ?: "")
    out.add(hit.textOf("artist_names"))
    for (field in listOf("primary_artists", "featured_artists")) {
        for (w in (hit[field] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()) {
            w.textOf("name").takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
    }
    return out.filter { it.isNotBlank() }
}

private fun artistAlike(artist: String, hit: JsonObject): Double {
    val ours = mutableListOf(artist, bare(artist))
    ours += CREDIT_APART.split(artist).filter { it.isNotBlank() }
    var best = 0.0
    for (mine in ours) {
        for (theirs in namesOn(hit)) {
            best = maxOf(best, similar(bare(mine), bare(theirs)))
        }
    }
    return best
}

/** Plain text for a song id, via the embed endpoint. */
internal fun lyricsFor(songId: Long, http: Http, markup: Boolean = false): String {
    val js = http.get("https://genius.com/songs/$songId/embed", "*/*", GENIUS_HEAD)
        ?.decodeToString() ?: return ""
    var chunk = js
    Regex("JSON\\.parse\\('(.*)'\\)", RegexOption.DOT_MATCHES_ALL).find(js)?.let { m ->
        val raw = Regex("\\\\(.)").replace(m.groupValues[1]) { e ->
            when (e.groupValues[1]) { "n" -> "\n"; "t" -> "\t"; else -> e.groupValues[1] }
        }
        // Python's `raw_decode`: take the FIRST JSON value and ignore what
        // follows. `parseToJsonElement` insists the whole input be one value,
        // and this input is a JSON string with a tail after it -- so it failed,
        // the still-escaped text was used, and every line came back carrying a
        // literal backslash-n.
        chunk = leadingJsonString(raw) ?: raw
    }
    Regex("<div[^>]+class=\"[^\"]*rg_embed_body[^\"]*\"[^>]*>(.*?)</div>",
          RegexOption.DOT_MATCHES_ALL).find(chunk)?.let { chunk = it.groupValues[1] }

    chunk = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE).replace(chunk, "\n")
    chunk = Regex("</(p|div)>", RegexOption.IGNORE_CASE).replace(chunk, "\n")
    chunk = if (markup) Regex("<(?!/?(?:i|b|em|strong)\\b)[^>]+>").replace(chunk, "")
            else ANY_TAG.replace(chunk, "")
    return unescape(chunk)
}

/**
 * The JSON string this text opens with, decoded -- or null if it does not.
 *
 * Only a string, because that is the only shape the embed wraps its page in,
 * and a general parser that tolerated a tail would be a bigger thing to get
 * right than the one case that needs it.
 */
internal fun leadingJsonString(raw: String): String? {
    if (raw.firstOrNull() != '"') return null
    val out = StringBuilder()
    var i = 1
    while (i < raw.length) {
        val c = raw[i]
        when {
            c == '"' -> return out.toString()
            c == '\\' && i + 1 < raw.length -> {
                val e = raw[i + 1]
                i++
                when (e) {
                    'n' -> out.append('\n'); 't' -> out.append('\t')
                    'r' -> out.append('\r'); 'b' -> out.append('\b')
                    'f' -> out.append('\u000c')
                    'u' -> {
                        if (i + 4 < raw.length) {
                            val hex = raw.substring(i + 1, i + 5)
                            hex.toIntOrNull(16)?.let { out.append(it.toChar()) }
                            i += 4
                        }
                    }
                    else -> out.append(e)
                }
            }
            else -> out.append(c)
        }
        i++
    }
    // No closing quote: not a string after all.
    return null
}

private fun unescape(s: String): String = s
    .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
    .replace("&#x27;", "'").replace("&#39;", "'").replace("&apos;", "'")
    .replace("&nbsp;", " ")
    .let { Regex("&#(\\d+);").replace(it) { m -> m.groupValues[1].toInt().toChar().toString() } }
    .let { Regex("&#x([0-9a-fA-F]+);").replace(it) { m ->
        m.groupValues[1].toInt(16).toChar().toString() } }
    .replace("&amp;", "&")

/** One song's full record from the API. Everybody `creditOf` names lives here. */
internal fun songOf(token: String, songId: Long, http: Http): JsonObject? {
    if (songId == 0L) return null
    val head = if (token.isNotEmpty()) mapOf("Authorization" to "Bearer $token") else emptyMap()
    val blob = http.get("$GENIUS_API/songs/$songId", "*/*", GENIUS_HEAD + head) ?: return null
    val js = runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }
        .getOrNull() ?: return null
    return (js["response"] as? JsonObject)?.get("song") as? JsonObject
}

/**
 * The hits for a song, over four differently-shaped queries.
 *
 * One query failing is ordinary and says nothing; ALL of them failing is the
 * door being shut.
 */
internal fun geniusHits(token: String, title: String, artist: String, http: Http): List<JsonObject> {
    val got = mutableListOf<JsonObject>()
    val seen = mutableSetOf<Long>()
    val first = bare(title)
    val lead = bare(CREDIT_APART.split(artist).firstOrNull() ?: "")
    val queries = listOf("$lead $first".trim(), "$first $lead".trim(),
                         "$first ${bare(artist)}".trim(), first)
    val head = if (token.isNotEmpty()) mapOf("Authorization" to "Bearer $token") else emptyMap()

    for (query in queries) {
        var hits: List<JsonObject> = emptyList()
        for (attempt in 0 until GENIUS_TRIES) {
            val blob = http.get("$GENIUS_API/search?q=${esc(query)}", "*/*", GENIUS_HEAD + head)
            if (blob != null) {
                hits = runCatching {
                    ((Json.parseToJsonElement(blob.decodeToString()) as JsonObject)["response"]
                        as? JsonObject)?.get("hits") as? JsonArray
                }.getOrNull()?.filterIsInstance<JsonObject>() ?: emptyList()
            }
            if (hits.isNotEmpty()) break
        }
        for (hit in hits) {
            val res = hit["result"] as? JsonObject ?: continue
            val id = (res["id"] as? JsonPrimitive)?.longOrNull ?: continue
            if (seen.add(id)) got.add(res)
        }
    }
    return got
}

fun fromGenius(token: String, meta: Track, http: Http): JsonObject? {
    val title = meta.title.trim()
    if (title.isEmpty() || token.isEmpty()) return null
    val artist = meta.artist.trim()

    var best: Pair<Double, Long>? = null
    for (hit in geniusHits(token, title, artist, http)) {
        val sid = (hit["id"] as? JsonPrimitive)?.longOrNull ?: continue
        val tsim = similar(bare(title), bare(hit.textOf("title")))
        if (tsim < TITLE_MIN) continue
        if (!sameCut("${hit.textOf("title")} ${hit.textOf("full_title")}", title)) continue
        var asim = 1.0
        if (artist.isNotEmpty()) {
            asim = artistAlike(artist, hit)
            if (asim < ARTIST_MIN) continue
        }
        val score = tsim + asim
        if (best == null || score > best!!.first) best = score to sid
    }
    val songId = best?.second ?: return null

    val about = songOf(token, songId, http)
    val credit = creditOf(about)
    val links = creditLinks(about)
    var marked = voicedLines(lyricsFor(songId, http, markup = true))
    if (marked.isEmpty()) {
        marked = cleanLines(lyricsFor(songId, http)).map { Voiced(it, "", "") }
    }
    if (marked.size < 2) return null

    val flags = sides(marked)
    val content = marked.mapIndexed { i, line ->
        buildJsonObject {
            put("Text", line.text)
            put("Type", "Vocal")
            if (flags[i]) put("OppositeAligned", true)
            if (line.who.isNotEmpty()) put("_who", line.who)
        }
    }
    return buildJsonObject {
        put("Type", "Static")
        put("Content", JsonArray(content))
        if (credit.isNotEmpty()) {
            put("_words_by", credit)
            if (links.isNotEmpty()) put("_words_links", JsonArray(links.map { (n, u) -> JsonArray(listOf(JsonPrimitive(n), JsonPrimitive(u))) }))
        }
    }
}
