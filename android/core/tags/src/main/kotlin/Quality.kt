package lyrics.tags

import java.util.Locale

/** How a song's sound is said and sorted -- the desktop's `sound_quality.py`. */

private fun grouped(n: Int) = "%,d".format(Locale.ROOT, n)

private fun kilo(hz: Int): String =
    if (hz % 1000 == 0) "${hz / 1000}" else (hz / 1000.0).toBigDecimal().round(java.math.MathContext(6)).stripTrailingZeros().toPlainString()

/** "FLAC 24-bit / 96 kHz", "MP3 320 kbps"; [full]: the bitrate and the sample rate both. */
fun Sound?.said(sep: String = " ", full: Boolean = false): String {
    if (this == null || codec.isEmpty()) return ""
    val speed = if (kbps > 0) "${grouped(kbps)} kbps" else ""
    val hertz = if (rate > 0) "${kilo(rate)} kHz" else ""
    val bits = if (codec in LOSSLESS) {
        val depth = listOf(if (bits > 0) "$bits-bit" else "", hertz).filter { it.isNotEmpty() }.joinToString(" / ")
        if (full) listOf(depth, speed) else listOf(depth.ifEmpty { speed })
    } else if (full) listOf(speed, hertz) else listOf(speed)
    return (listOf(codec) + bits).filter { it.isNotEmpty() }.joinToString(sep)
}

/** A kept copy's, from its name, size and length alone. */
fun soundOfSize(ext: String, size: Long, secs: Double): Sound? {
    val codec = when (ext.lowercase().removePrefix(".")) {
        "m4a", "mp4" -> "AAC"
        "webm", "opus" -> "Opus"
        "mp3" -> "MP3"
        else -> return null
    }
    return if (size > 0 && secs > 0) Sound(codec, Math.rint(size * 8 / 1000.0 / secs).toInt()) else null
}

/** A stream's, from what its link says of itself; null where it says nothing. */
fun soundOfLink(url: String): Sound? {
    val u = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val host = u.host.orEmpty()
    if (host.endsWith(".googlevideo.com")) {
        val q = u.rawQuery.orEmpty().split('&').associate {
            it.substringBefore('=') to runCatching { java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("")
        }
        val codec = when (q["mime"]) { "audio/mp4" -> "AAC"; "audio/webm" -> "Opus"; else -> return null }
        val size = q["clen"]?.toLongOrNull()
        val secs = q["dur"]?.toDoubleOrNull()
        return Sound(codec, if (size != null && secs != null && secs > 0) Math.rint(size * 8 / 1000.0 / secs).toInt() else 0)
    }
    return if (host.endsWith(".bcbits.com") && "/mp3-128/" in u.path.orEmpty()) Sound("MP3", 128) else null
}
