import lyrics.player.Autoplay
import lyrics.player.AutoSources
import lyrics.player.Autoplay.Cand
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoplayTest {
    @Test fun normDropsVersionsAndFeatures() {
        assertEquals("blinding lights", Autoplay.norm("Blinding Lights - Remastered 2020"))
        assertEquals("starboy", Autoplay.norm("Starboy (feat. Daft Punk)"))
        assertEquals("vampp", Autoplay.norm("vämpp"))
        assertEquals("dont stop", Autoplay.norm("Don't Stop"))
        assertEquals("exorcist", Autoplay.titleOf("アクマバライ - Exorcist"))
        assertEquals("the weeknd", Autoplay.artistOf("The Weeknd, Daft Punk"))
    }

    @Test fun fuseLetsAgreementLead() {
        val a = listOf(Cand("One", "A"), Cand("Two", "B"), Cand("Three", "C"))
        val b = listOf(Cand("Three", "C"), Cand("Four", "D"))
        val got = Autoplay.fuse(listOf(a, b), listOf(1.0, 1.0), listOf("a", "b"))
        assertEquals("Three", got.first().title)
        assertEquals(4, got.size)
        assertEquals("a", got.first { it.title == "One" }.src)
    }

    @Test fun fuseLeavesOutDroppedWithoutLosingRank() {
        val a = listOf(Cand("Heard", "A"), Cand("New", "B"))
        val got = Autoplay.fuse(listOf(a), listOf(1.0), listOf("a"), drop = { it.title == "Heard" })
        assertEquals(listOf("New"), got.map { it.title })
        assertEquals(1.0 / Autoplay.RRF_K, got.first().fused!!, 1e-9)
    }

    @Test fun pickCapsArtistsAndNeverRepeatsOneInARow() {
        val cands = (1..30).map { Cand("Song $it", "Artist ${it % 10}") }
        val fused = Autoplay.fuse(listOf(cands), listOf(1.0), listOf("x"))
        val got = Autoplay.pick(fused, 25, "Seed", emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(), rnd = Random(1))
        val per = got.groupingBy { it.artist }.eachCount()
        assertTrue(per.values.all { it <= Autoplay.PER_ARTIST })
        assertTrue(got.zipWithNext().none { (x, y) -> x.artist == y.artist })
    }

    @Test fun aSecondTopUpCountsWhatTheFirstQueued() {
        val cands = Autoplay.fuse(listOf((1..8).map { Cand("A$it", "Alpha") } + (1..3).map { Cand("B$it", "Beta") }),
                                  listOf(1.0), listOf("x"))
        val got = Autoplay.pick(cands, 10, "Seed", emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(),
                                rnd = Random(2), queued = mapOf("alpha" to 2), lastQueued = "beta")
        assertEquals(0, got.count { it.artist == "Alpha" })
        assertTrue(got.all { it.artist == "Beta" } && got.size <= Autoplay.PER_ARTIST)
    }

    @Test fun pickSkipsHeardTitlesBannedAndTwiceSkipped() {
        val cands = Autoplay.fuse(listOf(listOf(
            Cand("Heard (Live)", "A"), Cand("Banned", "B"), Cand("Skipped", "C"), Cand("Fine", "D"))), listOf(1.0), listOf("x"))
        val got = Autoplay.pick(cands, 10, "", heardTitles = setOf("heard"), heardSongs = emptySet(),
            banned = setOf("banned|b"), liked = emptySet(), favourites = emptyMap(),
            skipped = mapOf("c" to Autoplay.SKIPS_OUT))
        assertEquals(listOf("Fine"), got.map { it.title })
    }

    /** As the desktop's: a month out, a liked one a week; and what is played often comes lower. */
    @Test fun playedLatelyRestsAndPlayedOftenComesLower() {
        val now = 1_766_700_000.0; val day = 86400.0
        val past = Autoplay.history(listOf(
            Triple("New", "A", now - 29 * day), Triple("Old", "B", now - 90 * day), Triple("Old", "B", now - 31 * day),
            Triple("Liked New", "C", now - 6 * day), Triple("Liked Old", "D", now - 8 * day)))
        assertEquals(Autoplay.Past(now - 31 * day, 2), past["old|b"])
        assertEquals(setOf("new|a", "liked new|c"), Autoplay.resting(past, setOf("liked new|c", "liked old|d"), now))
        // Side by side in a list, a song played 63 times (6 points) falls behind the next five.
        val cands = Autoplay.fuse(listOf((1..8).map { Cand("S$it", "Artist$it") }), listOf(1.0), listOf("x"))
        fun order(p: Map<String, Autoplay.Past>) = Autoplay.pick(cands, 8, "", emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(),
            rnd = Random(4), past = p).indexOfFirst { it.title == "S1" }
        assertEquals(0, order(emptyMap()))
        assertTrue(order(mapOf("s1|artist1" to Autoplay.Past(now, 63))) >= 4)
    }

    @Test fun aCreditLineIsAskedForUncutFirst() {
        assertEquals(listOf("Earth, Wind & Fire", "Earth", "Wind & Fire", "Wind", "Fire"), AutoSources.creditNames("Earth, Wind & Fire"))
        assertEquals("Tyler, The Creator", AutoSources.creditNames("Tyler, The Creator")[0])
        assertEquals(listOf("Of Mice & Men", "Of Mice", "Men"), AutoSources.creditNames("Of Mice & Men"))
        assertEquals(listOf("Dimitri Vegas & Like Mike, Ne-Yo", "Dimitri Vegas & Like Mike", "Ne-Yo"),
                     AutoSources.creditNames("Dimitri Vegas & Like Mike, Ne-Yo").take(3))
        assertEquals(listOf("Drake", "Rihanna"), AutoSources.creditNames("Drake feat. Rihanna"))
    }

    @Test fun seedArtistComesOnceEarlyThenWaits() {
        val seedSongs = (1..5).map { Cand("S$it", "Seed") }
        val others = (1..10).map { Cand("O$it", "Other$it") }
        val cands = Autoplay.fuse(listOf(seedSongs + others), listOf(1.0), listOf("x"))
        val got = Autoplay.pick(cands, 12, "Seed", emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(), rnd = Random(3))
        val at = got.withIndex().filter { it.value.artist == "Seed" }.map { it.index }
        assertTrue(at.size <= Autoplay.PER_ARTIST)
        if (at.size == 2) assertTrue(at[1] - at[0] >= Autoplay.SEED_SHARE)
    }

    @Test fun strayNeedsLongListsThatDisagree() {
        val kids = (1..25).map { Cand("K$it", "Kid$it") }
        val pop = (1..25).map { Cand("P$it", "Pop$it") }
        assertTrue(Autoplay.stray(kids, pop))
        assertFalse(Autoplay.stray(pop, pop))
        assertFalse(Autoplay.stray(kids.take(5), pop))
    }

    @Test fun srcNetCountsSkipsBeyondHeard() {
        val t = mapOf("yt:x" to intArrayOf(3, 1))
        assertEquals(2, Autoplay.srcNet(t, "yt:x"))
        assertEquals(0, Autoplay.srcNet(t, "dz:y"))
    }
}
