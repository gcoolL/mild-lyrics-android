package lyrics.player

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * What the listener actually did, kept between runs -- the radio's whole input.
 *
 * A file rather than a database: one row per track change and a few thousand
 * rows over a year. Written through [AtomicFile] on a background thread, so a
 * crash mid-write cannot lose the history, and the player's thread never waits
 * on the disk.
 */
class Plays(context: Context) {

    /** How many plays to keep: the recency half-life makes older ones count for almost nothing. */
    private val keep = 4000

    private val file = AtomicFile(File(context.filesDir, "plays.json"))
    private val rows = mutableListOf<Play>()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "plays").apply { isDaemon = true } }

    init { load() }

    @Synchronized fun all(): List<Play> = rows.toList()

    /** Distinct tracks played most recently, newest first. */
    @Synchronized fun recent(): List<Long> = rows.asReversed().map { it.trackId }.distinct()

    @Synchronized fun last(): Play? = rows.lastOrNull()

    @Synchronized
    fun add(p: Play) {
        rows.add(p)
        if (rows.size > keep) rows.subList(0, rows.size - keep).clear()
        val snapshot = rows.toList()
        writer.execute { save(snapshot) }
    }

    private fun load() {
        runCatching {
            val arr = JSONArray(file.readFully().decodeToString())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                rows.add(Play(
                    trackId = o.getLong("id"),
                    at = o.getDouble("at"),
                    through = o.optDouble("through", 0.0),
                    skipped = o.optBoolean("skipped", false),
                    after = o.optLong("after", -1L),
                ))
            }
        }
        // The old home of this file, before the history moved into the player.
        if (rows.isEmpty()) runCatching {
            val old = File(file.baseFile.parentFile, "plays.json")
            if (old.isFile && old.length() > 0) {
                val arr = JSONArray(old.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    rows.add(Play(o.getLong("id"), o.getDouble("at"), o.optDouble("through", 0.0),
                        o.optBoolean("skipped", false), o.optLong("after", -1L)))
                }
            }
        }
    }

    private fun save(snapshot: List<Play>) {
        val arr = JSONArray()
        for (p in snapshot) arr.put(JSONObject().apply {
            put("id", p.trackId); put("at", p.at)
            put("through", p.through); put("skipped", p.skipped)
            put("after", p.after)
        })
        val out = runCatching { file.startWrite() }.getOrNull() ?: return
        try {
            out.write(arr.toString().toByteArray())
            file.finishWrite(out)
        } catch (_: Throwable) {
            file.failWrite(out)
        }
    }
}
