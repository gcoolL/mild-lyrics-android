package lyrics.tags

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** A file read at places rather than from its start to its end; short where the file ends. */
internal class Src(val ch: FileChannel) {
    val size: Long = ch.size()

    fun at(pos: Long, n: Int): ByteArray {
        val want = minOf(n.toLong(), size - pos).coerceAtLeast(0).toInt()
        val buf = ByteBuffer.allocate(want)
        while (buf.hasRemaining()) if (ch.read(buf, pos + buf.position()) < 0) break
        return if (buf.hasRemaining()) buf.array().copyOf(buf.position()) else buf.array()
    }
}

/** [n] bytes of [src] from [pos] on to the end of [to]. */
internal fun copy(src: Src, pos: Long, n: Long, to: FileChannel) {
    val buf = ByteBuffer.allocate(1 shl 16)
    var at = pos
    val end = minOf(src.size, pos + n)
    while (at < end) {
        buf.clear().limit(minOf(buf.capacity().toLong(), end - at).toInt())
        val got = src.ch.read(buf, at)
        if (got <= 0) break
        at += got
        buf.flip()
        while (buf.hasRemaining()) to.write(buf)
    }
}

internal fun put(b: ByteArray, to: FileChannel) {
    val buf = ByteBuffer.wrap(b)
    while (buf.hasRemaining()) to.write(buf)
}

internal fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xff
internal fun ByteArray.be16(i: Int): Int = (u8(i) shl 8) or u8(i + 1)
internal fun ByteArray.be24(i: Int): Int = (u8(i) shl 16) or be16(i + 1)
internal fun ByteArray.be32(i: Int): Long = (be16(i).toLong() shl 16) or be16(i + 2).toLong()
internal fun ByteArray.be64(i: Int): Long = (be32(i) shl 32) or be32(i + 4)
internal fun ByteArray.le16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.le32(i: Int): Long = le16(i).toLong() or (le16(i + 2).toLong() shl 16)
internal fun ByteArray.le64(i: Int): Long = le32(i) or (le32(i + 4) shl 32)
internal fun ByteArray.says(i: Int, what: String): Boolean =
    i >= 0 && i + what.length <= size && what.indices.all { u8(i + it) == what[it].code }
internal fun ByteArray.name(i: Int, n: Int = 4): String = String(this, i, n, Charsets.ISO_8859_1)

internal fun be32(v: Long): ByteArray = ByteArray(4) { (v shr (24 - 8 * it)).toByte() }
internal fun be64(v: Long): ByteArray = ByteArray(8) { (v shr (56 - 8 * it)).toByte() }
internal fun be24(v: Int): ByteArray = ByteArray(3) { (v shr (16 - 8 * it)).toByte() }
internal fun le32(v: Long): ByteArray = ByteArray(4) { (v shr (8 * it)).toByte() }
internal fun latin(s: String): ByteArray = s.toByteArray(Charsets.ISO_8859_1)

internal fun joined(vararg parts: ByteArray): ByteArray = joined(parts.asList())
internal fun joined(parts: List<ByteArray>): ByteArray =
    ByteArrayOutputStream(parts.sumOf { it.size }).also { out -> parts.forEach { out.write(it) } }.toByteArray()

/** Bits read from the top of each byte. */
internal class Bits(private val b: ByteArray, private var at: Int = 0) {
    fun take(n: Int): Int {
        var v = 0
        repeat(n) {
            v = (v shl 1) or ((b.u8(at shr 3) shr (7 - (at and 7))) and 1)
            at++
        }
        return v
    }
}
