package lyrics.sources

import kotlinx.serialization.json.*
import java.net.URLEncoder

/**
 * Who wrote, produced, played on and engineered a song, and what else a
 * person wrote -- the desktop's `credits.py` (after Roon's and Tidal's
 * credits). Apple Music's catalogue first, which names each role; MusicBrainz
 * where Apple has nothing; the lyric file's own writers until either answers.
 */

/** One name on a song, with what they did there; [mbid] where MusicBrainz knows them. */
data class Credit(val name: String, val role: String = "", val mbid: String = "")

/** A song's credits in their groups ("Written by", "Produced by", ...), and where they came from. */
data class SongCredits(val groups: List<Pair<String, List<Credit>>>, val from: String) {
    /** Without the placeholders for nobody ("UNKNOWN WRITER"), which answers kept before had; null where nobody else is credited. */
    fun named(): SongCredits? =
        copy(groups = groups.map { (label, people) -> label to people.filterNot { noWriter(it.name) } }.filter { it.second.isNotEmpty() })
            .takeIf { it.groups.isNotEmpty() }
}

/** A person's songs, most recorded first: each with its other writers, and who likely performs it. */
data class Songwriter(val name: String, val mbid: String, val songs: List<Written>)
data class Written(val title: String, val with: List<String>, val by: String, val recordings: Int)

private val GROUPS = listOf(
    "Written by" to setOf("writer", "composer", "lyricist"),
    "Produced by" to setOf("producer"),
    "Mixed and engineered by" to setOf("mix", "engineer", "recording", "mastering"))
private val APPLE_KINDS = mapOf("composer-and-lyrics" to "Written by", "performer" to "Performed by")
private val APPLE_ORDER = listOf("Written by", "Produced by", "Performed by", "Mixed and engineered by")
private const val SCORE = 90            // MusicBrainz's own match score a search hit needs
private const val LENGTH_SLACK = 4.0    // seconds a recording may differ from the song and still be it
private const val TRIES = 2             // recordings looked up for one song: a video upload often has none
private const val WORKS = 100           // a person's works asked for

private const val MB = "https://musicbrainz.org/ws/2"
private const val MB_UA = "MildLyrics/1.2 (https://github.com/gcoolL/mild-lyrics)"
private val mbLock = Any()
@Volatile private var mbLast = 0L

/** One MusicBrainz request, never more than one a second (its rate limit). */
private fun Http.mb(path: String): JsonObject? = synchronized(mbLock) {
    val wait = 1050 - (System.currentTimeMillis() - mbLast)
    if (wait > 0) Thread.sleep(wait)
    try {
        get("$MB/$path", "application/json", mapOf("User-Agent" to MB_UA))
            ?.let { Json.parseToJsonElement(it.decodeToString()) as? JsonObject }
    } finally {
        mbLast = System.currentTimeMillis()
    }
}

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
private fun quoted(s: String) = s.replace("\\", " ").replace("\"", " ").trim()
private fun JsonObject.arr(k: String) = (this[k] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
private fun JsonObject.obj(k: String) = this[k] as? JsonObject
private fun squash(s: String) = s.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

/** The writers a lyric file names (Apple's TTML carries `SongWriters`), as credits without ids. */
fun creditsFromDoc(doc: JsonObject?): SongCredits? {
    val names = mutableListOf<String>()
    for (w in writersOf(doc)) {
        val n = squash(w)
        if (names.none { it.equals(n, ignoreCase = true) }) names.add(n)
    }
    if (names.isEmpty()) return null
    return SongCredits(listOf("Written by" to names.map { Credit(it) }), "the lyrics")
}

/** Groups out of a MusicBrainz recording looked up with its work and artist relations. */
internal fun mbParse(rec: JsonObject): List<Pair<String, List<Credit>>> {
    val found = GROUPS.associate { it.first to mutableListOf<Credit>() }
    fun add(kind: String, a: JsonObject) {
        val name = a.textOf("name"); val id = a.textOf("id")
        if (name.isEmpty() || id.isEmpty()) return
        for ((label, kinds) in GROUPS) if (kind in kinds && found.getValue(label).none { it.mbid == id })
            found.getValue(label).add(Credit(name, "", id))
    }
    for (rel in rec.arr("relations")) {
        rel.obj("artist")?.let { add(rel.textOf("type"), it) }
        for (wr in rel.obj("work")?.arr("relations").orEmpty()) wr.obj("artist")?.let { add(wr.textOf("type"), it) }
    }
    return GROUPS.mapNotNull { (label, _) -> found.getValue(label).takeIf { it.isNotEmpty() }?.let { label to it.toList() } }
}

/** Recording ids worth looking up, likeliest to carry credits first: the ISRC's own, then by length; never a video. */
internal fun mbOrder(recs: List<JsonObject>, isrc: String, length: Double): List<String> {
    val code = isrc.uppercase()
    return recs.withIndex().mapNotNull { (n, r) ->
        if (r.numOf("score") < SCORE || (r["video"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
        val secs = r.numOf("length") / 1000.0
        val isrcs = (r["isrcs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        if (length > 0 && secs > 0 && Math.abs(secs - length) > LENGTH_SLACK && code !in isrcs) return@mapNotNull null
        Triple(if (code.isNotEmpty() && code in isrcs) 0 else 1, if (length > 0 && secs > 0) 0 else 1, n) to r.textOf("id")
    }.sortedWith(compareBy({ it.first.first }, { it.first.second }, { it.first.third })).map { it.second }
}

/** A song's credits from MusicBrainz, or null when it knows none. */
fun mbCredits(meta: Track, http: Http, isrc: String = ""): SongCredits? {
    var recs = emptyList<JsonObject>()
    if (isrc.isNotEmpty()) recs = http.mb("recording?query=${enc("isrc:" + quoted(isrc))}&limit=5&fmt=json")?.arr("recordings").orEmpty()
    if (recs.isEmpty() && meta.title.isNotBlank()) {
        val q = "recording:\"${quoted(meta.title)}\"" + if (meta.artist.isNotBlank()) " AND artist:\"${quoted(meta.artist)}\"" else ""
        recs = http.mb("recording?query=${enc(q)}&limit=8&fmt=json")?.arr("recordings").orEmpty()
    }
    var best: SongCredits? = null
    for (rid in mbOrder(recs, isrc, meta.length).take(TRIES)) {
        val groups = http.mb("recording/$rid?inc=artist-rels+work-rels+work-level-rels&fmt=json")?.let { mbParse(it) }.orEmpty()
        if (groups.isNotEmpty() && (best == null || groups.size > best.groups.size)) best = SongCredits(groups, "MusicBrainz")
        if (best != null && best.groups.size >= 2) break
    }
    return best
}

/** Groups out of Apple's `songs/{id}/credits` answer: each person with their roles. */
internal fun appleParse(got: JsonObject?): List<Pair<String, List<Credit>>> {
    val found = APPLE_ORDER.associateWith { mutableListOf<Credit>() }
    for (cat in got?.arr("data").orEmpty()) {
        val kind = cat.obj("attributes")?.textOf("kind").orEmpty()
        for (a in cat.obj("relationships")?.obj("credit-artists")?.arr("data").orEmpty()) {
            val at = a.obj("attributes") ?: continue
            val name = squash(at.textOf("name"))
            val roles = (at["roleNames"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.filter { it.isNotEmpty() }.orEmpty()
            if (noWriter(name)) continue
            val label = APPLE_KINDS[kind] ?: if (kind == "production-and-engineering")
                (if (roles.any { "producer" in it.lowercase() }) "Produced by" else "Mixed and engineered by") else continue
            if (found.getValue(label).none { it.name.equals(name, ignoreCase = true) })
                found.getValue(label).add(Credit(name, roles.take(3).joinToString(", ")))
        }
    }
    return APPLE_ORDER.mapNotNull { l -> found.getValue(l).takeIf { it.isNotEmpty() }?.let { l to it.toList() } }
}

/**
 * A song's credits from Apple Music's catalogue, or null: the song by its
 * ISRC, else by a search; either way by this artist and near this length --
 * Apple files covers under some ISRCs.
 */
fun appleCredits(meta: Track, http: Http, store: Store = NoStore, isrc: String = ""): SongCredits? {
    fun ours(at: JsonObject) = sameArtist(at.textOf("artistName"), meta.artist).second &&
        near(at.numOf("durationInMillis") / 1000.0, meta.length)
    var ids = emptyList<String>()
    if (isrc.isNotEmpty())
        ids = appleAsk(http, store, "songs?filter[isrc]=${enc(isrc.uppercase())}")?.arr("data").orEmpty()
            .filter { r -> r.obj("attributes")?.let { ours(it) } == true }.map { it.textOf("id") }.filter { it.isNotEmpty() }
    if (ids.isEmpty() && meta.title.isNotBlank())
        ids = appleSearch(http, store, "${meta.artist} ${meta.title}".trim(), "")
            .filter { sameSong(it.textOf("name"), meta.title) && ours(it) }
            .map { it.obj("playParams")?.textOf("id").orEmpty() }.filter { id -> id.isNotEmpty() && id.all { it.isDigit() } }
    for (sid in ids.take(1)) {
        val groups = appleParse(appleAsk(http, store, "songs/$sid/credits?l=en-US"))
        if (groups.isNotEmpty()) return SongCredits(groups, "Apple Music")
    }
    return null
}

/** Apple Music's credits (roles named, producers there far more often), else MusicBrainz's. */
fun bestCredits(meta: Track, http: Http, store: Store = NoStore, isrc: String = ""): SongCredits? =
    runCatching { appleCredits(meta, http, store, isrc) }.getOrNull() ?: mbCredits(meta, http, isrc)

/**
 * The songs a person wrote, most recorded first (the ones people know). A
 * name without an id is looked up first and needs an exact match. A work
 * lists its writers, not who performs it, so each song is played by name as
 * its first other writer -- usually the performer.
 */
fun personWorks(name: String, mbid: String, http: Http): Songwriter? {
    var id = mbid
    var called = name
    if (id.isEmpty()) {
        val hit = http.mb("artist?query=${enc("\"" + quoted(name) + "\"")}&limit=3&fmt=json")?.arr("artists").orEmpty()
            .firstOrNull { it.numOf("score") >= 95 && it.textOf("name").equals(name, ignoreCase = true) } ?: return null
        id = hit.textOf("id"); called = hit.textOf("name").ifEmpty { name }
    }
    val works = http.mb("work?query=arid:$id&limit=$WORKS&fmt=json")?.arr("works").orEmpty()
    val seen = HashSet<String>()
    val songs = works.mapNotNull { w ->
        val title = squash(w.textOf("title"))
        if (title.isEmpty() || !seen.add(title.lowercase())) return@mapNotNull null
        val others = mutableListOf<String>()
        var recs = 0
        for (rel in w.arr("relations")) {
            rel.obj("artist")?.let { a -> val n = a.textOf("name"); if (n.isNotEmpty() && a.textOf("id") != id && n !in others) others.add(n) }
            if (rel.containsKey("recording")) recs++
        }
        Written(title, others, others.firstOrNull() ?: called, recs)
    }.sortedByDescending { it.recordings }
    return Songwriter(called, id, songs)
}
