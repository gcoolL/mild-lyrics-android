package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.destampJson
import lyrics.document.parseLrc

/**
 * Musixmatch's own door, and no other.
 *
 * Ported from `_musixmatch` in `aligner/lyric_sources.py`. Ranked next to last
 * deliberately: it comes back word-timed far more often than the alternatives,
 * but on the songs a blend also word-times the blend is the closer document,
 * so what this is for is the songs nobody above it has word-timed at all.
 */

const val MXM_BASE = "https://apic-appmobile.musixmatch.com/ws/1.1/"
private const val MXM_APP = "mac-ios-v2.0"

/** The iOS app's clothes. token.get gives one to anyone who asks in them. */
private val MXM_HEAD = mapOf(
    "X-Cookie" to "x-mxm-token-guid=",
    "x-mxm-app-version" to "10.1.1",
    "X-User-Agent" to "Musixmatch/2025120901 CFNetwork/3860.300.31 Darwin/25.2.0",
    "Accept-Language" to "en-US,en;q=0.9",
    "Accept" to "application/json",
)

/** A word shorter than this never started; it is a missing reading. */
private const val MXM_STOP = 0.005

/** A gap shorter than this is the word cutting out, not a rest. */
private const val MXM_GAP = 0.4

/** How long a captcha refusal is respected before asking for a token again. */
private const val MXM_COLD = 1800.0

private const val TOKEN_KEY = "musixmatch-token.json"

private val MXM_WROTE = Regex("writer\\(s\\)\\s*:\\s*(.+)", RegexOption.IGNORE_CASE)
private val WRITERS_APART = Regex("\\s*[/,\u3001\uff0c&]\\s*")

/** Everything here answers HTTP 200 and puts the real answer in the envelope. */
private fun Http.mxm(path: String, vararg args: Pair<String, Any?>): JsonObject? {
    // app_id and format go LAST. The desktop sets them with `setdefault` on a
    // dict that already holds the call's own arguments, and Python keeps
    // insertion order -- so they land at the end of the query string, and a
    // URL with them at the front is a different URL.
    val all: Array<Pair<String, Any?>> = args.toList().toTypedArray() +
        arrayOf<Pair<String, Any?>>("app_id" to MXM_APP, "format" to "json")
    val q = qs(*all)
    val blob = get(MXM_BASE + path + "?" + q, "application/json", MXM_HEAD) ?: return null
    val got = runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }
        .getOrNull() ?: return null
    return got["message"] as? JsonObject
}

private fun mxmCode(msg: JsonObject?): Int =
    ((msg?.get("header") as? JsonObject)?.get("status_code") as? JsonPrimitive)?.intOrNull ?: 0

/**
 * A user token, fetched once and kept.
 *
 * Not a secret and not a credential. But it cannot be asked for often -- a few
 * in a row and the endpoint answers 401 `hint: captcha` for a while -- so one
 * is fetched, written down, and used until a call comes back unauthorised.
 */
internal fun mxmToken(http: Http, store: Store, force: Boolean = false): String {
    val held = runCatching {
        store.read(TOKEN_KEY)?.let { Json.parseToJsonElement(it).jsonObject }
    }.getOrNull()
    val token = held?.textOf("token") ?: ""
    if (token.isNotEmpty() && !force) return token

    val cold = held?.numOf("cold") ?: 0.0
    if (System.currentTimeMillis() / 1000.0 - cold < MXM_COLD) return if (force) "" else token

    val msg = http.mxm("token.get")
    val fresh = (msg?.get("body") as? JsonObject)?.textOf("user_token") ?: ""
    runCatching {
        store.write(TOKEN_KEY, buildJsonObject {
            if (fresh.isNotEmpty()) {
                put("token", fresh); put("at", System.currentTimeMillis() / 1000.0)
            } else {
                put("cold", System.currentTimeMillis() / 1000.0)
            }
        }.toString())
    }
    return fresh
}

/**
 * The one macro call, asked for everything at once.
 *
 * `optional_calls` is what puts the word timing in the answer at all -- the
 * macro leaves track.richsync out unless it is asked for by name.
 *
 * `track_spotify_id` is what makes the answer the right recording, and it is
 * not a nicety: asked for "In the End" by name and duration the matcher returns
 * a track with no richsync; asked with the Spotify id it returns one that has.
 */
private fun mxmAsk(tid: String, meta: Track, token: String, http: Http): JsonObject? =
    http.mxm("macro.subtitles.get",
        "usertoken" to token,
        "namespace" to "lyrics_richsynched",
        "subtitle_format" to "lrc",
        "optional_calls" to "track.richsync",
        "richsync_compact_type" to "words",
        "track_spotify_id" to tid.ifEmpty { null },
        "q_track" to meta.title.trim().ifEmpty { null },
        "q_artist" to meta.artist.trim().ifEmpty { null },
        "q_album" to meta.album.trim().ifEmpty { null },
        "q_duration" to pyRound(meta.length, 3).takeIf { it != 0.0 },
        "f_subtitle_length" to pyRound(meta.length).takeIf { it != 0L })

/**
 * One call out of the macro envelope, read through its OWN status.
 *
 * Six come back together and any of them can have failed on its own.
 */
private fun mxmBody(calls: JsonObject, which: String): JsonObject {
    val got = calls[which] as? JsonObject ?: return JsonObject(emptyMap())
    val msg = got["message"] as? JsonObject
    val body = msg?.get("body") as? JsonObject
    if (mxmCode(msg) != 200 || body == null) return JsonObject(emptyMap())
    return body
}

/**
 * One richsync row as syllables.
 *
 * richsync writes the spaces as entries of their own, so the space says when
 * the word before it stopped. That is a MEASURED end, and Musixmatch is the
 * only source here that has one -- the others all tile, running every word
 * until the next one starts.
 *
 * A gap also ends a WORD, which is what tells the two apart where richsync is
 * letter-by-letter rather than word-by-word.
 */
internal fun mxmSyllables(row: JsonObject): List<Syl> {
    val ts = row.numOf("ts")
    val te = row.numOf("te")
    val out = mutableListOf<Syl>()
    var gap: Double? = null
    for (w in (row["l"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()) {
        val text = w.textOf("c")
        val at = ts + w.numOf("o")
        if (text.isBlank()) {
            if (gap == null) gap = at
            continue
        }
        if (out.isNotEmpty()) {
            val last = out.last()
            last.end = maxOf(last.start, gap ?: at)
            last.part = gap == null
        }
        out.add(Syl(text, at, at, false))
        gap = null
    }
    if (out.isEmpty()) return emptyList()
    out.last().end = maxOf(out.last().start, te)
    for (i in 0 until out.size - 1) {
        out[i].end = minOf(maxOf(out[i].end, out[i].start), out[i + 1].start)
    }
    return out
}

private class Row(val text: String, var start: Double, var end: Double,
                  val syls: MutableList<Syl>, var leadEnd: Double)

/**
 * The two things wrong with richsync's spans, repaired.
 *
 * First, a word whose end is its own start never lights at all, and richsync
 * writes a good many -- mostly the last word of a line, where the line ends
 * exactly where that word begins. Nothing can be read off that, so the word is
 * given the LENGTH of the words beside it: the median of its own line, which
 * tracks a verse sung faster than its chorus, and the document's median where
 * the line has none to offer. Clamped to the next onset.
 *
 * Then the gaps. Musixmatch stops a word where the singing stops rather than
 * running it to the next one, and at the scale a lyric is read at a tenth of a
 * second of dead air in the middle of a phrase reads as the word cutting out.
 * So a gap shorter than [MXM_GAP] is closed and a longer one is left, because
 * at that length it is a rest somebody actually took.
 */
private fun mxmSpans(out: List<Row>) {
    val every = out.flatMap { it.syls }.map { it.end - it.start }
        .filter { it > MXM_STOP }.sorted()
    if (every.isEmpty()) return
    val usual = every[every.size / 2]

    for ((i, it) in out.withIndex()) {
        val mine = it.syls.map { y -> y.end - y.start }.filter { d -> d > MXM_STOP }.sorted()
        val span = if (mine.isNotEmpty()) mine[mine.size / 2] else usual
        for ((j, y) in it.syls.withIndex()) {
            if (y.end - y.start > MXM_STOP) continue
            val room = when {
                j + 1 < it.syls.size -> it.syls[j + 1].start
                i + 1 < out.size -> out[i + 1].syls.firstOrNull()?.start ?: out[i + 1].start
                else -> it.end
            }
            var end = y.start + span
            if (room > y.start) end = minOf(end, room)
            y.end = maxOf(y.end, end)
        }
    }

    val flat = out.flatMap { it.syls }
    for (i in 0 until flat.size - 1) {
        val d = flat[i + 1].start - flat[i].end
        if (d > 0.0 && d < MXM_GAP) flat[i].end = flat[i + 1].start
    }
    for (it in out) {
        val last = it.syls.lastOrNull()?.end ?: continue
        it.leadEnd = maxOf(it.leadEnd, last)
        it.end = maxOf(it.end, last)
    }
}

internal fun mxmRich(body: String): JsonObject? {
    val rows = runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null
    val built = mutableListOf<Row>()
    for (r in rows.filterIsInstance<JsonObject>()) {
        val syls = mxmSyllables(r)
        if (syls.isEmpty()) continue
        val at = syls.first().start
        val end = maxOf(r.numOf("te"), syls.last().end)
        val text = r.textOf("x").trim().ifEmpty {
            val sb = StringBuilder()
            for (s in syls) if (s.part) sb.append(s.text) else sb.append(s.text.trim()).append(' ')
            sb.toString().trim()
        }
        built.add(Row(text, at, end, syls.toMutableList(), end))
    }
    mxmSpans(built)
    if (built.isEmpty()) return null

    val items = built.map { r ->
        buildJsonObject {
            put("Text", r.text); put("StartTime", r.start); put("EndTime", r.end)
            put("Lead", buildJsonObject {
                put("Syllables", JsonArray(r.syls.map { it.toJson() }))
                put("StartTime", r.start); put("EndTime", r.leadEnd)
            })
        }
    }
    if (instrumental(items)) return null

    val doc = buildJsonObject {
        put("Type", "Syllable")
        put("Content", JsonArray(destampJson(items)))
        put("HasTransliterations", items.any { scripted(it.textOf("Text")) })
    }
    // A document whose "syllables" are one per line is a line sync wearing a
    // word sync's shape; say so rather than let the view highlight confidently.
    val cut = built.count { it.syls.size > 1 }
    return if (cut > WORDED_SHARE * built.size) doc else deword(doc)
}

private val SCRIPTED = Regex(
    "[\u3040-\u30ff\u2e80-\u2fdf\u3400-\u4dbf\u4e00-\u9fff" +
        "\u1100-\u11ff\u3131-\u318e\uac00-\ud7a3\ud7b0-\ud7fb]")

internal fun scripted(s: String) = SCRIPTED.containsMatchIn(s)

/**
 * Songwriters, out of whichever copyright line came back with the words.
 *
 * Musixmatch has a writer_list field and leaves it empty; what it fills in is
 * the copyright line.
 */
internal fun mxmWriters(vararg bodies: JsonObject): List<String> {
    for (body in bodies) {
        val m = MXM_WROTE.find(body.textOf("lyrics_copyright")) ?: continue
        val out = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (name in WRITERS_APART.split(m.groupValues[1])) {
            val n = name.trim().trimEnd('.')
            if (n.length > 1 && n.lowercase() !in seen) { seen.add(n.lowercase()); out.add(n) }
        }
        if (out.isNotEmpty()) return out
    }
    return emptyList()
}

/** The best of what one macro answer holds. */
internal fun mxmDoc(calls: JsonObject): JsonObject? {
    val track = mxmBody(calls, "matcher.track.get")["track"] as? JsonObject
        ?: return null
    if (track.textOf("track_id").isEmpty() && track["track_id"] == null) return null
    if (track.flagOf("instrumental") || track.numOf("instrumental") != 0.0) return null
    if (track.flagOf("restricted") || track.numOf("restricted") != 0.0) return null

    val rich = mxmBody(calls, "track.richsync.get")["richsync"] as? JsonObject
        ?: JsonObject(emptyMap())
    val listed = (mxmBody(calls, "track.subtitles.get")["subtitle_list"] as? JsonArray)
        ?.filterIsInstance<JsonObject>() ?: emptyList()
    val sub = listed.firstOrNull()?.get("subtitle") as? JsonObject ?: JsonObject(emptyMap())
    val words = mxmBody(calls, "track.lyrics.get")["lyrics"] as? JsonObject
        ?: JsonObject(emptyMap())

    var doc: JsonObject? = null
    val richBody = rich.textOf("richsync_body")
    val richBlocked = rich.flagOf("restricted") || rich.numOf("restricted") != 0.0
    if (richBody.isNotEmpty() && !richBlocked) doc = mxmRich(richBody)

    if (doc == null || quality(doc) != "syllable") {
        val subBlocked = sub.flagOf("restricted") || sub.numOf("restricted") != 0.0
        val wordsBlocked = words.flagOf("restricted") || words.numOf("restricted") != 0.0
        val lrc = if (subBlocked) "" else sub.textOf("subtitle_body")
        val plain = if (wordsBlocked) "" else words.textOf("lyrics_body")
        val other = parseLrc(lrc, plain)
        if (other != null && rankOf(other) >= rankOf(doc)) doc = other
    }
    if (doc == null) return null

    val lang = listOf(rich.textOf("richssync_language"), rich.textOf("richsync_language"),
                      sub.textOf("subtitle_language"), words.textOf("lyrics_language"))
        .firstOrNull { it.isNotEmpty() }
    val wrote = mxmWriters(rich, sub, words)

    val head = doc!!.toMutableMap()
    if (lang != null) head["Language"] = JsonPrimitive(lang)
    if (wrote.isNotEmpty()) head["SongWriters"] = JsonArray(wrote.map { JsonPrimitive(it) })
    return JsonObject(head)
}

fun fromMusixmatch(tid: String, meta: Track, http: Http, store: Store = NoStore): JsonObject? {
    var token = mxmToken(http, store)
    var msg = if (token.isNotEmpty()) mxmAsk(tid, meta, token, http) else null
    if (mxmCode(msg) == 401) {
        token = mxmToken(http, store, force = true)
        msg = if (token.isNotEmpty()) mxmAsk(tid, meta, token, http) else null
    }
    val calls = (msg?.get("body") as? JsonObject)?.get("macro_calls") as? JsonObject ?: return null
    return mxmDoc(calls)
}
