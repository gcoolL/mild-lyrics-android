package lyrics.tags

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Base64

/** Vorbis comments, as FLAC, Ogg Vorbis, Opus and FLAC in Ogg keep them. */

private class Comments(val vendor: ByteArray, val rows: List<Pair<String, String>>) {
    fun all(k: String) = rows.filter { it.first.equals(k, ignoreCase = true) }.map { it.second }

    val names get() = FIELDS.associateWith { all(it).joinToString(", ") }
    val lyrics get() = listOf("SYNCEDLYRICS", "LYRICS", "UNSYNCEDLYRICS").flatMap(::all)

    fun with(new: Map<String, String>): Comments =
        Comments(vendor, rows.filter { r -> new.keys.none { it.equals(r.first, ignoreCase = true) } } +
            new.filterValues { it.isNotEmpty() }.map { it.key to it.value })

    fun bytes(): ByteArray = joined(listOf(le32(vendor.size.toLong()), vendor, le32(rows.size.toLong())) + rows.flatMap { (k, v) ->
        "$k=$v".toByteArray().let { listOf(le32(it.size.toLong()), it) }
    })
}

private fun comments(b: ByteArray, from: Int): Comments {
    var at = from
    fun next(): ByteArray {
        val n = b.le32(at).toInt()
        require(n >= 0 && n <= b.size - at - 4) { "a comment runs past its block" }
        return b.copyOfRange(at + 4, at + 4 + n).also { at += 4 + n }
    }
    val vendor = next()
    val n = b.le32(at).toInt()
    at += 4
    val rows = mutableListOf<Pair<String, String>>()
    repeat(n) {
        val s = String(next())
        if ('=' in s) rows.add(s.substringBefore('=') to s.substringAfter('='))
    }
    return Comments(vendor, rows)
}

/** A FLAC picture block. */
private fun picture(b: ByteArray): Pic? = runCatching {
    var at = 4
    at += 4 + b.be32(at).toInt()                        // what it is
    at += 4 + b.be32(at).toInt()                        // and its words
    at += 16
    Pic(b.be32(0).toInt(), b.copyOfRange(at + 4, at + 4 + b.be32(at).toInt()), b)
}.getOrNull()

private fun pictureBlock(cover: ByteArray): ByteArray {
    val mime = latin(mimeOf(cover))
    return joined(be32(3), be32(mime.size.toLong()), mime, be32(0), ByteArray(16), be32(cover.size.toLong()), cover)
}

private class Stream(val rate: Int, val bits: Int, val length: Double)

private fun streamInfo(b: ByteArray, at: Int): Stream {
    val r = Bits(b, (at + 10) * 8)
    val rate = r.take(20)
    r.take(3)
    val bits = r.take(5) + 1
    val total = (r.take(4).toLong() shl 32) or b.be32(at + 14)
    return Stream(rate, bits, if (rate > 0) total.toDouble() / rate else 0.0)
}

internal fun openFlac(src: Src, from: Long): Held? {
    val blocks = mutableListOf<Pair<Int, ByteArray>>()
    var at = from + 4
    while (true) {
        val h = src.at(at, 4)
        if (h.size < 4) return null
        val n = h.be24(1)
        blocks.add((h.u8(0) and 0x7f) to src.at(at + 4, n))
        at += 4 + n
        if (h.u8(0) and 0x80 != 0) break
    }
    val sound = at
    val info = streamInfo(blocks.firstOrNull { it.first == 0 }?.second ?: return null, 0)
    val said = blocks.firstOrNull { it.first == 4 }?.let { runCatching { comments(it.second, 0) }.getOrNull() } ?: Comments(latin("mild"), emptyList())
    val pics = blocks.filter { it.first == 6 }.mapNotNull { picture(it.second) }
    return Held("vorbis", said.names, said.lyrics, coverOf(pics), "FLAC",
        if (info.length > 0) (src.size - sound) * 8 / info.length else 0.0, info.rate, info.bits, info.length,
        blocks.filter { it.first == 4 || it.first == 6 }.sumOf { it.second.size.toLong() }) { new, cover, to ->
        val gone = cover?.let { fronts(pics, it).map { p -> p.keep } }.orEmpty()
        val kept = blocks.filter { (t, b) -> t != 4 && t != 1 && gone.none { it === b } }
        val out = kept.filter { it.first != 6 } + (4 to said.with(new).bytes()) +
            (if (cover != null && cover.isNotEmpty()) listOf(6 to pictureBlock(cover)) else emptyList()) +
            kept.filter { it.first == 6 } + (1 to ByteArray(2048))
        require(out.all { it.second.size < 1 shl 24 }) { "that picture is too big for a FLAC file" }
        copy(src, 0, from + 4, to)
        for ((i, one) in out.withIndex())
            put(joined(byteArrayOf((one.first or if (i == out.size - 1) 0x80 else 0).toByte()), be24(one.second.size), one.second), to)
        copy(src, sound, src.size - sound, to)
    }
}

// ---- Ogg -------------------------------------------------------------------------------------

private val CRC = IntArray(256) { i ->
    var r = i shl 24
    repeat(8) { r = if (r and Int.MIN_VALUE != 0) (r shl 1) xor 0x04c11db7 else r shl 1 }
    r
}

private fun crc(b: ByteArray): Int {
    var r = 0
    for (x in b) r = (r shl 8) xor CRC[(r ushr 24) xor (x.toInt() and 0xff)]
    return r
}

/** A page with its checksum worked out. */
internal fun sealed(page: ByteArray): ByteArray {
    for (i in 22..25) page[i] = 0
    le32(crc(page).toLong() and 0xffffffffL).copyInto(page, 22)
    return page
}

private class Page(val at: Long, val head: ByteArray) {
    val segs = head.u8(26)
    val body: Int = (0 until segs).sumOf { head.u8(27 + it) }
    val size: Int get() = 27 + segs + body
    val serial = head.le32(14)
    /** Whether its last packet ends on it. */
    val whole = segs > 0 && head.u8(26 + segs) < 255
}

private fun pageAt(src: Src, at: Long): Page? {
    val h = src.at(at, 27)
    if (h.size < 27 || !h.says(0, "OggS")) return null
    return Page(at, src.at(at, 27 + h.u8(26))).takeIf { it.head.size == 27 + h.u8(26) }
}

internal fun openOgg(src: Src): Held? {
    val first = pageAt(src, 0) ?: return null
    val id = src.at((27 + first.segs).toLong(), first.body)
    // The pages of the packets that head the sound: the comments, and what shares their pages.
    val pages = mutableListOf<Page>()
    val packets = mutableListOf(java.io.ByteArrayOutputStream())
    var at = first.size.toLong()
    while (true) {
        val p = pageAt(src, at) ?: return null
        if (p.serial != first.serial) return null       // another stream between them: a video
        pages.add(p)
        val body = src.at(at + 27 + p.segs, p.body)
        var o = 0
        for (i in 0 until p.segs) {
            val n = p.head.u8(27 + i)
            packets.last().write(body, o, n)
            o += n
            if (n < 255) packets.add(java.io.ByteArrayOutputStream())
        }
        at += p.size
        if (p.whole) break
        if (at - first.size > 64L shl 20) return null
    }
    val after = at
    val held = packets.map { it.toByteArray() }.dropLast(1)
    val said = held.firstOrNull() ?: return null
    val (codec, skip) = when {
        id.says(1, "vorbis") -> "Vorbis" to 7
        id.says(0, "OpusHead") -> "Opus" to 8
        id.says(1, "FLAC") -> "FLAC" to 4
        else -> return null
    }
    val tags = comments(said, skip)
    // The last page says how long it all is.
    var granule = 0L
    val tail = src.at(maxOf(0L, src.size - 65536), 65536)
    for (i in tail.size - 27 downTo 0) if (tail.says(i, "OggS") && tail.le32(i + 14) == first.serial) { granule = tail.le64(i + 6); break }
    val stream = when (codec) {
        "Vorbis" -> id.le32(12).toInt().let { Stream(it, 0, if (it > 0) granule.toDouble() / it else 0.0) }
        "Opus" -> Stream(48000, 0, (granule - id.le16(10)) / 48000.0)
        // Written as it was made, it does not know how long it got: its last page does.
        else -> streamInfo(id, 17).let { if (it.length > 0 || it.rate <= 0) it else Stream(it.rate, it.bits, granule.toDouble() / it.rate) }
    }
    val pics = tags.all("metadata_block_picture").mapNotNull { s -> runCatching { picture(Base64.getMimeDecoder().decode(s)) }.getOrNull() }
    return Held("vorbis", tags.names, tags.lyrics, coverOf(pics), codec, 0.0, stream.rate, stream.bits, stream.length,
        tags.rows.sumOf { it.second.length.toLong() }) { new, cover, to ->
        var fresh = tags.with(new)
        if (cover != null) fresh = fresh.with(mapOf("metadata_block_picture" to
            (if (cover.isEmpty()) "" else Base64.getEncoder().encodeToString(pictureBlock(cover)))))
        var body = joined(said.copyOf(skip), fresh.bytes())
        if (codec == "Vorbis") body = joined(body, byteArrayOf(1))
        if (codec == "FLAC") be24(body.size - 4).copyInto(body, 1)
        val made = paged(listOf(body) + held.drop(1), first.serial, 1)
        put(src.at(0, first.size), to)
        made.forEach { put(it, to) }
        val by = made.size - pages.size
        if (by == 0) copy(src, after, src.size - after, to)
        else renumbered(src, after, first.serial, by, to)
    }
}

/** Packets laid into pages, from number [from] on. */
private fun paged(packets: List<ByteArray>, serial: Long, from: Int): List<ByteArray> {
    class Seg(val packet: Int, val at: Int, val n: Int)
    val segs = packets.flatMapIndexed { i, b -> (0..b.size / 255).map { Seg(i, it * 255, minOf(255, b.size - it * 255)) } }
    return segs.chunked(255).mapIndexed { k, run ->
        val ends = run.any { it.n < 255 }
        val head = ByteArray(27 + run.size)
        latin("OggS").copyInto(head)
        head[5] = if (run[0].at > 0) 1 else 0
        for (i in 6..13) head[i] = if (ends) 0 else -1    // no packet ends here: no place in the sound
        le32(serial).copyInto(head, 14)
        le32((from + k).toLong()).copyInto(head, 18)
        head[26] = run.size.toByte()
        run.forEachIndexed { i, s -> head[27 + i] = s.n.toByte() }
        sealed(joined(listOf(head) + run.map { packets[it.packet].copyOfRange(it.at, it.at + it.n) }))
    }
}

/** The pages from [from] on with [by] added to the numbers of [serial]'s. */
private fun renumbered(src: Src, from: Long, serial: Long, by: Int, to: FileChannel) {
    var at = from
    val out = ByteBuffer.allocate(1 shl 20)
    fun flush() { out.flip(); while (out.hasRemaining()) to.write(out); out.clear() }
    while (true) {
        val p = pageAt(src, at) ?: break
        val b = src.at(at, p.size)
        if (p.serial == serial && b.size == p.size) { le32(b.le32(18) + by).copyInto(b, 18); sealed(b) }
        if (out.remaining() < b.size) flush()
        out.put(b)
        at += p.size
    }
    flush()
    copy(src, at, src.size - at, to)
}
