package lyrics.player

import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** One rule of a smart playlist: a field, a comparison, and a number, a text or nothing. */
data class SmartRule(val f: String, val op: String, val n: Double = 0.0, val text: String = "")

/** What a smart playlist is made by. */
data class SmartRules(val any: Boolean = false, val fresh: Boolean = false, val order: String = "plays", val limit: Int = 100,
                      val rules: List<SmartRule> = emptyList())

class SmartList(val id: String, val name: String, val created: Long, val rules: SmartRules)

/** A song with what is known of it here. [last] is when it was last played, ms; 0 for never. */
class SmartSong(var song: ListSong, var plays: Int = 0, var recent: Int = 0, var skips: Int = 0, var last: Long = 0,
                var liked: Boolean = false, var here: Boolean = false, val rank: Int = 0)

/** Playlists that fill themselves from rules: the desktop's `smart_playlists.py`. */
object Smart {
    const val AT_LEAST = "at least"; const val AT_MOST = "at most"
    const val IS = "is"; const val IS_NOT = "is not"
    const val HAS = "contains"; const val HAS_NOT = "does not contain"
    const val WITHIN = "in the last"; const val NOT_WITHIN = "not in the last"

    /** A field: its name, the comparisons it has, and what its value is. */
    class Field(val label: String, val ops: List<String>, val kind: String)
    val FIELDS = linkedMapOf(
        "plays" to Field("Plays", listOf(AT_LEAST, AT_MOST), "number"),
        "recent" to Field("Plays, last 30 days", listOf(AT_LEAST, AT_MOST), "number"),
        "skips" to Field("Skips", listOf(AT_MOST, AT_LEAST), "number"),
        "last" to Field("Last played", listOf(WITHIN, NOT_WITHIN), "days"),
        "liked" to Field("Liked", listOf(IS, IS_NOT), ""),
        "here" to Field("On this phone", listOf(IS, IS_NOT), ""),
        "artist" to Field("Artist", listOf(HAS, HAS_NOT), "text"),
        "title" to Field("Title", listOf(HAS, HAS_NOT), "text"),
        "album" to Field("Album", listOf(HAS, HAS_NOT), "text"),
        "lyrics" to Field("Lyrics", listOf(IS, IS_NOT), "lyrics"),
        "length" to Field("Length", listOf(AT_LEAST, AT_MOST), "minutes"))
    /** What a rule about lyrics may ask for, and which of our qualities are that. */
    val LYRICS = linkedMapOf("word-by-word" to setOf("syllable"), "line by line" to setOf("line", "static"), "none" to setOf("none"))
    val ORDERS = linkedMapOf("plays" to "Most played", "last" to "Last played first", "oldest" to "Longest unplayed first",
                             "artist" to "Artist", "title" to "Title", "random" to "Shuffled daily")
    val LIMITS = listOf(25, 50, 100, 200, 500, 0)
    val NEW = SmartRules(rules = listOf(SmartRule("plays", AT_LEAST, 5.0)))
    private val NUMBERS = setOf("number", "days", "minutes")
    /** Rules about a history: a song never played has none. */
    private val PLAYED = setOf("plays", "recent", "skips", "last")
    private const val DAY = 86_400_000L
    private const val RECENT = 30
    /** Artists new songs come from when no rule names one, and how many of each. */
    const val NEAR = 8
    private const val NEAR_EACH = 10

    /** One song wherever its row came from; a live cut or a remix is its own. */
    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun key(title: String, artist: String): String {
        if (names.size > 32_768) names.clear()
        return names.getOrPut("$title\u0001$artist") {
            Autoplay.titleOf(title) + "|" + Autoplay.artistOf(artist) + "|" +
                CUT.findAll(title).map { it.value.lowercase() }.toSortedSet().joinToString(",")
        }
    }
    fun key(s: ListSong) = key(s.title, s.artist)

    /** Rules as kept: known fields and comparisons only, values of the right kind. */
    fun clean(r: SmartRules) = SmartRules(r.any, r.fresh, r.order.takeIf { it in ORDERS } ?: "plays", r.limit.takeIf { it in LIMITS } ?: 100,
        r.rules.mapNotNull { x ->
            val f = FIELDS[x.f] ?: return@mapNotNull null
            val op = x.op.takeIf { it in f.ops } ?: f.ops[0]
            when (f.kind) {
                in NUMBERS -> if (x.n.isNaN()) null else SmartRule(x.f, op, x.n.coerceAtLeast(0.0))
                "text" -> x.text.trim().takeIf { it.isNotEmpty() }?.let { SmartRule(x.f, op, text = it) }
                "lyrics" -> SmartRule(x.f, op, text = x.text.takeIf { it in LYRICS } ?: LYRICS.keys.first())
                else -> SmartRule(x.f, op)
            }
        })

    private fun num(n: Double) = if (n == Math.floor(n)) n.toLong().toString() else n.toString()

    /** The rules in a line, for the page's head. */
    fun said(r: SmartRules): String {
        val bits = r.rules.map { x ->
            val f = FIELDS.getValue(x.f)
            val label = f.label.lowercase()
            when (f.kind) {
                "" -> (if (x.op == IS) "" else "not ") + label
                "days" -> "played ${x.op} ${num(x.n)} day${if (x.n != 1.0) "s" else ""}"
                "text" -> "$label ${x.op} “${x.text}”"
                "lyrics" -> "$label ${x.op} ${x.text}"
                else -> "$label ${x.op} ${num(x.n)}" + if (f.kind == "minutes") " min" else ""
            }
        }
        val text = bits.joinToString(if (r.any) " or " else ", ").ifEmpty { "every song" }
        return text.replaceFirstChar { it.uppercase() } + if (r.fresh) "; and songs not played yet" else ""
    }

    /** Every song known, once: the first row of it names it. [plays] and [skips] are (title, artist, when). */
    fun pool(plays: List<Pair<ListSong, Long>>, skips: List<Pair<ListSong, Long>>, liked: List<ListSong>, lists: List<ListSong>,
             here: List<ListSong>, now: Long): List<SmartSong> {
        val out = LinkedHashMap<String, SmartSong>()
        fun at(s: ListSong): SmartSong {
            val e = out.getOrPut(key(s)) { SmartSong(s) }
            // What this row knows that the first did not.
            val h = e.song
            if (h.length <= 0 && s.length > 0 || h.art.isEmpty() && s.art.isNotEmpty() || h.album.isEmpty() && s.album.isNotEmpty() || h.stream.isEmpty() && s.stream.isNotEmpty())
                e.song = h.copy(length = if (h.length > 0) h.length else s.length, art = h.art.ifEmpty { s.art }, album = h.album.ifEmpty { s.album },
                                stream = h.stream.ifEmpty { s.stream })
            return e
        }
        for (s in liked) at(s).liked = true
        for (s in lists) at(s)
        for (s in here) at(s).here = true
        for ((s, t) in plays) at(s).let { e -> e.plays++; if (now - t <= RECENT * DAY) e.recent++; e.last = maxOf(e.last, t) }
        for ((s, _) in skips) at(s).skips++
        return out.filterKeys { !it.startsWith("|") }.values.toList()
    }

    /** Whether one song passes one rule. [kindOf] gives a song's lyrics, null where they are not known. */
    private fun fits(e: SmartSong, r: SmartRule, now: Long, kindOf: (ListSong) -> String?): Boolean {
        fun over(n: Int) = if (r.op == AT_LEAST) n >= r.n else n <= r.n
        fun has(s: String) = s.contains(r.text, ignoreCase = true) == (r.op == HAS)
        return when (r.f) {
            "plays" -> over(e.plays)
            "recent" -> over(e.recent)
            "skips" -> over(e.skips)
            "last" -> (e.last > 0 && now - e.last <= r.n * DAY) == (r.op == WITHIN)     // never played: not in the last anything
            "liked" -> e.liked == (r.op == IS)
            "here" -> e.here == (r.op == IS)
            "lyrics" -> (kindOf(e.song) in LYRICS.getValue(r.text)) == (r.op == IS)
            "length" -> e.song.length > 0 && if (r.op == AT_LEAST) e.song.length >= r.n * 60 else e.song.length <= r.n * 60
            "artist" -> has(e.song.artist)
            "title" -> has(e.song.title)
            else -> has(e.song.album)
        }
    }

    private fun lets(e: SmartSong, rs: List<SmartRule>, any: Boolean, now: Long, kindOf: (ListSong) -> String?) =
        rs.isEmpty() || if (any) rs.any { fits(e, it, now, kindOf) } else rs.all { fits(e, it, now, kindOf) }

    /** The artists the rules ask for by name. */
    fun named(r: SmartRules): List<String> = r.rules.filter { it.f == "artist" && it.op == HAS }.map { it.text }.distinct()

    private fun first(s: ListSong) = s.artist.substringBefore(",").trim()

    /** The first artists of [songs] most played, those with [text] in their name. */
    fun artistsIn(songs: List<SmartSong>, text: String = "", n: Int = NEAR): List<String> =
        songs.filter { first(it.song).let { a -> a.isNotEmpty() && a.contains(text, ignoreCase = true) } }.groupBy { first(it.song).lowercase() }.values
            .sortedWith(compareBy({ -it.sumOf { e -> e.plays } }, { -it.size })).take(n).map { first(it[0].song) }

    /**
     * Songs never played that the rest of the rules let in: from [songs] (the pool) and each artist's
     * [catalogue]. With no artist named, only ones by the artists of [known], a few each.
     */
    fun fresh(songs: List<SmartSong>, r: SmartRules, catalogue: List<List<ListSong>>, known: List<SmartSong>, now: Long,
              kindOf: (ListSong) -> String? = { null }, banned: (ListSong) -> Boolean = { false }): List<SmartSong> {
        val rs = r.rules.filter { it.f !in PLAYED }
        val near = if (named(r).isNotEmpty()) null else artistsIn(known).map { it.lowercase() }.toSet()
        val seen = songs.mapTo(HashSet()) { key(it.song) }
        val cands = songs.filter { it.plays == 0 && it.skips == 0 }.toMutableList()
        for (rows in catalogue) rows.forEachIndexed { i, s ->
            val k = key(s)
            if (!k.startsWith("|") && k !in seen && !banned(s)) { seen.add(k); cands.add(SmartSong(s, rank = i)) }
        }
        val each = HashMap<String, Int>()
        return cands.filter { e ->
            val who = first(e.song).lowercase()
            if (near != null && (who !in near || (each[who] ?: 0) >= NEAR_EACH)) return@filter false
            lets(e, rs, r.any, now, kindOf).also { if (it && near != null) each[who] = (each[who] ?: 0) + 1 }
        }
    }

    /**
     * The songs of [pool] the rules let in, in their order, up to their limit. [new]: [fresh]'s, sorted
     * in with them, and never crowded out: a quarter of the limit is theirs.
     */
    fun pick(songs: List<SmartSong>, r: SmartRules, now: Long, seed: String = "", kindOf: (ListSong) -> String? = { null },
             new: List<SmartSong> = emptyList()): List<SmartSong> {
        // The lyrics rule last: it alone looks beyond the song's own numbers.
        val rs = r.rules.sortedBy { it.f == "lyrics" }
        val got = songs.filter { lets(it, rs, r.any, now, kindOf) }.toMutableList()
        val have = got.mapTo(HashSet()) { key(it.song) }
        val more = new.filter { key(it.song) !in have }
        got += more
        val title = { e: SmartSong -> e.song.title.lowercase() }
        when (r.order) {
            "plays" -> got.sortWith(compareBy<SmartSong>({ -it.plays }, { -it.last }, { it.rank }, title))
            "last" -> got.sortWith(compareBy<SmartSong>({ -it.last }, { it.rank }, title))
            "oldest" -> got.sortWith(compareBy<SmartSong>({ it.last }, title))
            "artist" -> got.sortWith(compareBy<SmartSong>({ it.song.artist.lowercase() }, { it.song.album.lowercase() }, title))
            else -> got.sortWith(compareBy(title))
        }
        if (r.order == "random") got.shuffle(Random((seed + Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()).hashCode()))
        val most = r.limit
        if (most == 0 || got.size <= most) return got
        if (more.isEmpty()) return got.take(most)
        val fresh = more.toHashSet()
        val old = got.filter { it !in fresh }
        val room = maxOf(most - old.size, minOf(more.size, most / 4))
        val keep = (old.take(most - room) + got.filter { it in fresh }.take(room)).toHashSet()
        return got.filter { it in keep }
    }

    // ---- kept as the desktop keeps them -------------------------------------

    fun json(r: SmartRules): JSONObject = JSONObject().put("any", r.any).put("fresh", r.fresh).put("order", r.order).put("limit", r.limit).put("rules", JSONArray().apply {
        for (x in r.rules) put(JSONObject().put("f", x.f).put("op", x.op).put("v", when (FIELDS[x.f]?.kind) {
            in NUMBERS -> if (x.n == Math.floor(x.n)) x.n.toLong() else x.n
            else -> x.text
        }))
    })

    fun rules(o: JSONObject?): SmartRules {
        val a = o?.optJSONArray("rules")
        return clean(SmartRules(o?.optBoolean("any") == true, o?.optBoolean("fresh") == true, o?.optString("order").orEmpty(), o?.optInt("limit", 100) ?: 100,
            (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.map { SmartRule(it.optString("f"), it.optString("op"), it.optDouble("v"), it.optString("v")) }))
    }
}
