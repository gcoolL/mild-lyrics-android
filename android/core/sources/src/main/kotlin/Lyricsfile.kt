package lyrics.sources

import kotlinx.serialization.json.*
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.AliasEvent
import org.snakeyaml.engine.v2.schema.CoreSchema

/** Bytes; LRCLIB's run to a few tens of KB. */
private const val LYRICSFILE_MAX = 1 shl 20
/** Seconds: a line's last word with no end anywhere to borrow. */
private const val LAST_WORD = 2.0

/**
 * A Lyricsfile 1.0 (LRCLIB's `lyricsfile`) as a word-timed document, the
 * desktop's `parse_lyricsfile`: null when it is not 1.0, holds no timed words,
 * or cannot be read. Words carry only starts as a rule: each ends where the
 * next begins, the last at the line's end. Lines without words come in
 * line-timed. Duplicate keys and aliases are refused, as the format asks.
 */
fun parseLyricsfile(text: String): JsonObject? {
    if (text.isBlank() || text.toByteArray().size > LYRICSFILE_MAX) return null
    val settings = LoadSettings.builder().setAllowDuplicateKeys(false).setSchema(CoreSchema()).build()
    val y = runCatching {
        if (Parse(settings).parseString(text).any { it is AliasEvent }) return null
        Load(settings).loadFromString(text) as? Map<*, *>
    }.getOrNull() ?: return null
    if (y["version"] != "1.0") return null
    if ((y["metadata"] as? Map<*, *>)?.get("instrumental") == true) return null
    fun ms(v: Any?): Double? = (v as? Number)?.takeIf { it is Int || it is Long }?.toLong()?.takeIf { it >= 0 }?.let { it / 1000.0 }

    class Word(val text: String, val start: Double, val end: Double?)
    class Line(val start: Double, val end: Double?, val text: String, val words: List<Word>)
    val lines = (y["lines"] as? List<*>).orEmpty().mapNotNull { l ->
        val ln = l as? Map<*, *> ?: return@mapNotNull null
        val body = ln["text"] as? String ?: return@mapNotNull null
        val start = ms(ln["start_ms"]) ?: return@mapNotNull null
        val words = (ln["words"] as? List<*>).orEmpty().mapNotNull { w ->
            val m = w as? Map<*, *> ?: return@mapNotNull null
            val t = (m["text"] as? String)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            ms(m["start_ms"])?.let { Word(t, it, ms(m["end_ms"])) }
        }
        Line(start, ms(ln["end_ms"])?.takeIf { it >= start }, body, words)
    }.sortedBy { it.start }

    val items = mutableListOf<JsonObject>()
    val plain = mutableListOf<JsonObject>()
    for ((i, l) in lines.withIndex()) {
        val next = lines.drop(i + 1).firstOrNull { it.start > l.start }?.start
        if (l.words.isEmpty()) {
            if (l.text.isNotBlank()) plain.add(buildJsonObject {
                put("Text", l.text.trim()); put("StartTime", l.start)
                put("EndTime", l.end ?: next?.let { minOf(it, l.start + 10.0) } ?: (l.start + 6.0))
            })
            continue
        }
        val timed = l.words.mapIndexed { k, w ->
            val end = w.end?.takeIf { it >= w.start }
                ?: l.words.drop(k + 1).filter { it.start > w.start }.minOfOrNull { it.start }
                ?: l.end?.takeIf { it > w.start }
                ?: next?.takeIf { it > w.start }?.let { minOf(it, w.start + LAST_WORD) } ?: (w.start + LAST_WORD)
            Triple(w.text, w.start, end)
        }
        if (timed.joinToString("") { it.first }.isBlank()) continue
        stampedItem(l.start, l.end ?: timed.maxOf { it.third }, timed)?.let { items.add(it) }
    }
    if (items.isEmpty()) return null
    val all = (items + plain).sortedBy { it.numOf("StartTime") }
    if (instrumental(all)) return null
    return buildJsonObject {
        put("Type", "Syllable")
        put("Content", JsonArray(all))
        put("HasTransliterations", all.any { scripted(it.textOf("Text")) })
    }
}
