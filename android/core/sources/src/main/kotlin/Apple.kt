package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.parseTtml
import java.net.URI
import java.util.Base64
import java.util.concurrent.FutureTask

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
    APPLE_NAMES.split(who ?: "").map { it.trim() }.filterNot { noWriter(it) }

/**
 * One catalogue request, or null.
 *
 * [store] names a storefront other than the default one. The catalogue is the
 * same catalogue either way -- the same recordings under the same ISRCs -- but
 * each storefront writes the names in its own language, which is the whole
 * reason for asking a second one. See [NATIVE_STORE].
 *
 * A key Apple does not take is no fault: it goes to [refused]. Anything else but an answer is one.
 */
internal fun Http.amp(token: String, path: String, store: String = "", refused: (() -> Unit)? = null): JsonObject? {
    if (token.isEmpty()) return null
    val where = if (store.isEmpty()) APPLE_AMP else "$APPLE_CATALOG/$store"
    val r = fetch("$where/$path", mapOf(
        "Authorization" to "Bearer $token",
        "Origin" to "https://music.apple.com",
        "Referer" to "https://music.apple.com/",
        "User-Agent" to APPLE_UA,
    )) ?: return null
    if (r.status == 401 || r.status == 403) { refused?.invoke(); return null }
    if (r.status != 200) { if (r.status !in MISSED) blame("HTTP ${r.status}"); return null }
    return runCatching { Json.parseToJsonElement(r.body!!.decodeToString()) as? JsonObject }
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
/** Until when no key is read again, one having failed to be (ms). */
@Volatile private var tokenRest = 0L
/** After a page that would not come, and after a script of megabytes that gave no key. */
private const val TOKEN_REST_MS = 60_000L
private const val TOKEN_REST_LONG_MS = 10 * 60_000L
private val tokenLock = Any()

/** For the tests: a key may be read again at once. */
internal fun appleTokenRested() { tokenRest = 0L }

/**
 * The key held, while it lasts; a new one is read only where there is none, or where Apple refused
 * the one held ([stale]). Any other failure used to read a new one too, megabytes each time, and a
 * failed read then put a key that was still good out of use for ten minutes.
 */
internal fun appleToken(http: Http, store: Store, stale: String = ""): String = synchronized(tokenLock) {
    val held = runCatching { store.read(TOKEN_KEY)?.let { Json.parseToJsonElement(it).jsonObject } }.getOrNull()
    if (held != null && held.textOf("token").isNotEmpty() && held.textOf("token") != stale &&
        held.numOf("exp") > System.currentTimeMillis() / 1000.0 + 3600) return held.textOf("token")
    if (System.currentTimeMillis() < tokenRest) {
        http.blame("no key for Apple's catalogue")
        return ""
    }
    readToken(http, store)
}

private fun readToken(http: Http, store: Store): String {
    /** A walk that was dropped proves nothing: the next one may read at once. */
    fun none(rest: Long): String {
        if (http.wanted) {
            tokenRest = System.currentTimeMillis() + rest
            http.blame("no key for Apple's catalogue")
        }
        return ""
    }
    val html = http.get("https://music.apple.com/us/browse", "text/html",
        mapOf("User-Agent" to APPLE_UA, PATIENT to "1"))?.decodeToString() ?: return none(TOKEN_REST_MS)

    for (js in APPLE_ASSET.findAll(html).map { it.value }.distinct().take(3)) {
        if (!http.wanted) return ""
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
            tokenRest = 0L
            return tok
        }
    }
    return none(TOKEN_REST_LONG_MS)
}

/** One catalogue request under the key held, and once more under a new one where Apple refused that. Null: not answered. */
fun appleAsk(http: Http, store: Store, path: String, where: String = ""): JsonObject? {
    val tok = appleToken(http, store)
    var refused = false
    val got = http.amp(tok, path, where) { refused = true }
    if (!refused) return got
    // Refused under a new key as well is a failure, and said.
    return http.amp(appleToken(http, store, stale = tok), path, where) { http.blame("Apple refused the key") }
}

/** One storefront's answer to one search, as its rows' attributes; null where it could not be asked. */
internal fun appleRows(http: Http, store: Store, term: String, where: String, limit: Int = 10): List<JsonObject>? {
    val q = qs("term" to term, "types" to "songs", "limit" to limit, "extend" to "isrc") + "&include[songs]=artists,albums"
    val got = appleAsk(http, store, "search?$q", where) ?: return null
    val rows = (((got["results"] as? JsonObject)?.get("songs") as? JsonObject)
        ?.get("data") as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
    return rows.mapNotNull { row ->
        val at = row["attributes"] as? JsonObject ?: return@mapNotNull null
        // The album row: a song's own releaseDate is the recording's, the same on every compilation.
        val album = ((((row["relationships"] as? JsonObject)?.get("albums") as? JsonObject)?.get("data") as? JsonArray)
            ?.firstOrNull() as? JsonObject)?.get("attributes") as? JsonObject ?: return@mapNotNull at
        JsonObject(at + mapOf("_compilation" to (album["isCompilation"] ?: JsonPrimitive(false)),
            "_album_date" to JsonPrimitive(album.textOf("releaseDate")), "_album_artist" to JsonPrimitive(album.textOf("artistName"))))
    }
}

internal fun appleSearch(http: Http, store: Store, term: String, where: String, limit: Int = 10): List<JsonObject> =
    appleRows(http, store, term, where, limit) ?: emptyList()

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

/** What Apple Music knows about a track: its ISRCs, its writers, and the ISRCs of another guest's cut of it. */
internal data class AppleSong(val isrcs: List<String> = emptyList(), val writers: List<String> = emptyList(),
                              val others: List<String> = emptyList(),
                              /** Apple could not be asked. */
                              val unasked: Boolean = false)

/** Catalogue answers of this walk's songs: both of [fromBini]'s doors ask, and the writers after them. */
private val songs = object : LinkedHashMap<String, FutureTask<AppleSong>>() {
    override fun removeEldestEntry(e: Map.Entry<String, FutureTask<AppleSong>>) = size > 8
}

/** [askApple], asked once for a song however many callers want it at the same time. */
internal fun appleSong(meta: Track, http: Http, store: Store): AppleSong {
    val key = "${System.identityHashCode(http)}|${norm(meta.title)}|${norm(meta.artist)}|${Math.round(meta.length)}"
    val made = FutureTask { askApple(meta, http, store) }
    val task = synchronized(songs) { songs[key] ?: made.also { songs[key] = it } }
    if (task === made) made.run()
    val got = try { task.get() } catch (e: java.util.concurrent.ExecutionException) { null }
    // Nothing found may be a search that failed: the next song's walk asks again.
    if (got == null || got.isrcs.isEmpty()) synchronized(songs) { if (songs[key] === task) songs.remove(key) }
    // Filed against whoever asked first; the others that shared the ask were let down as well.
    if (task !== made && got?.unasked == true) http.blame("Apple Music could not be asked")
    return got ?: AppleSong()
}

private fun askApple(meta: Track, http: Http, store: Store): AppleSong {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty()) return AppleSong()

    val term = "$artist $title".trim()
    val first = appleRows(http, store, term, "")
    val reads = mutableListOf(first ?: emptyList())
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
    return AppleSong(isrcs.ifEmpty { guested }, writers, if (isrcs.isNotEmpty()) guested else emptyList(),
                     unasked = first == null)
}

/** Where a recording was first issued, from its ISRC, to the storefront that writes its names there: `ISRC_HOME`. */
private val ISRC_HOME = mapOf("JP" to "jp", "KR" to "kr", "TW" to "tw", "HK" to "hk")

/**
 * The song's names as its home storefront writes them, where the player gave them translated or
 * romanised ("New Genesis" for 新時代) -- the desktop's `native_names`. Null where it has none.
 */
fun nativeNames(meta: Track, http: Http, store: Store = NoStore): Spelling? {
    val title = meta.title.trim(); val artist = meta.artist.trim()
    if (title.isEmpty() || nativeStores(title, artist).isNotEmpty()) return null
    for (code in appleSong(meta, http, store).isrcs.take(2)) {
        val where = ISRC_HOME[code.take(2)] ?: continue
        val got = appleAsk(http, store, "songs?filter[isrc]=" + java.net.URLEncoder.encode(code, "UTF-8"), where)
        val at = (got?.get("data") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.get("attributes") as? JsonObject }
            .filter { it.textOf("name").isNotEmpty() && near(it.numOf("durationInMillis") / 1000.0, meta.length) }
            .minByOrNull { Math.abs(it.numOf("durationInMillis") / 1000.0 - meta.length) } ?: continue
        val named = Spelling(at.textOf("artistName").ifEmpty { artist }, at.textOf("name"))
        if (norm(named.track) != norm(title) || norm(named.artist) != norm(artist)) return named
    }
    return null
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
 * than any string comparison. Gives (TTML URL, timing_type).
 */
internal fun biniPick(rows: List<JsonObject>, title: String, want: Double,
                      checked: Boolean): Pair<String, String> {
    var best: Pair<Pair<Int, Double>, Pair<String, String>>? = null
    for (row in rows) {
        val url = row.textOf("lyricsUrl")
        if (url.isEmpty()) continue
        if (checked && !(sameSong(row.textOf("track_name"), title) &&
                near(row.numOf("duration"), want))) continue
        val score = (if (row.textOf("timing_type").lowercase() == "word") 1 else 0) to
            (if (want > 0) -Math.abs(row.numOf("duration") - want) else 0.0)
        if (best == null || score.first > best!!.first.first ||
            (score.first == best!!.first.first && score.second > best!!.first.second)
        ) best = score to (url to row.textOf("timing_type").lowercase())
    }
    return best?.second ?: ("" to "")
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
                        else appleSong(meta, http, store).isrcs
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
            else {
                // No album: an edition's name ("Long Way Down (Deluxe)") misses Apple's
                // "Long Way Down" outright. Rows are checked by title and length.
                val rows = http.biniRows(qs("track" to title, "artist" to artist,
                    "duration" to (if (want > 0) pyRound(want) else null)))
                // Rows carry no byline: Apple's codes for another guest's cut are dropped (Enemy with JID).
                val others = appleSong(meta, http, store).others
                rows.filter { it.textOf("isrc").uppercase() !in others }
            }
        },
    ), walk)
    val byIsrc = doors[0] ?: emptyList()
    val byName = doors[1] ?: emptyList()

    for ((which, rows) in listOf("isrc" to byIsrc, "named" to byName)) {
        val (url, said) = biniPick(rows, title, want, checked = which == "named")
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
            val doc = parseTtml(raw.decodeToString()) ?: continue
            // The row keeps Apple's own level; word timing beyond it is
            // lrc.red's model, which is that source's, not Apple's.
            if (said != "word" && quality(doc) == "syllable") break
            return doc
        }
    }
    return null
}

/** Apple Music's songwriter credit, one name each -- `apple_writers`. */
fun appleWriters(meta: Track, http: Http, store: Store = NoStore): List<String> =
    runCatching { appleSong(meta, http, store).writers }.getOrDefault(emptyList())

/** A catalogue's card for a track: its cover, album and whether it is marked explicit. */
data class Card(val album: String = "", val art: String = "", val explicit: Boolean? = null, val from: String = "",
                /** The catalogue's own names for the song, where it gave them. */
                val title: String = "", val artist: String = "", val length: Double = 0.0)

/** Apple Music's card for this track, or null -- `apple_card`: with the song's own album, not a compilation's ([songHome]). */
fun appleCard(meta: Track, http: Http, store: Store = NoStore): Card? {
    val home = runCatching { songHome(meta, http, store) }.getOrNull() ?: return null
    val hit = home.row?.takeIf { near(it.numOf("durationInMillis") / 1000.0, meta.length) } ?: return null
    val rating = hit.textOf("contentRating")
    return Card(home.album.ifEmpty { hit.textOf("albumName") }, home.art.ifEmpty { appleArt(hit["artwork"] as? JsonObject) },
                if (rating.isEmpty()) null else rating == "explicit", "Apple Music",
                hit.textOf("name"), hit.textOf("artistName"), hit.numOf("durationInMillis") / 1000.0)
}
