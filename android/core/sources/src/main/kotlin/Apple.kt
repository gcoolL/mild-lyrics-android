package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.parseTtml
import java.net.URI
import java.util.Base64

/**
 * BiniLyrics -- Apple Music's TTML, reached by a different key.
 *
 * Ported from `from_bini` and `apple_song` in `aligner/lyric_sources.py`. The
 * words are the same ones Apple Music hands over, so this is not a new
 * catalogue; it is a door on that one. What makes it the good door is what it
 * is indexed by: every other source here is found by a Spotify id or by the
 * words in a title, and this one is found by **ISRC**, which names the
 * recording rather than the song.
 */

const val BINI_BASE = "https://lyrics-api.binimum.org"
const val BINI_STORE = "https://lyrics-storage.binimum.org"
private val BINI_HOSTS = listOf("binimum.org", "lrc.red")
private val ISRC_RE = Regex("^[A-Z]{2}[A-Z0-9]{3}\\d{7}$")
const val APPLE_AMP = "https://amp-api.music.apple.com/v1/catalog/us"
private const val APPLE_CATALOG = "https://amp-api.music.apple.com/v1/catalog"

/**
 * Kana, Hangul and Han, and the storefront that writes each one natively.
 *
 * The US storefront romanises: it answers "Idol" for YOASOBI's アイドル,
 * "Usseewa" for Ado's うっせぇわ, "Show" for 唱. A player says what its own
 * catalogue says, which for this repertoire is the native title -- so the
 * search matched nothing, no ISRC came back, and BiniLyrics (which files by
 * ISRC) was never asked. Measured over eight Japanese-titled tracks, six of
 * them got no ISRC at all from `us` alone, and all eight do now.
 *
 * Han on its own does not say which language it is, so it asks both.
 */
private val NATIVE_STORE: List<Pair<Regex, List<String>>> = listOf(
    Regex("[\u3040-\u30ff]") to listOf("jp"),
    Regex("[\uac00-\ud7af]") to listOf("kr"),
    Regex("[\u4e00-\u9fff]") to listOf("jp", "tw"),
)

/** The storefronts that write these names the way the player does. */
internal fun nativeStores(vararg texts: String): List<String> {
    val said = texts.joinToString(" ")
    for ((script, stores) in NATIVE_STORE)
        if (script.containsMatchIn(said)) return stores
    return emptyList()
}

private const val APPLE_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

private const val TOKEN_KEY = "apple-token.json"

private val APPLE_JWT = Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
private val APPLE_ASSET = Regex("/assets/index[^\"']*?\\.js")
private val APPLE_NAMES = Regex("\\s*(?:,|&| and )\\s*")

fun appleNames(who: String?): List<String> =
    APPLE_NAMES.split(who ?: "").map { it.trim() }.filter { it.isNotEmpty() }

/**
 * One catalogue request, or null.
 *
 * [store] names a storefront other than the default one. The catalogue is the
 * same catalogue either way -- the same recordings under the same ISRCs -- but
 * each storefront writes the names in its own language, which is the whole
 * reason for asking a second one. See [NATIVE_STORE].
 */
internal fun Http.amp(token: String, path: String, store: String = ""): JsonObject? {
    if (token.isEmpty()) return null
    val where = if (store.isEmpty()) APPLE_AMP else "$APPLE_CATALOG/$store"
    val blob = get("$where/$path", "application/json", mapOf(
        "Authorization" to "Bearer $token",
        "Origin" to "https://music.apple.com",
        "Referer" to "https://music.apple.com/",
        "User-Agent" to APPLE_UA,
    )) ?: return null
    return runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }
        .getOrNull()
}

/**
 * The music.apple.com web player's catalogue key, kept until it expires.
 *
 * Apple's catalogue API needs a developer token and the web player carries one
 * in its own JavaScript bundle -- the same one handed to every visitor. The
 * bundle holds more than one JWT and only one of them is the catalogue key, so
 * they are tried in turn rather than guessed at by shape.
 *
 * **This is the expensive call in the whole chain.** The bundle is megabytes,
 * for a lookup of one field, which is why the answer is kept with the expiry
 * Apple stamped into it. On a phone it belongs behind a wifi check.
 */
/** When the last token fetch failed; a failed fetch is not tried again for a while. */
@Volatile private var tokenFailedAt = 0L
private const val TOKEN_RETRY_MS = 10 * 60_000L
private val tokenLock = Any()

internal fun appleToken(http: Http, store: Store, force: Boolean = false): String = synchronized(tokenLock) {
    appleTokenLocked(http, store, force)
}

private fun appleTokenLocked(http: Http, store: Store, force: Boolean): String {
    // One page and a script bundle of several megabytes: on a phone that
    // fails often, and a failure repeated per storefront per walk was six
    // bundle downloads in a row. So a failure is remembered.
    if (System.currentTimeMillis() - tokenFailedAt < TOKEN_RETRY_MS) return ""
    if (!force) {
        runCatching {
            val got = store.read(TOKEN_KEY)?.let { Json.parseToJsonElement(it).jsonObject }
            if (got != null && got.numOf("exp") > System.currentTimeMillis() / 1000.0 + 3600) {
                return got.textOf("token")
            }
        }
    }
    val html = http.get("https://music.apple.com/us/browse", "text/html",
        mapOf("User-Agent" to APPLE_UA, PATIENT to "1"))?.decodeToString()
        ?: run { tokenFailedAt = System.currentTimeMillis(); return "" }

    for (js in APPLE_ASSET.findAll(html).map { it.value }.distinct().take(3)) {
        val src = http.get("https://music.apple.com$js", "text/javascript",
            mapOf("User-Agent" to APPLE_UA, PATIENT to "1"))?.decodeToString() ?: continue
        for (tok in APPLE_JWT.findAll(src).map { it.value }.distinct().sortedBy { it.length }) {
            if (http.amp(tok, "search?term=test&types=songs&limit=1") == null) continue
            var exp = System.currentTimeMillis() / 1000.0 + 86400
            runCatching {
                val body = tok.split(".")[1]
                val pad = body + "=".repeat((4 - body.length % 4) % 4)
                val claims = Json.parseToJsonElement(
                    Base64.getUrlDecoder().decode(pad).decodeToString()).jsonObject
                claims.numOf("exp").takeIf { it > 0 }?.let { exp = it }
            }
            runCatching {
                store.write(TOKEN_KEY, buildJsonObject {
                    put("token", tok); put("exp", exp)
                }.toString())
            }
            tokenFailedAt = 0L
            return tok
        }
    }
    tokenFailedAt = System.currentTimeMillis()
    return ""
}

/** One storefront's answer to one search, as its rows' attributes. */
internal fun appleSearch(http: Http, store: Store, term: String,
                        where: String): List<JsonObject> {
    val q = qs("term" to term, "types" to "songs", "limit" to 10, "extend" to "isrc")
    val tok = appleToken(http, store)
    if (tok.isEmpty()) return emptyList()
    var got = http.amp(tok, "search?$q", where)
    // A stored token Apple no longer takes is fetched afresh ONCE; a token
    // that was just fetched and still refused is not fetched a second time.
    if (got == null && tokenFailedAt == 0L) {
        val fresh = appleToken(http, store, force = true)
        if (fresh.isNotEmpty() && fresh != tok) got = http.amp(fresh, "search?$q", where)
    }
    val rows = (((got?.get("results") as? JsonObject)?.get("songs") as? JsonObject)
        ?.get("data") as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
    return rows.mapNotNull { it["attributes"] as? JsonObject }
}

/**
 * Recordings both writings of the catalogue agree about, by ISRC.
 *
 * The last resort, and not a loose one. A player hands over a native title
 * with a romanised artist -- "感電" by "Kenshi Yonezu" -- and neither
 * storefront writes both of those: `us` has it romanised throughout, `jp` has
 * "感電" by "米津玄師". Asked of either alone the song is missed, and asked of
 * either alone with one half of the test dropped it is worse than missed:
 * every Kenshi Yonezu track of about the right length matches on the artist,
 * and the first of them is a different song.
 *
 * A recording named by one storefront and billed by the other is checked on
 * the title, the artist AND the duration, same as anything here -- the three
 * answers are simply spread across two writings of the same entry, and the
 * ISRC is what staples them back together.
 */
private fun confirmed(named: Map<String, JsonObject>, billed: Map<String, JsonObject>,
                      want: Double): List<Triple<Pair<Int, Double>, JsonObject, Int>> {
    fun gap(at: JsonObject): Double {
        val secs = at.numOf("durationInMillis") / 1000.0
        return if (want > 0 && secs > 0) Math.abs(secs - want) else NEAR
    }
    return named.filterKeys { it in billed }.values
        .sortedBy { gap(it) }
        .mapIndexed { n, at -> Triple(0 to gap(at), at, n) }
}

/** What Apple Music knows about this track: its ISRCs and its writers. */
internal fun appleSong(meta: Track, http: Http, store: Store): Pair<List<String>, List<String>> {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return emptyList<String>() to emptyList()

    val term = "$artist $title".trim()
    val reads = mutableListOf(appleSearch(http, store, term, ""))
    for (where in nativeStores(title, artist)) {
        val rows = appleSearch(http, store, term, where)
        if (rows.isNotEmpty()) reads.add(rows)
    }

    val want = meta.length
    var hits = mutableListOf<Triple<Pair<Int, Double>, JsonObject, Int>>()
    val named = linkedMapOf<String, JsonObject>()
    val billed = linkedMapOf<String, JsonObject>()
    for ((which, rows) in reads.withIndex()) {
        for ((rank, at) in rows.withIndex()) {
            val secs = at.numOf("durationInMillis") / 1000.0
            val code = at.textOf("isrc").trim().uppercase()
            val said = sameSong(at.textOf("name"), title)
            val (lead, anyone) = sameArtist(at.textOf("artistName"), artist)
            // Each half of the name, remembered against the recording it
            // names, so a storefront that writes only one of them the player's
            // way still gets a vote. See [confirmed].
            if (code.isNotEmpty() && near(secs, want)) {
                if (said) named.putIfAbsent(code, at)
                if (anyone) billed.putIfAbsent(code, at)
            }
            if (!said || !anyone || !near(secs, want)) continue
            val gap = if (want > 0 && secs > 0) Math.abs(secs - want) else NEAR
            // The desktop's `_ranked` order: storefront, lead, a guest the row
            // credits that we do not; then length; then a guest it lacks.
            val (extra, missing) = guestHalves(at.textOf("name"), at.textOf("artistName"), title, artist)
            val key = (which * 2 + if (lead) 0 else 1) * 2 + (if (extra) 1 else 0)
            // A missing guest only breaks a tie in length: lengths are whole
            // milliseconds, so a nanosecond never reorders two different ones.
            hits.add(Triple(key to gap + (if (missing) 1e-9 else 0.0), at, rank))
        }
    }
    hits.sortWith(compareBy({ it.first.first }, { it.first.second }))
    if (hits.isEmpty()) hits = confirmed(named, billed, want).toMutableList()

    // More than one ISRC, because a song is issued more than once -- album cut,
    // single, remaster -- and they are all the same lyric with the same timing.
    // Another guest's cut goes last, used only where Apple has no other.
    val isrcs = mutableListOf<String>()
    val guested = mutableListOf<String>()
    var writers = emptyList<String>()
    for ((_, at, _) in hits) {
        val code = at.textOf("isrc").trim().uppercase()
        val odd = guestHalves(at.textOf("name"), at.textOf("artistName"), title, artist).let { it.first || it.second }
        if (code.isNotEmpty() && code !in isrcs && code !in guested) (if (odd) guested else isrcs).add(code)
        if (writers.isEmpty() && !odd) writers = appleNames(at.textOf("composerName"))
    }
    if (writers.isEmpty() && hits.isNotEmpty()) writers = appleNames(hits[0].second.textOf("composerName"))
    return isrcs.ifEmpty { guested } to writers
}

private fun Http.biniRows(q: String): List<JsonObject> {
    val blob = get("$BINI_BASE/?$q", "application/json") ?: return emptyList()
    val got = runCatching { Json.parseToJsonElement(blob.decodeToString()) as? JsonObject }
        .getOrNull() ?: return emptyList()
    return (got["results"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
}

/**
 * Which row to take.
 *
 * [checked] says the rows came back from a query that only matched on the words
 * in a name, so the title and the duration are looked at again here. Rows
 * fetched by ISRC are not checked: the ISRC IS the check, and a stricter one
 * than any string comparison.
 */
internal fun biniPick(rows: List<JsonObject>, title: String, want: Double,
                      checked: Boolean): String {
    var best: Pair<Pair<Int, Double>, String>? = null
    for (row in rows) {
        val url = row.textOf("lyricsUrl")
        if (url.isEmpty()) continue
        if (checked && !(sameSong(row.textOf("track_name"), title) &&
                near(row.numOf("duration"), want))) continue
        val score = (if (row.textOf("timing_type").lowercase() == "word") 1 else 0) to
            (if (want > 0) -Math.abs(row.numOf("duration") - want) else 0.0)
        if (best == null || score.first > best!!.first.first ||
            (score.first == best!!.first.first && score.second > best!!.first.second)
        ) best = score to url
    }
    return best?.second ?: ""
}

fun fromBini(meta: Track, http: Http, store: Store = NoStore, isrc: String = "",
             walk: Walk? = null): JsonObject? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    val want = meta.length
    if (isrc.isEmpty() && !(title.isNotEmpty() && (artist.isNotEmpty() || want > 0))) return null

    // Both doors are opened, and at once. The ISRC one cannot be the wrong
    // recording and the name one can, so where the ISRC lands a document that
    // is the one taken -- but the name query is one request against a database
    // and there is no sense making its answer wait behind a lookup it does not
    // need, still less behind two catalogue searches.
    val doors = parallel<List<JsonObject>>(listOf(
        {
            val codes = if (isrc.isNotEmpty()) listOf(isrc)
                        else appleSong(meta, http, store).first
            // Every pressing's rows, merged, until one of them is word-timed:
            // the codes are the same lyric issued more than once, and the
            // question between them is which is better TIMED -- the desktop's
            // "take the pressing that is timed".
            val found = mutableListOf<JsonObject>()
            for (code in codes.take(3)) {
                found += http.biniRows(qs("isrc" to code))
                if (found.any { it.textOf("timing_type").lowercase() == "word" }) break
            }
            found
        },
        {
            if (isrc.isNotEmpty() || title.isEmpty() || artist.isEmpty()) emptyList()
            else http.biniRows(qs("track" to title, "artist" to artist,
                "album" to meta.album,
                "duration" to (if (want > 0) pyRound(want) else null)))
        },
    ), walk)
    val byIsrc = doors[0] ?: emptyList()
    val byName = doors[1] ?: emptyList()

    for ((which, rows) in listOf("isrc" to byIsrc, "named" to byName)) {
        val url = biniPick(rows, title, want, checked = which == "named")
        if (url.isEmpty()) continue
        // Followed only while it stays on the host that named it: a document
        // is worth having, a redirect somewhere else is not.
        val host = runCatching { URI(url) }.getOrNull() ?: continue
        val name = host.host ?: ""
        if (host.scheme != "https" || BINI_HOSTS.none { name == it || name.endsWith(".$it") }) continue
        // The storage mirror first, by ISRC, and the link as given after it:
        // the mirror is what 1.0.6 of the desktop reads, and the lyric links
        // now live on more than one host.
        val code = host.path.substringAfterLast('/').removeSuffix(".ttml").uppercase()
        val urls = (if (ISRC_RE.matches(code)) listOf("$BINI_STORE/$code.ttml") else emptyList()) + url
        for (at in urls) {
            val raw = http.get(at, "application/xml") ?: continue
            parseTtml(raw.decodeToString())?.let { return it }
        }
    }
    return null
}

/** Apple Music's songwriter credit, one name each -- `apple_writers`. */
fun appleWriters(meta: Track, http: Http, store: Store = NoStore): List<String> =
    runCatching { appleSong(meta, http, store).second }.getOrDefault(emptyList())

/** A catalogue's card for a track: its cover, album and whether it is marked explicit. */
data class Card(val album: String = "", val art: String = "", val explicit: Boolean? = null, val from: String = "")

/** Apple Music's card for this track, or null -- `apple_card`. */
fun appleCard(meta: Track, http: Http, store: Store = NoStore): Card? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return null
    val rows = runCatching { appleSearch(http, store, "$artist $title".trim(), "") }.getOrDefault(emptyList())
    val hit = rows.firstOrNull { at ->
        sameSong(at.textOf("name"), title) && sameArtist(at.textOf("artistName"), artist).second &&
            near(at.numOf("durationInMillis") / 1000.0, meta.length)
    } ?: return null
    val art = ((hit["artwork"] as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull.orEmpty()
        .replace("{w}", "600").replace("{h}", "600")
    val rating = hit.textOf("contentRating")
    return Card(hit.textOf("albumName"), art, if (rating.isEmpty()) null else rating == "explicit", "Apple Music")
}
