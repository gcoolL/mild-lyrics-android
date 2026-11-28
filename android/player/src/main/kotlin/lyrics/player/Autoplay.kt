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
    const val LIKED_REST = 20       // a liked song may come back once this many plays have passed
    const val AGREE_MIN = 5         // a song radio with fewer rows by the artist radio's artists is another audience's
    const val AGREE_ROWS = 20       // ...judged only when both lists are this long
    const val STRAY_W = 0.25        // such a radio's weight in fusion
    const val SRC_HALF = 0.5        // a list's weight per skip of its songs beyond those heard through
    const val SRC_SOUR = 2          // ...its heard songs no longer seed at this many net skips
    const val SRC_OUT = 3           // ...and the list is left out at this many

    /** A song a source offered: [yt] is its YouTube video id where the source gave one. */
    data class Cand(
        val title: String, val artist: String, val album: String = "", val art: String = "",
        val length: Double = 0.0, val yt: String = "", val spotify: String = "",
        val hop: Int = 1, val src: String = "", val fused: Double? = null,
    )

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
                val s = w / (k + rank)
                score[key] = (score[key] ?: 0.0) + s
                if (src[key].let { it == null || s > it.second }) src[key] = names.getOrElse(n) { "" } to s
                hop[key] = minOf(hop[key] ?: t.hop, t.hop)
                rank++
            }
        }
        return score.keys.sortedByDescending { score[it] }.map { key ->
            first.getValue(key).copy(fused = score[key], hop = hop[key] ?: 1, src = src[key]?.first ?: "")
        }
    }

    /**
     * Up to [n] songs out of [cands] (best first), varied and new: no other
     * version of a heard title ([heardTitles] holds [keys]), banned keys left
     * out ("*|artist" leaves out the artist), favourite artists nudged.
     */
    fun pick(cands: List<Cand>, n: Int, seedArtist: String, heardTitles: Set<String>, heardSongs: Set<String>,
             banned: Set<String>, liked: Set<String>, favourites: Map<String, Double>,
             skipped: Map<String, Int> = emptyMap(), rnd: Random = Random.Default,
             queued: Map<String, Int> = emptyMap(), lastQueued: String = ""): List<Cand> {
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
            seenTitles.addAll(its)
            val fused = t.fused
            val nudge = if (fused == null) 1.0 else 0.35     // fused: likes and habits tip, they do not lead
            var score = if (fused == null) -rank.toDouble() else fused * FUSED
            score += nudge * 6.0 * (favourites[who] ?: 0.0)
            if (key in liked) score += nudge * 8.0
            score -= SKIP_STEP * (skipped[who] ?: 0)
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
}
