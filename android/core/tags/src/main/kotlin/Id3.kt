package lyrics.tags

import java.io.ByteArrayOutputStream
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.zip.InflaterInputStream

/** ID3v2 tags (2.2, 2.3 and 2.4), as MP3, WAV and AIFF files keep them, and the MPEG sound under them. */

internal class Frame(val id: String, val flags: Int, val body: ByteArray)

internal class Id3(val version: Int, val frames: List<Frame>)

private fun synch(b: ByteArray, i: Int): Int =
    (b.u8(i) and 0x7f shl 21) or (b.u8(i + 1) and 0x7f shl 14) or (b.u8(i + 2) and 0x7f shl 7) or (b.u8(i + 3) and 0x7f)

private fun synch(v: Int): ByteArray = ByteArray(4) { ((v shr (21 - 7 * it)) and 0x7f).toByte() }

/** The zero put after every ff of an unsynchronised tag taken out again. */
private fun resync(b: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(b.size)
    var i = 0
    while (i < b.size) {
        out.write(b[i].toInt())
        if (b.u8(i) == 0xff && i + 1 < b.size && b[i + 1].toInt() == 0) i++
        i++
    }
    return out.toByteArray()
}

/** Where the sound starts after every ID3v2 tag at the front of a file. */
internal fun id3End(src: Src): Long {
    var at = 0L
    while (true) {
        val h = src.at(at, 10)
        if (h.size < 10 || !h.says(0, "ID3")) return at
        val n = synch(h, 6)
        if (n <= 0) return at
        at += 10 + n + (if (h.u8(3) == 4 && h.u8(5) and 0x10 != 0) 10 else 0)
    }
}

private val FRAME_ID = Regex("[A-Z][A-Z0-9]{3}")

/** Whether 2.4 frame sizes are plain numbers, as some programs write them, not seven bits a byte. */
private fun plainSizes(b: ByteArray): Boolean {
    fun walk(size: (Int) -> Long): Pair<Int, Long> {
        var o = 0L
        var known = 0
        while (o < b.size - 10) {
            val i = o.toInt()
            if ((i until i + 10).all { b[it].toInt() == 0 }) return known to -((b.size - o) % 10)
            if (FRAME_ID.matches(b.name(i))) known++
            o += 10 + size(i + 4)
        }
        return known to o - b.size
    }
    val (safe, safeOff) = walk { synch(b, it).toLong() }
    val (plain, plainOff) = walk { b.be32(it) }
    return plain > safe || (plain == safe && safeOff >= 1 && plainOff <= 1)
}

/** The ID3v2 tag that starts [raw], or null. */
internal fun readId3(raw: ByteArray): Id3? {
    if (raw.size < 10 || !raw.says(0, "ID3")) return null
    val version = raw.u8(3)
    val flags = raw.u8(5)
    if (version !in 2..4) return null
    var b = raw.copyOfRange(10, minOf(raw.size, 10 + synch(raw, 6)))
    if (flags and 0x80 != 0 && version < 4) b = resync(b)
    var at = 0
    if (flags and 0x40 != 0 && version > 2 && b.size > 4)
        at = if (version == 4) synch(b, 0) else (b.be32(0) + 4).toInt()
    val head = if (version == 2) 6 else 10
    val plain = version == 4 && plainSizes(b.copyOfRange(at.coerceIn(0, b.size), b.size))
    val out = mutableListOf<Frame>()
    while (at >= 0 && at + head <= b.size && b[at].toInt() != 0) {
        val id = b.name(at, if (version == 2) 3 else 4)
        val n = when {
            version == 2 -> b.be24(at + 3).toLong()
            version == 3 || plain -> b.be32(at + 4)
            else -> synch(b, at + 4).toLong()
        }
        var fl = if (version == 2) 0 else b.be16(at + 8)
        if (version == 4 && flags and 0x80 != 0) fl = fl or 2
        at += head
        if (n > b.size - at) break
        if (n > 0) out.add(Frame(id, fl, b.copyOfRange(at, at + n.toInt())))
        at += n.toInt()
    }
    return Id3(version, out)
}

/** A frame's own bytes, unpacked; null for one that is encrypted. */
private fun opened(f: Frame, version: Int): ByteArray? {
    if (version == 2 || f.flags and 0xff == 0) return f.body
    var b = f.body
    if (version == 3) {
        if (f.flags and 0x40 != 0) return null
        if (f.flags and 0x80 != 0) b = b.copyOfRange(4, b.size)
        if (f.flags and 0x20 != 0) b = b.copyOfRange(1, b.size)
        return if (f.flags and 0x80 != 0) InflaterInputStream(b.inputStream()).readBytes() else b
    }
    if (f.flags and 0x04 != 0) return null
    if (f.flags and 0x40 != 0) b = b.copyOfRange(1, b.size)
    if (f.flags and 0x01 != 0) b = b.copyOfRange(4, b.size)
    if (f.flags and 0x02 != 0) b = resync(b)
    return if (f.flags and 0x08 != 0) InflaterInputStream(b.inputStream()).readBytes() else b
}

private fun decode(b: ByteArray, enc: Int): String = when (enc) {
    0 -> String(b, Charsets.ISO_8859_1)
    1 -> when {
        b.size > 1 && b.u8(0) == 0xfe && b.u8(1) == 0xff -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
        b.size > 1 && b.u8(0) == 0xff && b.u8(1) == 0xfe -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
        else -> String(b, Charsets.UTF_16LE)
    }
    2 -> String(b, Charsets.UTF_16BE)
    else -> String(b, Charsets.UTF_8)
}

/** Where the text from [at] ends, and where what follows it starts. */
private fun ends(b: ByteArray, at: Int, enc: Int): Pair<Int, Int> {
    var i = at
    if (enc == 1 || enc == 2) {
        while (i + 1 < b.size) { if (b[i].toInt() == 0 && b[i + 1].toInt() == 0) return i to i + 2; i += 2 }
        return b.size to b.size
    }
    while (i < b.size) { if (b[i].toInt() == 0) return i to i + 1; i++ }
    return b.size to b.size
}

private fun texts(b: ByteArray): List<String> {
    if (b.isEmpty()) return emptyList()
    val out = mutableListOf<String>()
    var at = 1
    while (at < b.size) {
        val (end, next) = ends(b, at, b.u8(0))
        out.add(decode(b.copyOfRange(at, end), b.u8(0)))
        at = next
    }
    return out.dropLastWhile { it.isEmpty() }
}

/** An SYLT frame (text with its milliseconds) as LRC. */
private fun sylt(b: ByteArray): String {
    if (b.size < 6 || b.u8(4) != 2) return ""           // MPEG frames, not milliseconds
    val enc = b.u8(0)
    var at = ends(b, 6, enc).second
    val said = mutableListOf<Pair<String, Long>>()
    while (at < b.size) {
        val (end, next) = ends(b, at, enc)
        if (next + 4 > b.size) break
        said.add(decode(b.copyOfRange(at, end), enc) to b.be32(next))
        at = next + 4
    }
    val broken = said.any { '\n' in it.first }
    val rows = mutableListOf<Pair<Long, StringBuilder>>()
    for ((text, ms) in said) {
        val parts = text.split(Regex("\r?\n"))
        if (parts[0].isNotEmpty()) {
            if (rows.isNotEmpty() && broken) rows.last().second.append(parts[0]) else rows.add(ms to StringBuilder(parts[0]))
        }
        for (r in parts.drop(1)) rows.add(ms to StringBuilder(r))
    }
    return rows.filter { it.second.isNotBlank() }.joinToString("\n") { (ms, t) ->
        "[%02d:%05.2f]%s".format(Locale.ROOT, ms / 60000, ms % 60000 / 1000.0, t.trim())
    }
}

private fun uslt(b: ByteArray): String {
    if (b.size < 5) return ""
    val enc = b.u8(0)
    val from = ends(b, 4, enc).second
    return decode(b.copyOfRange(from, b.size), enc).trimEnd('\u0000')
}

private fun picture(f: Frame, b: ByteArray, version: Int): Pic? {
    if (b.size < 6) return null
    val enc = b.u8(0)
    val at = if (version == 2) 4 else ends(b, 1, 0).second
    if (at + 1 >= b.size) return null
    return Pic(b.u8(at), b.copyOfRange(ends(b, at + 1, enc).second, b.size), f.body)
}

private val NAMES = mapOf("title" to ("TIT2" to "TT2"), "artist" to ("TPE1" to "TP1"), "album" to ("TALB" to "TAL"))
private val OTHERS = mapOf("isrc" to ("TSRC" to "TRC"), "lyrics" to ("USLT" to "ULT"))

/** What a tag says, in [Held]'s terms, and how it is written back into bytes. */
internal class Id3Said(private val tag: Id3?) {
    private val version = tag?.version ?: 4
    private fun idOf(k: String) = (NAMES[k] ?: OTHERS.getValue(k)).let { if (version == 2) it.second else it.first }
    private val open = tag?.frames.orEmpty().map { it to runCatching { opened(it, version) }.getOrNull() }
    private fun of(vararg ids: String) = open.filter { it.first.id in ids && it.second != null }

    val names = NAMES.keys.associateWith { k -> of(idOf(k)).firstOrNull()?.let { texts(it.second!!).joinToString(", ") }.orEmpty() }
    val lyrics = of("SYLT", "SLT").map { runCatching { sylt(it.second!!) }.getOrDefault("") } +
        of("USLT", "ULT").map { runCatching { uslt(it.second!!) }.getOrDefault("") }
    private val pics = of("APIC", "PIC").mapNotNull { (f, b) -> runCatching { picture(f, b!!, version) }.getOrNull() }
    val cover = coverOf(pics)
    val tagBytes = tag?.frames?.sumOf { it.body.size.toLong() } ?: 0L

    /** The whole tag again with [new] names and [cover], in the version it was, room left after it. */
    fun bytes(new: Map<String, String>, cover: ByteArray?): ByteArray {
        val gone = new.keys.map(::idOf).toSet()
        val old = cover?.let { fronts(pics, it).map { p -> p.keep } }.orEmpty()
        val frames = tag?.frames.orEmpty().filter { f -> f.id !in gone && old.none { it === f.body } }.toMutableList()
        fun text(s: String): ByteArray =
            if (version == 4) joined(byteArrayOf(3), s.toByteArray())
            else joined(byteArrayOf(1, 0xff.toByte(), 0xfe.toByte()), s.toByteArray(Charsets.UTF_16LE))
        for ((k, v) in new) if (v.isNotEmpty()) frames.add(Frame(idOf(k), 0,
            // Words name their language and themselves first: neither is known.
            if (k != "lyrics") text(v)
            else if (version == 4) joined(byteArrayOf(3), latin("XXX"), byteArrayOf(0), v.toByteArray())
            else joined(byteArrayOf(1), latin("XXX"), byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0, 0, 0xff.toByte(), 0xfe.toByte()), v.toByteArray(Charsets.UTF_16LE))))
        if (cover != null && cover.isNotEmpty()) {
            val mime = mimeOf(cover)
            frames.add(if (version == 2) Frame("PIC", 0, joined(byteArrayOf(0), latin(if (mime == "image/png") "PNG" else "JPG"), byteArrayOf(3, 0), cover))
                       else Frame("APIC", 0, joined(byteArrayOf(0), latin(mime), byteArrayOf(0, 3, 0), cover)))
        }
        val body = joined(frames.flatMap { f ->
            listOf(latin(f.id), when (version) {
                2 -> be24(f.body.size)
                3 -> be32(f.body.size.toLong())
                else -> synch(f.body.size)
            }, if (version == 2) ByteArray(0) else byteArrayOf((f.flags shr 8).toByte(), f.flags.toByte()), f.body)
        } + ByteArray(1024))
        return joined(latin("ID3"), byteArrayOf(version.toByte(), 0, 0), synch(body.size), body)
    }
}

// ---- MPEG ----------------------------------------------------------------------------------

private val RATE_1 = mapOf(
    1 to intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448),
    2 to intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384),
    3 to intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320))
private val RATE_2 = mapOf(
    1 to intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256),
    2 to intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160))
private val HERTZ = mapOf(3 to intArrayOf(44100, 48000, 32000), 2 to intArrayOf(22050, 24000, 16000), 0 to intArrayOf(11025, 12000, 8000))

private class Mpeg(val at: Long, val size: Int, val bitrate: Double, val hertz: Int, val length: Double, val sure: Boolean)

private fun mpegAt(src: Src, at: Long): Mpeg? {
    val h = src.at(at, 4)
    if (h.size < 4 || h.u8(0) != 0xff || h.u8(1) and 0xe0 != 0xe0) return null
    val ver = h.u8(1) shr 3 and 3
    val lay = 4 - (h.u8(1) shr 1 and 3)
    val br = h.u8(2) shr 4
    val sr = h.u8(2) shr 2 and 3
    if (ver == 1 || lay == 4 || sr == 3 || br == 15 || br == 0) return null
    val mono = h.u8(3) shr 6 == 3
    val rate = (if (ver == 3) RATE_1.getValue(lay) else RATE_2.getValue(minOf(lay, 2)))[br] * 1000
    val hertz = HERTZ.getValue(ver)[sr]
    val samples = if (lay == 1) 384 else if (ver != 3 && lay == 3) 576 else 1152
    val size = (samples / 8 * rate / hertz + (h.u8(2) shr 1 and 1)) * (if (lay == 1) 4 else 1)
    if (lay == 3) {
        // What the encoder wrote of the whole file, over what one frame says of itself.
        val x = src.at(at + (if (ver == 3) (if (mono) 21 else 36) else (if (mono) 13 else 21)), 16)
        if (x.size == 16 && (x.says(0, "Xing") || x.says(0, "Info"))) {
            val flags = x.be32(4)
            val frames = if (flags and 1L != 0L) x.be32(8) else -1
            val bytes = if (flags and 2L != 0L) x.be32(if (flags and 1L != 0L) 12 else 8) else -1
            if (frames < 0) return Mpeg(at, size, rate.toDouble(), hertz, 0.0, true)
            val all = samples.toDouble() * frames
            val kept = if (bytes >= 0 && all > 0) Math.rint(maxOf(0L, bytes - size) * 8.0 * hertz / all) else rate.toDouble()
            return Mpeg(at, size, kept, hertz, all / hertz, true)
        }
        val v = src.at(at + 36, 18)
        if (v.size == 18 && v.says(0, "VBRI")) {
            val long = samples.toDouble() * v.be32(14) / hertz
            return Mpeg(at, size, if (long > 0) v.be32(10) * 8 / long else rate.toDouble(), hertz, long, true)
        }
    }
    return Mpeg(at, size, rate.toDouble(), hertz, 0.0, false)
}

/** The first frame of the sound from [from] on: one the encoder signed, or one with another right after it. */
private fun mpegFrom(src: Src, from: Long): Mpeg? {
    var at = from
    val end = from + (1 shl 20)
    while (at < end) {
        val b = src.at(at, 1 shl 14)
        if (b.size < 4) return null
        for (i in 0 until b.size - 1) {
            if (b.u8(i) != 0xff || b.u8(i + 1) and 0xe0 != 0xe0) continue
            val f = mpegAt(src, at + i) ?: continue
            if (f.sure || mpegAt(src, f.at + f.size) != null) return f
        }
        at += b.size - 1
    }
    return null
}

/** The old 128-byte tag at a file's end, or null. */
private fun oldTag(src: Src): ByteArray? = src.at(src.size - 128, 128).takeIf { src.size > 128 && it.size == 128 && it.says(0, "TAG") }

internal fun openMp3(src: Src): Held? {
    val from = id3End(src)
    val sound = mpegFrom(src, from) ?: return null
    val tag = if (from > 0) readId3(src.at(0, from.toInt())) else null
    val said = Id3Said(tag)
    val old = oldTag(src)
    val places = mapOf("title" to 3, "artist" to 33, "album" to 63)
    val names = if (tag != null || old == null) said.names
                else places.mapValues { (_, i) -> old.name(i, 30).substringBefore('\u0000').trim() }
    return Held("id3", names, said.lyrics, said.cover, "MP3", sound.bitrate, sound.hertz, 0,
        if (sound.length > 0) sound.length else (src.size - sound.at) * 8 / sound.bitrate, said.tagBytes) { new, cover, to ->
        // Names only the old tag had go into the new one with the changes, or they would be lost to it.
        val all = if (tag == null && old != null) names.filterValues { it.isNotEmpty() } + new else new
        put(said.bytes(all, cover), to)
        copy(src, from, src.size - from - (if (old != null) 128 else 0), to)
        if (old != null) {
            for ((k, v) in new) if (k in places) {
                val b = v.toByteArray(Charsets.ISO_8859_1).copyOf(30)
                b.copyInto(old, places.getValue(k))
            }
            put(old, to)
        }
    }
}

internal fun openAdts(src: Src, from: Long, head: ByteArray): Held {
    val hertz = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    val said = Id3Said(if (from > 0) readId3(src.at(0, from.toInt())) else null)
    return Held("", said.names, said.lyrics, said.cover, "AAC", 0.0, hertz.getOrElse(head.u8(2) shr 2 and 15) { 0 },
        tagBytes = said.tagBytes)
}

// ---- WAV and AIFF ----------------------------------------------------------------------------

private class Chunk(val id: String, val at: Long, val size: Long)

internal fun openRiff(src: Src, wav: Boolean): Held? {
    val chunks = mutableListOf<Chunk>()
    var at = 12L
    while (at + 8 <= src.size) {
        val h = src.at(at, 8)
        val n = if (wav) h.le32(4) else h.be32(4)
        chunks.add(Chunk(h.name(0), at + 8, minOf(n, src.size - at - 8)))
        at += 8 + n + (n and 1)
    }
    val tagAt = chunks.firstOrNull { it.id.equals("id3 ", ignoreCase = true) }
    val said = Id3Said(tagAt?.let { readId3(src.at(it.at, it.size.toInt())) })
    val rate: Int; val bits: Int; val channels: Int; val length: Double
    if (wav) {
        val f = chunks.firstOrNull { it.id == "fmt " }?.let { src.at(it.at, 16) }?.takeIf { it.size == 16 } ?: return null
        channels = f.le16(2); rate = f.le32(4).toInt(); bits = f.le16(14)
        val block = f.le16(12)
        length = if (block > 0 && rate > 0) (chunks.firstOrNull { it.id == "data" }?.size ?: 0L).toDouble() / block / rate else 0.0
    } else {
        val f = chunks.firstOrNull { it.id == "COMM" }?.let { src.at(it.at, 18) }?.takeIf { it.size == 18 } ?: return null
        channels = f.be16(0); bits = f.be16(6)
        // An 80-bit float: its exponent, and as much of the rest as a rate needs.
        rate = Math.scalb(f.be32(10).toDouble(), (f.be16(8) and 0x7fff) - 16383 - 31).toInt()
        length = if (rate > 0) f.be32(2).toDouble() / rate else 0.0
    }
    return Held("id3", said.names, said.lyrics, said.cover, if (wav) "WAV" else "AIFF",
        channels.toDouble() * bits * rate, rate, bits, length, said.tagBytes) { new, cover, to ->
        val tag = said.bytes(new, cover).let { if (it.size % 2 == 1) it + 0 else it }
        put(src.at(0, 12), to)
        for (c in chunks) if (c !== tagAt) {
            put(src.at(c.at - 8, 8), to)
            copy(src, c.at, c.size, to)
            if (c.size and 1L != 0L) put(byteArrayOf(0), to)
        }
        put(joined(latin(tagAt?.id ?: if (wav) "id3 " else "ID3 "), if (wav) le32(tag.size.toLong()) else be32(tag.size.toLong()), tag), to)
        val all = to.position() - 8
        to.position(4)
        put(if (wav) le32(all) else be32(all), to)
        to.position(all + 8)
    }
}
