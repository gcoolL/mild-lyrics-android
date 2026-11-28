package lyrics.app

import android.content.Context
import android.net.Uri
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import lyrics.clock.songKey
import lyrics.document.parseLrc
import lyrics.document.parseTtml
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
        tmp.renameTo(f)
    }

    fun dropEdit(title: String, artist: String) = editFile(songKey(title, artist)).delete()

    fun hasEdit(title: String, artist: String) = editFile(songKey(title, artist)).isFile

    /**
     * Take a TTML or LRC from anywhere -- a share, an "open with" -- and file
     * it under the song it names. The song is read out of the file's own
     * metadata where it has any, else out of an "Artist - Title" file name.
     * Answers what it was filed as, or why not.
     */
    fun import(context: Context, uri: Uri, name: String?): Result<String> = runCatching {
        val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        val ext = if (text.trimStart().startsWith("<")) "ttml" else "lrc"
        val body = parse(text, ext) ?: error("that file has no lyrics in it that this can read")
        val stem = (name ?: "").substringBeforeLast('.')
        val fromName = stem.split(" - ", limit = 2).takeIf { it.size == 2 }
        val payload = lyrics.document.payload(body)
        fun str(k: String) = (payload[k] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        val title = str("Title").ifEmpty { fromName?.get(1) ?: stem }
        val artist = str("Artist").ifEmpty { fromName?.get(0) ?: "" }
        if (title.isBlank()) error("could not tell which song it is from the file or its name")
        File(dir, safe(songKey(title, artist)) + "." + ext).writeText(text)
        if (artist.isBlank()) title else "$artist – $title"
    }

    private fun parse(text: String, ext: String): JsonObject? =
        runCatching { if (ext == "ttml") parseTtml(text) else parseLrc(text) }.getOrNull()
}
