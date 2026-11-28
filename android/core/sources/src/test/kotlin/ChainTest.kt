package lyrics.sources

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Where the blends sit in the walk, and whether they get asked at all.
 *
 * The engine itself is covered by `BlendTest` against the desktop's own
 * answers; this is the glue -- which blend goes where in an order the reader
 * wrote, and that a blend is only reached when the lines on the table are not
 * word-timed already.
 */
class ChainTest {

    @Test
    fun aBlendSitsJustAboveTheHighestDonorItBorrowsFrom() {
        // apple, amll, unison, netease, kugou, qq, lrclib, mxm, genius
        assertEquals(
            listOf("kutriblend", "triblend", "kwtriblend", "neblend", "kublend", "blend", "kwblend"),
            blendOrder(DEFAULT_ORDER),
            "the default order puts the NetEase-timed blends first")

        // A reader who ranks QQ Music above NetEase gets QQ-timed blends first,
        // and the three-ways follow whichever of the two they put on top.
        val qqFirst = listOf(Source.APPLE, Source.QQ, Source.KUGOU,
                             Source.NETEASE, Source.LRCLIB)
        assertEquals(
            listOf("blend", "kublend", "triblend", "kutriblend", "kwtriblend", "neblend", "kwblend"),
            blendOrder(qqFirst),
            "the timing donor decides, not the best-ranked of all of them")

        // A blend carrying a filler goes ahead of the same blend without one:
        // it can only cover more of the song. Both are NetEase-timed, so the
        // first element of the rank ties and the count breaks it.
        val three = blendRank(DEFAULT_ORDER, "triblend")
        val two = blendRank(DEFAULT_ORDER, "neblend")
        assertEquals(three.first, two.first, "both are timed by NetEase")
        assertTrue(three.second < two.second, "the filler should win the tie")
    }

    /** A real base-and-donor pair out of the blend fixture. */
    private fun pair(): Pair<JsonObject, JsonObject>? {
        if (Goldens.skip("blend.json")) return null
        val rows = Json.parseToJsonElement(
            File("src/test/resources/goldens/blend.json").readText()).jsonArray
        for (row in rows) {
            val o = row.jsonObject
            val base = o["base"] as? JsonObject ?: continue
            val timing = o["timing"] as? JsonObject ?: continue
            if (quality(timing) == "syllable" && quality(base) == "syllable")
                return base to timing
        }
        return null
    }

    @Test
    fun theBlendIsReachedOnlyWhenTheLinesAreNotWordTimedAlready() {
        val (base, timing) = pair() ?: return

        // Word-timed lines on the table: nothing a blend can add, and the walk
        // stopped before the donors were even asked.
        val settled = Found(base, Source.APPLE,
                            listOf(Answer(Source.APPLE, base, "syllable")), emptyMap())
        assertEquals(base, withBlends(settled).doc,
                     "a blend should not displace word-timed lines")

        // The same base dropped to its line stamps -- which is the shape the
        // blend exists for -- with a word-timed donor underneath it.
        val bare = deword(base)
        val walked = Found(bare, Source.APPLE, listOf(
            Answer(Source.APPLE, bare, quality(bare)),
            Answer(Source.QQ, timing, quality(timing)),
        ), emptyMap())
        val got = withBlends(walked)
        println("  chain: base ${quality(bare)}, donor ${quality(timing)} -> " +
            "${quality(got.doc)} via ${got.tried.last().why}")
        assertEquals("syllable", quality(got.doc),
                     "the donor's word timing should have come through")
        assertTrue(got.tried.any { it.why.startsWith("blend:") },
                   "no blend was tried at all")
    }
}
