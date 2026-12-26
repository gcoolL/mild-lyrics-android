package lyrics.sources

import kotlinx.serialization.json.*
import java.net.URLEncoder
import java.util.zip.Inflater
import lyrics.document.lineText

/**
 * QQ Music, by way of QRC.
 *
 * Ported from `_qq` in `aligner/lyric_sources.py`. Two requests deep -- find
 * the recording, download the lyric filed against it -- and the walk stops at
 * the first copy that answers, since a release QQ has no words for is not
 * evidence about the next one.
 */

const val QQ_SEARCH = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp"
/** The search QQ's own player uses now; asked where the older one fails. */
const val QQ_SEARCH_NOW = "https://u.y.qq.com/cgi-bin/musicu.fcg"
const val QQ_DOWN = "https://c.y.qq.com/qqmusic/fcgi-bin/lyric_download.fcg"
private const val QQ_TRIES = 3

/** Three passes: decrypt, encrypt, decrypt, each with its own key. */
private val QRC_KEYS = listOf("!@#)(NHL", "123ZXC!@", "!@#)(*$%")
private val QRC_DECRYPT = listOf(true, false, true)

private const val WS = " \\t\\n\\u000b\\u000c\\r\\u00a0\\u2000-\\u200a\\u3000"

private val QRC_CDATA = Regex("<(contentroma|content)\\b[^>]*>\\s*<!\\[CDATA\\[(.*?)]]>",
                              RegexOption.DOT_MATCHES_ALL)
private val QRC_BODY = Regex("LyricContent=\"(.*)\"\\s*/>", RegexOption.DOT_MATCHES_ALL)
private val QRC_TAIL = Regex("^~+[$WS]*end[$WS]*~+$", RegexOption.IGNORE_CASE)

private val QQ_CREDIT = Regex(
    "^.{0,40}\\bby[$WS]*[:\uff1a]|^.{0,30}\\b(?:title|writer|publisher|lyrics?|composer|" +
    "arranger|producer|vocals?|programming|engineer|mix|master)[$WS]*[:\uff1a]",
    RegexOption.IGNORE_CASE)

/** A line that is nothing but a name and a colon -- a speaker label. */
private val QQ_SAYS = Regex("^[$WS]*(.+?)[$WS]*[:\uff1a][$WS]*$")

private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/**
 * One hex QRC payload as its plain text, or null if it will not decrypt.
 *
 * QQ files the translation in the same envelope as the lyric but leaves it in
 * the clear, so a payload that is not hex at all is handed back as it stands
 * rather than treated as a failure.
 *
 * The cipher is QQ's own and not the platform's -- see `QrcDes.kt`, which says
 * why `javax.crypto` cannot be used for it.
 */
internal fun qrc(blob: String?): String? {
    val hex = (blob ?: "").trim()
    if (hex.isEmpty()) return null
    val raw = runCatching { unhex(hex) }.getOrNull() ?: return hex
    var buf = raw
    for ((key, decrypt) in QRC_KEYS.zip(QRC_DECRYPT)) {
        buf = qrcDes(buf, key.toByteArray(Charsets.ISO_8859_1), decrypt)
    }
    return runCatching {
        val inf = Inflater()
        inf.setInput(buf)
        val out = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(8192)
        while (!inf.finished()) {
            val n = inf.inflate(tmp)
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
            out.write(tmp, 0, n)
        }
        inf.end()
        // utf-8-sig: the byte order mark is not part of the lyric.
        out.toByteArray().decodeToString().removePrefix("\ufeff")
    }.getOrNull()
}

private fun unhex(s: String): ByteArray {
    require(s.length % 2 == 0) { "odd-length hex" }
    return ByteArray(s.length / 2) {
        ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte()
    }
}

/** The lyric and the romanisation out of one download response. */
internal fun qrcParts(raw: ByteArray?): Map<String, String> {
    val text = raw?.decodeToString() ?: ""
    val out = linkedMapOf<String, String>()
    for (m in QRC_CDATA.findAll(text)) {
        val got = qrc(m.groupValues[2]) ?: continue
        if (got.isEmpty()) continue
        out[m.groupValues[1]] = QRC_BODY.find(got)?.groupValues?.get(1) ?: got
    }
    return out
}

/**
 * QRC into timed items, and whoever its credit lines named.
 *
 * A line is `[start,length]` and then one `word(start,length)` per syllable,
 * with the word BEFORE its stamp and every time measured from the song -- where
 * Kugou writes the stamp first and measures it from the line.
 *
 * The words are read BETWEEN the stamps rather than matched as tokens of their
 * own, because a lyric may open a bracket the pattern would eat.
 */
internal fun qrcItems(text: String?): Pair<List<JsonObject>, List<String>> = stampedItems(stampedRows(text, QRC)) { body ->
    QRC_TAIL.containsMatchIn(body) || neCredit(body) || QQ_CREDIT.containsMatchIn(body)
}

/**
 * QQ's own furniture taken out of the lyric.
 *
 * Two kinds. The title card is recognised by its SHAPE -- the title and the
 * byline either side of a dash -- because comparing text fails when the title
 * carries a bracket that has already been lifted out as a backing vocal.
 *
 * The second is the speaker label: on a collaboration QQ marks the handover
 * with a line reading a name and a colon, stamped and timed like a verse. A
 * label is only a label when what it names is somebody actually credited --
 * and not only in the byline, because a group is billed under the group's name
 * and hands over between members the byline never mentions. So the document's
 * own credit block is asked as well.
 */
internal fun qqHead(items: List<JsonObject>, name: String, artist: String,
                    wrote: List<String>): List<JsonObject> {
    var rest = items
    while (rest.isNotEmpty()) {
        val text = lineText(rest[0]).trim()
        val cutAt = text.lastIndexOf(" - ")
        if (cutAt < 0) break
        val head = text.substring(0, cutAt)
        val tail = text.substring(cutAt + 3)
        if (!(who(tail).isNotEmpty() && sameSong(head, name) && sameArtist(tail, artist).second)) break
        rest = rest.drop(1)
    }

    val known = who(artist).toSet() + wrote.map { norm(it) }.filter { it.isNotEmpty() }.toSet()
    return rest.filter { it ->
        val said = QQ_SAYS.find(lineText(it))
        val names = if (said != null) who(said.groupValues[1]) else emptyList()
        !(names.isNotEmpty() && names.all { n -> n in known })
    }
}

/** One download response's payloads as a lyrics document. */
internal fun qqDoc(parts: Map<String, String>, name: String, artist: String): JsonObject? {
    val (items0, wrote) = qrcItems(parts["content"])
    val items = furniture(qqHead(items0, name, artist, wrote), name, artist)
    if (items.isEmpty() || instrumental(items)) return null

    val (roma, _) = qrcItems(parts["contentroma"])
    val said = roma.associate {
        pyRound(((it["StartTime"] as? JsonPrimitive)?.doubleOrNull ?: 0.0) * 1000) to lineText(it)
    }
    val withRoma = items.map { it ->
        val at = pyRound(((it["StartTime"] as? JsonPrimitive)?.doubleOrNull ?: 0.0) * 1000)
        val got = (said[at] ?: "").trim()
        if (got.isNotEmpty()) JsonObject(it + ("TransliteratedText" to JsonPrimitive(got))) else it
    }

    return buildJsonObject {
        put("Type", "Syllable")
        put("Content", JsonArray(lyrics.document.destampJson(withRoma)))
        put("HasTransliterations", false)
        if (wrote.isNotEmpty()) put("SongWriters", JsonArray(wrote.map { JsonPrimitive(it) }))
    }
}

/** How long each search is left alone once it failed: the old one took 6 s to say HTTP 500, on every song. */
private val QQ_REST_MS = mapOf(QQ_SEARCH to 600_000L, QQ_SEARCH_NOW to 120_000L)
private val qqRests = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

/** Ask QQ's searches again at once: a reload by hand. */
fun qqRested() = qqRests.clear()

/** (answer, "") from one of QQ's searches, or (null, why) where it failed or still rests; why is "" too for a dropped walk. */
private fun qqAsk(http: Http, search: String, tail: String = "", body: JsonObject? = null): Pair<JsonObject?, String> {
    qqRests[search]?.let { (until, why) -> if (System.currentTimeMillis() < until) return null to why }
    val quiet = mapOf(QUIET to "1")
    val r = (if (body == null) http.fetch(search + tail, quiet)
             else http.post(search, body.toString().toByteArray(), headers = quiet)) ?: return null to ""
    val got = if (r.status == 200) runCatching { Json.parseToJsonElement(r.body!!.decodeToString()) as? JsonObject }.getOrNull() else null
    val said = if (body != null) got?.get("req") as? JsonObject else got
    val code = (said?.get("code") as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (said != null && (code.isEmpty() || code == "0")) { qqRests.remove(search); return said to "" }
    val why = when {
        said != null -> "search answered code $code"
        r.status == 200 -> "search answered nothing readable"
        r.status == 0 -> r.header(QUIET) ?: "failed"
        else -> "HTTP ${r.status}"
    }
    qqRests[search] = System.currentTimeMillis() + QQ_REST_MS.getValue(search) to why
    return null to why
}

private fun JsonObject.under(vararg keys: String): JsonObject? =
    keys.fold(this as JsonObject?) { o, k -> o?.get(k) as? JsonObject }

/** QQ's search answer as the older search's rows; the source is only blamed where both searches fail. */
private fun qqRows(title: String, artist: String, http: Http): List<JsonObject> {
    val q = "$title $artist".trim()
    val (old, why) = qqAsk(http, QQ_SEARCH, "?format=json&p=1&n=10&w=${esc(q)}&cr=1&t=0&aggr=1&lossless=0&flag_qc=0")
    if (old != null) return (old.under("data", "song")?.get("list") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    val (now, also) = qqAsk(http, QQ_SEARCH_NOW, body = buildJsonObject {
        putJsonObject("comm") { put("ct", 19); put("cv", 1859); put("uin", "0") }
        putJsonObject("req") {
            put("module", "music.search.SearchCgiService"); put("method", "DoSearchForQQMusicDesktop")
            putJsonObject("param") {
                put("query", q); put("search_type", 0); put("num_per_page", 10); put("page_num", 1); put("grp", 1)
            }
        }
    })
    if (now == null) {
        why.ifEmpty { also }.takeIf { it.isNotEmpty() }?.let(http::blame)
        return emptyList()
    }
    return (now.under("data", "body", "song")?.get("list") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty().map { r ->
        JsonObject(mapOf("songid" to "id", "songname" to "name", "singer" to "singer", "interval" to "interval")
            .mapNotNull { (to, from) -> r[from]?.let { to to it } }.toMap())
    }
}

/** (id, the name and byline QQ files it under) for its likeliest copies. */
internal fun qqHits(title: String, artist: String, want: Double, http: Http):
    List<Triple<Long, String, String>> {
    val rows = qqRows(title, artist, http)

    // Ranked as the desktop's `_qq_hits`: lead, then a guest the hit credits
    // that we do not, then length, then a guest our title names that it lacks.
    data class Hit(val lead: Int, val extra: Boolean, val gap: Double, val missing: Boolean,
                   val sid: Long, val name: String, val singer: String)
    val out = mutableListOf<Hit>()
    for (row in rows) {
        val sid = (row["songid"] as? JsonPrimitive)?.longOrNull ?: continue
        val dur = (row["interval"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        val name = (row["songname"] as? JsonPrimitive)?.content ?: ""
        val singer = ((row["singer"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList())
            .joinToString("/") { (it["name"] as? JsonPrimitive)?.content ?: "" }
        val (lead, anyOf0) = sameArtist(singer, artist)
        val anyOf = anyOf0 || billedApart(name, title, dur, want, singer, artist)
        if (!(sameSong(name, title) && near(dur, want) && anyOf)) continue
        val (extra, missing) = guestHalves(name, singer, title, artist)
        out.add(Hit(if (lead) 0 else 1, extra, if (want > 0) Math.abs(dur - want) else 0.0, missing, sid, name, singer))
    }
    out.sortWith(compareBy<Hit>({ it.lead }, { it.extra }, { it.gap }, { it.missing }, { it.sid }, { it.name }, { it.singer }))
    return out.map { Triple(it.sid, it.name, it.singer) }
}

fun fromQq(meta: Track, http: Http): JsonObject? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return null

    for ((sid, name, singer) in qqHits(title, artist, meta.length, http).take(QQ_TRIES)) {
        val raw = http.get("$QQ_DOWN?version=15&miniversion=82&lrctype=4&musicid=$sid", "text/xml")
        val doc = qqDoc(qrcParts(raw), name.ifEmpty { title }, singer.ifEmpty { artist })
        if (doc != null) return doc
    }
    return null
}
