package lyrics.sources

import lyrics.document.writeWhole
import kotlinx.serialization.json.*
import java.io.File

/**
 * The answer for a track, kept on disk between runs.
 *
 * Ported from `_store`, `_cached`, `_touch` and `sweep` in
 * `aligner/lyric_sources.py`. Without it every launch asks nine providers
 * about a song it has already been told the answer for -- and on a phone that
 * is not merely wasteful: on a train, with the music coming out of a file on
 * the phone, there is nothing to ask and the words simply never arrive.
 *
 * **What is stored is the answer AND the question.** `names` and `bar` are
 * what was asked -- which sources were allowed to speak and what quality was
 * good enough to stop at -- and a record whose question differs cannot be
 * reused: a walk that stopped early because one source had word timing reads
 * back as "nobody has anything" to a later ask that really did want to know.
 * `people` is the rest of the question: who was being refused and who
 * preferred while it was decided.
 *
 * **Two ages, for two kinds of answer.** A MISS ages from when it was taken --
 * six hours after a provider said no, asking again is worth the round trip. A
 * HIT ages from when it was last USED, so a song in rotation keeps its words
 * for as long as it stays in rotation and only a month of silence lets go.
 */

/** Bumped when the shape of what is stored changes. */
const val CACHE_REV = 3  // 3: drops misses from asking Spicy by the stand-in id

private const val MISS_TTL = 6 * 3600 * 1000L
private const val HIT_TTL = 30L * 86400 * 1000L

/** One remembered answer. */
data class Kept(
    val doc: JsonObject?,
    val source: String,
    /** What the blend or the source called itself, for the credit line. */
    val from: String,
    val quality: String,
    /** False where a source that failed when this was asked could still beat it: shown, and asked about again. */
    val settled: Boolean = true,
)

/** Whether an answer from [source] stands though the sources in [missed] failed: only word timing from one above them all. */
internal fun stands(quality: String, source: String, names: List<String>, missed: List<String>): Boolean {
    val gone = missed.filter { it in names }
    if (gone.isEmpty()) return true
    if (quality != "syllable" || source !in names) return false
    return gone.all { names.indexOf(it) > names.indexOf(source) }
}

class DocCache(private val dir: File) {

    private fun at(tid: String): File =
        File(dir, tid.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

    /**
     * The stored answer for [tid], or null where there is not a usable one.
     *
     * [names] and [bar] and [people] are the question; a record that answers a
     * different one is not an answer to this.
     */
    fun read(tid: String, names: List<String>, bar: Int, people: String = ""): Kept? {
        val file = at(tid)
        val rec = runCatching {
            Json.parseToJsonElement(file.readText()).jsonObject
        }.getOrNull() ?: return null
        if ((rec["rev"] as? JsonPrimitive)?.intOrNull != CACHE_REV) return null
        if (rec.strOf("people") != people) return null
        if ((rec["bar"] as? JsonPrimitive)?.intOrNull != bar) return null
        val asked = (rec["names"] as? JsonArray)?.mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        } ?: return null
        if (asked != names) return null

        val now = System.currentTimeMillis()
        val taken = ((rec["at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toLong()
        val doc = rec["doc"] as? JsonObject
        if (doc == null || doc.isEmpty()) {
            // A "nobody has this" note, which is worth keeping for an evening
            // and not for a month.
            return if (now - taken > MISS_TTL) null
                   else Kept(null, rec.strOf("source"), rec.strOf("from"), "none")
        }
        val used = maxOf(taken, runCatching { file.lastModified() }.getOrDefault(0L))
        if (now - used > HIT_TTL) return null
        // Spicy's terms: nothing of theirs kept past SPICY_MAX_AGE from its fetch, used or not.
        if (spicyStale(doc)) { runCatching { file.delete() }; return null }
        // Read is use: the mtime is what a hit ages from.
        runCatching { file.setLastModified(now) }
        val grade = rec.strOf("quality").ifEmpty { quality(doc) }
        val missed = (rec["missed"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return Kept(doc, rec.strOf("source"), rec.strOf("from"), grade,
                    stands(grade, rec.strOf("source"), names, missed))
    }

    /** Whatever document is stored for [tid], asked any way at all -- for searching the words. */
    fun peek(tid: String): JsonObject? = runCatching {
        Json.parseToJsonElement(at(tid).readText()).jsonObject["doc"] as? JsonObject
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /**
     * Whatever is stored for [tid], asked any way at all: what there is to show while nothing can
     * be asked. Never past what Spicy's terms allow.
     */
    fun any(tid: String): Kept? = runCatching {
        val rec = Json.parseToJsonElement(at(tid).readText()).jsonObject
        val doc = (rec["doc"] as? JsonObject)?.takeIf { it.isNotEmpty() && !spicyStale(it) } ?: return null
        Kept(doc, rec.strOf("source"), rec.strOf("from"), rec.strOf("quality").ifEmpty { quality(doc) })
    }.getOrNull()

    /** Remember an answer, what was asked to get it, and the sources that failed meanwhile. Never throws. */
    fun write(tid: String, kept: Kept, names: List<String>, bar: Int,
              people: String = "", missed: Collection<String> = emptyList()) {
        runCatching {
            dir.mkdirs()
            at(tid).writeWhole(buildJsonObject {
                put("rev", CACHE_REV)
                put("at", System.currentTimeMillis().toDouble())
                put("source", kept.source)
                put("from", kept.from)
                put("quality", kept.quality)
                put("names", JsonArray(names.map { JsonPrimitive(it) }))
                put("bar", bar)
                put("people", people)
                if (missed.isNotEmpty()) put("missed", JsonArray(missed.map { JsonPrimitive(it) }))
                kept.doc?.let { put("doc", it) }
            }.toString())
        }
    }

    /**
     * Delete what nothing has asked for in a month. Returns how many went.
     *
     * Nothing else removes a document: a song is a few kilobytes and the whole
     * point is to still be there next time. What ages out is what stopped
     * being listened to, plus the six-hour notes.
     */
    fun sweep(): Int {
        val now = System.currentTimeMillis()
        var gone = 0
        val files = runCatching { dir.listFiles() }.getOrNull() ?: return 0
        for (f in files) {
            if (!f.name.endsWith(".json")) continue
            val rec = runCatching {
                Json.parseToJsonElement(f.readText()).jsonObject
            }.getOrNull()
            val stale = if (rec == null) true else {
                val taken = ((rec["at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toLong()
                val doc = rec["doc"] as? JsonObject
                if (doc == null || doc.isEmpty()) now - taken > MISS_TTL
                else now - maxOf(taken, f.lastModified()) > HIT_TTL || spicyStale(doc)
            }
            if (stale && runCatching { f.delete() }.getOrDefault(false)) gone++
        }
        return gone
    }
}

private fun JsonObject.strOf(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull ?: ""
