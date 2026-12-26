package lyrics.app

import java.net.URI

/**
 * Whose servers a cover sent by somebody else may be loaded from: none where the sender could see
 * who asks. The desktop's `online/cover_hosts.py`, its lists kept identical.
 */
object CoverHosts {
    /** These and what is under them belong to one service whole. */
    private val SERVICES = listOf("scdn.co", "spotifycdn.com", "mzstatic.com", "dzcdn.net", "ytimg.com", "sndcdn.com", "bcbits.com",
        "coverartarchive.org", "music.126.net")
    /** Only these names: beside them the same domain has servers anybody can rent (*.bc.googleusercontent.com). */
    private val NAMES = setOf("yt3.googleusercontent.com", "lh3.googleusercontent.com", "yt3.ggpht.com", "resources.tidal.com",
        "static.qobuz.com", "images.genius.com", "images.rapgenius.com", "y.gtimg.cn", "m.media-amazon.com")

    /** Whether this is a cover on a music service's own server, over https. */
    fun known(url: String): Boolean {
        // "\" and a name before "@" are read as the host by some and not by others.
        if ('\\' in url) return false
        val at = runCatching { URI(url) }.getOrNull() ?: return false
        val host = at.host?.lowercase() ?: return false
        if (!at.scheme.equals("https", ignoreCase = true) || at.port !in setOf(-1, 443) || '@' in at.rawAuthority.orEmpty()) return false
        return host in NAMES || SERVICES.any { host == it || host.endsWith(".$it") }
    }
}
