package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.payload

/**
 * The questions the shaping asks about a document before it acts on it.
 *
 * Ported from `aligner/lyric_sources.py`. None of these read the words -- they
 * read the marks a document picked up on its way here, which is the only
 * honest way to ask who wrote its timings. Both the cache envelope and the
 * inner document are scanned, because either can carry them.
 */

/** The providers that hand their lyrics over LRC-shaped -- the desktop's `CJK_MAKERS`. */
val CJK_MAKERS = listOf("qq", "kugou", "kuwo", "netease")

private val BLEND_NAMES = setOf("blend", "kublend", "neblend", "triblend", "kutriblend", "kwblend", "kwtriblend")
private val CJK_SOURCES = CJK_MAKERS.toSet() + BLEND_NAMES
private val CJK_VIA = Regex(CJK_MAKERS.joinToString("|"), RegexOption.IGNORE_CASE)

private fun JsonObject.mark(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""

private fun JsonObject.truthy(key: String): Boolean {
    val p = this[key] as? JsonPrimitive ?: return false
    if (p is JsonNull) return false
    p.booleanOrNull?.let { return it }
    p.doubleOrNull?.let { return it != 0.0 }
    return p.content.isNotEmpty()
}

/** The envelope and the document inside it, in that order. */
private fun both(doc: JsonObject?): List<JsonObject> =
    listOf(doc ?: JsonObject(emptyMap()), payload(doc))

/**
 * Whether NetEase, QQ Music or Kugou had a hand in this document.
 *
 * Three marks, because that hand can arrive by three routes: `_source` is the
 * provider the walk settled on, `_alone` is the one a blend stood down to, and
 * `_via` names the upstream a proxy answered from.
 *
 * A grafted document is deliberately not one of them: there NetEase lends its
 * word timings and nothing else, and the lines on screen are somebody else's.
 */
fun lrcShaped(doc: JsonObject?): Boolean {
    for (d in both(doc)) {
        val alone = d.mark("_alone")
        if (alone.isNotEmpty()) return alone in CJK_MAKERS
        if (d.mark("_source") in CJK_SOURCES) return true
        if (CJK_VIA.containsMatchIn(d.mark("_via"))) return true
    }
    return false
}

/**
 * Whether these lines were line-synced until somebody lent them words.
 *
 * Written where it happens rather than worked out here: by the time a document
 * reaches this it no longer remembers.
 */
fun lifted(doc: JsonObject?): Boolean = both(doc).any { it.truthy("_lifted") }

/**
 * Whether this document's timings were stitched together from more than one
 * source.
 *
 * `_via` names the makeup a blend wrote out -- "Apple Music + QQ Music" -- so
 * more than one part in it is the mark of a blend. `_lifted` is the same answer
 * arriving another way.
 *
 * `_alone` is read first and answers no: it is written where a blend stood down
 * and handed over one donor's own document, and that document is one source's
 * work however close it came to being a blend.
 *
 * A document nobody blended carries none of these -- a file off disk, a
 * provider's own answer, a lyric somebody timed by hand -- and its ends are its
 * author's measurements.
 */
fun blended(doc: JsonObject?): Boolean {
    for (d in both(doc)) {
        if (d.mark("_alone").isNotEmpty()) return false
        if (d.truthy("_lifted") || " + " in d.mark("_via")) return true
    }
    return false
}

/**
 * Whether this document's ad-libs are still written into its lyric.
 *
 * Two ways they can be, different faults with the same shape: an LRC-shaped
 * document has nowhere to put a second voice at all, and a lifted one had no
 * word groups to hang a background on until a donor lent it a clock.
 *
 * Still not "repair everything": a document that marks its own backgrounds is
 * believed, whoever wrote it.
 */
fun needsAdlibs(doc: JsonObject?): Boolean = lrcShaped(doc) || lifted(doc)
