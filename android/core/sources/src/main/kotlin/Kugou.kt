package lyrics.sources

import kotlinx.serialization.json.*
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.Inflater
import lyrics.document.lineText

/**
 * Kugou, by way of KRC.
 *
 * Ported from `from_kugou` in `aligner/lyric_sources.py`. Worth a slot of its
 * own: Kugou times its lyrics per syllable, and its catalogue is the Chinese
 * one, which is the half of the library the English-speaking sources here are
 * worst at.
 *
 * Three requests deep -- find the recording, ask which lyric documents are
 * filed against it, download one -- so the walk stops at the first release that
 * answers rather than opening every one.
 */

const val KUGOU_SEARCH = "https://mobileservice.kugou.com/api/v3/search/song"
const val KUGOU_KRCS = "https://krcs.kugou.com/search"
const val KUGOU_DOWN = "https://lyrics.kugou.com/download"

internal const val KRC_SLACK = 2.0

/** Kugou's AI transcriptions name it in the header, not a line: 18% of words >1 s off, 38% coverage (desktop 2026-11-29). */
internal val KRC_MACHINE = Regex("^\\[by:\\s*天琴实验室", RegexOption.MULTILINE)

/** The static key a KRC body is XORed with, after "krc1". */
private val KRC_KEY = byteArrayOf(
    0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
    0x51, 0x36, 0x31, 0x2d, 0xce.toByte(), 0xd2.toByte(), 0x6e, 0x69)

private val KRC_LINE = Regex("^\\[(\\d+),(\\d+)]")
private val KRC_TOK = Regex("<(\\d+),(\\d+),\\d+>([^<]*)")

private const val WS = " \\t\\n\\u000b\\u000c\\r\\u00a0\\u2000-\\u200a\\u3000"

private val WROTE_APART = Regex("[$WS]*[/、,，&][$WS]*")

/**
 * Percent-encoding as Python's `quote` does it.
 *
 * `URLEncoder` is form encoding, not URL encoding: it writes a space as `+`.
 * The desktop asks with `%20`, and a server that treats the two differently --
 * or a cache in front of it -- then answers a different question.
 */
private fun esc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

private fun Http.json(url: String): JsonObject? {
    val blob = get(url, "application/json") ?: return null
    return runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }
        .getOrNull()
}

/** The KRC behind one download response, or null if it is not one. */
internal fun krc(blob: String?): String? {
    val raw = runCatching { Base64.getDecoder().decode(blob ?: "") }.getOrNull() ?: return null
    if (raw.size < 5) return null
    if (raw[0] != 'k'.code.toByte() || raw[1] != 'r'.code.toByte() ||
        raw[2] != 'c'.code.toByte() || raw[3] != '1'.code.toByte()) return null
    val body = ByteArray(raw.size - 4) { i -> (raw[i + 4].toInt() xor KRC_KEY[i % 16].toInt()).toByte() }
    return runCatching {
        val inf = Inflater()
        inf.setInput(body)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
            out.write(buf, 0, n)
        }
        inf.end()
        out.toByteArray().decodeToString()
    }.getOrNull()
}

/**
 * KRC into timed items, and whoever its credit lines named.
 *
 * A line is `[start,length]` and then one `<offset,length,0>` per syllable, the
 * offset measured from the line rather than from the song. Kugou writes the
 * credits as lyric lines, so the same credit filter runs here.
 */
internal fun krcItems(text: String?): Pair<List<JsonObject>, List<String>> {
    val items = mutableListOf<JsonObject>()
    val wrote = mutableListOf<String>()

    for (raw in (text ?: "").lines()) {
        val m = KRC_LINE.find(raw) ?: continue
        val toks = KRC_TOK.findAll(raw.substring(m.range.last + 1)).toList()
        if (toks.isEmpty()) continue

        val body = toks.joinToString("") { it.groupValues[3] }.trim()
        if (body.isEmpty() || neCredit(body)) {
            neWrote(body)?.let { said ->
                for (name in creditNames(said)) {
                    val n = name.trim()
                    if (n.isNotEmpty() && n !in wrote) wrote.add(n)
                }
            }
            continue
        }

        val start = m.groupValues[1].toDouble() / 1000.0
        val length = m.groupValues[2].toDouble() / 1000.0
        val syls = mutableListOf<Syl>()
        for (t in toks) {
            val word = t.groupValues[3]
            val got = word.trimEnd()
            if (got.isEmpty()) {
                if (syls.isNotEmpty()) syls[syls.size - 1] = syls.last().copy(part = false)
                continue
            }
            val at = start + t.groupValues[1].toDouble() / 1000.0
            syls.add(Syl(got, at, at + t.groupValues[2].toDouble() / 1000.0, word == got))
        }
        if (syls.isEmpty()) continue

        var (lead, bg) = splitBacking(syls)
        if (lead.isEmpty()) { lead = syls; bg = emptyList() }
        val leadList = lead.toMutableList()
        leadList[leadList.size - 1] = leadList.last().copy(part = false)

        val end = maxOf(
            start + length,
            leadList.last().end,
            bg.maxOfOrNull { it["EndTime"]!!.jsonPrimitive.double } ?: Double.NEGATIVE_INFINITY)

        items.add(buildJsonObject {
            put("Text", syllablesText(leadList))
            put("StartTime", start)
            put("EndTime", end)
            put("Lead", buildJsonObject {
                put("StartTime", start)
                put("EndTime", start + length)
                put("Syllables", JsonArray(leadList.map { it.toJson() }))
            })
            if (bg.isNotEmpty()) put("Background", JsonArray(bg))
        })
    }
    return items to wrote
}

/** The words a run of syllables spells; the gap comes from IsPartOfWord. */
private fun syllablesText(syls: List<Syl>): String {
    val out = StringBuilder()
    for (s in syls) {
        if (s.part) out.append(s.text) else out.append(s.text.trim()).append(' ')
    }
    return out.toString().trim()
}

/**
 * The lyrics with Kugou's own title card taken off the front.
 *
 * Nearly every KRC opens with "artist - title" timed across the intro, as a
 * line of the song. It is not one -- nobody sings it -- and left in it takes
 * the whole introduction as its own line.
 */
internal fun krcHead(items: List<JsonObject>, title: String, artist: String): List<JsonObject> {
    var out = items
    while (out.isNotEmpty()) {
        val got = norm(lineText(out[0]))
        if (got.isNotEmpty() && (got == norm("$artist$title") || got == norm("$title$artist"))) {
            out = out.drop(1)
            continue
        }
        break
    }
    return out
}

/** (hash, milliseconds) for the Kugou recordings that look like this one. */
internal fun kugouHits(title: String, artist: String, want: Double, http: Http): List<Pair<String, Long>> {
    val q = esc("$title $artist".trim())
    val got = http.json("$KUGOU_SEARCH?format=json&keyword=$q&page=1&pagesize=10&showtype=1")
    val info = ((got?.get("data") as? JsonObject)?.get("info") as? JsonArray)
        ?.filterIsInstance<JsonObject>() ?: return emptyList()

    // Ranked as the desktop's `_kugou_hits`: lead, a guest it credits that we
    // do not, length, a guest our title names that it lacks.
    data class Hit(val lead: Int, val extra: Boolean, val gap: Double, val missing: Boolean,
                   val hash: String, val ms: Long)
    val out = mutableListOf<Hit>()
    for (row in info) {
        val hash = (row["hash"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() } ?: continue
        val dur = (row["duration"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        var name = (row["songname"] as? JsonPrimitive)?.content ?: ""
        var singer = (row["singername"] as? JsonPrimitive)?.content ?: ""
        if (name.isEmpty()) {
            // The search puts the title nowhere else but "artist - title".
            val said = ((row["filename"] as? JsonPrimitive)?.content ?: "").split(" - ", limit = 2)
            name = said.last()
            if (singer.isEmpty() && said.size > 1) singer = said[0]
        }
        val (lead, anyOf0) = sameArtist(singer, artist)
        val anyOf = anyOf0 || billedApart(name, title, dur, want, singer, artist)
        if (!(sameSong(name, title) && near(dur, want) && anyOf)) continue
        val (extra, missing) = guestHalves(name, singer, title, artist)
        out.add(Hit(if (lead) 0 else 1, extra, if (want > 0) Math.abs(dur - want) else 0.0, missing,
                    hash, (dur * 1000).toLong()))
    }
    out.sortWith(compareBy<Hit>({ it.lead }, { it.extra }, { it.gap }, { it.missing }, { it.hash }, { it.ms }))
    return out.map { it.hash to it.ms }
}

fun fromKugou(meta: Track, http: Http): JsonObject? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return null
    val want = meta.length

    for ((hash, ms) in kugouHits(title, artist, want, http).take(3)) {
        val got = http.json("$KUGOU_KRCS?ver=1&man=yes&client=mobi&hash=$hash" +
            "&duration=$ms&keyword=${esc(title)}")
        val cands = (got?.get("candidates") as? JsonArray)?.filterIsInstance<JsonObject>()
            ?: emptyList()
        for (cand in cands.take(2)) {
            val id = (cand["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() } ?: continue
            val dur = (cand["duration"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            val song = (cand["song"] as? JsonPrimitive)?.content ?: ""
            if (!(near(dur / 1000.0, ms / 1000.0, KRC_SLACK) && sameCut(song, title))) continue

            val key = (cand["accesskey"] as? JsonPrimitive)?.content ?: ""
            val down = http.json("$KUGOU_DOWN?ver=1&client=pc&id=${esc(id)}" +
                "&accesskey=${esc(key)}&fmt=krc&charset=utf8") ?: continue
            val text = krc((down["content"] as? JsonPrimitive)?.content) ?: continue
            if (KRC_MACHINE.containsMatchIn(text)) continue     // Kugou's own AI transcription

            val (items0, wrote) = krcItems(text)
            val items = furniture(krcHead(items0, title, artist), title, artist)
            if (items.isEmpty() || instrumental(items)) continue

            return buildJsonObject {
                put("Type", "Syllable")
                put("Content", JsonArray(items))
                put("HasTransliterations", false)
                if (wrote.isNotEmpty()) put("SongWriters", JsonArray(wrote.map { JsonPrimitive(it) }))
            }
        }
    }
    return null
}
