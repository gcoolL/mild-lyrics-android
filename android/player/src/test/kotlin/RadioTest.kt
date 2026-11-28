package lyrics.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The radio, checked against what it claims to do.
 *
 * No desktop fixture for this one: the recommendation algorithm is new work,
 * not a port -- the desktop has no built-in player and nothing to recommend
 * from. So the tests are the claims in its own docstring, each one written so
 * it fails if the term it is about is removed.
 */
class RadioTest {

    private fun track(id: Long, artist: String = "A", album: String = "X") =
        Track(id, "uri$id", "song $id", artist, album, id, 180.0, 2020, id.toInt())

    private val now = 1_700_000_000.0
    private fun radio(seed: Long = 7) =
        Radio(now = { now }, random = java.util.Random(seed))

    @Test
    fun playsWhatHasBeenPlayed() {
        val pool = (1L..6L).map { track(it) }
        val history = listOf(
            Play(3, now - 3600, 1.0, false),
            Play(3, now - 7200, 1.0, false),
            Play(3, now - 10800, 1.0, false),
        )
        val best = radio().score(pool, history, emptyList()).first().first
        assertEquals(3L, best.id, "the one played three times should lead")
    }

    @Test
    fun aPlayFromLastYearCountsLessThanOneFromThisMorning() {
        val pool = listOf(track(1), track(2))
        val old = List(6) { Play(1, now - 365 * 86400.0, 1.0, false) }
        val fresh = listOf(Play(2, now - 3600, 1.0, false))
        val got = radio().score(pool, old + fresh, emptyList()).first().first
        assertEquals(2L, got.id,
                     "six plays a year ago should not beat one this morning")
    }

    @Test
    fun aSkipIsEvidenceAgainst() {
        val pool = listOf(track(1, artist = "Liked"), track(2, artist = "Skipped"))
        val history = listOf(
            Play(1, now - 3600, 0.98, skipped = false),
            Play(2, now - 3600, 0.05, skipped = true),
        )
        val scored = radio().score(pool, history, emptyList()).toMap()
        assertTrue(scored[pool[0]]!! > scored[pool[1]]!!,
                   "a track skipped at five per cent should not outrank one heard whole")
    }

    @Test
    fun itFollowsWhatActuallyFollowedWhat() {
        val pool = (1L..8L).map { track(it) }
        // Whenever 1 played, 5 came next. Nothing else has a pattern.
        val history = (1..6).map { Play(5, now - it * 3600.0, 1.0, false, after = 1) } +
            (1..6).map { Play(1, now - it * 3600.0 - 60, 1.0, false) }
        val best = radio().score(pool, history, recent = listOf(1L)).first().first
        assertEquals(5L, best.id, "the track that always follows 1 should lead after 1")
    }

    @Test
    fun theLastFortyAreRefusedOutright() {
        // Distinct artists, or the artist-run rule refuses them as well and
        // this would be testing two things at once.
        // A library of a hundred: the window is its full forty. (A small one
        // has the window capped at half of it, so it cannot lock itself out.)
        val pool = (1L..100L).map { track(it, artist = "A$it") }
        val recent = (1L..40L).toList()
        val got = radio().score(pool, emptyList(), recent).map { it.first.id }
        assertTrue(got.none { it in recent },
                   "a track played in the last forty should not be offered")
        assertEquals(60, got.size)
    }

    @Test
    fun oneArtistCannotTakeAThirdTurn() {
        val pool = (1L..6L).map { track(it, artist = if (it <= 3) "Same" else "Other") }
        // The last two played were both "Same".
        val got = radio().score(pool, emptyList(), recent = listOf(1L, 2L))
        assertTrue(got.none { it.first.artist == "Same" },
                   "a third song by the same artist in a row should be refused")
        assertTrue(got.isNotEmpty(), "and the others should still be there")
    }

    @Test
    fun aTrackWithWordsIsPreferredWhereNothingElseSeparatesThem() {
        val pool = listOf(track(1), track(2))
        val got = radio().score(pool, emptyList(), emptyList(),
                                hasLyrics = { it == 2L }).first().first
        assertEquals(2L, got.id, "this app is for the words")
    }

    @Test
    fun aQueueIsNeverTheSameTwice() {
        val pool = (1L..40L).map { track(it, artist = "A$it") }
        // Drawn repeatedly from ONE radio, not once each from twelve seeded
        // ones. `java.util.Random(n).nextDouble()` for small sequential n is
        // very nearly the same number every time -- the seed is scrambled by
        // a single multiply, and twelve consecutive seeds land in the same
        // bucket. Asking twelve seeded radios once each measured that, not
        // the sampler.
        val r = radio()
        val a = (1..24).map { r.nextUp(pool, emptyList(), emptyList())?.id }
        println("  radio: picked ${a.filterNotNull().toSet().sorted()}")
        assertTrue(a.toSet().size > 1,
                   "sampling from the top should not answer the same every time")
    }

    @Test
    fun anEmptyLibraryAnswersNothingRatherThanThrowing() {
        assertEquals(null, radio().nextUp(emptyList(), emptyList(), emptyList()))
    }

    @Test
    fun theRadioFollowsATrackWithSomethingThatSoundsLikeIt() {
        // Two tracks the listener has never played, alike in everything the
        // other terms can see. The only thing telling them apart is that one
        // of them is the same speed as what just finished.
        val pool = listOf(track(1, "One"), track(2, "Two"), track(3, "Three"))
        val feel = mapOf(
            1L to Feel(128.0, -9.0, 1.0),
            2L to Feel(126.0, -9.5, 1.0),
            3L to Feel(96.0, -20.0, 1.0))
        val got = Radio(now = { 0.0 }).score(
            pool, emptyList(), listOf(1L), feel = { feel[it] })
        assertEquals(2L, got.first().first.id)
    }

    @Test
    fun aTrackNobodyHasMeasuredIsNeitherHelpedNorHurt() {
        // The term is centred, so an unscanned library scores zero here rather
        // than half a point each -- otherwise measuring the library would
        // change every OTHER term's balance as a side effect.
        val pool = listOf(track(1, "One"), track(2, "Two"))
        val plain = Radio(now = { 0.0 }).score(pool, emptyList(), listOf(1L))
        val measured = Radio(now = { 0.0 }).score(
            pool, emptyList(), listOf(1L), feel = { null })
        // Within the tie-breaking jitter, which is a thousandth at most.
        assertEquals(plain.first().second, measured.first().second, 2e-3)
    }
}
