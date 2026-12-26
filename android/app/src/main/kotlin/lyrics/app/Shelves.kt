package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import lyrics.clock.songKey
import lyrics.player.Play
import lyrics.player.Scored
import lyrics.player.Station
import lyrics.player.Track
import lyrics.sources.DocCache
import lyrics.sources.quality
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The songs the reader has hearted, by song key -- so a song liked while it
 * played in Spotify is the same heart when the same song plays from the phone.
 */
class Likes private constructor(context: Context) {
    companion object {
        @Volatile private var one: Likes? = null
        /** The one in this process: the screens and the player's notification share it. */
        fun get(context: Context): Likes =
            one ?: synchronized(this) { one ?: Likes(context.applicationContext).also { one = it } }
    }

    private val prefs = context.getSharedPreferences("mild-likes", Context.MODE_PRIVATE)

    /** Bumped on every change, for a screen reading [has] to redraw. */
    var version by mutableIntStateOf(0)
        private set

    fun has(title: String, artist: String): Boolean {
        @Suppress("UNUSED_EXPRESSION") version
        return prefs.contains(songKey(title, artist))
    }

    /** A liked song goes by other names now: its heart stays with it, where it was in the list. */
    fun renamed(title: String, artist: String, newTitle: String, newArtist: String, album: String) {
        val old = songKey(title, artist); val key = songKey(newTitle, newArtist)
        if (newTitle.isEmpty() || !prefs.contains(old)) return
        val at = prefs.getLong(old, System.currentTimeMillis())
        prefs.edit().remove(old).putLong(key, at).apply()
        names.edit().remove(old).putString(key, "$newTitle\u0001$newArtist\u0001$album").apply()
        version++
        lyrics.player.Hearts.changed()
    }

    /** The names behind the keys, so a heart given in another player can be listed too. */
    private val names = context.getSharedPreferences("mild-likes-names", Context.MODE_PRIVATE)

    fun toggle(title: String, artist: String, album: String = "") {
        val key = songKey(title, artist)
        val e = prefs.edit()
        if (prefs.contains(key)) {
            val at = prefs.getLong(key, System.currentTimeMillis())
            val name = names.getString(key, null)
            e.remove(key); names.edit().remove(key).apply()
            // Back where it was in the list, not as newly liked.
            Undo.offer("Removed \u201c$title\u201d from Liked songs") {
                prefs.edit().putLong(key, at).apply()
                names.edit().putString(key, name ?: "$title\u0001$artist\u0001$album").apply()
                version++
                lyrics.player.Hearts.changed()
            }
        }
        else { e.putLong(key, System.currentTimeMillis()); names.edit().putString(key, "$title\u0001$artist\u0001$album").apply() }
        e.apply()
        version++
        lyrics.player.Hearts.changed()
    }

    /** Every liked song whose name is known, newest first: (title, artist, album). */
    fun named(): List<Triple<String, String, String>> {
        @Suppress("UNUSED_EXPRESSION") version
        val at = prefs.all
        return names.all.mapNotNull { (k, v) ->
            val p = (v as? String)?.split('\u0001') ?: return@mapNotNull null
            val t = at[k] as? Long ?: return@mapNotNull null
            Triple(p.getOrElse(0) { "" }, p.getOrElse(1) { "" }, p.getOrElse(2) { "" }) to t
        }.sortedByDescending { it.second }.map { it.first }
    }

    /** Library tracks that are liked, newest like first. */
    fun among(tracks: List<Track>): List<Track> {
        @Suppress("UNUSED_EXPRESSION") version
        val at = prefs.all
        return tracks.mapNotNull { t -> (at[songKey(t.title, t.artist)] as? Long)?.let { t to it } }
            .sortedByDescending { it.second }.map { it.first }
    }

    fun count(): Int { @Suppress("UNUSED_EXPRESSION") version; return prefs.all.size }
}

/**
 * What words this phone holds for a library track: "Word-by-word", "Line",
 * or "No lyrics". From the stored answers and the reader's own files, never
 * the network -- a library list that asked twelve sources per row would be a
 * very slow list.
 */
class Kinds(private val context: Context) {
    private val kept = DocCache(File(context.filesDir, "lyrics"))
    private val local = Local(context)
    private val known = ConcurrentHashMap<Long, String>()

    /** The best copy at hand, the ones in the song's own file included. */
    private fun bodyOf(t: Track): kotlinx.serialization.json.JsonObject? {
        val held = local.find(t.title, t.artist)?.first ?: kept.peek(songKey(t.title, t.artist))
        fun rank(b: kotlinx.serialization.json.JsonObject?) = FileWords.RANK[runCatching { quality(b) }.getOrDefault("none")] ?: 0
        if (t.id < 0 || rank(held) == FileWords.RANK["syllable"]) return held
        val own = FileWords.read(context, t)?.first
        return if (rank(own) > rank(held)) own else held
    }

    /** "syllable", "line", "static" or "none". Blocking: call off the main thread. */
    fun of(t: Track): String = known.getOrPut(t.id) {
        val body = bodyOf(t)
        runCatching { quality(body) }.getOrDefault("none")
    }

    fun peek(t: Track): String? = known[t.id]

    private val covered = ConcurrentHashMap<Long, String>()

    /**
     * The card badge: the share of the song's lines timed word by word
     * ("100%", "82%"), "Line" for a line-timed copy, or "" for none. Blocking.
     */
    fun coverage(t: Track): String = covered.getOrPut(t.id) {
        val body = bodyOf(t) ?: return@getOrPut ""
        val rows = runCatching { lyrics.document.items(lyrics.document.payload(body)) }.getOrDefault(emptyList())
        if (rows.isEmpty()) return@getOrPut ""
        val worded = rows.count { item ->
            ((item["Lead"] as? kotlinx.serialization.json.JsonObject)?.get("Syllables") as? kotlinx.serialization.json.JsonArray)
                ?.any { ((it as? kotlinx.serialization.json.JsonObject)?.get("StartTime") as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.toDoubleOrNull() != null } == true
        }
        when {
            worded > 0 -> "${Math.round(worded * 100.0 / rows.size)}%"
            quality(body) == "line" -> "Line"
            else -> ""
        }
    }

    private val byName = ConcurrentHashMap<String, String>()

    /** The same for a song that is not in the library: by its names, or the Spotify id it was fetched under. */
    fun ofNames(title: String, artist: String, spotifyId: String = ""): String = byName.getOrPut("$title\u0001$artist") {
        val body = local.find(title, artist)?.first ?: kept.peek(songKey(title, artist))
            ?: spotifyId.takeIf { it.isNotEmpty() }?.let { kept.peek(it) }
        runCatching { quality(body) }.getOrDefault("none")
    }

    /** Forget what was read, after the reader clears the cache. */
    fun forget() { known.clear(); byName.clear(); covered.clear() }

    companion object {
        fun label(q: String?) = when (q) {
            "syllable" -> "Word-by-word"
            "line" -> "Line"
            "static" -> "Unsynced"
            null -> ""
            else -> "No lyrics"
        }
    }
}

/** The last few searches, newest first, with what kind of thing each found. */
class RecentSearches(context: Context) {
    private val prefs = context.getSharedPreferences("mild-searches", Context.MODE_PRIVATE)

    fun all(): List<Pair<String, String>> =
        prefs.getString("rows", "").orEmpty().split('\n').filter { it.isNotBlank() }.mapNotNull {
            it.split('\u0001').takeIf { p -> p.size == 2 }?.let { p -> p[0] to p[1] }
        }

    fun add(q: String, kind: String) {
        val clean = q.trim().takeIf { it.length >= 2 } ?: return
        val rows = listOf(clean to kind) + all().filter { !it.first.equals(clean, ignoreCase = true) }
        put(rows)
    }

    fun remove(q: String) = put(all().filter { it.first != q })
    fun clear() = put(emptyList())

    private fun put(rows: List<Pair<String, String>>) =
        prefs.edit().putString("rows", rows.take(8).joinToString("\n") { "${it.first}\u0001${it.second}" }).apply()
}

/**
 * The shelf at the top of Home: "Made from your listening", "Like this
 * song", "Something new". All three are the radio's own ranking, asked a
 * different question each time, so every card can say why it is there.
 */
object Suggest {
    data class Pick(val track: Track, val why: String)

    fun forMode(station: Station, mode: String, now: Track?, n: Int = 4): List<Pick> {
        val tracks = station.tracks
        if (tracks.isEmpty()) return emptyList()
        val history: List<Play> = station.plays.all()
        val recent = station.plays.recent()
        val playedArtists = history.mapNotNull { station.trackOf(it.trackId)?.artist }.toSet()
        val pool = when (mode) {
            // Artists never played -- near the ones that are, which the
            // ranking's own terms take care of.
            "fresh" -> tracks.filter { it.artist !in playedArtists }.ifEmpty { tracks }
            else -> tracks
        }.filter { it.id != now?.id }
        val seed = if (mode == "song") now else null
        val scored: List<Scored> = runCatching {
            station.radio.explain(pool, history, listOfNotNull(now?.id) + recent, station.hasLyrics,
                                  station.analysis::cached, seed)
        }.getOrDefault(emptyList())
        val out = mutableListOf<Pick>()
        val artists = mutableSetOf<String>()
        // One per artist where there is the choice: four cards by the same
        // band is a list, not a suggestion.
        for (s in scored) {
            if (out.size >= n) break
            if (s.track.artist in artists && scored.size > n * 3) continue
            artists.add(s.track.artist)
            out.add(Pick(s.track, whyOf(s, mode, now)))
        }
        return out
    }

    private fun whyOf(s: Scored, mode: String, now: Track?): String {
        val said = s.why()
        if (said.isNotEmpty()) return said
        return when {
            mode == "song" && now != null && s.track.album == now.album -> "Same album"
            mode == "song" && now != null && s.track.artist == now.artist -> "More from ${now.artist}"
            mode == "fresh" -> "Not played yet"
            else -> "More from ${s.track.artist}"
        }
    }

    /** The most played this month, for "Top songs". */
    fun top(station: Station, n: Int = 5): List<Pair<Track, Int>> {
        val since = System.currentTimeMillis() / 1000.0 - 30 * 86400
        return station.plays.all().filter { it.at >= since && !it.skipped }
            .groupingBy { it.trackId }.eachCount().entries.sortedByDescending { it.value }
            .mapNotNull { (id, c) -> station.trackOf(id)?.let { it to c } }.take(n)
    }

    /** A mix built round one artist: theirs, and what the radio ranks nearest to them. */
    data class Mix(val name: String, val sub: String, val tracks: List<Track>)

    /**
     * "Nora Vell Mix": for each of the most-played artists, their songs and
     * the radio's nearest picks seeded on their most-played song, mixed in.
     */
    fun mixes(station: Station, n: Int = 3): List<Mix> {
        val since = System.currentTimeMillis() / 1000.0 - 60 * 86400
        val plays = station.plays.all().filter { it.at >= since && !it.skipped }
        val byArtist = plays.mapNotNull { station.trackOf(it.trackId) }.filter { it.artist.isNotBlank() }
            .groupingBy { it.artist }.eachCount().entries.sortedByDescending { it.value }.take(n)
        return byArtist.mapNotNull { (artist, _) ->
            val own = station.tracks.filter { it.artist == artist }
            val seed = plays.mapNotNull { station.trackOf(it.trackId) }.filter { it.artist == artist }
                .groupingBy { it.id }.eachCount().maxByOrNull { it.value }?.key?.let { station.trackOf(it) } ?: own.firstOrNull()
            val near = runCatching {
                station.radio.explain(station.tracks.filter { it.artist != artist }, station.plays.all(),
                                      station.plays.recent(), station.hasLyrics, station.analysis::cached, seed)
            }.getOrDefault(emptyList()).map { it.track }.take(own.size.coerceIn(6, 20))
            val mixed = mutableListOf<Track>()
            val a = own.shuffled(); var i = 0; var j = 0
            while (i < a.size || j < near.size) { if (i < a.size) mixed.add(a[i++]); if (j < near.size) mixed.add(near[j++]) }
            if (mixed.size < 3) return@mapNotNull null
            val others = near.map { it.artist }.distinct().take(2)
            Mix("$artist Mix", (listOf(artist) + others).joinToString(", ") + " and more", mixed.take(40))
        }
    }

    /** What was heard last, one row per song. */
    fun recent(station: Station, n: Int = 3): List<Track> =
        station.plays.recent().mapNotNull { station.trackOf(it) }.take(n)
}

/**
 * Every song heard, from every player Mild Lyrics follows -- the desktop's
 * play log (`play_log.py`), on this phone only. A song is logged once it has
 * played for [AFTER] seconds, so skipping through a playlist is not a history.
 * Library → Songs and Home's "Recently played" are read from it.
 */
class Heard private constructor(context: Context) {
    data class Row(val title: String, val artist: String, val album: String, val who: String,
                   val at: Long, val tid: String, val art: String, val length: Double,
                   /** Left early after all: a skip, not a play. */
                   val skip: Boolean = false)
    /** A song left within [SKIP_BEFORE] seconds: the desktop's `skip` rows, in a file of their own. */
    data class Skip(val title: String, val artist: String, val at: Long)

    private val file = File(context.filesDir, "heard.json")
    private val skipFile = File(context.filesDir, "skips.json")
    private var skips: List<Skip> = runCatching {
        val a = org.json.JSONArray(skipFile.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { Skip(it.getString("title"), it.optString("artist"), it.optLong("at")) }
    }.getOrDefault(emptyList())
    private val dir = context.filesDir
    private var rows: MutableList<Row> = load()

    /** Bumped on every new row, for the lists that read [recent] to redraw. */
    var version by mutableIntStateOf(0)
        private set

    private var key = ""
    private var heardFor = 0.0
    private var lastAt = 0L
    private var logged = false
    /** The last reading of the song in hand, for telling a skip from a song heard out. */
    private var held: lyrics.clock.Reading? = null

    /** Left for another song: heard for some seconds and no more, and not near its end. */
    private fun left() {
        val r = held ?: return
        held = null
        if (heardFor < 5 || heardFor >= SKIP_BEFORE || r.meta.length <= 60 || r.pos >= r.meta.length - 10) return
        val now = System.currentTimeMillis()
        skips = (skips + Skip(r.meta.title, r.meta.artist, now)).takeLast(KEEP)
        val out = org.json.JSONArray()
        for (s in skips) out.put(org.json.JSONObject().put("title", s.title).put("artist", s.artist).put("at", s.at))
        Thread { runCatching { skipFile.writeWhole(out.toString()) } }.start()
        val last = rows.lastOrNull()
        if (logged && last != null && last.title == r.meta.title && last.artist == r.meta.artist) { rows[rows.size - 1] = last.copy(skip = true); save() }
        version++
    }

    @Synchronized fun skips(): List<Skip> = skips
    /** Every row, oldest first. */
    @Synchronized fun log(): List<Row> = rows.toList()
    /** Songs left early at least [times] times, as [key] gives them: the desktop's `skipped`. */
    @Synchronized
    fun skipped(times: Int = 2, key: (String, String) -> String): Set<String> =
        skips.groupingBy { key(it.title, it.artist) }.eachCount().filterValues { it >= times }.keys

    private fun load(): MutableList<Row> = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(file.readText()).let { it as kotlinx.serialization.json.JsonArray }
            .mapNotNull { e ->
                val o = e as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                fun s(n: String) = (o[n] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                Row(s("title"), s("artist"), s("album"), s("who"), s("at").toLongOrNull() ?: 0L, s("tid"), s("art"),
                    s("length").toDoubleOrNull() ?: 0.0, s("skip") == "1")
            }.toMutableList()
    }.getOrDefault(mutableListOf())

    private fun save() {
        val out = kotlinx.serialization.json.JsonArray(rows.takeLast(KEEP).map { r ->
            kotlinx.serialization.json.JsonObject(mapOf(
                "title" to r.title, "artist" to r.artist, "album" to r.album, "who" to r.who, "at" to r.at.toString(),
                "tid" to r.tid, "art" to r.art, "length" to r.length.toString(), "skip" to if (r.skip) "1" else "",
            ).mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) })
        })
        Thread { runCatching { file.writeWhole(out.toString()) } }.start()
    }

    /** Fed every reading of the followed player. */
    @Synchronized
    fun observe(r: lyrics.clock.Reading?) {
        if (r == null || r.meta.title.isBlank()) { lastAt = 0L; return }
        val k = "${r.meta.title}\u0001${r.meta.artist}"
        val now = System.currentTimeMillis()
        if (k != key) { left(); key = k; heardFor = 0.0; lastAt = 0L; logged = false }
        held = r
        val playing = r.status == "Playing"
        if (playing && lastAt > 0) heardFor += ((now - lastAt) / 1000.0).coerceAtMost(2.5)
        lastAt = if (playing) now else 0L
        if (logged || heardFor < AFTER) return
        logged = true
        // A player that hands over only a picture (or a link this app cannot
        // open later) still gets a cover on Home: the copy kept while it played.
        val art = r.meta.art.takeIf { it.startsWith("http") }
            ?: KeptCovers.fileFor(dir, r.meta.title, r.meta.artist).takeIf { it.isFile }?.path.orEmpty()
        rows.add(Row(r.meta.title, r.meta.artist, r.meta.album, r.who, now, r.tid.orEmpty(), art, r.meta.length))
        if (rows.size > KEEP + 200) rows = rows.takeLast(KEEP).toMutableList()
        save()
        version++
    }

    /**
     * "On this day" (play_log.on_this_day): (how long ago, songs played around
     * this date then, most played first), the furthest back the log has three
     * songs for -- within three days either side of the same date a month to
     * five years ago.
     */
    @Synchronized
    fun onThisDay(n: Int = 12, now: Long = System.currentTimeMillis()): Pair<String, List<Row>> {
        val ago = listOf(60 to "five years ago", 48 to "four years ago", 36 to "three years ago", 24 to "two years ago",
                         12 to "a year ago", 6 to "six months ago", 3 to "three months ago", 1 to "a month ago")
        for ((months, label) in ago) {
            val c = java.util.Calendar.getInstance().apply {
                timeInMillis = now
                val day = get(java.util.Calendar.DAY_OF_MONTH)
                set(java.util.Calendar.DAY_OF_MONTH, 1)
                add(java.util.Calendar.MONTH, -months)
                set(java.util.Calendar.DAY_OF_MONTH, minOf(day, getActualMaximum(java.util.Calendar.DAY_OF_MONTH)))
                set(java.util.Calendar.HOUR_OF_DAY, 12); set(java.util.Calendar.MINUTE, 0)
            }
            val mid = c.timeInMillis
            val a = mid - (3.5 * 86_400_000).toLong(); val b = mid + (3.5 * 86_400_000).toLong()
            val count = LinkedHashMap<String, Int>(); val last = HashMap<String, Row>()
            for (r in rows) if (r.at in a until b) {
                val k = (r.title + "\u0001" + r.artist).lowercase()
                count[k] = (count[k] ?: 0) + 1; last[k] = r
            }
            if (count.size >= 3) return label to count.entries.sortedByDescending { it.value }.take(n).map { last.getValue(it.key) }
        }
        return "" to emptyList()
    }

    /** "Rediscover" (play_log.faded): played four times within 30 days, and not at all for 60. */
    @Synchronized
    fun faded(n: Int = 12, now: Long = System.currentTimeMillis()): List<Row> {
        val times = HashMap<String, MutableList<Long>>(); val last = HashMap<String, Row>()
        for (r in rows) {
            val k = (r.title + "\u0001" + r.artist).lowercase()
            times.getOrPut(k) { mutableListOf() }.add(r.at); last[k] = r
        }
        val out = mutableListOf<Triple<Int, Long, Row>>()
        for ((k, ts) in times) {
            if (now - last.getValue(k).at < 60L * 86_400_000) continue
            ts.sort()
            var peak = 0; var j = 0
            for (i in ts.indices) {
                while (ts[i] - ts[j] > 30L * 86_400_000) j++
                peak = maxOf(peak, i - j + 1)
            }
            if (peak >= 4) out.add(Triple(peak, ts.last(), last.getValue(k)))
        }
        return out.sortedWith(compareBy({ -it.first }, { -it.second })).take(n).map { it.third }
    }

    /** Every row, oldest first: one per time a song was heard. */
    @Synchronized
    fun all(): List<Row> = rows.toList()

    /** One row per song, newest first. */
    @Synchronized
    fun recent(n: Int = 400): List<Row> {
        @Suppress("UNUSED_EXPRESSION") version
        val seen = HashSet<String>()
        return rows.asReversed().filter { seen.add((it.title + "|" + it.artist).lowercase()) }.take(n)
    }

    /** How many times a song was heard. */
    @Synchronized
    fun playsOf(title: String, artist: String): Int {
        @Suppress("UNUSED_EXPRESSION") version
        return rows.count { it.title.equals(title, ignoreCase = true) && it.artist.equals(artist, ignoreCase = true) }
    }

    /** Songs heard by an artist, newest first, one row each. */
    fun byArtist(artist: String, n: Int = 8): List<Row> {
        if (artist.isBlank()) return emptyList()
        val a = lyrics.player.artistNames(artist).first().lowercase()
        // Straight down the log, newest first, stopping at [n]: going through
        // `recent` de-duplicated all three thousand rows to keep eight.
        val seen = HashSet<String>()
        val out = ArrayList<Row>(n)
        synchronized(this) {
            for (i in rows.indices.reversed()) {
                val r = rows[i]
                if (!r.artist.lowercase().contains(a) || !seen.add(r.title.lowercase())) continue
                out.add(r)
                if (out.size >= n) break
            }
        }
        return out
    }

    /** The rows heard in the last [days] days. */
    @Synchronized
    fun since(days: Int): List<Row> {
        val cut = System.currentTimeMillis() - days * 86400_000L
        return rows.filter { it.at >= cut }
    }

    /** Artists by how often they were heard in the last [days] days, with that count. */
    @Synchronized
    fun topArtists(n: Int = 40, days: Int = 365): List<Pair<String, Int>> {
        @Suppress("UNUSED_EXPRESSION") version
        val since = System.currentTimeMillis() - days * 86400_000L
        return rows.filter { it.at >= since && it.artist.isNotBlank() }
            .groupingBy { lyrics.player.artistNames(it.artist).first() }.eachCount()
            .entries.sortedByDescending { it.value }.take(n).map { it.key to it.value }
    }

    companion object {
        const val AFTER = 20.0
        /** Heard for less than this and left: a skip. */
        const val SKIP_BEFORE = 30.0
        const val KEEP = 3000
        @Volatile private var one: Heard? = null
        fun get(context: Context): Heard = one ?: synchronized(this) { one ?: Heard(context.applicationContext).also { one = it } }
    }
}

/** A heard song as something [Nav.playSpotify] can play: by its Spotify id where the player gave one. */
fun Heard.Row.asSp(): SpTrack = SpTrack(
    uri = if (lyrics.sources.spicyAsks(tid)) "spotify:track:$tid" else "",
    title = title, artist = artist, album = album, art = art, length = length)

/**
 * Home's "Made from your listening", as the desktop builds it (`build_recs`):
 * not from the songs on this phone but from the catalogue -- the most-played
 * artists in the play log, their top songs, and the artists near them --
 * through Deezer's public catalogue, the one the desktop uses without Spotify.
 */
object Recs {
    data class Pick(val track: SpTrack, val why: String)

    private val artistIds = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val tops = java.util.concurrent.ConcurrentHashMap<Long, List<SpTrack>>()
    private val near = java.util.concurrent.ConcurrentHashMap<Long, List<Pair<Long, String>>>()

    private fun get(url: String): kotlinx.serialization.json.JsonObject? = runCatching {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("Accept", "application/json")
        c.inputStream.use { kotlinx.serialization.json.Json.parseToJsonElement(it.readBytes().decodeToString()) as kotlinx.serialization.json.JsonObject }
    }.getOrNull()

    private fun kotlinx.serialization.json.JsonElement?.str(k: String) =
        ((this as? kotlinx.serialization.json.JsonObject)?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()

    private fun data(o: kotlinx.serialization.json.JsonObject?) =
        (o?.get("data") as? kotlinx.serialization.json.JsonArray).orEmpty()

    private fun artistId(name: String): Long? {
        val key = name.trim().lowercase()
        if (key.isEmpty()) return null
        artistIds[key]?.let { return it.takeIf { it > 0 } }
        val got = data(get("https://api.deezer.com/search/artist?limit=1&q=" + java.net.URLEncoder.encode(name, "UTF-8")))
            .firstOrNull()?.str("id")?.toLongOrNull() ?: -1L
        artistIds[key] = got
        return got.takeIf { it > 0 }
    }

    private fun topOf(id: Long): List<SpTrack> = tops.getOrPut(id) {
        data(get("https://api.deezer.com/artist/$id/top?limit=10")).map { t ->
            val al = (t as kotlinx.serialization.json.JsonObject)["album"]
            SpTrack("", t.str("title"), t["artist"].str("name"), al.str("title"), al.str("cover_medium"),
                    t.str("duration").toDoubleOrNull() ?: 0.0)
        }.filter { it.title.isNotBlank() }
    }

    private fun nearOf(id: Long): List<Pair<Long, String>> = near.getOrPut(id) {
        data(get("https://api.deezer.com/artist/$id/related?limit=8")).mapNotNull { a ->
            a.str("id").toLongOrNull()?.let { it to a.str("name") }
        }
    }

    private fun lead(artist: String) = artist.split(Regex("\\s*(?:,|&| feat\\.? | ft\\.? )\\s*")).first().trim()

    /**
     * Up to twelve picks for [mode] ("history", "song", "fresh"), each saying
     * why. Blocking, on the network: call off the main thread.
     */
    fun forMode(mode: String, heard: Heard, fallbackArtists: List<String>, nowTitle: String, nowArtist: String,
                dropSkips: Boolean = false, plain: ((String, String) -> Boolean)? = null): Pair<List<Pick>, String> {
        val skips = if (dropSkips) heard.skipped { t, a -> (t + "|" + lead(a)).lowercase() } else emptySet()
        val out = mutableListOf<Pick>()
        val seen = HashSet<String>()
        val heardSongs = heard.recent(Heard.KEEP).map { (it.title + "|" + lead(it.artist)).lowercase() }.toSet()
        val recent = heard.since(3).map { (it.title + "|" + lead(it.artist)).lowercase() }.toSet()
        val playing = (nowTitle + "|" + lead(nowArtist)).lowercase()
        fun add(t: SpTrack, why: String) {
            val k = (t.title + "|" + lead(t.artist)).lowercase()
            if (k == playing || k in skips || !seen.add(k)) return
            out.add(Pick(t, why))
        }
        val look = 30
        val ranked = heard.topArtists(days = look).take(5).ifEmpty { fallbackArtists.take(5).map { it to 0 } }
        var note = ""
        when (mode) {
            "song" -> {
                val title = nowTitle.ifBlank { "this song" }
                note = "Like $title, from the playing song only"
                val id = artistId(lead(nowArtist)) ?: return emptyList<Pick>() to note
                for (t in topOf(id).take(5)) add(t, "Same artist")
                for ((rid, _) in nearOf(id).take(4)) for (t in topOf(rid).take(2)) add(t, "Similar to $title")
            }
            "fresh" -> {
                note = "Artists you have not played, near your taste"
                val heardArtists = heard.topArtists(days = 3650, n = 1000).map { it.first.lowercase() }.toSet()
                for ((name, _) in ranked.take(4)) {
                    val id = artistId(name) ?: continue
                    for ((rid, rname) in nearOf(id).take(4)) {
                        if (rname.lowercase() in heardArtists) continue
                        topOf(rid).firstOrNull()?.let { add(it, "New to you · near $name") }
                    }
                }
            }
            else -> {
                if (ranked.isNotEmpty()) note = "From $look days of plays. Most played: " + ranked.take(3).joinToString(", ") { it.first }
                for ((name, n) in ranked) {
                    val id = artistId(name) ?: continue
                    var took = 0
                    for (t in topOf(id).take(6)) {
                        val k = (t.title + "|" + lead(t.artist)).lowercase()
                        if (k in recent) continue
                        val pl = heard.playsOf(t.title, t.artist)
                        add(t, when {
                            k !in heardSongs -> "$name · not played yet"
                            pl > 0 -> "$name · $pl plays"
                            n > 0 -> "$name · $n plays in $look days"
                            else -> name
                        })
                        if (++took >= 2) break
                    }
                }
                for ((name, _) in ranked.take(3)) {
                    val id = artistId(name) ?: continue
                    for ((rid, _) in nearOf(id).take(2)) topOf(rid).firstOrNull()?.let { add(it, "Near $name") }
                }
            }
        }
        // Songs known to have no word-by-word lyrics after the others.
        if (plain != null) out.sortBy { if (plain(it.track.title, it.track.artist)) 1 else 0 }
        return out.take(12) to note
    }
}

/** A song's cover as another player handed it over, kept for Home's rows (one small JPEG a song). */
object KeptCovers {
    fun fileFor(filesDir: File, title: String, artist: String): File {
        val k = (title.trim() + "\u0001" + artist.trim()).lowercase()
        val sha = java.security.MessageDigest.getInstance("SHA-1").digest(k.toByteArray())
        return File(File(filesDir, "covers").apply { mkdirs() }, sha.joinToString("") { "%02x".format(it) }.take(24) + ".jpg")
    }

    fun keep(filesDir: File, title: String, artist: String, bmp: android.graphics.Bitmap) {
        if (title.isBlank()) return
        runCatching {
            val side = 256
            val small = if (maxOf(bmp.width, bmp.height) <= side) bmp
                        else android.graphics.Bitmap.createScaledBitmap(bmp, side, side * bmp.height / bmp.width.coerceAtLeast(1), true)
            fileFor(filesDir, title, artist).outputStream().use { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
        }
    }
}
