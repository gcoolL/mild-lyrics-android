package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import lyrics.player.ListSong
import lyrics.player.Lists
import lyrics.player.OwnList
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The reader's own playlists, made here or brought in from a file -- the
 * desktop's `library.py` and `library_io.py`. M3U (#EXTINF "Artist - Title",
 * or file names matched to the phone's songs) and CSV (Exportify's and
 * TuneMyMusic's headers). Played from the phone where it has a song and
 * streamed where it does not.
 */
object Mine {
    private var file: File? = null
    var lists by mutableStateOf<List<OwnList>>(emptyList())
        private set

    private fun newId() = java.util.UUID.randomUUID().toString().replace("-", "").take(12)

    fun load(ctx: Context) {
        if (file != null) return
        file = File(ctx.filesDir, "playlists.json")
        lists = runCatching {
            val a = JSONArray(file!!.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                val s = o.getJSONArray("songs")
                // Those imported before 1.0.02 had no id.
                OwnList(o.optString("id").ifEmpty { newId() }, o.getString("name"), o.optLong("created"),
                        (0 until s.length()).map { s.getJSONObject(it) }.map {
                            ListSong(it.optString("title"), it.optString("artist"), it.optString("album"), it.optDouble("length", 0.0),
                                     it.optString("art"), it.optString("stream"))
                        })
            }
        }.getOrDefault(emptyList())
    }

    private fun save(new: List<OwnList>) {
        lists = new
        val a = JSONArray()
        for (p in new) a.put(JSONObject().put("id", p.id).put("name", p.name).put("created", p.created).put("songs", JSONArray().apply {
            for (n in p.songs) put(JSONObject().put("title", n.title).put("artist", n.artist).put("album", n.album).put("length", n.length).apply {
                if (n.art.isNotEmpty()) put("art", n.art)
                if (n.stream.isNotEmpty()) put("stream", n.stream)
            })
        }))
        val to = file ?: return
        // Beside it and then over it: a write cut short leaves the playlists as they were.
        runCatching { File(to.path + ".tmp").apply { writeText(a.toString()) }.renameTo(to) }
    }

    fun of(id: String): OwnList? = lists.firstOrNull { it.id == id }

    fun create(name: String, songs: List<ListSong> = emptyList()): OwnList {
        val p = OwnList(newId(), name.trim().ifEmpty { "My playlist" }, System.currentTimeMillis(), songs)
        save(listOf(p) + lists)
        return p
    }
    fun rename(id: String, name: String) = save(Lists.rename(lists, id, name))
    /** How many of [songs] were not in it yet, and now are. */
    fun add(id: String, songs: List<ListSong>): Int = Lists.add(lists, id, songs).let { (new, n) -> if (n > 0) save(new); n }
    fun put(id: String, songs: List<ListSong>) = save(Lists.put(lists, id, songs))
    fun move(id: String, from: Int, to: Int) { of(id)?.let { put(id, Lists.move(it.songs, from, to)) } }

    /** Covers looked up since, by a song's key: into every playlist that has it without one. */
    fun covers(found: Map<String, String>) {
        if (lists.none { p -> p.songs.any { it.art.isEmpty() && it.key in found } }) return
        save(lists.map { p -> p.with(songs = p.songs.map { s -> found[s.key]?.takeIf { s.art.isEmpty() }?.let { s.copy(art = it) } ?: s }) })
    }

    /** A song's file goes by other names now: so do the playlists' rows of it. */
    fun renamed(key: String, title: String, artist: String, album: String) {
        if (title.isEmpty() || lists.none { p -> p.songs.any { it.key == key } }) return
        save(lists.map { p -> p.with(songs = p.songs.map { if (it.key == key) it.copy(title = title, artist = artist, album = album) else it }) })
    }

    /** Out of a playlist, with a way back. */
    fun remove(id: String, song: ListSong) {
        val p = of(id) ?: return
        val at = p.songs.indexOfFirst { it.row == song.row }.takeIf { it >= 0 } ?: return
        put(id, p.songs.filterIndexed { i, _ -> i != at })
        Undo.offer("Removed “${song.title}”") {
            of(id)?.let { now -> put(id, now.songs.toMutableList().apply { add(at.coerceAtMost(size), song) }) }
        }
    }

    fun delete(id: String) {
        val at = lists.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val gone = lists[at]
        save(lists.filterIndexed { i, _ -> i != at })
        Undo.offer("Deleted “${gone.name}”") { save(lists.toMutableList().apply { add(at.coerceIn(0, size), gone) }) }
    }

    /** Read a playlist file; its name, songs found, or why not. */
    fun import(ctx: Context, uri: Uri, tracks: List<lyrics.player.Track>): Result<OwnList> = runCatching {
        load(ctx)
        val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }.removePrefix("﻿")
        val name0 = runCatching {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()?.substringBeforeLast('.') ?: "Imported playlist"
        val songs = if (text.trimStart().startsWith("#EXTM3U") || name0.endsWith(".m3u") || text.lines().any { it.startsWith("#EXTINF") })
            m3u(text, tracks) else csv(text)
        require(songs.isNotEmpty()) { "no songs in it" }
        create(name0, songs)
    }

    private fun m3u(text: String, tracks: List<lyrics.player.Track>): List<ListSong> {
        val out = mutableListOf<ListSong>()
        var pending: ListSong? = null
        val byFile = tracks.associateBy { it.uri.substringAfterLast('/').substringBeforeLast('.').lowercase() }
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) {
                val info = line.substringAfter(':')
                val secs = info.substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                val said = info.substringAfter(',', "").trim()
                pending = if (" - " in said) said.split(" - ", limit = 2).let { ListSong(it[1].trim(), it[0].trim(), "", secs.coerceAtLeast(0.0)) }
                          else if (said.isNotEmpty()) ListSong(said, "", "", secs.coerceAtLeast(0.0)) else null
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                val p = pending
                if (p != null) out.add(p)
                else {
                    val base = line.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
                    val t = byFile[base.lowercase()]
                    out.add(if (t != null) ListSong(t.title, t.artist, t.album, t.length)
                            else if (" - " in base) base.split(" - ", limit = 2).let { ListSong(it[1].trim(), it[0].trim()) }
                            else ListSong(base, ""))
                }
                pending = null
            }
        }
        return out.filter { it.title.isNotBlank() }
    }

    /** CSV with a header naming the track and artist columns (Exportify, TuneMyMusic, and the like). */
    private fun csv(text: String): List<ListSong> {
        val rows = parseCsv(text)
        if (rows.size < 2) return emptyList()
        val head = rows[0].map { it.trim().lowercase() }
        fun col(vararg names: String) = head.indexOfFirst { h -> names.any { h == it } }.takeIf { it >= 0 }
            ?: head.indexOfFirst { h -> names.any { h.contains(it) } }
        val ti = col("track name", "title", "song", "name"); val ai = col("artist name(s)", "artist name", "artist", "artists")
        val al = col("album name", "album"); val du = col("duration (ms)", "track duration (ms)", "duration")
        if (ti < 0) return emptyList()
        return rows.drop(1).mapNotNull { r ->
            val t = r.getOrNull(ti)?.trim().orEmpty()
            if (t.isEmpty()) null else ListSong(t, r.getOrNull(ai)?.split(';', ',')?.firstOrNull()?.trim().orEmpty(),
                r.getOrNull(al)?.trim().orEmpty(),
                r.getOrNull(du)?.trim()?.toDoubleOrNull()?.let { if (it > 10_000) it / 1000 else it } ?: 0.0)
        }
    }

    private fun parseCsv(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var row = mutableListOf<String>(); val cell = StringBuilder(); var quoted = false; var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quoted) {
                if (ch == '"' && i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ }
                else if (ch == '"') quoted = false else cell.append(ch)
            } else when (ch) {
                '"' -> quoted = true
                ',' -> { row.add(cell.toString()); cell.clear() }
                '\n' -> { row.add(cell.toString()); cell.clear(); out.add(row); row = mutableListOf() }
                '\r' -> {}
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); out.add(row) }
        return out
    }
}

/**
 * Everything kept, in one zip: the settings (as the desktop's gui.json), the
 * likes, the listening, the playlists, favourites, offsets and the rest --
 * tokens left out. A restore keeps a copy of what it replaces first.
 */
object WholeBackup {
    private val FILES = listOf("heard.json", "plays.json", "playlists.json", "smart-playlists.json", "skips.json", "radio-favourites.json", "games.json",
                               "earlier-queues.json", "identified.json")
    private val PREFS = listOf("mild-likes", "mild-likes-names", "mild-offsets", "mild-roman", "mild-aliases", "mild-searches", "mild-lyric-picks")
    private val SECRET = Regex("token|secret|refresh|sp_dc|session|password|key$", RegexOption.IGNORE_CASE)

    fun write(ctx: Context, set: lyrics.viewer.Settings, out: java.io.OutputStream) {
        ZipOutputStream(out).use { z ->
            fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
            put("settings.json", backup(set).toByteArray())
            for (f in FILES) File(ctx.filesDir, f).takeIf { it.isFile }?.let { put("files/$f", it.readBytes()) }
            for (p in PREFS) {
                val o = JSONObject()
                // Each value with its kind, so a Long comes back a Long.
                for ((k, v) in ctx.getSharedPreferences(p, Context.MODE_PRIVATE).all) if (!SECRET.containsMatchIn(k)) {
                    val kind = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is Set<*> -> "s"; else -> "t" }
                    o.put(k, JSONObject().put("k", kind).put("v", if (v is Set<*>) JSONArray(v.map { it.toString() }) else v))
                }
                put("prefs/$p.json", o.toString().toByteArray())
            }
        }
    }

    /** Read a backup zip back in; how many parts were restored. */
    fun read(ctx: Context, set: lyrics.viewer.Settings, input: java.io.InputStream): Int {
        // What is here now, first, so a wrong file is not the end of it.
        runCatching {
            File(ctx.filesDir, "before-restore.zip").outputStream().use { write(ctx, set, it) }
        }
        var n = 0
        ZipInputStream(input).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val bytes = z.readBytes()
                when {
                    e.name == "settings.json" -> { restore(set, bytes.decodeToString()); n++ }
                    e.name.startsWith("files/") -> {
                        val name = e.name.removePrefix("files/")
                        if (name in FILES) { File(ctx.filesDir, name).writeWhole(bytes); n++ }
                    }
                    e.name.startsWith("prefs/") -> {
                        val name = e.name.removePrefix("prefs/").removeSuffix(".json")
                        if (name in PREFS) {
                            val o = JSONObject(bytes.decodeToString())
                            val ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                            for (k in o.keys()) {
                                val w = o.optJSONObject(k) ?: continue
                                when (w.optString("k")) {
                                    "b" -> ed.putBoolean(k, w.optBoolean("v"))
                                    "i" -> ed.putInt(k, w.optInt("v"))
                                    "l" -> ed.putLong(k, w.optLong("v"))
                                    "f" -> ed.putFloat(k, w.optDouble("v").toFloat())
                                    "s" -> ed.putStringSet(k, w.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet())
                                    else -> ed.putString(k, w.optString("v"))
                                }
                            }
                            ed.apply(); n++
                        }
                    }
                }
            }
        }
        return n
    }
}
