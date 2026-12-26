package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import android.net.Uri
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import lyrics.clock.songKey
import lyrics.document.parseLrc
import lyrics.document.parseTtml
import lyrics.sources.Formats
import java.io.File

/**
 * Lyrics that live on this phone: the reader's own edits, and files they
 * imported. This is the `local` source the settings have always listed as
 * "This phone" -- the plan's repurposing of the desktop's local folder.
 *
 * Filed by song key (the same title+artist key the clock uses), so a file
 * called anything at all is found for the song it is about. An edit is kept
 * as the body JSON the editor writes; an import is kept as the file it was,
 * so it can be shared back out byte for byte.
 */
class Local(context: Context) {
    private companion object {
        const val KEEP = 10
        val OTHERS = Formats.READS.toSet() - setOf(".ttml", ".xml", ".lrc", ".elrc", ".txt")
    }
    private val dir = File(context.filesDir, "local").apply { mkdirs() }

    private fun safe(key: String) = key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)

    private fun editFile(key: String) = File(dir, safe(key) + ".json")

    /** The reader's edit for this song, or an import, or null. */
    fun find(title: String, artist: String): Pair<JsonObject, String>? {
        val key = songKey(title, artist)
        editFile(key).takeIf { it.isFile }?.let { f ->
            runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull()
                ?.let { return it to "Your edit" }
        }
        for (ext in listOf("ttml", "lrc")) {
            val f = File(dir, safe(key) + "." + ext)
            if (!f.isFile) continue
            val body = parse(f.readText(), ext) ?: continue
            return body to "Imported file"
        }
        return null
    }

    fun saveEdit(title: String, artist: String, body: JsonObject) {
        val f = editFile(songKey(title, artist))
        val tmp = File(f.path + ".tmp")
        tmp.writeText(body.toString())
        if (f.isFile && f.readText() != tmp.readText()) keep(f)
        tmp.renameTo(f)
    }

    /** Take the reader's edit away, so an import or the sources show again. It is kept aside, not deleted. */
    fun dropEdit(title: String, artist: String): Boolean {
        val f = editFile(songKey(title, artist))
        if (!f.isFile) return false
        keep(f)
        return f.delete()
    }

    /**
     * A copy of an edit about to be written over or taken away, in local/kept/,
     * the last [KEEP] for each song: a save must never be the end of an earlier one.
     */
    private fun keep(f: File) {
        val kept = File(dir, "kept").apply { mkdirs() }
        val stem = f.name.removeSuffix(".json")
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        runCatching { f.copyTo(File(kept, "$stem.$stamp.json"), overwrite = true) }
        kept.listFiles { x -> x.name.startsWith("$stem.") }?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
    }

    fun hasEdit(title: String, artist: String) = editFile(songKey(title, artist)).isFile

    /**
     * Take a lyric file (TTML, LRC, KRC, QRC, YRC, LYS, ASS, SRT, plain text) from anywhere -- a share, an "open with" -- and file
     * it under the song it names. The song is read out of the file's own
     * metadata where it has any, else out of an "Artist - Title" file name,
     * else it is [playing]'s (title, artist), the song it was opened over.
     * Answers what it was filed as, or why not.
     */
    fun import(context: Context, uri: Uri, name: String?, playing: Pair<String, String>? = null): Result<String> = runCatching {
        val raw = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        // Its own name: the end of a picker's address is only a number.
        val called = runCatching { context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: name.orEmpty().substringAfterLast('/')
        val suffix = if ('.' in called) "." + called.substringAfterLast('.').lowercase() else ""
        var text = raw.decodeToString()
        var ext = if (text.trimStart().startsWith("<")) "ttml" else "lrc"
        val body = parse(text, ext)?.takeIf { suffix !in OTHERS } ?: run {
            // A format the app does not keep: it is filed as the TTML that says the same.
            if (suffix !in OTHERS && suffix != ".txt") error("that file has no lyrics in it that this can read")
            val doc = Formats.read(raw, suffix) ?: error("that file has no lyrics in it that this can read")
            text = Formats.ttml(doc); ext = "ttml"
            doc
        }
        val stem = called.substringBeforeLast('.')
        val fromName = stem.split(" - ", limit = 2).takeIf { it.size == 2 }
        val payload = lyrics.document.payload(body)
        fun str(k: String) = (payload[k] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        val over = playing.takeIf { str("Title").isEmpty() && fromName == null }
        val title = over?.first ?: str("Title").ifEmpty { fromName?.get(1) ?: stem }
        val artist = over?.second ?: str("Artist").ifEmpty { fromName?.get(0) ?: "" }
        if (title.isBlank()) error("could not tell which song it is from the file or its name")
        File(dir, safe(songKey(title, artist)) + "." + ext).writeWhole(text)
        if (artist.isBlank()) title else "$artist – $title"
    }

    private fun parse(text: String, ext: String): JsonObject? =
        runCatching { if (ext == "ttml") parseTtml(text) else parseLrc(text) }.getOrNull()
}
