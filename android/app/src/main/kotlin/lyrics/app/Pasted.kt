package lyrics.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import lyrics.clock.songFromVideo
import lyrics.player.Track
import lyrics.player.Uploads
import lyrics.player.streamedTrack
import lyrics.sources.*
import java.net.HttpURLConnection
import java.net.URL

/** Pasted and shared links on the phone: [LinkReader] with this phone's network. */
object Pasted {
    /** A link shared to the app, for Search to open. */
    var shared by mutableStateOf<String?>(null)

    private const val KEEP_MS = 10 * 60_000L
    private val held = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, LinkFound>>()

    private object Web : LinkWeb {
        override fun page(url: String): Pair<String, String> {
            var at = url
            // Followed by hand: a redirect from https to http (or back) is not followed by itself.
            repeat(8) {
                val c = URL(at).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 10_000; c.readTimeout = 10_000
                    c.instanceFollowRedirects = false
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                        "Chrome/140.0.0.0 Safari/537.36")
                    c.setRequestProperty("Accept-Language", "en")
                    val code = c.responseCode
                    if (code in 300..399) {
                        at = URL(URL(at), c.getHeaderField("Location") ?: throw LinkStatus(code)).toString()
                    } else {
                        if (code != 200) throw LinkStatus(code)
                        return at to c.inputStream.bufferedReader().use { it.readText() }
                    }
                } finally { c.disconnect() }
            }
            throw java.io.IOException("too many redirects")
        }

        override fun uploads(link: Link): LinkFound {
            fun row(u: lyrics.player.Upload, album: String = "") =
                if (link.service == "youtube") reader.upload(u.title, u.by, u.url, u.art, u.seconds * 1000)
                else LinkSong(u.title, u.by, album, u.seconds * 1000, u.art, stream = u.url)
            if (link.kind == "track") return row(Uploads.one(link.url)).let { LinkFound("track", it.name, it.by, it.art, listOf(it)) }
            // YouTube Music's album page moves on to the playlist it is.
            val url = if ("/browse/" !in link.url) link.url else
                Regex("OLAK5uy_[A-Za-z0-9_-]+").find(page(link.url).second)?.let { "https://www.youtube.com/playlist?list=${it.value}" }
                    ?: throw LinkError("that YouTube Music album cannot be read here")
            val (head, rows) = Uploads.list(url)
            val songs = rows.map { row(it, head.title) }
            return LinkFound("playlist", head.title.ifEmpty { if (link.service == "youtube") "YouTube playlist" else "SoundCloud set" },
                             head.by, songs.firstOrNull()?.art.orEmpty().ifEmpty { head.art }, songs)
        }
    }

    private val reader = LinkReader(Web, { t, a -> songFromVideo(t, a) })

    /** What [link] is, kept ten minutes; throws [LinkError]. Blocking. */
    fun read(link: Link): LinkFound {
        held[link.url]?.let { (at, got) -> if (System.currentTimeMillis() - at < KEEP_MS) return got }
        return reader.read(link).also { held[link.url] = System.currentTimeMillis() to it }
    }
}

/** An upload as something the queue can hold: under the song it is of, streamed from its own page. */
@UnstableApi
private fun LinkSong.track(queue: Queue): Track = streamedTrack(key = stream, title = song, artist = songBy, album = album,
    length = ms / 1000.0, uri = stream).also { queue.know(it, art) }

private fun LinkSong.sp() = SpTrack(spotify, name, by, album, art, ms / 1000.0, disc, no)

/** What a link in the search field is: the song, or the album, artist or playlist with its songs. */
@UnstableApi
@Composable
fun LinkResult(link: Link?, offline: Boolean, queue: Queue, kinds: Kinds, nav: Nav, keep: (String) -> Unit, bottom: Dp) {
    var got by remember(link) { mutableStateOf<LinkFound?>(null) }
    var why by remember(link) { mutableStateOf<String?>(null) }
    /** The one picked of a number's several. */
    var picked by remember(link) { mutableStateOf<LinkFound?>(null) }
    LaunchedEffect(link, offline) {
        why = null
        if (link == null) { why = "That link is no song, album, artist or playlist this knows."; return@LaunchedEffect }
        if (offline) { why = "You’re offline: that link is read once you’re back online."; return@LaunchedEffect }
        delay(150)
        try { got = withContext(Dispatchers.IO) { Pasted.read(link) }; keep(link.url) }
        catch (e: LinkError) { why = e.message?.replaceFirstChar { it.uppercase() } + "." }
    }
    val f = picked ?: got
    fun play(songs: List<LinkSong>, i: Int) {
        // Uploads stream from their own page; every other song plays by name, wherever songs play.
        if (songs[i].stream.isNotEmpty()) queue.playList(songs.map { it.track(queue) }, i)
        else nav.playSpotify(songs.map { it.sp() }, i)
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(top = 16.dp, bottom = bottom)) {
        when {
            f == null -> item { Note(why ?: "Reading the link…") }
            f.choices.isNotEmpty() -> {
                item { Note("More than one song has that id. Which one?") }
                for ((i, c) in f.choices.withIndex()) item(key = "c$i") {
                    PlaceRow(c.name, c.sub, null, null, artUrl = c.art) { if (c.songs.size == 1) play(c.songs, 0) else picked = c }
                }
            }
            else -> {
                val from = LINK_NAMES[f.service].orEmpty()
                if (f.kind != "track") item(key = "head") {
                    Row(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Art(f.art, f.art, 320, f.name, Modifier.size(96.dp), radius = if (f.kind == "artist") 48.dp else 8.dp)
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(f.name, color = Mild.t, fontSize = 22.sp, fontWeight = FontWeight.Black, lineHeight = 26.sp, maxLines = 3)
                            Text(listOf(f.kind.replaceFirstChar { it.uppercase() }, f.sub.takeIf { it != "Artist" }.orEmpty(), from)
                                     .filter { it.isNotEmpty() }.joinToString(" · "),
                                 color = Mild.t(0.62f), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2,
                                 modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    if (f.songs.isNotEmpty()) Row(Modifier.padding(start = 6.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Play", primary = true, icon = Icons.playFill) { play(f.songs, 0) }
                        SmallButton("Shuffle", icon = Icons.shuffle) { play(f.songs.shuffled(), 0) }
                        SmallButton("Add to playlist", icon = Icons.plus) {
                            PlaylistMenu.adding = f.songs.map {
                                if (it.stream.isEmpty()) lyrics.player.ListSong(it.name, it.by, it.album, it.ms / 1000.0, it.art)
                                else lyrics.player.ListSong(it.song, it.songBy, it.album, it.ms / 1000.0, it.art, it.stream)
                            }
                        }
                    }
                }
                if (f.songs.isEmpty()) item { Note("No songs could be read there.") }
                for ((i, s) in f.songs.withIndex()) item(key = "s$i") {
                    val lead = if (f.kind == "album") "${if (s.no > 0) s.no else i + 1}" else null
                    if (s.stream.isNotEmpty()) {
                        val t = remember(s) { s.track(queue) }
                        SongRow(queue, t, null, null, onPlay = { play(f.songs, i) }, tag = from,
                                sub = listOf(s.by, s.album).filter { it.isNotEmpty() }.joinToString(" · "))
                    } else SpRow(s.sp(), kinds, lead) { play(f.songs, i) }
                }
            }
        }
    }
}
