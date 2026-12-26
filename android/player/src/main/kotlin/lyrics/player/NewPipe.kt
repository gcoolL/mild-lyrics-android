package lyrics.player

import androidx.media3.common.util.UnstableApi
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * A [Streamer] over NewPipeExtractor: YouTube Music, by scraping.
 *
 * There is no key and no account. The extractor asks the site for the page a
 * browser would get and reads the answer, which is why it has to run the
 * site's own JavaScript to work the stream URL out -- that is the Rhino
 * dependency, and it is most of the size this adds to the APK.
 *
 * Two things follow from that and are worth being plain about. It can BREAK,
 * because it depends on somebody else's page staying the shape it was; every
 * call here is therefore allowed to fail and every caller treats an empty
 * answer as ordinary. And it is asked for MUSIC songs specifically, not
 * videos, so a radio that runs past the end of the library lands on a song
 * rather than on an hour-long upload of rain noise.
 */

/**
 * The extractor's HTTP, on the JDK's own client.
 *
 * `core:sources` has an OkHttp with per-host caps and a cancel token, but it
 * is shaped around the lyric walk -- coalescing, its own retry rule, its own
 * patience table -- and none of that is right for a page fetch whose result is
 * a stream URL. A plain connection is the honest amount of machinery.
 */
private object JdkDownloader : Downloader() {

    /** Ordinary-browser shaped, because an extractor that announces itself is blocked. */
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:129.0) Gecko/20100101 Firefox/129.0"

    override fun execute(request: Request): Response {
        val url = URL(request.url())
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        conn.requestMethod = request.httpMethod()
        conn.setRequestProperty("User-Agent", UA)
        for ((name, values) in request.headers()) {
            conn.setRequestProperty(name, null)
            for (v in values) conn.addRequestProperty(name, v)
        }
        val body = request.dataToSend()
        if (body != null) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
        }
        try {
            val code = conn.responseCode
            // The extractor has a type for this one case, and it means
            // something specific: not "we are down" but "prove you are a
            // person". Everything above it just fails.
            if (code == 429) throw ReCaptchaException("reCaptcha", request.url())
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            return Response(code, conn.responseMessage, conn.headerFields, text,
                            conn.url.toString())
        } catch (e: IOException) {
            throw e
        } finally {
            conn.disconnect()
        }
    }
}

/** Set up once, whatever asks first. The extractor is global by design. */
private val ready: Unit by lazy {
    NewPipe.init(JdkDownloader,
                 Localization.fromLocale(Locale.getDefault()),
                 ContentCountry(Locale.getDefault().country.ifBlank { "US" }))
}

@UnstableApi
class YouTubeMusic : Streamer {

    override val name = "YouTube Music"

    private val service: StreamingService get() { ready; return ServiceList.YouTube }

    override fun search(query: String): List<Track> = runCatching {
        val handler = service.searchQHFactory.fromQuery(
            query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        SearchInfo.getInfo(service, handler).relatedItems
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { it.asTrack() }
    }.getOrDefault(emptyList())

    override fun resolve(track: Track): String? = link(track, plain = false)
    override fun plain(track: Track): String? = link(track, plain = true)

    private fun link(track: Track, plain: Boolean): String? = runCatching {
        ready
        // By the page's own site: a pasted link's songs stream from SoundCloud and Bandcamp too.
        val info = StreamInfo.getInfo(NewPipe.getServiceByUrl(track.uri), track.uri)
        ((if (plain) bestAudio(info.audioStreams.filter { it.format == org.schabi.newpipe.extractor.MediaFormat.M4A }) else null) ?: bestAudio(info.audioStreams)).also {
            if (it == null) android.util.Log.w("MildStream", "no progressive audio among ${info.audioStreams.size} streams " +
                info.audioStreams.joinToString { s -> s.deliveryMethod.name })
        }?.let { it.content ?: it.url }
    }.onFailure { android.util.Log.w("MildStream", "YouTube refused ${track.uri}: $it") }.getOrNull()

    override fun related(track: Track): List<Track> = runCatching {
        ready
        if ("youtu" !in track.uri) return emptyList()
        // A watch page's "related" is YouTube's, not YouTube Music's: next to
        // a song it happily offers gaming videos, vlogs and music videos. Only
        // uploads from an artist's auto-made "- Topic" channel are taken --
        // the plain studio audio, never a video with its skits and intros.
        StreamInfo.getInfo(service, track.uri).relatedItems
            .filterIsInstance<StreamInfoItem>()
            .filter { it.uploaderName.orEmpty().trim().endsWith(" - Topic", ignoreCase = true) }
            .mapNotNull { it.asTrack() }
            .map { it.copy(artist = it.artist.removeSuffix(" - Topic")) }
    }.getOrDefault(emptyList())

    /**
     * The best progressive audio stream, or none.
     *
     * Progressive only: an adaptive manifest would have to be handed to
     * ExoPlayer as a manifest, and what the seam promises its callers is a URL
     * that plays. Highest bitrate among those, because the phone is going to
     * decode it either way and the difference is bytes over the air, not work.
     */
    private fun bestAudio(streams: List<AudioStream>): AudioStream? =
        streams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.averageBitrate.takeIf { b -> b > 0 } ?: it.bitrate }
}

/** A page of uploads: a song by itself, or a playlist or set with its songs. */
data class Upload(val title: String, val by: String, val url: String, val art: String, val seconds: Long)

/**
 * SoundCloud's songs and sets and YouTube's playlists, for pasted links: the
 * part of the desktop's `pasted_links` that asks yt-dlp. Blocking; throws
 * where the site does not answer.
 */
object Uploads {
    private fun art(images: List<org.schabi.newpipe.extractor.Image>?) =
        images.orEmpty().maxByOrNull { it.width }?.url.orEmpty()

    fun one(url: String): Upload {
        ready
        val i = StreamInfo.getInfo(NewPipe.getServiceByUrl(url), url)
        return Upload(i.name.orEmpty(), i.uploaderName.orEmpty(), url, art(i.thumbnails), i.duration.coerceAtLeast(0))
    }

    /** The list itself (its url "" and seconds 0), and its first [most] songs. */
    fun list(url: String, most: Int = 100): Pair<Upload, List<Upload>> {
        ready
        val site = NewPipe.getServiceByUrl(url)
        val info = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(site, url)
        val rows = info.relatedItems.toMutableList()
        var next = info.nextPage
        while (rows.size < most && org.schabi.newpipe.extractor.Page.isValid(next)) {
            val more = runCatching { org.schabi.newpipe.extractor.playlist.PlaylistInfo.getMoreItems(site, url, next) }.getOrNull() ?: break
            if (more.items.isEmpty()) break
            rows += more.items
            next = more.nextPage
        }
        val songs = rows.take(most).filter { it.duration != 0L }.map {      // a deleted or private one has no length
            Upload(it.name.orEmpty(), it.uploaderName.orEmpty(), it.url.orEmpty(), art(it.thumbnails), it.duration.coerceAtLeast(0))
        }
        return Upload(info.name.orEmpty(), info.uploaderName.orEmpty(), "", art(info.thumbnails), 0) to songs
    }
}

/** One search result as a track, if it is one. */
private fun StreamInfoItem.asTrack(): Track? {
    val link = url ?: return null
    if (duration <= 0) return null
    // `looks_like_a_song` on the desktop refuses anything under twenty
    // seconds, and an hour is the other end of the same judgement: neither is
    // a song, and a radio that queues one has plainly lost the thread.
    if (duration < 20 || duration > 3600) return null
    return streamedTrack(
        key = link,
        title = name ?: "",
        // The uploader on a MUSIC search is the artist; on a video search it
        // would be a channel, which is one reason this only asks for songs.
        artist = uploaderName ?: "",
        album = "",
        length = duration.toDouble(),
        uri = link)
}

/**
 * YouTube videos as the YouTube app plays them, for the lyrics on a video's
 * clock (the desktop's `yt_captions`): which upload a session is, and its
 * caption tracks' json3 links.
 */
object YouTubeVideos {

    private val service: StreamingService get() { ready; return ServiceList.YouTube }

    /**
     * The upload a player's session is: the video search's hit with that very
     * title, the channel as the session names it, and the length within two
     * seconds. "" rather than a near miss: another upload's cut moves the
     * lyrics the wrong way. Null where YouTube could not be asked (ask again).
     */
    fun find(title: String, channel: String, length: Double): String? = runCatching {
        val handler = service.searchQHFactory.fromQuery(
            title, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        val norm = { s: String -> s.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim() }
        SearchInfo.getInfo(service, handler).relatedItems
            .filterIsInstance<StreamInfoItem>()
            .take(12)
            .firstOrNull { item ->
                norm(item.name ?: "") == norm(title) &&
                    (channel.isBlank() || norm(item.uploaderName ?: "").removeSuffix(" - topic") == norm(channel).removeSuffix(" - topic")) &&
                    (length <= 0 || item.duration <= 0 || kotlin.math.abs(item.duration - length) <= 2.0)
            }
            ?.url?.let { idOf(it) } ?: ""
    }.onFailure { android.util.Log.w("MildCaptions", "search failed: $it") }.getOrNull()

    private val ID = Regex("(?:v=|youtu\\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})")

    /** The video id in a YouTube link, or the link when it is an id already. */
    fun idOf(link: String): String? =
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(link)) link else ID.find(link)?.groupValues?.get(1)

    /**
     * The json3 links of a video's own-language uploaded subtitles and its
     * recogniser's own automatic track ("uploaded", "auto"; "" for none), as
     * the desktop's `links_of`: never a machine translation (the desktop's `-orig`).
     */
    fun captionLinks(id: String): Map<String, String>? = runCatching {
        val info = StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$id")
        val subs = info.subtitles.orEmpty()
        // A video YouTube dubs lists the recogniser's own track (no variant, or one that changes from
        // ask to ask: unified, gemini) among translations of it (variant=timing-optimized): the own one first.
        val auto = subs.filter { it.isAutoGenerated }
            .sortedBy { if ("variant=timing-optimized" in it.content) 1 else 0 }
        val spoken = auto.firstOrNull()?.languageTag?.substringBefore('-')?.lowercase(Locale.ROOT).orEmpty()
        fun json3(url: String) = url.replace(Regex("&fmt=[^&]*"), "") + "&fmt=json3"
        fun base(tag: String) = tag.substringBefore('-').lowercase(Locale.ROOT)
        val uploaded = subs.filter { !it.isAutoGenerated }
            .sortedWith(compareBy({ spoken.isNotEmpty() && base(it.languageTag) != spoken }, { base(it.languageTag) != "en" }))
            .firstOrNull()
        mapOf("uploaded" to (uploaded?.content?.let(::json3) ?: ""),
              "auto" to (auto.firstOrNull()?.content?.let(::json3) ?: ""))
    }.onFailure { android.util.Log.w("MildCaptions", "no captions for $id: $it") }.getOrNull()

    /** A link's JSON text, or null where it could not be had. */
    fun fetch(url: String): String? = runCatching {
        ready
        val r = org.schabi.newpipe.extractor.NewPipe.getDownloader().get(url)
        if (r.responseCode() in 200..299) r.responseBody() else null
    }.getOrNull()
}
