package lyrics.player

import java.text.Normalizer
import kotlin.random.Random

/**
 * What the built-in player plays after its queue, ported from the desktop's
 * `autoplay.py`: [fuse] merges the sources' radios by rank (YouTube Music's
 * song radio, Spotify's when logged in, Deezer's artist radio), [pick] makes a
 * varied run of them -- no other version of a title heard or queued, a cap per
 * artist, never the same artist twice in a row.
 *
 * Kept free of Android so it runs under plain JVM tests. The constants and
 * their dates are the desktop's; keep them in step with it rather than tuning
 * them here.
 */
object Autoplay {
    const val AHEAD = 25            // autoplay songs kept queued ahead
    const val TOP_UP_BELOW = 10     // ...topped up when fewer than this are left
    const val PER_ARTIST = 2        // most songs by one artist in a top-up
    const val SEED_SHARE = 5        // the seed's own artist at most once in this many
    const val SEED_HOPS = 1         // a heard autoplay song seeds only if it came from the anchor's own lists
    const val RRF_K = 8.0           // rank fusion's k: small, so a list's 1st and 20th still differ
    const val FUSED = 100.0         // a fused score to pick's points
    const val SKIP_STEP = 3.0       // points off an artist per autoplay skip this session
    const val SKIPS_OUT = 2         // ...and left out after this many
    const val LIKED_REST = 20       // a liked song never comes back within this many plays
    const val REST_DAYS = 30.0      // a song played stays out this long, while there are others (desktop 2026-12-26)
    const val LIKED_DAYS = 7.0      // ...a liked one this long
    const val REST_PLAYS = 300      // too few others: what was not among the last this many plays comes back
    const val PLAYED_STEP = 1.0     // points off per doubling of a song's plays
    const val SPOT_W = 0.1          // Spotify's radio leans on the account's taste more than on the song (desktop 2026-12-26)
    const val AGREE_MIN = 5         // a song radio with fewer rows by the artist radio's artists is another audience's
    const val AGREE_ROWS = 20       // ...judged only when both lists are this long
    const val STRAY_W = 0.25        // such a radio's weight in fusion
    const val SRC_HALF = 0.5        // a list's weight per skip of its songs beyond those heard through
    const val SRC_SOUR = 2          // ...its heard songs no longer seed at this many net skips
    const val SRC_OUT = 3           // ...and the list is left out at this many
    const val SMALL_FANS = 50_000   // an anchor artist with fewer Deezer fans: its YouTube radio pads with others' hits
    const val FAR_W = 0.1           // ...its rows by artists outside the artist's circle
    const val KIDS_MIN = 2          // rows from children's channels that make a song radio another audience's
    const val UGC_MIN = 3           // a fan upload's radio with fewer other uploads is filler
    const val HOOD_N = 3            // the anchor radio's first rows whose own radios are asked too
    const val HOOD_MIN = 2          // ...a song in this many of them is the song's community, not a radio's padding
    const val HOOD_W = 0.75         // ...their list's weight
    const val THEME_W = 1.0         // a soundtrack's albums: as strong as the anchor's own radio
    const val FAN_W = 0.75          // a fan song's or meme's search ("minecraft parody")
    const val THEME_ALBUMS = 4      // albums named after the game or film, the anchor's own first
    const val THEME_MIN_TRACKS = 4  // ...each at least this long: singles called "Rocket League" are other songs
    const val THEME_NUDGE = 10.0    // pick's points for a song naming the theme: a list's 3rd place
    const val YT_RELATED = 6        // YouTube Music related artists whose top songs join, where Deezer has none

    /** A song a source offered: [yt] is its YouTube video id where the source gave one. */
    data class Cand(
        val title: String, val artist: String, val album: String = "", val art: String = "",
        val length: Double = 0.0, val yt: String = "", val spotify: String = "",
        val hop: Int = 1, val src: String = "", val fused: Double? = null,
        /** How many lists have it, once fused. */
        val lists: Int = 1,
        /** A children's channel's row: it joins no run made from a song that is not one. */
        val child: Boolean = false,
    )

    /** What a song belongs to: a game, film or show ("soundtrack"), or what a fan song is about ("parody", "rap"...). */
    data class Theme(val name: String, val kind: String)

    /** YouTube Music's radio for a song: [seed] is what kind of upload the song itself is, [kids] and [ugc] how many of its rows are children's channels and fan uploads. */
    data class Radio(val tracks: List<Cand>, val seed: String = "", val kids: Int = 0, val ugc: Int = 0)

    private val marks = Regex("[\\u0300-\\u036f]")
    private val brackets = Regex("[(\\[].*?[)\\]]")
    private val dashTail = Regex("\\s+-\\s+.*$")
    private val feat = Regex("\\b(feat|ft|with)\\b.*$")
    private val quotes = Regex("['’‘ʼ`]")
    private val nonWord = Regex("[^\\p{L}\\p{N}_]+")
    private val latin = Regex("[A-Za-z]")

    fun norm(s: String?): String {
        var t = Normalizer.normalize(s ?: "", Normalizer.Form.NFKD).lowercase()
        t = marks.replace(t, "")                    // "vämpp" is "vampp", not "va mpp"
        t = brackets.replace(t, " ")
        t = dashTail.replace(t, " ")                // " - Remastered", " - Radio Edit"
        t = feat.replace(t, " ")
        t = quotes.replace(t, "")
        return nonWord.replace(t, " ").trim()
    }

    fun artistOf(artist: String) = norm(artist.substringBefore(","))

    /** YouTube Music's "アクマバライ - Exorcist": the half in Latin letters, which the other sources call the song. */
    private fun latinHalf(title: String): String {
        val at = title.indexOf(" - ")
        if (at < 0) return title
        val a = title.substring(0, at); val b = title.substring(at + 3)
        return if (latin.containsMatchIn(b) && !latin.containsMatchIn(a)) b else title
    }

    fun titleOf(title: String) = norm(latinHalf(title))

    fun songKey(title: String, artist: String) = titleOf(title) + "|" + artistOf(artist)

    /** Every name a song goes by here, and its stream ids: copies from two sources are the same song. */
    fun keys(title: String, yt: String = "", spotify: String = ""): Set<String> {
        val out = HashSet<String>()
        titleOf(title).takeIf { it.isNotEmpty() }?.let { out.add(it) }
        if (yt.isNotEmpty()) out.add("youtube:video:$yt")
        if (spotify.isNotEmpty()) out.add("spotify:track:$spotify")
        return out
    }

    fun keys(c: Cand) = keys(c.title, c.yt, c.spotify)

    /** Whether a song radio is another audience than the artist's (the Trolls cut of a pop song). */
    fun stray(radio: List<Cand>, artistRadio: List<Cand>): Boolean {
        if (radio.size < AGREE_ROWS || artistRadio.size < AGREE_ROWS) return false
        val theirs = artistRadio.map { artistOf(it.artist) }.toSet()
        return radio.count { artistOf(it.artist) in theirs } < AGREE_MIN
    }

    /** Skips of a list's songs beyond those heard through; [tally] is src to (skips, heard). */
    fun srcNet(tally: Map<String, IntArray>, src: String): Int {
        val t = tally[src] ?: return 0
        return maxOf(0, t[0] - t[1])
    }

    /**
     * Reciprocal rank fusion: a song scores w / (k + rank) in each list it is
     * in, so songs several sources agree on lead. The first copy is kept, with
     * the smallest hop of its copies and the list it scored most in. Songs
     * [drop] leaves out are not ranked.
     */
    fun fuse(lists: List<List<Cand>>, weights: List<Double>, names: List<String>,
             drop: (Cand) -> Boolean = { false }, k: Double = RRF_K): List<Cand> {
        val first = LinkedHashMap<String, Cand>()
        val score = HashMap<String, Double>()
        val hop = HashMap<String, Int>()
        val src = HashMap<String, Pair<String, Double>>()
        val many = HashMap<String, Int>()
        for ((n, lst) in lists.withIndex()) {
            val w = weights.getOrElse(n) { 1.0 }
            val seen = HashSet<String>()
            var rank = 0
            for (t in lst) {
                val title = titleOf(t.title)
                val key = title + "|" + artistOf(t.artist)
                if (title.isEmpty() || key in seen || drop(t)) continue
                seen.add(key)
                first.putIfAbsent(key, t)
                many[key] = (many[key] ?: 0) + 1
                val s = w / (k + rank)
                score[key] = (score[key] ?: 0.0) + s
                if (src[key].let { it == null || s > it.second }) src[key] = names.getOrElse(n) { "" } to s
                hop[key] = minOf(hop[key] ?: t.hop, t.hop)
                rank++
            }
        }
        return score.keys.sortedByDescending { score[it] }.map { key ->
            first.getValue(key).copy(fused = score[key], hop = hop[key] ?: 1, src = src[key]?.first ?: "", lists = many[key] ?: 1)
        }
    }

    /** A song's plays: the last (seconds since 1970), and how many. */
    data class Past(val at: Double, val times: Int)

    /** Each song's plays by [songKey], from (title, artist, when) rows, one per play. */
    fun history(rows: Iterable<Triple<String, String, Double>>): Map<String, Past> {
        val out = HashMap<String, Past>()
        for ((title, artist, at) in rows) out.merge(songKey(title, artist), Past(at, 1)) { a, b -> Past(maxOf(a.at, b.at), a.times + 1) }
        return out
    }

    /** The songs of [past] played too lately to come back: [REST_DAYS], a liked one [LIKED_DAYS]. */
    fun resting(past: Map<String, Past>, liked: Set<String>, now: Double): Set<String> =
        past.filter { (k, p) -> now - p.at < 86400 * (if (k in liked) LIKED_DAYS else REST_DAYS) }.keys

    /**
     * Up to [n] songs out of [cands] (best first), varied and new: no other
     * version of a heard title ([heardTitles] holds [keys]), banned keys left
     * out ("*|artist" leaves out the artist), favourite artists nudged (with
     * [backed], only songs two lists have), songs naming the [theme] lifted,
     * other alphabets than [scripts] left out, songs [plain] knows to have no
     * word-by-word lyrics put back a little, songs played often ([past]) more.
     */
    fun pick(cands: List<Cand>, n: Int, seedArtist: String, heardTitles: Set<String>, heardSongs: Set<String>,
             banned: Set<String>, liked: Set<String>, favourites: Map<String, Double>,
             skipped: Map<String, Int> = emptyMap(), rnd: Random = Random.Default,
             queued: Map<String, Int> = emptyMap(), lastQueued: String = "",
             theme: String = "", scripts: Set<String>? = null, backed: Boolean = false,
             plain: (Cand) -> Boolean = { false }, past: Map<String, Past> = emptyMap()): List<Cand> {
        val seed = norm(seedArtist)
        data class Scored(val score: Double, val t: Cand, val who: String)
        val scored = mutableListOf<Scored>()
        val seenTitles = HashSet<String>()
        for ((rank, t) in cands.withIndex()) {
            val title = titleOf(t.title); val who = artistOf(t.artist)
            val key = "$title|$who"
            val its = keys(t)
            if (title.isEmpty() || its.any { it in heardTitles } || its.any { it in seenTitles } || key in heardSongs ||
                key in banned || "*|$who" in banned || (skipped[who] ?: 0) >= SKIPS_OUT) continue
            if (scripts != null && script(t) !in scripts) continue
            seenTitles.addAll(its)
            val fused = t.fused
            val nudge = if (fused == null) 1.0 else 0.35     // fused: likes and habits tip, they do not lead
            var score = if (fused == null) -rank.toDouble() else fused * FUSED
            val themed = theme.isNotEmpty() && namesTheme(t.title, t.album, theme)
            // Another list's Rocket League song; the theme's own list ranks its own.
            if (themed && !t.src.startsWith("theme:")) score += THEME_NUDGE
            // Likes and habits only tip a song two lists have (or the theme names).
            if (!backed || fused == null || t.lists >= 2 || themed) {
                score += nudge * 6.0 * (favourites[who] ?: 0.0)
                if (key in liked) score += nudge * 8.0
            }
            if (plain(t)) score -= nudge * 6.0
            score -= SKIP_STEP * (skipped[who] ?: 0)
            past[key]?.let { score -= PLAYED_STEP * kotlin.math.log2(1.0 + it.times) }
            score += rnd.nextDouble() * 4.0 * nudge * nudge
            scored.add(Scored(score, t, who))
        }
        scored.sortByDescending { it.score }

        val out = mutableListOf<Cand>()
        // Counted from what autoplay already has queued, not from nothing: a
        // top-up that follows another (the phone tops up as soon as a fill
        // lands short) gave each artist two more places every time.
        val per = HashMap<String, Int>(queued)
        val pool = scored.toMutableList()
        var last = lastQueued.ifEmpty { seed }
        var sinceSeed = if ((queued[seed] ?: 0) > 0) 0 else SEED_SHARE   // the seed's artist may come once early on
        while (pool.isNotEmpty() && out.size < n) {
            var i = pool.indexOfFirst { s ->
                (per[s.who] ?: 0) < PER_ARTIST && s.who != last && !(s.who == seed && sinceSeed < SEED_SHARE)
            }
            if (i < 0) {
                // Only the order rules can be eased; the cap per artist is kept.
                i = pool.indexOfFirst { (per[it.who] ?: 0) < PER_ARTIST }
                if (i < 0) break
            }
            val s = pool.removeAt(i)
            out.add(s.t)
            per[s.who] = (per[s.who] ?: 0) + 1
            sinceSeed = if (s.who == seed) 0 else sinceSeed + 1
            last = s.who
        }
        return out
    }

    // ------------------------------------------------- staying on the song (desktop 2026-12-05, 2026-12-17)

    private val I = RegexOption.IGNORE_CASE

    /** Children's channels and songs: a radio they fill is another audience's. */
    private val KIDS = Regex("\\b(cocomelon|pinkfong|baby shark|looloo kids|kidz bop|the wiggles|bebefinn|little baby bum|" +
        "super simple songs|mini pop kids|chuchu ?tv|little angel|blippi|baby bingo|kidooy|" +
        "nursery rhymes?|kids songs?|songs for (kids|children)|for kids|learn (the )?(abc|colou?rs|numbers|shapes)|" +
        "abc song|johny johny)\\b", I)

    /** What a soundtrack's album says: "Rocket League: Sideswipe (Original Soundtrack), Vol. 1", "F1® The Album". */
    private val THEME_ALBUM = Regex("\\b(soundtrack|o\\.?s\\.?t|original (score|motion picture|game|series|television|cast)" +
        "|music from|songs from|music inspired by|grand theft auto|gta|the album|x monstercat)\\b", I)
    /** "(from GTAVI: The Album)", "[From F1® The Movie]", "(From the series Arcane League of Legends)". */
    private val FROM_WORK = Regex("[(\\[]\\s*from\\s+(?:the\\s+(?:series|film|movie|show|game|video game|motion picture|" +
        "netflix series|animated series)\\s+)?[\"“”'‘’]?(.+?)[\"“”'‘’]?\\s*[)\\]]", I)
    private val WORK_WORDS = Regex("\\b(original|motion picture|video game|game|television|series|soundtrack|o\\.?s\\.?t|score|" +
        "music from|songs from|music inspired by|and inspired by|deluxe|edition|expanded|complete|" +
        "the album|the movie|the film|the game|the series|the musical|movie|vol(ume)?\\.?\\s*\\d*)\\b", I)
    /** A fan song's title: "Don't Mine at Night - Minecraft Parody", "Hello Neighbor Song (Get Out)", "Sonic Rap". */
    private val FAN_TITLE = listOf(
        Regex("[(\\[]\\s*(an?\\s+)?(.+?)\\s+(parody|song|rap)\\s*[)\\]]", I),
        Regex("(?:\\s[-–—]|:)\\s*(an?\\s+)?(.+?)\\s+(parody|song|rap)\\s*$", I),
        Regex("^()(.+?)\\s+(parody|rap)\\b", I),
        Regex("^()(.+?)\\s+(song)\\s*(?:[(\\[].*)?$", I))
    private val FAN_KINDS = setOf("parody", "song", "rap", "freestyle")
    /** Words that make "X Song" a kind of song, not one about a game or show: "Love Song", "Gangsta Rap". */
    private val GENERIC = ("a an the my your our his her their this that these those love sad happy birthday theme " +
        "christmas summer winter night day drinking dance party lullaby baby little old new last first same one another " +
        "silly school work fight war national folk protest pop rock rap trap emo battle gangsta hood street real freestyle " +
        "diss song songs simple stupid funny goodbye hello").split(' ').toSet()

    /** Who sounds like a small artist: the artist, its Deezer radio's artists and its related artists. */
    fun circle(seedArtist: String, artistRadio: List<Cand>, related: List<String>): Set<String> =
        (setOf(norm(seedArtist)) + artistRadio.map { artistOf(it.artist) } + related.map { norm(it) }) - ""

    /**
     * Whether a song radio is no list of songs like the song: children's
     * channels fill it for a song that is not children's music, or its seed is
     * an upload with no release behind it and the radio has almost no other
     * uploads -- YouTube had nothing to go on and filled it with music videos.
     * A fan upload whose radio is other fan uploads is a real one.
     */
    fun junk(radio: Radio?, title: String = "", artist: String = "", album: String = ""): Boolean {
        radio ?: return false
        if (radio.kids >= KIDS_MIN && !isKids(title, artist, album)) return true
        return radio.seed == "UGC" && radio.ugc < UGC_MIN
    }

    fun isKids(title: String, artist: String = "", album: String = "") = KIDS.containsMatchIn("$title $artist $album")

    /**
     * The songs [radios] (those of the anchor radio [base]'s first rows) share,
     * the most shared first, then by best rank: the song's community. A song
     * of [base] needs HOOD_MIN of them, one it lacks all of them. The hits a
     * radio pads a niche song with are seldom in two.
     */
    fun hood(radios: List<List<Cand>>, base: List<Cand>): List<Cand> {
        fun key(t: Cand) = titleOf(t.title) + "|" + artistOf(t.artist)
        val mine = base.map { key(it) }.toSet()
        val votes = LinkedHashMap<String, Int>(); val best = HashMap<String, Int>(); val first = HashMap<String, Cand>()
        for (lst in radios) {
            val seen = HashSet<String>()
            for ((rank, t) in lst.withIndex()) {
                val k = key(t)
                if (titleOf(t.title).isEmpty() || !seen.add(k)) continue
                votes[k] = (votes[k] ?: 0) + 1
                best[k] = minOf(best[k] ?: rank, rank)
                first.putIfAbsent(k, t)
            }
        }
        return votes.keys.filter { votes.getValue(it) >= if (it in mine) HOOD_MIN else radios.size }
            .sortedWith(compareBy({ -votes.getValue(it) }, { best.getValue(it) })).map { first.getValue(it) }
    }

    /** A game's, film's or show's name out of its soundtrack's: "Rocket League x Monstercat - Legacy" is "Rocket League". */
    private fun workName(of: String): String {
        var s = Regex("[®™©]").replace(of, "")
        s = Regex("\\bGTA\\s*(VI{0,3}|IV|\\d+)?\\b", I).replace(s) { m ->
            "Grand Theft Auto" + m.groupValues[1].let { if (it.isNotEmpty()) " $it" else "" } }       // "(from GTAVI: The Album)"
        s = Regex("\\s+x\\s+monstercat\\b.*$", I).replace(s, "")
        s = Regex("[(\\[].*?[)\\]]").replace(s, " ")
        s = s.split(Regex("\\s*:\\s+|\\s+[-–—]\\s+|,\\s+vol", I), 2)[0]
        s = WORK_WORDS.replace(s, " ")
        s = Regex("^\\s*(the|a|an)\\s+", I).replace(s.trim(), "")
        s = Regex("[\\s,.:;\\-–—]+$").replace(Regex("\\s+").replace(s, " "), "").trim()
        return if (Regex("[^\\p{L}\\p{N}_]").replace(s, "").length >= 2) s else ""
    }

    /**
     * X of "X Song", "X Parody", "X Rap" when X names something ("Minecraft"),
     * "" for a kind of song ("Love Song"): one word not in GENERIC, and for
     * "Song" two words or "a X Song".
     */
    private fun fanName(of: String, kind: String, article: Boolean): String {
        var x = Regex("[(\\[].*?[)\\]]").replace(of, " ")
        x = Regex("\\s+\\d+$").replace(Regex("\\s+").replace(x, " ").trim(' ', '-', '–', '—', ':', ','), "")
        val words = Regex("[\\p{L}\\p{N}]+(?:'[\\p{L}\\p{N}]+)?").findAll(x.lowercase()).map { it.value }.toList()
        if (words.none { it !in GENERIC } || words.size > 6) return ""
        if (kind == "song" && !article && words.count { it != "the" && it != "a" && it != "an" } < 2) return ""
        return Regex("^(the|a|an)\\s+", I).replace(x, "")
    }

    /** What a song belongs to, out of its album ("... Original Soundtrack") or its title ("X Parody", "(from X)"), or null. */
    fun themeOf(title: String, album: String = ""): Theme? {
        for ((n, s) in listOf(album, title).withIndex()) {
            FROM_WORK.find(s)?.let { m -> workName(m.groupValues[1]).takeIf { it.isNotEmpty() }?.let { return Theme(it, "soundtrack") } }
            if (n == 0 && THEME_ALBUM.containsMatchIn(s)) workName(s).takeIf { it.isNotEmpty() }?.let { return Theme(it, "soundtrack") }
        }
        for (rx in FAN_TITLE) rx.find(title)?.let { m ->
            val kind = m.groupValues[3].lowercase()
            fanName(m.groupValues[2], kind, m.groupValues[1].isNotEmpty()).takeIf { it.isNotEmpty() }?.let { return Theme(it, kind) }
        }
        for (tag in Regex("#([\\p{L}\\p{N}_]{6,})").findAll(title)) {
            val parts = Regex("[A-Z][a-z0-9]*|[a-z0-9]+").findAll(tag.groupValues[1]).map { it.value }.toList()
            if (parts.size >= 2 && parts.last().lowercase() in FAN_KINDS && parts[0].length >= 4 && parts[0].lowercase() !in GENERIC)
                return Theme(parts[0], parts.last().lowercase())
        }
        return null
    }

    private fun wordsOf(s: String): Set<String> {
        var t = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFKD).lowercase(), "")
        t = Regex("['’‘ʼ`®™]").replace(t, "")
        return Regex("[\\p{L}\\p{N}]+").findAll(t).map { it.value }.toSet()
    }

    /** Whether a song's title or album has every word of the theme's name. */
    fun namesTheme(title: String, album: String, theme: String): Boolean {
        val want = wordsOf(theme)
        return want.isNotEmpty() && wordsOf("$title $album").containsAll(want)
    }

    /** Whether a row of a fan-song search names the kind of song but not the theme: an instrumental "FREESTYLE BEAT". */
    fun offTheme(t: Cand, theme: Theme): Boolean =
        wordsOf(theme.kind).any { it in wordsOf("${t.title} ${t.album}") } && !namesTheme(t.title, t.album, theme.name)

    private val SCRIPTS = listOf("hangul" to "HANGUL", "cjk" to "CJK", "kana" to "HIRAGANA", "kana" to "KATAKANA",
        "cyrillic" to "CYRILLIC", "arabic" to "ARABIC", "hebrew" to "HEBREW", "greek" to "GREEK", "thai" to "THAI",
        "devanagari" to "DEVANAGARI", "latin" to "LATIN")

    /** The dominant writing system of a text, by character counts, or "". */
    private fun scriptOf(text: String): String {
        val tally = LinkedHashMap<String, Int>()
        text.codePoints().forEach { cp ->
            if (!Character.isLetter(cp)) return@forEach
            val name = Character.getName(cp) ?: return@forEach
            SCRIPTS.firstOrNull { it.second in name }?.let { tally[it.first] = (tally[it.first] ?: 0) + 1 }
        }
        return tally.maxByOrNull { it.value }?.key.orEmpty()
    }

    /** The writing system a song's title is in, else its artist's; kana counts with CJK. */
    fun script(title: String, artist: String): String =
        scriptOf(title).ifEmpty { scriptOf(artist) }.let { if (it == "kana") "cjk" else it }
    fun script(t: Cand) = script(t.title, t.artist)

    /** The writing systems a run from a song keeps: Latin and the song's own. */
    fun alphabets(title: String, artist: String): Set<String> = setOf("latin", "", script(title, artist))
}
