package lyrics.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.clock.Reading
import lyrics.document.Doc
import lyrics.document.fromBody
import lyrics.sources.Answer
import lyrics.sources.DocCache
import lyrics.sources.FileStore
import lyrics.sources.Kept
import lyrics.sources.Source
import lyrics.sources.Found
import lyrics.sources.OkHttp
import lyrics.sources.Track
import lyrics.sources.Walk
import lyrics.sources.fetch
import lyrics.sources.shaped
import lyrics.sources.withBlends
import java.io.File

/**
 * Getting the words for whatever is playing.
 *
 * One fetch per track, kept until the track changes: the chain is nine sources
 * deep and asking it twice for the same song is nine requests nobody needed.
 */
/**
 * The quality the walk is content to stop at, as part of the question.
 *
 * One value today -- the walk always stops at syllable timing -- and in the
 * record because the desktop's is, and because the day it becomes a setting a
 * stored answer taken under a lower bar must not be read back under a higher.
 */
private const val BAR = 0

/** The longest a walk may take before it answers with what it has. */
private const val WALK_LIMIT_MS = 20_000L

/** Which settings key lets each source's lines be a blend's base -- `LS.BASE_KEY`. */
private val BASE_KEYS = mapOf(
    "apple" to "blend_base_apple", "lrclib" to "blend_base_lrclib",
    "genius" to "blend_base_genius")

/** What the settings call each blend the chain knows by its own name. */
private val BLEND_KEYS = mapOf(
    "blend" to "blend_qq", "kublend" to "blend_kugou",
    "neblend" to "blend_netease", "triblend" to "blend_ne_qq",
    "kutriblend" to "blend_ne_kugou", "kwblend" to "blend_kuwo", "kwtriblend" to "blend_ne_kuwo")

class Lyrics(context: Context) {
    private val appContext: Context = context.applicationContext

    /**
     * What the reader said a track really is, where its tags were wrong --
     * kept by track id, so "Track 03" is looked up as the song it is every
     * time it plays, not only the time it was corrected.
     */
    private val aliases = context.getSharedPreferences("mild-aliases", Context.MODE_PRIVATE)

    fun aliasOf(tid: String): Pair<String, String>? =
        aliases.getString(tid, null)?.split('\u0001')?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    /** Keep a correction for this track and forget the answer, so the next poll asks under it. */
    fun searchAs(tid: String, title: String, artist: String) {
        aliases.edit().putString(tid, "$title\u0001$artist").apply()
        forgetTrack(tid)
    }

    private val store = FileStore(File(context.cacheDir, "sources"))

    /**
     * The answers themselves, kept between runs.
     *
     * Not the same thing as [store], which holds the indexes and tokens a
     * provider needs to ASK. This holds what came back, so a song played
     * again -- tomorrow, or on a train with no signal at all -- has its words
     * without a single request. Files rather than a database, as on the
     * desktop: a few kilobytes a song and nothing to migrate.
     */
    private val kept = DocCache(File(context.filesDir, "lyrics"))

    /** Lyrics on this phone: the reader's edits and imports, asked before the network. */
    val local = Local(context)

    /** Whether the `local` source is switched on in the settings. */
    var localOn: () -> Boolean = { true }

    /** Whose syncs to refuse and prefer -- the settings' two people lists. */
    var people: lyrics.sources.Roster = lyrics.sources.OpenRoster

    /** Which sources to ask, in which order, and what quality stops the walk. */
    var order: List<Source> = lyrics.sources.DEFAULT_ORDER

    /**
     * Whether a blend may be built, by its settings key.
     *
     * The five toggles in the settings screen moved nothing before this: every
     * blend the donors allowed was built whatever the reader had said.
     */
    var blendOn: (String) -> Boolean = { true }

    /**
     * What has been asked about, and what came back.
     *
     * Keyed by track rather than kept as a single answer, so stepping back to
     * the previous song does not ask the whole chain again -- and, more to the
     * point, so a track can be told apart from the one that happens to be
     * playing now.
     */
    private val answers = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, Held>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Held>) = size > 24
        })

    /** Tracks being asked about right now, so two polls do not both ask. */
    private val asking = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** When a track that FAILED may be asked about again. */
    private val retryAt = java.util.Collections.synchronizedMap(mutableMapOf<String, Long>())

    data class Held(
        val tid: String,
        /** The document as it arrived, which is what the timeline is built of. */
        val body: kotlinx.serialization.json.JsonObject?,
        val doc: Doc?,
        val from: String,
        val quality: String,
        val tried: List<Answer>,
        val faults: Map<String, String>,
        /** Seconds the load took, and where it came from ("file", "kept", "walk"): the debug overlay's load row. */
        val took: Double = -1.0,
        val came: String = "",
        /** Moved onto a YouTube video's clock ([YtTime]): the answer as it came, which is what edits and saves take. */
        val unmoved: Held? = null,
    )

    /**
     * Throw away every answer, so the next poll asks again.
     *
     * For a setting that changes what the chain would say -- a Genius token
     * arriving, a source switched on. Without this the reader types a token
     * in, nothing happens, and the only way to see it work is to skip to
     * another song and back.
     */
    fun forget() {
        answers.clear()
        failures.clear()
        retryAt.clear()
        tries.clear()
    }

    /**
     * Whether this track is known to have words with a clock on them.
     *
     * For the radio's lyric bonus. It answers from what has already been
     * asked, and says no about everything else -- there is no per-track
     * document cache on disk yet, so a track that has never been played is
     * not KNOWN to have lyrics even when it does. The bonus therefore leans
     * toward songs the listener has already had the words for, which is a
     * weaker claim than the plan's but a true one.
     */
    fun timed(tid: String): Boolean =
        answers[tid]?.quality?.let { it == "syllable" || it == "line" } == true

    /** One held answer, with the document shaped the way it is drawn. */
    private fun held(tid: String, body: kotlinx.serialization.json.JsonObject?,
                     from: String, quality: String, tried: List<Answer>,
                     faults: Map<String, String>, fold: Boolean): Held {
        // The document as it is DRAWN, not as it arrived: the holes closed,
        // the marks quieted, the ad-libs put back, and no line left running
        // over the one after it.
        var shapedBody = body?.let { runCatching { shaped(it, fold) }.getOrNull() ?: it }
        // After the shaping, not before: the unmasking reads words out of the
        // syllables, and until the unlump has run one can hold two of them.
        // The donors are what the walk already has -- no request is made.
        if (uncensorOn() && shapedBody != null) {
            // LRCLIB, then Genius, as the desktop since it dropped Musixmatch.
            val donors = listOf(Source.LRCLIB, Source.GENIUS).mapNotNull { src ->
                tried.firstOrNull { it.source == src }?.doc
            }
            if (donors.isNotEmpty()) shapedBody = runCatching {
                lyrics.sources.uncensor(shapedBody, donors, lastTitle, lastAlbum).first
            }.getOrNull() ?: shapedBody
        }
        return Held(
            tid = tid,
            body = shapedBody,
            doc = shapedBody?.let { fromBody(it) },
            from = from,
            quality = quality,
            tried = tried,
            faults = faults,
        )
    }

    /** Forget one track's answer, so the next poll asks again (after an edit is saved). */
    fun forgetTrack(tid: String) {
        answers.remove(tid)
        early.remove(tid)
        failures.remove(tid)
        retryAt.remove(tid)
    }

    fun forTrack(reading: Reading?): Held? {
        val tid = reading?.tid ?: return null
        val h = pushed[tid] ?: answers[tid] ?: early[tid] ?: failures[tid]
        // On the video's clock where a YouTube upload plays (its intro, skits and cuts).
        return YtTime.over(appContext, reading, h)
    }

    /**
     * The lyrics a paired device sent for the song it plays (Mild Connect): they
     * win over anything asked for here while that device is followed, so both
     * show the same copy -- edits and the source that device chose included.
     */
    private val pushed = java.util.concurrent.ConcurrentHashMap<String, Held>()

    fun push(tid: String, ttml: String, from: String, fold: Boolean,
             meta: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap())): Held? {
        val parsed = runCatching { lyrics.document.parseTtml(ttml) }.getOrNull() ?: return null
        // The sender's own document fields (its source, writers, maker), which TTML has no room for.
        val body = if (meta.isEmpty()) parsed else {
            val extra = meta.filterKeys { it != "Content" && it != "Lines" }
            val inner = parsed["Content"]
            if (inner is kotlinx.serialization.json.JsonObject)
                kotlinx.serialization.json.JsonObject(parsed + ("Content" to kotlinx.serialization.json.JsonObject(inner + extra)))
            else kotlinx.serialization.json.JsonObject(parsed + extra)
        }
        if (pushed.size > 8) pushed.clear()
        return held(tid, body, from, lyrics.sources.quality(body), emptyList(), emptyMap(), fold)
            .also { pushed[tid] = it }
    }

    fun pushedFor(tid: String?): Held? = tid?.let { pushed[it] }

    fun unpush() = pushed.clear()

    /**
     * The best answer a walk still running has so far: shown at once, and
     * replaced if a better one comes in, as the desktop draws the first good
     * answer instead of waiting on the slowest source.
     */
    private val early = java.util.concurrent.ConcurrentHashMap<String, Held>()

    /** Whether [forTrack] is a settled answer rather than a failure awaiting a retry. */
    fun settled(tid: String?) = tid != null && answers.containsKey(tid)

    /**
     * Ask the sources about this reading, off the main thread.
     *
     * Returns null where the track has not changed -- the caller already has
     * the answer -- so a poll running four times a second costs nothing.
     */
    suspend fun fetchFor(given: Reading, token: String = "",
                         fold: Boolean = true): Held? {
        val tid = given.tid ?: return null
        val reading = aliasOf(tid)?.let { (t, a) ->
            given.copy(meta = given.meta.copy(title = t, artist = a))
        } ?: given
        noticeLogin()
        answers[tid]?.let { return it }
        // A fetch that FAILED is not an answer. It used to be filed as one --
        // the track was marked asked before the walk ran, so a chain that
        // threw once (no network yet at launch, a DNS that was not up) left
        // that song with no lyrics for as long as the app stayed open, and
        // nothing on screen said why. It is asked again, after a wait.
        val now = System.currentTimeMillis()
        val wait = retryAt[tid]
        if (wait != null && now < wait) return null
        // A player publishes the title before the length; a walk taken in that
        // moment matches loosely and LRCLIB's exact door is not even tried.
        // Half a second of patience, then it goes ahead either way.
        if (reading.meta.length <= 0.0) {
            val first = firstSeen.getOrPut(tid) { now }
            if (now - first < 600) return null
        }
        if (!asking.add(tid)) return null
        try {
            val t0 = System.nanoTime()
            return withContext(Dispatchers.IO) { walkFor(tid, reading, token, fold) }?.let { h ->
                val timed = h.copy(took = (System.nanoTime() - t0) / 1e9)
                answers.replace(tid, h, timed)
                timed
            }
        } finally {
            // Only now: the final answer is filed by then, so the screen goes
            // from the early one straight to it.
            early.remove(tid)
            asking.remove(tid)
        }
    }

    /** The last failed walk per track: shown, but never taken as the answer. */
    private val failures = java.util.Collections.synchronizedMap(HashMap<String, Held>())

    /** Back off, doubling from 4 s to 2 min, before asking about [tid] again. */
    private fun backOff(tid: String, now: Long) {
        // Counted, not read back from retryAt: by the time a retry fails its
        // time is in the past, so "double what is left" was always 4 s.
        val n = (tries[tid] ?: 0) + 1
        tries[tid] = n
        retryAt[tid] = now + (4_000L shl (n - 1).coerceAtMost(5)).coerceAtMost(120_000L)
    }

    /** Failed walks per track in a row, for the back-off. */
    private val tries = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** When each track was first asked about, for the wait on a length. */
    private val firstSeen = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Long>) = size > 64
    })

    /** Whether masked words are put back from other sources -- `uncensor`. */
    @Volatile var uncensorOn: () -> Boolean = { true }
    @Volatile private var lastTitle = ""
    @Volatile private var lastAlbum = ""

    /** Whether NetEase's word timing may be lent to line-timed lines -- `ne_graft`. */
    @Volatile var graftOn: () -> Boolean = { true }

    /**
     * The desktop's NetEase graft: where the answer is only line-timed and
     * came from a source ranked above NetEase, and NetEase had the song
     * word-timed, NetEase's clock is laid under the chosen lines -- the
     * wording stays the better source's, the timing becomes per word.
     */
    private fun grafted(found: Found): Found {
        val best = found.doc ?: return found
        if (!graftOn() || lyrics.sources.quality(best) != "line") return found
        val ne = found.tried.firstOrNull { it.source == Source.NETEASE && it.quality == "syllable" }?.doc
            ?: return found
        val from = found.source ?: return found
        val at = order.indexOf(from)
        val neAt = order.indexOf(Source.NETEASE)
        if (at < 0 || (neAt in 0 until at)) return found
        val merged = runCatching { lyrics.sources.graftSyllables(best, ne) }.getOrNull() ?: return found
        return found.copy(doc = merged)
    }

    /** Spotify's Web API, where the reader has given a token; finds ids for Spicy Lyrics. */
    @Volatile var spotify: lyrics.sources.SpotifyWeb? = null

    /** Spotify ids found for songs played elsewhere, kept so each is looked up once. */
    private val spotifyIds = context.getSharedPreferences("mild-spotify-ids", Context.MODE_PRIVATE)

    @Volatile private var spotifyLogin: String? = null

    /**
     * A new Spotify login changes what the walk can find, but answers already
     * held were made without it -- a song whose Spicy lyrics could not be
     * reached before would go on showing "no lyrics". Dropped here, once.
     */
    private fun noticeLogin() {
        val sig = spotify?.signature ?: return
        val was = spotifyLogin
        spotifyLogin = sig
        if (was != null && was != sig) forget()
    }

    /** The Spotify search behind each track's lookup, for the "no lyrics" screen. */
    private val searched = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun spotifySearch(tid: String): String = searched[tid].orEmpty()

    private fun spotifyIdFor(tid: String, meta: Track): String? {
        spotifyIds.getString(tid, null)?.takeIf { it.isNotEmpty() }?.let { searched[tid] = "remembered id from an earlier search: $it"; return it }
        val web = spotify?.takeIf { it.canSearch } ?: return null
        val id = runCatching { web.trackId(meta).also { searched[tid] = web.lastSearch.joinToString("\n") } }.getOrElse { throw IllegalStateException("Spotify: ${it.message}") }
        // Only a find is kept. A miss is not: a looser match, a fixed login or
        // Spotify adding the song later should each get their chance.
        if (id != null) spotifyIds.edit().putString(tid, id).apply()
        // Said, not swallowed: the chain files a throw as this source's fault,
        // and the screen shows it where "no lyrics" would otherwise stand.
        else if (web.lastFault.isNotEmpty()) throw IllegalStateException("Spotify: ${web.lastFault}")
        return id
    }

    /** Tracks being fetched ahead of time; their walks are wanted too. */
    @Volatile var ahead: Set<String> = emptySet()

    /** Whether a track is still the one wanted -- set by the screen, so a skip ends its walk. */
    var wanted: (String) -> Boolean = { true }

    /** Whether a fetch for [tid] would do anything now: not settled, not running, not waiting to retry. */
    fun due(tid: String?): Boolean {
        if (tid == null || answers.containsKey(tid) || tid in asking) return false
        val at = retryAt[tid] ?: return true
        return System.currentTimeMillis() >= at
    }

    /** Whether a walk for [tid] is running now. */
    fun busy(tid: String?) = tid != null && tid in asking

    /** Whether the last walk for this track failed and is waiting to be asked again. */
    fun failed(tid: String) = retryAt.containsKey(tid)

    private fun walkFor(tid: String, reading: Reading, token: String, fold: Boolean): Held? {
        val now = System.currentTimeMillis()
        lastTitle = reading.meta.title
        lastAlbum = reading.meta.album

        // The reader's own copy first: an edit they made, or a file they
        // imported, beats anything a server has -- it is the one copy that
        // is exactly what they wanted.
        if (localOn()) local.find(reading.meta.title, reading.meta.artist)?.let { (body, label) ->
            val grade = lyrics.sources.quality(body)
            val made = held(tid, body, label, grade, emptyList(), emptyMap(), fold).copy(came = "file")
            answers[tid] = made
            return made
        }

        // What was asked, so a stored answer to a DIFFERENT question is not
        // read back as an answer to this one.
        val asked = order.map { it.id } + (if (token.isEmpty()) emptyList() else listOf("token")) +
            people.key().let { if (it.isEmpty()) emptyList() else listOf("people$it") } +
            listOf("spicysearch") + (if (spotify?.canSearch == true) listOf("spotify") else emptyList()) +
            // Which blends and bases are on: a stored answer made under other
            // switches is not an answer to this question.
            listOf("blends:" + (BLEND_KEYS.values + BASE_KEYS.values).joinToString("") { if (blendOn(it)) "1" else "0" })
        kept.read(tid, asked, BAR)?.let { rec ->
            val made = held(tid, rec.doc, lyrics.sources.readableFrom(rec.from, rec.doc), rec.quality, emptyList(), emptyMap(), fold).copy(came = "kept")
            answers[tid] = made
            return made
        }

        val walk = Walk({ wanted(tid) })
        walk.deadline = now + WALK_LIMIT_MS
        val got: Found = try {
            fetch(
                order = order,
                tid = tid,
                meta = Track(
                    title = reading.meta.title,
                    artist = reading.meta.artist,
                    album = reading.meta.album,
                    length = reading.meta.length,
                ),
                http = OkHttp(walk), walk = walk, store = store, token = token,
                people = people, parallelWalk = true,
                spotifyId = if (spotify?.canSearch == true) { m -> spotifyIdFor(tid, m) } else null,
                onBetter = { doc, src ->
                    if (wanted(tid)) early[tid] = held(tid, doc, if (src == Source.SPICY) spicyLabel(doc) else src.label,
                                                       lyrics.sources.quality(doc), emptyList(), emptyMap(), fold)
                },
            ).let {
                // Apple's lines on somebody else's clock, out of what the walk
                // already collected -- nothing more is asked of the network.
                withBlends(it, order, { name -> blendOn(BLEND_KEYS[name] ?: name) },
                           { id -> BASE_KEYS[id]?.let(blendOn) ?: true })
            }.let { found -> grafted(found) }
        } catch (t: Throwable) {
            backOff(tid, now)
            throw t
        }
        // Nothing, and something went wrong on the way: that is not "this song
        // has no lyrics". It is not kept -- not on disk, not in memory -- and
        // is asked again after a wait that doubles. Keeping it was why a song
        // played once on a bad connection stayed wordless for six hours.
        // A skip also lands here (the walk stopped), and is simply dropped.
        if (got.doc == null && (got.faults.isNotEmpty() || !walk.walking())) {
            if (wanted(tid)) {
                backOff(tid, now)
                val made = held(tid, null, "", "none", got.tried, got.faults, fold)
                failures[tid] = made
                return made
            }
            return null
        }
        retryAt.remove(tid)
        tries.remove(tid)
        failures.remove(tid)
        // Only where there IS a document: `doc === doc` is true of every
        // source that answered nothing when the walk found nothing, so this
        // used to file "nobody has this one" under whoever was asked last.
        val label = if (got.doc == null) "" else got.tried.lastOrNull { it.doc === got.doc }
            ?.let { a ->
                // A blend files itself under its timing donor, so the donor's
                // label alone would not say the lines are Apple's. `why`
                // carries which blend it was; on a plain source it carries the
                // fault, so only the blend prefix is read here.
                if (a.why.startsWith("blend:")) lyrics.sources.blendLabel(a.why.removePrefix("blend:"), a.doc)
                else if (a.source == Source.SPICY) spicyLabel(a.doc)
                else if (a.source == Source.APPLE) appleLabel(a.doc)
                else a.source.label
            }
            ?: (got.source?.let { when (it) { Source.SPICY -> spicyLabel(got.doc); Source.APPLE -> appleLabel(got.doc); else -> it.label } } ?: "")
                .let { base ->
                    // A grafted answer says whose clock it is on.
                    val timing = (lyrics.document.payload(got.doc)["_timing"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (timing == "netease") "$base with NetEase Cloud Music" else base
                }
        val grade = got.doc?.let { lyrics.sources.quality(it) } ?: "none"
        // Written before it is shaped: shaping is what the SETTINGS make of a
        // document, and a record that baked them in would have to be thrown
        // away every time one moved.
        kept.write(tid, Kept(got.doc, got.source?.id ?: "", label, grade),
                   asked, BAR)
        val made = held(tid, got.doc, label, grade, got.tried, got.faults, fold).copy(came = "walk")
        answers[tid] = made
        return made
    }

    private val creditKept = context.getSharedPreferences("mild-credits", Context.MODE_PRIVATE)

    /**
     * Who wrote, produced, played on and engineered a song -- the desktop's
     * `credits.best`, kept as it keeps them: a month for an answer, three days
     * for "nothing known" (credits get added). A failed ask is not kept.
     * Blocking.
     */
    fun creditsFor(title: String, artist: String, length: Double): lyrics.sources.SongCredits? {
        if (title.isBlank()) return null
        val key = lyrics.clock.songKey(title, artist)
        creditKept.getString(key, null)?.let { raw ->
            runCatching {
                val o = org.json.JSONObject(raw)
                val age = System.currentTimeMillis() - o.optLong("at")
                val none = !o.has("groups")
                if (age < (if (none) 3L else 30L) * 86_400_000L) {
                    if (none) return null
                    val gs = o.getJSONArray("groups")
                    return lyrics.sources.SongCredits((0 until gs.length()).map { i ->
                        val g = gs.getJSONObject(i)
                        val ps = g.getJSONArray("people")
                        g.getString("label") to (0 until ps.length()).map { k ->
                            val c = ps.getJSONObject(k)
                            lyrics.sources.Credit(c.optString("name"), c.optString("role"), c.optString("mbid"))
                        }
                    }, o.optString("from"))
                }
            }
        }
        val http = OkHttp(Walk())
        val t = Track(title = title, artist = artist, length = length)
        val got = try { lyrics.sources.bestCredits(t, http, store) } catch (e: Throwable) { return null }
        val o = org.json.JSONObject().put("at", System.currentTimeMillis())
        if (got != null) {
            o.put("from", got.from).put("groups", org.json.JSONArray(got.groups.map { (label, ps) ->
                org.json.JSONObject().put("label", label).put("people", org.json.JSONArray(ps.map {
                    org.json.JSONObject().put("name", it.name).put("role", it.role).put("mbid", it.mbid)
                }))
            }))
        }
        creditKept.edit().putString(key, o.toString()).apply()
        return got
    }

    /** The catalogues' card for a song, and Apple's writer credit -- for song info. Blocking. */
    fun cardFor(title: String, artist: String, album: String, length: Double): Pair<lyrics.sources.Card?, List<String>> {
        val walk = Walk()
        val http = OkHttp(walk)
        val t = Track(title = title, artist = artist, album = album, length = length)
        return runCatching { lyrics.sources.trackCard(t, http, store) }.getOrNull() to
            runCatching { lyrics.sources.appleWriters(t, http, store) }.getOrDefault(emptyList())
    }
}

/** "Spicy Lyrics · community" and the like, from the catalogue code the answer carries. */
private fun spicyLabel(doc: kotlinx.serialization.json.JsonObject?): String {
    val code = (lyrics.document.payload(doc)["source"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
    val was = mapOf("spl" to "community", "aml" to "Apple Music", "spt" to "Spotify")[code] ?: code
    return if (was.isEmpty()) "Spicy Lyrics" else "Spicy Lyrics · $was"
}

/**
 * Apple's sync says which mirror handed it over -- lrc.red or BiniLyrics,
 * in `_door` -- as the desktop's `source_name` does: "Apple Music · lrc.red".
 */
private fun appleLabel(doc: kotlinx.serialization.json.JsonObject?): String {
    val door = listOf(doc, lyrics.document.payload(doc)).firstNotNullOfOrNull {
        (it?.get("_door") as? kotlinx.serialization.json.JsonPrimitive)?.content?.ifEmpty { null }
    }
    return if (door == null) Source.APPLE.label else "${Source.APPLE.label} · $door"
}

/** The songs a person wrote, most recorded first (MusicBrainz); kept for the session. */
object Writers {
    private val held = java.util.concurrent.ConcurrentHashMap<String, lyrics.sources.Songwriter>()

    /** Blocking; null where MusicBrainz does not know them or did not answer. */
    fun of(name: String, mbid: String): lyrics.sources.Songwriter? {
        val key = mbid.ifEmpty { name.lowercase() }
        held[key]?.let { return it }
        return runCatching { lyrics.sources.personWorks(name, mbid, OkHttp(Walk())) }.getOrNull()?.also { held[key] = it }
    }
}
