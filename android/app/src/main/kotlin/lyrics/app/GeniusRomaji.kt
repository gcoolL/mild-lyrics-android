package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.sources.GeniusRoman
import lyrics.sources.OkHttp
import lyrics.sources.Walk
import lyrics.sources.findRomanization
import lyrics.syllables.Row
import org.json.JSONObject
import java.io.File

/**
 * A romanisation from Genius, under our own lines -- the desktop's
 * `genius_auto`. A song in Japanese, Korean or Chinese is looked up once
 * (hit or miss, the answer is kept), the romanised page is aligned onto our
 * lead lines, and each aligned line's reading replaces the dictionary's.
 *
 * Kept per track on disk, so it costs one search per song ever.
 */
class GeniusRomaji(context: Context) {
    private val dir = File(context.filesDir, "genius-roman").apply { mkdirs() }
    private val held = HashMap<String, Map<Int, String>>()

    private fun file(tid: String) = File(dir, tid.replace(Regex("[^A-Za-z0-9._-]"), "_").take(100) + ".json")

    fun known(tid: String): Map<Int, String>? = held[tid] ?: runCatching {
        val o = JSONObject(file(tid).readText())
        o.keys().asSequence().associate { it.toInt() to o.getString(it) }.also { held[tid] = it }
    }.getOrNull()

    suspend fun fetch(tid: String, title: String, artist: String, ours: List<String>, token: String): Map<Int, String> =
        withContext(Dispatchers.IO) {
            known(tid)?.let { return@withContext it }
            val walk = Walk()
            val got = runCatching { findRomanization(token, title, artist, OkHttp(walk)) }.getOrNull()
            val map = if (got == null) emptyMap() else runCatching { GeniusRoman.align(ours, got.first) }.getOrDefault(emptyMap())
            // A miss is kept too -- only where Genius actually answered, so a
            // failed connection is asked again next time.
            if (got != null || walk.faults.isEmpty()) {
                held[tid] = map
                runCatching { file(tid).writeWhole(JSONObject(map.mapKeys { it.key.toString() }).toString()) }
            }
            map
        }

    companion object {
        private val SCRIPTED = Regex("[぀-ヿ㐀-䶿一-鿿가-힣ᄀ-ᇿ]")

        /** Whether a song has lines a romanisation would help with. */
        fun wanted(rows: List<Row>) = rows.any { SCRIPTED.containsMatchIn(it.text) }

        /** Our lead lines' texts, in order -- what the alignment is against. */
        fun ours(rows: List<Row>) = rows.filter { !it.background }.map { it.text }

        /** Lay the aligned readings over the lead rows; untouched rows keep the dictionary's. */
        fun apply(rows: List<Row>, map: Map<Int, String>): List<Row> {
            if (map.isEmpty()) return rows
            var lead = -1
            return rows.map { r ->
                if (r.background) r else {
                    lead++
                    map[lead]?.let { r.copy(textRoman = it, sylsRoman = emptyList()) } ?: r
                }
            }
        }
    }
}
