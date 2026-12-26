package lyrics.tags

import java.nio.channels.FileChannel

/** iTunes tags in MP4 files, and what the sound in them is. */

private class Atom(val name: String, val at: Long, val size: Long, val head: Int)

/** The atom at [at] of a file, or null at its end. */
private fun atomAt(src: Src, at: Long): Atom? {
    val h = src.at(at, 16)
    if (h.size < 8) return null
    val n = h.be32(0)
    val (size, head) = if (n == 1L && h.size == 16) h.be64(8) to 16 else (if (n == 0L) src.size - at else n) to 8
    return Atom(h.name(4), at, size, head).takeIf { size >= head && at + size <= src.size }
}

/** The atoms from [from] to [to] of [b]: their names, and where each is. */
private fun inside(b: ByteArray, from: Int, to: Int): List<Atom> {
    val out = mutableListOf<Atom>()
    var at = from
    while (at + 8 <= to) {
        val n = b.be32(at)
        val (size, head) = if (n == 1L && at + 16 <= to) b.be64(at + 8) to 16 else (if (n == 0L) (to - at).toLong() else n) to 8
        if (size < head || at + size > to) break
        out.add(Atom(b.name(at + 4), at.toLong(), size, head))
        at += size.toInt()
    }
    return out
}

private fun Atom.from() = at.toInt() + head
private fun Atom.end() = (at + size).toInt()
private fun Atom.of(b: ByteArray, skip: Int = 0) = inside(b, from() + skip, end())
private fun Atom.bytes(b: ByteArray) = b.copyOfRange(at.toInt(), end())
private fun List<Atom>.named(n: String) = firstOrNull { it.name == n }

private fun atom(name: String, vararg body: ByteArray): ByteArray = joined(listOf(be32(8L + body.sumOf { it.size }), latin(name)) + body)

private val KEYS = mapOf("title" to "\u00a9nam", "artist" to "\u00a9ART", "album" to "\u00a9alb")
private val LYR = "\u00a9lyr"

/** An iTunes tag of its own name, "com.apple.iTunes:ISRC". */
private fun Atom.isIsrc(b: ByteArray) = name == "----" && of(b).named("name")?.let { String(b, it.from() + 4, it.end() - it.from() - 4) == "ISRC" } == true

/** A `meta` atom's children start after four bytes of version, except as QuickTime writes it. */
private fun metaSkip(b: ByteArray, meta: Atom) = if (meta.of(b).named("hdlr") != null) 0 else 4

/** The bodies of an item's `data`. */
private fun data(b: ByteArray, item: Atom): List<ByteArray> =
    item.of(b).filter { it.name == "data" && it.size >= 16 }.map { b.copyOfRange(it.from() + 8, it.end()) }

private class Mp4Sound(val codec: String = "", val rate: Int = 0, val bits: Int = 0, val bitrate: Double = 0.0, val length: Double = 0.0)

private fun soundOf(b: ByteArray, moov: List<Atom>): Mp4Sound {
    val mdia = moov.filter { it.name == "trak" }.mapNotNull { it.of(b).named("mdia")?.of(b) }
        .firstOrNull { m -> m.named("hdlr")?.let { b.says(it.from() + 8, "soun") } == true } ?: return Mp4Sound()
    val length = mdia.named("mdhd")?.let { m ->
        val o = m.from()
        val (unit, long) = if (b.u8(o) == 1) b.be32(o + 20) to b.be64(o + 24) else b.be32(o + 12) to b.be32(o + 16)
        if (unit > 0) long.toDouble() / unit else 0.0
    } ?: 0.0
    val stsd = mdia.named("minf")?.of(b)?.named("stbl")?.of(b)?.named("stsd") ?: return Mp4Sound(length = length)
    val entry = stsd.of(b, 8).firstOrNull() ?: return Mp4Sound(length = length)
    val o = entry.from()
    var bits = b.be16(o + 18)
    var rate = b.be16(o + 24)
    var bitrate = 0.0
    val more = inside(b, o + 28, entry.end())
    val codec = when (entry.name) {
        "mp4a" -> {
            val es = more.named("esds")
            val got = es?.let { runCatching { esds(b, it.from() + 4) }.getOrNull() }
            if (got != null) { bitrate = got.first; if (got.third > 0) rate = got.third }
            if (got != null && got.second == 5 || got?.second == 29) "HE-AAC" else "AAC"
        }
        "alac" -> {
            more.named("alac")?.let { a ->
                val c = a.from() + 4
                if (a.end() - c >= 24 && b.u8(c + 4) == 0) { bits = b.u8(c + 5); bitrate = b.be32(c + 16).toDouble(); rate = b.be32(c + 20).toInt() }
            }
            "ALAC"
        }
        "ac-3" -> "Dolby Digital"
        "ec-3" -> "Dolby Digital Plus"
        "fLaC" -> "FLAC"
        "Opus", "opus" -> "Opus"
        else -> ""
    }
    return Mp4Sound(codec, rate, bits, bitrate, length)
}

/** An `esds`: the bits a second it averages, what kind of AAC it is, and its sample rate where it is sure. */
private fun esds(b: ByteArray, from: Int): Triple<Double, Int, Int>? {
    var at = from
    fun open(tag: Int): Boolean {
        if (b.u8(at++) != tag) return false
        while (b.u8(at++) and 0x80 != 0) Unit
        return true
    }
    if (!open(3)) return null
    val flags = b.u8(at + 2)
    at += 3
    if (flags and 0x80 != 0) at += 2
    if (flags and 0x40 != 0) at += 1 + b.u8(at)
    if (flags and 0x20 != 0) at += 2
    if (!open(4)) return null
    val kind = b.u8(at)
    val avg = b.be32(at + 9).toDouble()
    at += 13
    if (kind != 0x40 || !open(5)) return Triple(avg, 0, 0)
    val r = Bits(b, at * 8)
    val rates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    fun type() = r.take(5).let { if (it == 31) 32 + r.take(6) else it }
    fun hertz() = r.take(4).let { if (it == 15) r.take(24) else rates.getOrElse(it) { 0 } }
    val type = type()
    val rate = hertz()
    r.take(4)
    // A low rate may be half the real one, where nothing says whether the top half is there.
    return Triple(avg, type, if (type == 5 || type == 29) hertz() else if (rate > 24000) rate else 0)
}

internal fun openMp4(src: Src): Held? {
    val tops = generateSequence(atomAt(src, 0)) { atomAt(src, it.at + it.size) }.toList()
    val moov = tops.named("moov") ?: return null
    if (moov.size > 256L shl 20) return null
    val b = src.at(moov.at, moov.size.toInt())
    val kids = inside(b, moov.head, b.size)
    val udta = kids.named("udta")
    val meta = udta?.of(b)?.named("meta")
    val ilst = meta?.of(b, metaSkip(b, meta))?.named("ilst")
    val items = ilst?.of(b).orEmpty()
    fun text(k: String) = items.filter { it.name == k }.flatMap { data(b, it) }.map { String(it) }
    val covers = items.filter { it.name == "covr" }.flatMap { data(b, it) }
    val s = soundOf(b, kids)
    return Held("mp4", KEYS.mapValues { (_, k) -> text(k).joinToString(", ") }, text(LYR), covers.firstOrNull(),
        s.codec, s.bitrate, s.rate, s.bits, s.length, items.sumOf { it.size }) { new, cover, to ->
        val gone = new.keys.mapNotNull { KEYS[it] ?: LYR.takeIf { _ -> it == "lyrics" } }.toSet() + (if (cover != null) setOf("covr") else emptySet())
        fun item(name: String, type: Long, body: ByteArray) = atom(name, atom("data", be32(type), be32(0), body))
        val list = atom("ilst", *(items.filter { it.name !in gone && !("isrc" in new && it.isIsrc(b)) }.map { it.bytes(b) } +
            new.filterValues { it.isNotEmpty() }.map { (k, v) ->
                if (k == "isrc") atom("----", atom("mean", be32(0), latin("com.apple.iTunes")), atom("name", be32(0), latin("ISRC")),
                                      atom("data", be32(1), be32(0), v.toByteArray()))
                else item(KEYS[k] ?: LYR, 1, v.toByteArray())
            } +
            (if (cover != null && cover.isNotEmpty()) listOf(item("covr", if (mimeOf(cover) == "image/png") 14 else 13, cover)) else emptyList())
            ).toTypedArray())
        // The atoms round the list again, the room left after it grown or used up so nothing
        // behind it moves; where it cannot be, what points past it is moved too.
        val skip = meta?.let { metaSkip(b, it) } ?: 4
        val inMeta = meta?.of(b, skip).orEmpty()
        val hdlr = atom("hdlr", ByteArray(8), latin("mdirappl"), ByteArray(9))
        fun moovWith(room: Int): ByteArray {
            val pad = if (room > 0) listOf(be32(room.toLong()), latin("free"), ByteArray(room - 8)) else emptyList()
            val m = atom("meta", *(listOf(if (meta != null) b.copyOfRange(meta.from(), meta.from() + skip) else ByteArray(4)) +
                (if (meta == null) listOf(hdlr) else inMeta.filter { it.name != "ilst" && it.name != "free" }.map { it.bytes(b) }) +
                listOf(list) + pad).toTypedArray())
            val u = if (udta == null) atom("udta", m)
                    else if (meta == null) atom("udta", b.copyOfRange(udta.from(), udta.end()), m)
                    else atom("udta", *udta.of(b).map { if (it.at == meta.at) m else it.bytes(b) }.toTypedArray())
            return atom("moov", *((if (udta == null) kids.map { it.bytes(b) } + listOf(u)
                                   else kids.map { if (it.at == udta.at) u else it.bytes(b) }).toTypedArray()))
        }
        val bare = moovWith(0)
        val spare = b.size - bare.size
        val out = if (spare == 0) bare else if (spare >= 8) moovWith(spare) else moovWith(1024)
        val by = (out.size - b.size).toLong()
        if (by != 0L) shift(out, moov.at, by)
        for (t in tops) {
            if (t.at == moov.at) { put(out, to); continue }
            if (t.name == "moof" && by != 0L) {
                val m = src.at(t.at, t.size.toInt())
                for (traf in inside(m, t.head, m.size).filter { it.name == "traf" })
                    for (f in traf.of(m).filter { it.name == "tfhd" }) {
                        if (m.be24(f.from() + 1) and 1 == 0) continue
                        val at = m.be64(f.from() + 8)
                        if (at > moov.at) be64(at + by).copyInto(m, f.from() + 8)
                    }
                put(m, to)
                continue
            }
            copy(src, t.at, t.size, to)
        }
        val end = tops.last().let { it.at + it.size }
        copy(src, end, src.size - end, to)
    }
}

/** Every place in the file a `moov` points to past [after], moved [by] bytes on. */
private fun shift(moov: ByteArray, after: Long, by: Long) {
    for (trak in inside(moov, 8, moov.size).filter { it.name == "trak" }) {
        val stbl = trak.of(moov).named("mdia")?.of(moov)?.named("minf")?.of(moov)?.named("stbl")?.of(moov) ?: continue
        for (t in stbl) {
            val wide = when (t.name) { "stco" -> 4; "co64" -> 8; else -> continue }
            val n = moov.be32(t.from() + 4).toInt()
            for (i in 0 until n) {
                val o = t.from() + 8 + i * wide
                if (o + wide > t.end()) break
                val at = if (wide == 4) moov.be32(o) else moov.be64(o)
                if (at > after) (if (wide == 4) be32(at + by) else be64(at + by)).copyInto(moov, o)
            }
        }
    }
}
