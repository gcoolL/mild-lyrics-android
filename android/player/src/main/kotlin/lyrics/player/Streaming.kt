package lyrics.player

import androidx.media3.common.util.UnstableApi

/**
 * Where a track comes from when it is not on the phone.
 *
 * The desktop resolves a track to audio with yt-dlp. The Android equivalent is
 * NewPipeExtractor, and the shape is the same: resolve to a progressive audio
 * stream, hand the URL to ExoPlayer, and cache the resolution briefly because
 * the URLs expire.
 *
 * This is the SEAM rather than the extractor. NewPipe is a large dependency
 * that fetches and parses somebody else's web pages, and wiring it in is a
 * decision about what this app ships and what it does on somebody's network
 * -- so the interface is here, the local library implements it, and a
 * [Streamer] can be plugged in without anything above it changing.
 *
 * What matters for the rest of the app is already settled by this shape: a
 * streamed track carries the same [Track] identity as anything else, so the
 * lyrics, the header and the radio all work on it unchanged.
 */
interface Streamer {

    /** A name for it, for a screen that says where a track came from. */
    val name: String

    /** Tracks matching a query, or empty. Blocking: called off the main thread. */
    fun search(query: String): List<Track>

    /**
     * A playable audio URL for [track], or null.
     *
     * Short-lived by nature -- the hosts sign these -- so the caller resolves
     * late and does not keep one across a session.
     */
    fun resolve(track: Track): String?

    /** The same in a form old speakers know (AAC in MP4), where there is one. */
    fun plain(track: Track): String? = resolve(track)

    /**
     * Tracks related to this one, for a radio that has run out of library.
     *
     * The plan's reason for this: radio should not stop at the edge of what is
     * on the phone.
     */
    fun related(track: Track): List<Track> = emptyList()
}

/** How long a resolved URL is worth keeping. They are signed and they expire. */
private const val RESOLVE_TTL = 4 * 60 * 1000L

/** How many links are made for a song before one its host refuses is handed on. */
private const val LINKS = 3

/**
 * Whether the host honours [link]: two bytes of it, asked for. YouTube hands out links it then refuses for
 * good, about one in five (2026-12-24: 4 of 18, with another one for the same song fine), and says so in
 * 50 ms. Anything but a plain refusal counts as yes.
 */
internal fun opens(link: String): Boolean {
    if (!link.substringAfter("://").substringBefore('/').endsWith("googlevideo.com")) return true
    return runCatching {
        val c = java.net.URL(link).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 4000
        c.setRequestProperty("Range", "bytes=0-1")
        try { (c.responseCode !in Trouble.REFUSALS).also { ok -> if (ok) c.inputStream.use { it.readBytes() } } }
        finally { c.disconnect() }
    }.getOrDefault(true)
}

/**
 * A streamer with its resolutions remembered for a few minutes.
 *
 * Resolving costs a page fetch and a parse, and a queue asks for the same
 * track more than once -- when it is added, and again when it is prepared.
 */
@UnstableApi
class CachedStreamer(private val inner: Streamer, private val opens: (String) -> Boolean = ::opens) : Streamer by inner {
    private val held = java.util.concurrent.ConcurrentHashMap<Long, Pair<String, Long>>()

    /** Drop a resolved URL the host has stopped honouring (a 403 on a signed link); one made since stays. */
    fun refused(link: String) { held.entries.removeIf { it.value.first == link } }

    /**
     * Kept until the link says it expires (YouTube's `expire=`, hours away),
     * less a margin; [RESOLVE_TTL] where it does not say. A seek opens the
     * link again, and asking afresh then cost seconds of silence -- and could
     * hand back another format than the one half played.
     */
    /** One lock per track: the player and the look-ahead asking at once make one request, not two. */
    private val asking = java.util.concurrent.ConcurrentHashMap<Long, Any>()

    override fun resolve(track: Track): String? {
        held[track.id]?.let { (url, until) -> if (System.currentTimeMillis() < until) return url }
        val lock = asking.computeIfAbsent(track.id) { Any() }
        synchronized(lock) {
            try { return resolveNow(track) } finally { asking.remove(track.id, lock) }
        }
    }

    private fun resolveNow(track: Track): String? {
        val now = System.currentTimeMillis()
        held[track.id]?.let { (url, until) -> if (now < until) return url }
        var got = inner.resolve(track) ?: return null
        var good = opens(got)
        for (n in 2..LINKS) {
            if (good) break
            android.util.Log.i("MildStream", "a refused link for ${track.title}: link $n")
            got = inner.resolve(track) ?: break
            good = opens(got)
        }
        // Handed on for the player to try, but not kept.
        if (!good) return got
        val expires = runCatching { android.net.Uri.parse(got).getQueryParameter("expire")?.toLong() }
            .getOrNull()?.let { it * 1000 - 10 * 60_000L }
        held[track.id] = got to (expires?.takeIf { it > now } ?: (now + RESOLVE_TTL))
        return got
    }
}

/**
 * A track that came from a stream rather than from the phone.
 *
 * The id is negative so it cannot collide with a MediaStore row id, which is
 * what the play history and the radio are keyed on.
 */
fun streamedTrack(key: String, title: String, artist: String, album: String,
                  length: Double, uri: String): Track =
    Track(
        id = -(key.hashCode().toLong() and 0x7fffffffL) - 1,
        uri = uri, title = title, artist = artist, album = album,
        albumId = -1L, length = length, year = 0, trackNo = 0)
