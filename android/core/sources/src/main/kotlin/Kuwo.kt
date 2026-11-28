package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.lineText
import lyrics.document.parseLrc
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.Inflater

/**
 * Kuwo, by way of its LRCX: mostly QQ's own numbers, through a door that
 * fails apart from QQ's. A word-timed copy beats a line or a plain one.
 *
 * Ported from `from_kuwo`, `_kuwo_hits`, `_kuwo_text`, `_kuwo_krc` and
 * `_kuwo_doc` in `lyric_sources.py`, at the matching level the QQ and Kugou
 * ports here already use.
 */
private const val KUWO_SEARCH = "https://search.kuwo.cn/r.s"
private const val KUWO_LYRIC = "https://newlyric.kuwo.cn/newlyric.lrc"
private val KUWO_KEY = "yeelion".toByteArray()
private const val KUWO_TRIES = 3
private val KUWO_RID = Regex("MUSIC_\\d+")
private val KUWO_LINE = Regex("^\\[(\\d+):(\\d+)(?:\\.(\\d+))?]")
private val KUWO_TOK = Regex("<(-?\\d+),(-?\\d+)>([^<]*)")
private val KUWO_CUT = Regex("伴奏|片段|现场|翻唱|铃声|DJ版|试听")
private val KUWO_NOTE = Regex("歌词翻译由.{0,24}提供")
private val KUWO_KEY_TAG = Regex("\\[kuwo:(\\d+)]")
/** Kuwo's own credit spellings the shared pattern does not know: 合声, 合声编写, 伴唱. */


private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

private fun unescapeHtml(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")

internal fun kuwoXor(raw: ByteArray): ByteArray = ByteArray(raw.size) { i -> (raw[i].toInt() xor KUWO_KEY[i % KUWO_KEY.size].toInt()).toByte() }

/** (rid, Kuwo's title, byline) for its likeliest copies. */
internal fun kuwoHits(title: String, artist: String, want: Double, http: Http): List<Triple<String, String, String>> {
    val q = esc("$title $artist".trim())
    // The client's whole set: without it the studio cut can drop out of the top ten.
    val blob = http.get("$KUWO_SEARCH?all=$q&ft=music&rformat=json&encoding=utf8&rn=10&pn=0" +
        "&client=kt&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1" +
        "&newver=1&cluster=0&strategy=2012&vermerge=1&mobi=1&issubtitle=1", "application/json") ?: return emptyList()
    val got = runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }.getOrNull() ?: return emptyList()
    val rows = (got["abslist"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: return emptyList()
    data class Hit(val lead: Int, val exact: Int, val extra: Boolean, val gap: Double, val missing: Boolean,
                   val rid: String, val name: String, val singer: String)
    val out = mutableListOf<Hit>()
    for (row in rows) {
        val rid = row.textOf("MUSICRID")
        if (!KUWO_RID.matches(rid)) continue
        val name = unescapeHtml(row.textOf("SONGNAME"))
        val singer = unescapeHtml(row.textOf("ARTIST"))
        val dur = row.textOf("DURATION").toDoubleOrNull() ?: 0.0
        if (KUWO_CUT.containsMatchIn(name) && !KUWO_CUT.containsMatchIn(title)) continue
        val (lead, anyOf0) = sameArtist(singer, artist)
        val anyOf = anyOf0 || billedApart(name, title, dur, want, singer, artist)
        if (!(sameSong(name, title) && near(dur, want) && anyOf)) continue
        // An exact title and no extra names before a nearer length: Kuwo files
        // the 194s Justin Bieber remix as plain "bad guy" too (desktop).
        val (extra, missing) = guestHalves(name, singer, title, artist)
        out.add(Hit(if (lead) 0 else 1, if (norm(name) == norm(title)) 0 else 1, extra,
                    if (want > 0) Math.abs(dur - want) else 0.0, missing, rid, name, singer))
    }
    return out.sortedWith(compareBy<Hit>({ it.lead }, { it.exact }, { it.extra }, { it.gap }, { it.missing }, { it.rid }, { it.name }, { it.singer }))
        .map { Triple(it.rid, it.name, it.singer) }
}

/** The lyric filed against one recording, decoded; "" where there is none. */
internal fun kuwoText(rid: String, http: Http): String {
    val ask = "user=12345,web,web,web&requester=localhost&req=1&rid=$rid&lrcx=1"
    val raw = http.get("$KUWO_LYRIC?${Base64.getEncoder().encodeToString(kuwoXor(ask.toByteArray()))}") ?: return ""
    val sep = indexOf(raw, "\r\n\r\n".toByteArray())
    if (sep < 0 || !String(raw, 0, minOf(sep, 10), Charsets.ISO_8859_1).startsWith("tp=content")) return ""
    val body = raw.copyOfRange(sep + 4, raw.size)
    if (body.isEmpty()) return ""
    return runCatching {
        var text = inflate(body)
        if (!String(text, Charsets.ISO_8859_1).trimStart().startsWith("[")) text = kuwoXor(Base64.getDecoder().decode(text))
        String(text, charset("GB18030"))
    }.getOrDefault("")
}

private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
    outer@ for (i in 0..hay.size - needle.size) {
        for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
        return i
    }
    return -1
}

private fun inflate(data: ByteArray): ByteArray {
    val inf = Inflater()
    inf.setInput(data)
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (!inf.finished()) {
        val n = inf.inflate(buf)
        if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
        out.write(buf, 0, n)
    }
    inf.end()
    return out.toByteArray()
}

/**
 * LRCX as KRC: `<a,b>` decoded with the `[kuwo:]` key, translation lines
 * dropped. k = the key read as octal; offset = |a+b| / 2(k / 10), length =
 * |a-b| / 2(k % 10). A translation line is all `<0,0>`.
 */
internal fun kuwoKrc(text: String): String {
    val m = KUWO_KEY_TAG.find(text)
    val k = m?.groupValues?.get(1)?.toIntOrNull(8) ?: return ""
    val k1 = k / 10
    val k2 = k % 10
    if (k1 == 0 || k2 == 0) return ""
    val out = mutableListOf<String>()
    for (raw in text.lines()) {
        val lm = KUWO_LINE.find(raw) ?: continue
        val toks = KUWO_TOK.findAll(raw.substring(lm.range.last + 1)).map { it.groupValues }.toList()
        if (toks.isEmpty() || toks.all { it[1] == "0" && it[2] == "0" }) continue
        val at = (lm.groupValues[1].toInt() * 60 + lm.groupValues[2].toInt()) * 1000 +
            (lm.groupValues[3].ifEmpty { "0" }.padEnd(3, '0').take(3)).toInt()
        val syls = toks.map { t ->
            val a = t[1].toLong(); val b = t[2].toLong()
            Triple(Math.abs(a + b) / (2 * k1), Math.abs(a - b) / (2 * k2), t[3])
        }
        out.add("[$at,${syls.maxOf { it.first + it.second }}]" + syls.joinToString("") { "<${it.first},${it.second},0>${it.third}" })
    }
    return out.joinToString("\n")
}

/** One Kuwo lyric as a document: word-timed from LRCX, else line or plain LRC. */
internal fun kuwoDoc(text: String, name: String, artist: String): JsonObject? {
    val krc = if (KUWO_TOK.containsMatchIn(text)) kuwoKrc(text) else ""
    if (krc.isNotEmpty()) {
        val (items0, wrote) = krcItems(krc)
        val items = furniture(qqHead(items0, name, artist, wrote), name, artist)
        if (items.isEmpty() || instrumental(items)) return null
        return buildJsonObject {
            put("Type", "Syllable")
            put("Content", JsonArray(lyrics.document.destampJson(items)))
            put("HasTransliterations", false)
            if (wrote.isNotEmpty()) put("SongWriters", JsonArray(wrote.map { JsonPrimitive(it) }))
        }
    }
    val doc = parseLrc(text.lines().filter { !KUWO_NOTE.containsMatchIn(it) }.joinToString("\n")) ?: return null
    val key = if (doc.textOf("Type") == "Static") "Lines" else "Content"
    val rows = (doc[key] as? JsonArray)?.filterIsInstance<JsonObject>() ?: return null
    val kept = furniture(qqHead(rows, name, artist, emptyList()), name, artist)
    if (kept.isEmpty() || instrumental(kept)) return null
    return JsonObject(doc + (key to JsonArray(kept)))
}

fun fromKuwo(meta: Track, http: Http): JsonObject? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return null
    var fallback: JsonObject? = null
    for ((rid, name, singer) in kuwoHits(title, artist, meta.length, http).take(KUWO_TRIES)) {
        val text = kuwoText(rid, http)
        val doc = if (text.isNotEmpty()) kuwoDoc(text, name.ifEmpty { title }, singer.ifEmpty { artist }) else null
        if (doc != null && doc.textOf("Type") == "Syllable") return doc
        fallback = fallback ?: doc
    }
    return fallback
}
