package lyrics.app

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.player.Filing
import lyrics.player.HereAlbum
import lyrics.player.ListSong
import lyrics.player.Net
import lyrics.player.Track
import lyrics.player.albumsHere
import lyrics.player.artistsHere

/** What is on this phone and plays without a connection, and downloading more of it. */

/** The kinds of song here, as the desktop's On this computer page tells them apart. */
private val KINDS = listOf("All", "Your files", "Downloaded", "Heard before")

fun songsSaid(n: Int) = "%,d song".format(n) + if (n == 1) "" else "s"

/** The songs kept once heard that are no file here; read again when one comes or goes. */
@UnstableApi
@Composable
fun rememberKept(queue: Queue): List<Track> {
    val got by produceState(emptyList<Track>(), Offline.kept, queue.tracks.size) {
        value = withContext(Dispatchers.IO) { queue.stationRef.keptSongs() }
    }
    return got
}

/** The library's On this phone tab: files, downloads and the songs kept once heard, and how the downloads are doing. */
@UnstableApi
@Composable
fun HereTab(queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, bottom: Dp) {
    val side = sideways()
    val kept = rememberKept(queue)
    val tracks = queue.tracks
    val all = remember(tracks, kept) { tracks + kept }
    val own = remember(tracks) { tracks.groupBy { Filing.isDownload(it) } }
    val kind = nav.hereKind.takeIf { it in KINDS } ?: "All"
    val shown = when (kind) {
        "Your files" -> own[false].orEmpty()
        "Downloaded" -> own[true].orEmpty()
        "Heard before" -> kept
        else -> all
    }
    FadingColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(top = 14.dp, bottom = bottom)) {
        item(key = "downloads") { DownloadPanel(Modifier.padding(bottom = 12.dp)) }
        item(key = "head") {
            // Only where there is more than one kind to tell apart.
            if (kept.isNotEmpty() || own[true] != null) Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 6.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in KINDS) {
                    val on = k == kind
                    Box(Modifier.inSight(on).heightIn(min = 32.dp).clip(RoundedCornerShape(9.dp)).background(if (on) Mild.t else Mild.t(0.10f))
                        .clickable { nav.hereKind = k }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        Text(k, color = if (on) Mild.on else Mild.t(0.75f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
            val about: @Composable (Modifier) -> Unit = { m ->
                Text((if (Offline.now) "Offline · ${songsSaid(all.size)} ready" else "Played by Mild Lyrics itself · ${songsSaid(shown.size)}") +
                     (if (queue.folder.isNotBlank()) " · ${folderName(queue.folder)}" else ""),
                     color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = m)
            }
            if (!side) about(Modifier.padding(start = 6.dp, bottom = 8.dp))
            if (shown.isNotEmpty()) Row(Modifier.padding(start = 6.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                SmallButton("Shuffle all", primary = true, icon = Icons.shuffle) { queue.playList(shown, shuffle = true) }
                if (tracks.isNotEmpty()) SmallButton("Start radio") { queue.startRadio() }
                if (side) about(Modifier.weight(1f).padding(start = 8.dp))
            }
        }
        rows(shown, side, key = { _, t -> t.id }) { i, t -> SongRow(queue, t, kinds, likes, onPlay = { queue.playList(shown, i) }, nav = nav) }
        if (shown.isEmpty()) item {
            Note(when (kind) {
                "Downloaded" -> "Songs you download are saved here, in Music/${Filing.FOLDER}, with their covers and lyrics."
                "Heard before" -> if (queue.stationRef.heard.on) "Songs you stream stay here once heard, and play again without a connection."
                                  else "Keep heard songs is off, in Settings ▸ Playback."
                else -> "Nothing on this phone that Android calls music."
            })
        }
    }
}

/** The run of downloads: how far it is, and what did not work. */
@UnstableApi
@Composable
fun DownloadPanel(modifier: Modifier = Modifier) {
    @Suppress("UNUSED_EXPRESSION") Downloads.rev
    val bad = Downloads.failed
    val on = Downloads.running
    if (!on && bad.isEmpty()) return
    Panel(modifier) {
        if (on) Column(Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val now = Downloads.now
                TwoLines(downloadSaid(), now?.let { (s, more) -> listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" · ") +
                    if (more > 0) " and $more more" else "" }.orEmpty(), Modifier.weight(1f).padding(end = 10.dp))
                SmallButton("Cancel") { Downloads.cancel() }
            }
            val part = (Downloads.come / Downloads.total.coerceAtLeast(1)).coerceIn(0f, 1f)
            Box(Modifier.padding(top = 10.dp, end = 4.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Mild.t(0.12f))) {
                Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(Mild.PINK))
            }
        }
        if (on && bad.isNotEmpty()) PanelRule()
        if (bad.isNotEmpty()) Column(Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 12.dp)) {
            Text("${songsSaid(bad.size)} not downloaded", color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            for ((s, why) in bad.take(4)) Text("${s.title}: $why", color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                                               maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Try again", primary = true) { Downloads.retry() }
                SmallButton("Dismiss") { Downloads.forgetFailed() }
            }
        }
    }
}

// ---- downloading ------------------------------------------------------------

/** What is about to be downloaded, asked about first: the first time, a long list, or on mobile data. */
@UnstableApi
object DownloadAsk {
    class Ask(val songs: List<Queue.Named>, val had: Int, val name: String)
    var open by mutableStateOf<Ask?>(null)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mild-settings", Context.MODE_PRIVATE)
    private fun told(ctx: Context) = prefs(ctx).getBoolean("home_download_told", false)

    /** The songs of a list with no file here yet. */
    fun missing(queue: Queue, songs: List<Queue.Named>): List<Queue.Named> =
        songs.filter { queue.stationRef.fileFor(Offline.named(it.title, it.artist, it.length)) == null }

    /** A song, or all of an album or playlist, saved to the phone. */
    fun start(ctx: Context, queue: Queue, songs: List<Queue.Named>, name: String = "") {
        fun say(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
        if (Offline.now) { say("You're offline: downloads need a connection"); return }
        val want = missing(queue, songs)
        if (want.isEmpty()) { say(if (songs.isEmpty()) "Nothing in it to download yet" else "Already on this phone"); return }
        if (told(ctx) && want.size < Downloads.BIG && !Net.metered && Downloads.allowed()) go(ctx, want)
        else open = Ask(want, songs.size - want.size, name)
    }

    fun go(ctx: Context, songs: List<Queue.Named>) {
        prefs(ctx).edit().putBoolean("home_download_told", true).apply()
        val n = Downloads.add(songs)
        Toast.makeText(ctx, when (n) { 0 -> "Already being downloaded"; 1 -> "Downloading “${songs[0].title}”"; else -> "Downloading $n songs" },
                       Toast.LENGTH_SHORT).show()
    }
}

/** The question before a download, wherever it was asked for. */
@UnstableApi
@Composable
fun DownloadHost() {
    val ctx = LocalContext.current
    val ask = DownloadAsk.open ?: return
    val permit = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) DownloadAsk.go(ctx, ask.songs) else Toast.makeText(ctx, "Android didn't allow saving songs", Toast.LENGTH_SHORT).show()
        DownloadAsk.open = null
    }
    val n = ask.songs.size
    val mb = ask.songs.sumOf { if (it.length > 0) it.length else 210.0 } * Downloads.RATE / 8 / 1000
    val free = remember { runCatching { android.os.Environment.getExternalStorageDirectory().usableSpace / 1e6 }.getOrDefault(0.0) }
    fun big(x: Double) = if (x >= 1000) "%.1f GB".format(x / 1000) else "${Math.round(x).coerceAtLeast(1)} MB"
    MildDialog(if (n == 1) "Download “${ask.songs[0].title}”?" else "Download $n songs?", "Download",
        onConfirm = {
            if (!Downloads.allowed()) permit.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else { DownloadAsk.go(ctx, ask.songs); DownloadAsk.open = null }
        }, onDismiss = { DownloadAsk.open = null },
        note = listOfNotNull(
            "About ${big(mb)}" + (if (free > 0) ", ${big(free)} free" else "") + ". Saved in Music/${Filing.FOLDER}, with ${if (n == 1) "its name, cover and lyrics" else "their names, covers and lyrics"}.",
            if (Net.metered) "You're on mobile data." else null,
            if (ask.had > 0) "${ask.had} already on this phone ${if (ask.had == 1) "is" else "are"} skipped." else null,
            if (free > 0 && mb > free) "That is more than the space left there." else null).joinToString(" "))
}

/** What a list's Download button says now: to do, how far, done; null where there is nothing to say. */
@UnstableApi
@Composable
private fun downloadState(queue: Queue, songs: List<Queue.Named>): Pair<String, Float>? {
    @Suppress("UNUSED_EXPRESSION") Downloads.rev
    if (songs.isEmpty() || Offline.now) return null
    val missing = remember(songs, queue.tracks) { DownloadAsk.missing(queue, songs) }
    if (missing.isEmpty()) return "Downloaded" to 1f
    if (!Downloads.running) return "Download" to 0f
    if (missing.size == 1) return Downloads.partOf(missing[0])?.let { "${(it * 100).toInt()}%" to it }
        ?: if (Downloads.waiting(missing[0])) "Waiting" to 0f else "Download" to 0f
    val waits = missing.take(200).count { Downloads.waiting(it) }
    return if (waits == 0) "Download" to 0f else "${songs.size - missing.size} of ${songs.size}" to (songs.size - missing.size).toFloat() / songs.size
}

/** Download, for a page's list of songs: with its word, or ([small]) its glyph alone. */
@UnstableApi
@Composable
fun DownloadButton(queue: Queue, nav: Nav, songs: List<Queue.Named>, name: String, small: Boolean = false, tint: androidx.compose.ui.graphics.Color? = null) {
    val ctx = LocalContext.current
    val (said, part) = downloadState(queue, songs) ?: return
    val go = { if (said == "Download") DownloadAsk.start(ctx, queue, songs, name) else { nav.lib.clear(); nav.tab = Tab.LIBRARY; nav.libTab = "On this phone" } }
    val icon = if (said == "Downloaded") Icons.check else Icons.download
    if (!small) { SmallButton(said, icon = icon, onClick = go); return }
    val ink = tint ?: Mild.t
    Box(Modifier.size(if (tint != null) 40.dp else 34.dp).clip(RoundedCornerShape(10.dp)).background(if (tint != null) tint.copy(alpha = 0.16f) else Mild.t(0.10f)).clickable(onClick = go)
        .semantics { contentDescription = said }
        .drawBehind {
            if (said == "Download" || said == "Downloaded") return@drawBehind
            val w = 2.dp.toPx(); val pad = 6.dp.toPx()
            drawArc(ink, -90f, 360f * part.coerceIn(0.03f, 1f), false, androidx.compose.ui.geometry.Offset(pad, pad),
                    androidx.compose.ui.geometry.Size(size.width - 2 * pad, size.height - 2 * pad), style = Stroke(w))
        }, contentAlignment = Alignment.Center) { Glyph(icon, 17.dp, ink) }
}

fun SpTrack.named() = Queue.Named(title, artist, album, length, art)

/** A song's Download row in its menu, or null where there is nothing to say. */
@UnstableApi
@Composable
fun downloadRow(queue: Queue, nav: Nav, ref: SongRef, close: () -> Unit): Triple<androidx.compose.ui.graphics.vector.ImageVector, String, () -> Unit>? {
    val ctx = LocalContext.current
    val song = remember(ref) {
        val stream = ref.track?.uri?.takeIf { it.startsWith("https://") }.orEmpty()
        Queue.Named(ref.title, ref.artist, ref.album, ref.length, ref.art?.takeIf { it.startsWith("https://") }.orEmpty(), stream)
    }
    if (ref.track?.uri?.startsWith("http://") == true || ref.title.isBlank()) return null
    // The reader's own file: nothing to say of a download.
    if (ref.track != null && ref.track.id >= 0 && !Filing.isDownload(ref.track)) return null
    val (said, _) = downloadState(queue, listOf(song)) ?: return null
    val page = { close(); nav.lib.clear(); nav.tab = Tab.LIBRARY; nav.libTab = "On this phone" }
    return when (said) {
        "Download" -> Triple(Icons.download, "Download") { close(); DownloadAsk.start(ctx, queue, listOf(song)) }
        "Downloaded" -> Triple(Icons.check, "Downloaded", page)
        else -> Triple(Icons.download, if (said == "Waiting") "Waiting to download" else "Downloading $said", page)
    }
}

// ---- offline -----------------------------------------------------------------

/** Home with no connection: the albums and artists on this phone, what was played, and playlists with songs that play now. */
@UnstableApi
@Composable
fun OfflineHome(queue: Queue, likes: Likes, nav: Nav, set: lyrics.viewer.Settings) {
    val ctx = LocalContext.current
    val station = queue.stationRef
    val kept = rememberKept(queue)
    val tracks = queue.tracks
    val all = remember(tracks, kept) { tracks + kept }
    val side = sideways()
    val art = { t: Track -> queue.artOf(t).orEmpty() }
    val albums by produceState(emptyList<HereAlbum>(), all) { value = withContext(Dispatchers.Default) { albumsHere(all, art) } }
    val who by produceState(emptyList<Pair<String, List<Track>>>(), all) { value = withContext(Dispatchers.Default) { artistsHere(all) } }
    val heard = remember { Heard.get(ctx) }
    val recent by produceState(emptyList<Track>(), all, heard.version) {
        value = withContext(Dispatchers.Default) {
            val seen = HashSet<String>()
            heard.recent(300).asSequence().map { it.asSp() }.filter { seen.add((it.title + "|" + it.artist).lowercase()) }.mapNotNull { s ->
                val t = Offline.named(s.title, s.artist, s.length)
                station.fileFor(t) ?: station.keptFor(t)?.let(station::trackOf)
            }.distinctBy { it.id }.take(if (side) 10 else 9).toList()
        }
    }
    remember { Mine.load(ctx); true }
    class Place(val name: String, val sub: String, val songs: List<ListSong>?, val page: LibPage)
    val lists by produceState(emptyList<Place>(), all, Mine.lists.size, likes.version) {
        value = withContext(Dispatchers.Default) {
            fun count(songs: List<Pair<String, String>>) = songs.count { (t, a) -> station.ready(Offline.named(t, a, 0.0)) }
            fun said(n: Int, of: Int) = if (n < of) "%,d of %,d songs here".format(n, of) else songsSaid(of)
            val liked = likes.named().map { (t, a, _) -> t to a }
            val own = Mine.lists.mapNotNull { p -> count(p.songs.map { it.title to it.artist }).takeIf { it > 0 }?.let { Place(p.name, said(it, p.songs.size), p.songs, LibPage.Mine(p.id)) } }
            count(liked).takeIf { it > 0 }?.let { listOf(Place("Liked songs", said(it, liked.size), null, LibPage.Liked)) }.orEmpty() + own
        }
    }

    // Why the page is thin, and the ways on from here.
    Column(Modifier.padding(horizontal = 20.dp, vertical = if (side) 6.dp else 16.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mild.t(0.08f)).padding(16.dp)) {
        val byHand = set.offline == "on"
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.cloudOff, 20.dp, Mild.t)
            Text("Offline · ${songsSaid(all.size)} ready", color = Mild.t, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
        }
        Text("Songs play from this phone only" + if (Sends.held) ". ${Sends.HELD_SAYS}." else if (!byHand) ". This ends by itself once there is a connection."
             else if (Offline.connected && set.offlineWords) ", and lyrics are still looked up." else ".",
             color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp, modifier = Modifier.padding(top = 6.dp))
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (all.isNotEmpty()) SmallButton("Shuffle all", primary = true, icon = Icons.shuffle) { queue.playList(all, shuffle = true) }
            SmallButton("Show songs") { nav.lib.clear(); nav.libTab = "On this phone"; nav.tab = Tab.LIBRARY }
            if (byHand || Sends.held) SmallButton("Go online") {
                if (Sends.held) { if (byHand) set.offline = "auto"; Sends.ask(); return@SmallButton }
                set.offline = "auto"
                Toast.makeText(ctx, if (Offline.connected) "Back online" else "No connection yet: online again once there is one", Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (albums.isNotEmpty()) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
        val across = if (side) 5 else 2
        Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
            ShelfTitle("Albums on this phone", Modifier.weight(1f))
            if (albums.size > across * 2) Text("See all ${albums.size}", color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { nav.lib.clear(); nav.libTab = "Albums"; nav.tab = Tab.LIBRARY }.padding(4.dp))
        }
        for (row in albums.take(across * 2).chunked(across)) Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (a in row) HereAlbumTile(queue, a, Modifier.weight(1f)) { nav.open(LibPage.Here(a.title, a.by)) }
            repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (recent.isNotEmpty()) Column(Modifier.padding(top = 18.dp)) {
        ShelfTitle("Recently played", Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            recent.forEachIndexed { i, t ->
                Tile(queue, t, t.album, t.title, t.artist, titleSize = 14.sp, modifier = Modifier.width(118.dp)) { queue.playList(recent, i) }
            }
        }
    }
    if (who.size > 1) Column(Modifier.padding(top = 26.dp)) {
        ShelfTitle("Artists on this phone", Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for ((name, songs) in who) Column(Modifier.width(96.dp).clip(RoundedCornerShape(10.dp)).clickable { nav.open(LibPage.Here("", name)) }.padding(bottom = 6.dp),
                                              horizontalAlignment = Alignment.CenterHorizontally) {
                val face = rememberArtistArt(name).ifEmpty { queue.artOf(songs[0]).orEmpty() }
                Art(face.ifEmpty { null }, face.ifEmpty { null }, 160, name, Modifier.size(96.dp), initial = name, round = true)
                Text(name, color = Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                Text(songsSaid(songs.size), color = Mild.t(0.55f), fontSize = 12.5.sp, maxLines = 1)
            }
        }
    }
    if (lists.isNotEmpty()) Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 26.dp)) {
        ShelfTitle("Playlists", Modifier.padding(start = 8.dp, bottom = 6.dp))
        for (p in lists) if (p.songs == null) PlaceRow(p.name, p.sub, null, queue, heart = true) { nav.open(p.page) }
        else Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { nav.open(p.page) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ListArt(p.songs, p.name, queue, 44.dp)
            TwoLines(p.name, p.sub, Modifier.weight(1f).padding(start = 12.dp))
        }
    }
    if (albums.isEmpty() && recent.isEmpty() && lists.isEmpty() && all.isEmpty())
        Note("Songs you play or download show here, and play without a connection.")
}

@UnstableApi
@Composable
fun HereAlbumTile(queue: Queue, a: HereAlbum, modifier: Modifier, onOpen: () -> Unit) =
    Tile(queue, a.songs.firstOrNull { !queue.artOf(it).isNullOrEmpty() } ?: a.songs[0], a.title, a.title,
         listOf(a.by, songsSaid(a.songs.size)).filter { it.isNotBlank() }.joinToString(" · "), modifier = modifier, onClick = onOpen)

/** An album ([page]'s title) as far as it is on this phone, or an artist's songs here. */
@UnstableApi
@Composable
fun HerePage(page: LibPage.Here, queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, bottom: Dp) {
    val kept = rememberKept(queue)
    val all = remember(queue.tracks, kept) { queue.tracks + kept }
    val songs = remember(all, page) {
        if (page.title.isEmpty()) artistsHere(all, Int.MAX_VALUE).firstOrNull { it.first.equals(page.by, ignoreCase = true) }?.second.orEmpty()
        else albumsHere(all) { queue.artOf(it).orEmpty() }.let { l -> l.firstOrNull { it.title == page.title && it.by == page.by } ?: l.firstOrNull { it.title == page.title } }?.songs.orEmpty()
    }
    val side = sideways()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
        item {
            Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                val t = songs.firstOrNull { !queue.artOf(it).isNullOrEmpty() }
                if (t != null) Art(t.uri, queue.artOf(t), 320, page.title.ifEmpty { page.by }, Modifier.padding(end = 16.dp).size(if (side) 88.dp else 104.dp), radius = 10.dp,
                                   round = page.title.isEmpty())
                Column(Modifier.weight(1f)) {
                    Text(page.title.ifEmpty { page.by }, color = Mild.t, fontSize = 24.sp, fontWeight = FontWeight.Black, lineHeight = 29.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(listOf(if (page.title.isEmpty()) "" else page.by, "${songsSaid(songs.size)} on this phone").filter { it.isNotEmpty() }.joinToString(" · "),
                         color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 3.dp))
                    if (side && songs.isNotEmpty()) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Play", primary = true, icon = Icons.playFill) { queue.playList(songs) }
                        SmallButton("Shuffle", icon = Icons.shuffle) { queue.playList(songs, shuffle = true) }
                    }
                }
            }
            if (!side && songs.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Play", primary = true, icon = Icons.playFill, modifier = Modifier.weight(1f)) { queue.playList(songs) }
                SmallButton("Shuffle", icon = Icons.shuffle, modifier = Modifier.weight(1f)) { queue.playList(songs, shuffle = true) }
            }
        }
        rows(songs, side, key = { _, t -> t.id }) { i, t ->
            SongRow(queue, t, kinds, likes, onPlay = { queue.playList(songs, i) }, sub = if (page.title.isEmpty()) t.album.ifBlank { t.artist } else t.artist, nav = nav)
        }
        if (songs.isEmpty()) item { Note("None of it is on this phone.") }
    }
}

/** The Albums tab with no connection. */
@UnstableApi
@Composable
fun HereAlbums(queue: Queue, nav: Nav, query: String, sort: String, bottom: Dp) {
    val kept = rememberKept(queue)
    val all by produceState<List<HereAlbum>?>(null, queue.tracks, kept) {
        value = withContext(Dispatchers.Default) { albumsHere(queue.tracks + kept) { queue.artOf(it).orEmpty() } }
    }
    val got = all ?: return
    val shown = remember(got, query, sort) {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        got.filter { a -> (a.title + " " + a.by).lowercase().let { hay -> words.all { it in hay } } }.let { l ->
            when (sort) {
                "A–Z" -> l.sortedBy { it.title.lowercase() }
                "Year" -> l.sortedByDescending { a -> a.songs.maxOf { it.year } }
                else -> l.sortedWith(compareBy({ it.by.lowercase() }, { it.title.lowercase() }))
            }
        }
    }
    if (shown.isEmpty()) { Note(if (got.isEmpty()) "Albums on this phone show here." else "No albums match."); return }
    FadingGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(if (isTv()) tvCard() else if (sideways()) 132.dp else 160.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(shown.size, key = { "${shown[it].title}|${shown[it].by}" }) { i ->
            HereAlbumTile(queue, shown[i], Modifier) { nav.open(LibPage.Here(shown[i].title, shown[i].by)) }
        }
    }
}
