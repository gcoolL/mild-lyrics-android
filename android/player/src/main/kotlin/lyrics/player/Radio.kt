package lyrics.player

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * What to play next, and why.
 *
 * Not shuffle -- a radio that keeps going. Every candidate is scored as a
 * weighted sum of what the listener has actually done, and the queue is
 * SAMPLED from the top of that rather than taken as the argmax, so it is never
 * the same twice.
 *
 * Every term here is a thing the listener did, not a thing a catalogue says.
 * That is the whole design: this phone has no taste graph and no neighbours to
 * compare against, and the one thing it does have is a complete record of what
 * was played, what was skipped, and what followed what.
 */

/** What the listener did with one track. */
data class Play(
    val trackId: Long,
    /** When, in seconds since the epoch. */
    val at: Double,
    /** How much of it was heard, 0..1. */
    val through: Double,
    /** Whether it was skipped rather than left to finish. */
    val skipped: Boolean,
    /** What was playing immediately before it, or -1. */
    val after: Long = -1L,
)

/** How much each thing counts. Changing one of these changes the radio. */
data class Weights(
    val plays: Double = 1.0,
    val completion: Double = 1.2,
    val markov: Double = 1.6,
    val artist: Double = 0.8,
    val album: Double = 0.4,
    val hasLyrics: Double = 0.7,
    /** How much the track just played should sound like the next one. */
    val feel: Double = 0.9,
    val recentPenalty: Double = 3.0,
    /** How long a play takes to count half as much, in days. */
    val halfLifeDays: Double = 30.0,
    /** How many of the last tracks are refused outright. */
    val recentWindow: Int = 40,
    /** How many of one artist may run together. */
    val artistRun: Int = 2,
    /** How many of the best to sample from. */
    val poolSize: Int = 12,
)

class Radio(
    private val weights: Weights = Weights(),
    private val now: () -> Double = { System.currentTimeMillis() / 1000.0 },
    /**
     * Held rather than made per call, and time-seeded by default.
     * `java.util.Random(n)` for small sequential n is nearly the same number
     * every time, so a fresh one per pick would answer the same track again.
     */
    private val random: java.util.Random = java.util.Random(),
) {

    /** Why the last [nextUp] chose what it chose. */
    var lastPick: Scored? = null
        private set

    /**
     * The next track. [recent] is newest first and includes what is queued.
     * [seed] is the track a radio was started from, which it stays near.
     *
     * Sampled with a softmax over the best rather than proportionally to raw
     * scores: with no history every score is about zero, and proportional
     * sampling then drew uniformly from the first dozen tracks in LIBRARY
     * order -- the same twelve songs on every fresh install.
     */
    fun nextUp(
        pool: List<Track>,
        history: List<Play>,
        recent: List<Long>,
        hasLyrics: (Long) -> Boolean = { false },
        feel: (Long) -> Feel? = { null },
        seed: Track? = null,
    ): Track? {
        if (pool.isEmpty()) return null
        val scored = explain(pool, history, recent, hasLyrics, feel, seed)
        if (scored.isEmpty()) return null
        val top = scored.take(max(1, min(weights.poolSize, scored.size)))
        val best = top.first().total
        val w = top.map { exp((it.total - best) / TEMPERATURE) }
        var pick = random.nextDouble() * w.sum()
        for ((i, one) in top.withIndex()) {
            pick -= w[i]
            if (pick <= 0) { lastPick = one; return one.track }
        }
        lastPick = top.first()
        return top.first().track
    }

    fun score(
        pool: List<Track>,
        history: List<Play>,
        recent: List<Long>,
        hasLyrics: (Long) -> Boolean = { false },
        feel: (Long) -> Feel? = { null },
    ): List<Pair<Track, Double>> =
        explain(pool, history, recent, hasLyrics, feel).map { it.track to it.total }

    /**
     * The ranking, with every term kept apart -- so a queue row can say "same
     * tempo, and you always play it after this one" instead of leaving the
     * radio's choice looking like magic.
     */
    fun explain(
        pool: List<Track>,
        history: List<Play>,
        recent: List<Long>,
        hasLyrics: (Long) -> Boolean = { false },
        feel: (Long) -> Feel? = { null },
        seed: Track? = null,
    ): List<Scored> {
        val t = now()
        val halfLife = max(1.0, weights.halfLifeDays) * 86400.0
        val decay = ln(2.0) / halfLife

        val plays = HashMap<Long, Double>()
        val through = HashMap<Long, Pair<Double, Double>>()
        val skips = HashMap<Long, Double>()
        val follows = HashMap<Long, HashMap<Long, Double>>()
        val artistLove = HashMap<String, Double>()
        val albumLove = HashMap<String, Double>()
        val byId = pool.associateBy { it.id }
        for (p in history) {
            val age = exp(-decay * max(0.0, t - p.at))
            // A play counts by how much of it was HEARD: a track skipped
            // after five seconds was not a play of it.
            plays[p.trackId] = (plays[p.trackId] ?: 0.0) + age * p.through
            val (sum, n) = through[p.trackId] ?: (0.0 to 0.0)
            through[p.trackId] = (sum + p.through * age) to (n + age)
            if (p.skipped) skips.merge(p.trackId, age * (1.0 - p.through), Double::plus)
            if (p.after >= 0)
                // What followed what -- and a follower that was skipped is
                // evidence AGAINST the pair, not for it.
                follows.getOrPut(p.after) { HashMap() }
                    .merge(p.trackId, if (p.skipped) -age * 0.5 else age, Double::plus)
            byId[p.trackId]?.let { tr ->
                val w = if (p.skipped) -age else age * p.through.coerceAtLeast(0.25)
                artistLove.merge(tr.artist, w, Double::plus)
                albumLove.merge(tr.album, w, Double::plus)
            }
        }

        // Newest first, distinct: repeating one song must not use up the
        // window. Capped by the library, or a small one locks itself out.
        val order = recent.distinct()
        val window = min(weights.recentWindow, max(1, pool.size / 2))
        val recentSet = order.take(window).toSet()
        // Just outside the window: allowed, but not keen.
        val nearlyRecent = order.drop(window).take(window).toSet()
        val last = order.firstOrNull() ?: -1L
        // What the last few sounded like -- the last one where it has been
        // measured, else the average of those that have.
        val lastFeel = feel(last) ?: order.take(4).mapNotNull(feel).filter { it.tempo > 0 }.let { fs ->
            if (fs.isEmpty()) null else Feel(fs.map { it.tempo }.average(), fs.map { it.loudness }.average(),
                fs.map { it.sure }.average())
        }
        val next = follows[last] ?: HashMap()
        val nextTotal = next.values.sumOf { max(0.0, it) }
        val artistOf = { id: Long -> byId[id]?.artist }
        val runArtist = order.firstOrNull()?.let(artistOf)
        val run = if (runArtist == null) 0 else order.asSequence().map(artistOf).takeWhile { it == runArtist }.count()

        val out = mutableListOf<Scored>()
        for (tr in pool) {
            if (tr.id in recentSet) continue
            if (run >= weights.artistRun && tr.artist == runArtist) continue

            val played = plays[tr.id] ?: 0.0
            val (sum, n) = through[tr.id] ?: (0.0 to 0.0)
            val done = if (n > 0) sum / n else 0.5

            val terms = LinkedHashMap<String, Double>()
            terms["plays"] = weights.plays * ln(1.0 + played)
            terms["completion"] = weights.completion * (done - 0.5) * 2.0
            terms["skips"] = -weights.completion * squash(skips[tr.id] ?: 0.0)
            // Smoothed (k = 2): one observed pair is a hint, not a certainty.
            terms["markov"] = weights.markov * ((next[tr.id] ?: 0.0) / (nextTotal + MARKOV_K))
            terms["artist"] = weights.artist * squash(artistLove[tr.artist] ?: 0.0)
            terms["album"] = weights.album * squash(albumLove[tr.album] ?: 0.0)
            terms["lyrics"] = if (hasLyrics(tr.id)) weights.hasLyrics else 0.0
            terms["feel"] = if (lastFeel != null)
                weights.feel * (nearness(lastFeel, feel(tr.id)) - 0.5) * 2.0 else 0.0
            // A little credit for what has hardly been heard, so the radio is
            // not only ever a loop of the favourites.
            terms["new"] = EXPLORE / kotlin.math.sqrt(1.0 + played)
            // Near the song the radio was started from.
            terms["seed"] = if (seed == null || seed.id == tr.id) 0.0 else
                SEED * ((if (seed.artist == tr.artist) 0.6 else 0.0) + (if (seed.album == tr.album) 0.3 else 0.0) +
                    (nearness(feel(seed.id), feel(tr.id)) - 0.5))
            terms["recent"] = if (tr.id in nearlyRecent) -weights.recentPenalty * 0.25 else 0.0
            terms["run"] = if (run == 1 && tr.artist == runArtist) -weights.artist * 0.5 else 0.0
            // A hair of noise, so equal scores do not fall back to library order.
            val jitter = random.nextDouble() * 1e-3
            out.add(Scored(tr, terms.values.sum() + jitter, terms))
        }
        out.sortByDescending { it.total }
        return out
    }

    /** A signed count pressed into -1..1, so one favourite cannot run away. */
    private fun squash(x: Double): Double = x / (1.0 + Math.abs(x))

    private companion object {
        const val TEMPERATURE = 0.5
        const val MARKOV_K = 2.0
        const val EXPLORE = 0.35
        const val SEED = 0.8
    }
}

/** One candidate, its total, and what each term gave it. */
data class Scored(val track: Track, val total: Double, val terms: Map<String, Double>) {
    /** The two strongest reasons, as words; empty when nothing stood out. */
    fun why(): String {
        val said = mapOf(
            "plays" to "you play it a lot",
            "completion" to "you play it through",
            "markov" to "you often play it after this one",
            "artist" to "an artist you keep coming back to",
            "album" to "from an album you like",
            "lyrics" to "it has lyrics",
            "feel" to "sounds like what just played",
            "new" to "you have hardly heard it",
            "seed" to "near the song this radio started from",
        )
        return terms.entries.filter { it.value > 0.15 }
            .sortedByDescending { it.value }.take(2)
            .mapNotNull { said[it.key] }
            .joinToString(", and ")
            .replaceFirstChar { it.uppercase() }
    }
}
