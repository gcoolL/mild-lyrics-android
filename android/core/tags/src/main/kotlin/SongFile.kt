package lyrics.tags

import java.nio.channels.FileChannel

/** The names of a song a file's tags can hold, as [writeSong] takes them. */
val FIELDS = listOf("title", "artist", "album")

/** What else [writeSong] puts in a file: a download's lyrics, and the recording's own code. */
val MORE = listOf("lyrics", "isrc")

/**
 * What a song's audio really is, from the file rather than its name -- the desktop's
 * `sound_quality.of`. [kbps], [rate] and [bits] are 0 where unknown.
 */
data class Sound(val codec: String, val kbps: Int = 0, val rate: Int = 0, val bits: Int = 0)

/** What a song's own file says. [kind] is the way its tags are kept: "id3", "mp4" or "vorbis"; "" for none we write. */
class SongFile internal constructor(
    val kind: String,
    val names: Map<String, String>,
    /** Every lyric in its tags: the timed frames first. */
    val lyrics: List<String>,
    val cover: ByteArray?,
    val sound: Sound?,
    /** Seconds; 0 where the file does not say. */
    val length: Double,
) {
    /** The lyrics in its tags as text, timed ones first, or "" -- `file_words.tagged`. */
    val words: String
        get() {
            val texts = lyrics.filter { it.isNotBlank() }
            return texts.firstOrNull { TIMED.containsMatchIn(it) } ?: texts.firstOrNull().orEmpty()
        }

    private companion object { val TIMED = Regex("""\[\d+:\d\d|<tt[\s>]""") }
}

/** One kind's tags, open: what they say, and how to write them back changed. */
internal class Held(
    val kind: String,
    val names: Map<String, String> = emptyMap(),
    val lyrics: List<String> = emptyList(),
    val cover: ByteArray? = null,
    val codec: String = "",
    /** Bits a second as the file's own header has them, or 0. */
    val bitrate: Double = 0.0,
    val rate: Int = 0,
    val bits: Int = 0,
    val length: Double = 0.0,
    /** About how much of the file is its tags: not sound, so not bitrate. */
    val tagBytes: Long = 0,
    val write: ((new: Map<String, String>, cover: ByteArray?, to: FileChannel) -> Unit)? = null,
)

internal val LOSSLESS = setOf("FLAC", "ALAC", "WAV", "AIFF", "WMA Lossless")

private fun open(ch: FileChannel): Held? {
    val src = Src(ch)
    val head = src.at(0, 16)
    if (head.size < 12) return null
    val from = id3End(src)
    val body = if (from == 0L) head else src.at(from, 16)
    return when {
        head.says(4, "ftyp") -> openMp4(src)
        body.says(0, "fLaC") -> openFlac(src, from)
        head.says(0, "OggS") -> openOgg(src)
        head.says(0, "RIFF") && head.says(8, "WAVE") -> openRiff(src, wav = true)
        head.says(0, "FORM") && (head.says(8, "AIFF") || head.says(8, "AIFC")) -> openRiff(src, wav = false)
        // ADTS: the same first bits as an MPEG frame, with the layer that no frame has.
        body.size > 2 && body.u8(0) == 0xff && (body.u8(1) and 0xf6) == 0xf0 -> openAdts(src, from, body)
        else -> openMp3(src)
    }
}

/**
 * What the song in [ch] says of itself, or null where it is no song file this reads. [secs] is its
 * length as the library knows it, for a bitrate the file does not give.
 */
fun readSong(ch: FileChannel, secs: Double = 0.0): SongFile? {
    val f = runCatching { open(ch) }.getOrNull() ?: return null
    val long = if (f.length > 0) f.length else secs
    // Vorbis names the rate it aimed at, not its own.
    val kbps = if (long > 0 && (f.bitrate <= 0 || f.codec == "Vorbis" || f.codec == "Opus"))
        maxOf(0L, ch.size() - f.tagBytes) * 8 / 1000.0 / long else f.bitrate / 1000
    val sound = if (f.codec.isEmpty()) null else Sound(
        f.codec, Math.rint(kbps).toInt(), if (f.codec == "Opus") 48000 else f.rate,
        if (f.codec in LOSSLESS) f.bits else 0)
    return SongFile(f.kind, f.names, f.lyrics, f.cover, sound, f.length)
}

/**
 * The song of [from] written into [to] with [new] names ("" takes one out) and [cover] (empty takes
 * it out, null leaves it); every other tag and all of the sound stay as they are.
 */
fun writeSong(from: FileChannel, to: FileChannel, new: Map<String, String>, cover: ByteArray? = null) {
    val f = open(from)
    val write = f?.write ?: throw IllegalArgumentException("this kind of file cannot be changed")
    to.truncate(0)
    to.position(0)
    write(new.filterKeys { it in FIELDS || it in MORE }.mapValues { it.value.trim() }, cover, to)
}

internal fun mimeOf(raw: ByteArray): String = if (raw.size > 3 && raw.u8(0) == 0x89 && raw.says(1, "PNG")) "image/png" else "image/jpeg"

/** A picture in a file: what it is of (3 is the front cover), and itself. */
internal class Pic(val type: Int, val data: ByteArray, val keep: ByteArray)

/** The pictures a new cover stands in for: the front ones, else the one shown as the cover. */
internal fun fronts(pics: List<Pic>, cover: ByteArray): List<Pic> =
    pics.filter { it.type == 3 }.ifEmpty {
        if (cover.isEmpty()) pics.take(1) else pics.take(1).filter { it.type == 0 }
    }

internal fun coverOf(pics: List<Pic>): ByteArray? = (pics.firstOrNull { it.type == 3 } ?: pics.firstOrNull())?.data
