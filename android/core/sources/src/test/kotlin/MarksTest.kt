package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The gates, against the desktop's answers for 132 documents.
 *
 * `blended` is the one that matters most: it decides whether `no_overlap`
 * touches a document at all, and getting it wrong does not throw or look
 * broken -- it quietly clips a syllable somebody measured by hand.
 */
class MarksTest {

    @Test
    fun theGatesAgreeWithTheDesktop() {
        if (Goldens.skip("marks.json")) return
        val rows = Goldens.load("marks.json")

        val faults = mutableListOf<String>()
        var blendedYes = 0
        for (row in rows) {
            val o = row.jsonObject
            val name = o["file"]!!.jsonPrimitive.content
            val marks = o["marks"]!!.jsonObject
            // The fixture keeps the document under passes.json; here only the
            // verdicts are compared, so the document is looked up by name.
            val doc = docFor(name) ?: continue

            for ((what, want) in marks) {
                val got = when (what) {
                    "blended" -> blended(doc)
                    "lifted" -> lifted(doc)
                    "lrc_shaped" -> lrcShaped(doc)
                    "needs_adlibs" -> needsAdlibs(doc)
                    else -> continue
                }
                if (got != want.jsonPrimitive.boolean) {
                    faults.add("$name $what: wanted ${want.jsonPrimitive.boolean}, got $got")
                }
            }
            if (marks["blended"]!!.jsonPrimitive.boolean) blendedYes++
        }

        println("  marks: ${rows.size} document(s), $blendedYes blended, " +
            "${faults.size} fault(s)")
        faults.take(15).forEach { println("    $it") }
        assertEquals(0, faults.size, "the shaping gates disagree with the desktop")
        assertTrue(blendedYes > 0,
                   "no blended documents in the corpus -- the gate is untested")
    }

    /** Documents come from passes.json, which keeps each one whole. */
    private val docs: Map<String, JsonObject> by lazy {
        if (!Goldens.have("passes.json")) emptyMap()
        else Goldens.load("passes.json").associate {
            val o = it.jsonObject
            o["file"]!!.jsonPrimitive.content to o["before"]!!.jsonObject
        }
    }

    private fun docFor(name: String) = docs[name]

    /**
     * A hand-timed file is one hand's measurement, and must never read as a
     * blend -- that is the whole of what the narrowing turns on.
     */
    @Test
    fun nothingHandTimedReadsAsABlend() {
        if (Goldens.skip("marks.json")) return
        val rows = Goldens.load("marks.json")
        val hand = rows.filter { it.jsonObject["source"]!!.jsonPrimitive.content == "ttml" }
        assertTrue(hand.isNotEmpty(), "no hand-timed files in the corpus")
        val wrong = hand.filter { it.jsonObject["marks"]!!.jsonObject["blended"]!!.jsonPrimitive.boolean }
        assertEquals(0, wrong.size,
            "hand-timed files read as blends: ${wrong.map { it.jsonObject["file"] }}")
        println("  ${hand.size} hand-timed file(s), none reading as a blend")
    }
}
