package lyrics.tags

import java.io.ByteArrayOutputStream
import java.nio.channels.FileChannel

/** A sound file's ending, by its first bytes -- the desktop's `downloads.kind_of`; "" for none it knows. */
fun endingOf(head: ByteArray): String = when {
    head.size < 12 -> ""
    head.be32(0) == 0x1a45dfa3L -> ".webm"
    head.says(4, "ftyp") -> ".m4a"
    head.says(0, "OggS") -> ".opus"
    head.says(0, "fLaC") -> ".flac"
    head.says(0, "ID3") || head.u8(0) == 0xff && head.u8(1) and 0xe0 == 0xe0 -> ".mp3"
    else -> ""
}

/** One element of a WebM: its id, and where its body is. [end] is the file's where it does not say. */
private class El(val id: Long, val from: Long, val end: Long, val open: Boolean)

private fun elAt(src: Src, at: Long, limit: Long): El? {
    val h = src.at(at, 12)
    if (h.size < 2) return null
    val idLen = Integer.numberOfLeadingZeros(h.u8(0)) - 23
    if (idLen !in 1..4 || h.size < idLen + 1) return null
    var id = 0L
    for (i in 0 until idLen) id = (id shl 8) or h.u8(i).toLong()
    val nLen = Integer.numberOfLeadingZeros(h.u8(idLen)) - 23
    if (nLen !in 1..8 || h.size < idLen + nLen) return null
    var n = (h.u8(idLen) and ((1 shl (8 - nLen)) - 1)).toLong()
    var ones = n == ((1 shl (8 - nLen)) - 1).toLong()
    for (i in 1 until nLen) { val b = h.u8(idLen + i); n = (n shl 8) or b.toLong(); ones = ones && b == 0xff }
    val from = at + idLen + nLen
    return El(id, from, if (ones) limit else minOf(limit, from + n), ones)
}

private fun Src.kids(from: Long, end: Long): Sequence<El> = generateSequence(elAt(this, from, end)) { e -> if (e.end < end) elAt(this, e.end, end) else null }
private fun Src.whole(e: El): ByteArray = at(e.from, (e.end - e.from).toInt())
private fun ByteArray.uint(): Long = fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xff) }

private const val SEGMENT = 0x18538067L
private const val TRACKS = 0x1654ae6bL
private const val CLUSTER = 0x1f43b675L

/** How long an Opus packet plays, in samples at 48 kHz: its first byte says. */
internal fun opusSamples(p: ByteArray): Int {
    if (p.isEmpty()) return 0
    val toc = p.u8(0)
    val config = toc shr 3
    val one = when {
        config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3]
        config < 16 -> if (config and 1 == 0) 480 else 960
        else -> 120 shl (config and 3)
    }
    return one * when (toc and 3) { 0 -> 1; 1, 2 -> 2; else -> if (p.size > 1) p.u8(1) and 63 else 0 }
}

/**
 * The Opus sound of the WebM in [from] moved into an Ogg file in [to] as it is, nothing encoded
 * again: what the desktop asks ffmpeg to do (`downloads.rewrap`). Throws where there is none.
 */
fun webmToOpus(from: FileChannel, to: FileChannel) {
    val src = Src(from)
    val seg = src.kids(0, src.size).firstOrNull { it.id == SEGMENT } ?: throw IllegalArgumentException("not a WebM")
    var head: ByteArray? = null
    var track = -1L
    var out: Oggs? = null
    // A run of clusters without sizes follows the segment's own children, one after another.
    var at = seg.from
    while (at < seg.end) {
        val e = elAt(src, at, seg.end) ?: break
        at = e.end
        when (e.id) {
            TRACKS -> for (t in src.kids(e.from, e.end)) {
                if (t.id != 0xaeL) continue
                val kids = src.kids(t.from, t.end).toList()
                if (kids.firstOrNull { it.id == 0x86L }?.let { String(src.whole(it)) } != "A_OPUS") continue
                track = src.whole(kids.first { it.id == 0xd7L }).uint()
                head = kids.firstOrNull { it.id == 0x63a2L }?.let { src.whole(it) }
                break
            }
            CLUSTER -> {
                val h = head ?: throw IllegalArgumentException("no Opus in it")
                val o = out ?: Oggs(to, h).also { out = it }
                for (k in src.kids(e.from, e.end)) {
                    if (e.open && (k.id == CLUSTER || k.id == 0x1c53bb6bL)) { at = startOf(src, k); break }
                    when (k.id) {
                        0xa3L -> packet(src.whole(k), track)?.let { o.add(it, 0) }
                        0xa0L -> {
                            val g = src.kids(k.from, k.end).toList()
                            val cut = g.firstOrNull { it.id == 0x75a2L }?.let { c -> src.whole(c).let { b -> if (b.isNotEmpty() && b[0] < 0) 0L else b.uint() } } ?: 0L
                            g.firstOrNull { it.id == 0xa1L }?.let { packet(src.whole(it), track) }?.let { o.add(it, (cut * 48 / 1_000_000).toInt()) }
                        }
                    }
                }
            }
        }
    }
    (out ?: throw IllegalArgumentException("no sound in it")).end()
}

/** Where an element whose body is known begins: its id and its size are read back over. */
private fun startOf(src: Src, e: El): Long {
    for (n in 2..12) {
        val at = e.from - n
        if (at >= 0 && elAt(src, at, src.size)?.let { it.id == e.id && it.from == e.from } == true) return at
    }
    throw IllegalArgumentException("a cluster without a start")
}

/** A block's packet, where it is of [track]. */
private fun packet(b: ByteArray, track: Long): ByteArray? {
    val n = Integer.numberOfLeadingZeros(b.u8(0)) - 23
    var t = (b.u8(0) and ((1 shl (8 - n)) - 1)).toLong()
    for (i in 1 until n) t = (t shl 8) or b.u8(i).toLong()
    if (t != track) return null
    require(b.u8(n + 2) and 6 == 0) { "several packets in one block" }
    return b.copyOfRange(n + 3, b.size)
}

/** An Ogg Opus file as it is written: its two headers, then a page for about each second. */
private class Oggs(private val to: FileChannel, head: ByteArray) {
    private val serial = 0x4d696c64L
    private var number = 0
    private var place = 0L                          // samples up to the end of the last packet added
    private var from = 0L                           // ...and of the last page written
    private val segs = ByteArrayOutputStream()
    private val body = ByteArrayOutputStream()
    private var wait: ByteArray? = null             // held back: the last page says it is the last

    init {
        to.truncate(0)
        to.position(0)
        page(byteArrayOf(head.size.toByte()), head, 0, 2)
        val vendor = latin("Mild Lyrics")
        val tags = joined(latin("OpusTags"), le32(vendor.size.toLong()), vendor, le32(0))
        page(byteArrayOf(tags.size.toByte()), tags, 0, 0)
    }

    /** One packet, with [cut] samples at its end that are not to be heard. */
    fun add(p: ByteArray, cut: Int) {
        val need = p.size / 255 + 1
        require(need < 255) { "a packet too long" }
        if (segs.size() + need > 255 || place - from >= 48_000) flush()
        repeat(p.size / 255) { segs.write(255) }
        segs.write(p.size % 255)
        body.write(p)
        place += opusSamples(p) - cut
    }

    private fun flush() {
        if (segs.size() == 0) return
        wait?.let { put(it, to) }
        wait = made(segs.toByteArray(), body.toByteArray(), place, 0)
        segs.reset(); body.reset()
        from = place
    }

    fun end() {
        flush()
        wait?.let { it[5] = 4; put(sealed(it), to) }
        wait = null
    }

    private fun page(segs: ByteArray, body: ByteArray, place: Long, flags: Int) = put(made(segs, body, place, flags), to)

    private fun made(segs: ByteArray, body: ByteArray, place: Long, flags: Int): ByteArray {
        val h = ByteArray(27)
        latin("OggS").copyInto(h)
        h[5] = flags.toByte()
        for (i in 0..7) h[6 + i] = (place shr (8 * i)).toByte()
        le32(serial).copyInto(h, 14)
        le32((number++).toLong()).copyInto(h, 18)
        h[26] = segs.size.toByte()
        return sealed(joined(h, segs, body))
    }
}
