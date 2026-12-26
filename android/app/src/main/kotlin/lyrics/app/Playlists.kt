package lyrics.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import lyrics.player.ListSong
import lyrics.player.Lists
import lyrics.player.OwnList
import lyrics.player.Track

/** Lucide's trash-2, as the other glyphs in [Icons] are drawn. */
internal val TRASH: ImageVector = ImageVector.Builder("trash-2", 24.dp, 24.dp, 24f, 24f).apply {
    for (d in listOf("M3 6h18", "M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6", "M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2",
                     "M10 11v6", "M14 11v6"))
        addPath(pathData = addPathNodes(d), stroke = SolidColor(androidx.compose.ui.graphics.Color.Black),
                strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
}.build()

internal fun songs(n: Int) = "$n song" + if (n == 1) "" else "s"

/** "1 h 12 min", or "" where no song says how long it is. */
private fun lasting(all: List<ListSong>): String {
    val min = Math.round(all.sumOf { it.length } / 60).toInt()
    return when { min <= 0 -> ""; min < 60 -> "$min min"; else -> "${min / 60} h ${min % 60} min" }
}

internal fun ListSong.named() = Queue.Named(title, artist, album, length, art, stream)
private fun ListSong.sp() = SpTrack("", title, artist, album, art, length)

/** A song as a playlist keeps it. The phone's own covers are found again from the file. */
@UnstableApi
fun SongRef.listSong(queue: Queue): ListSong {
    val cover = (art ?: track?.let { queue.artOf(it) }).orEmpty()
    return ListSong(title, artist, album, length, if (cover.startsWith("http")) cover else "",
                    track?.uri?.takeIf { it.startsWith("http") }.orEmpty())
}

/** A playlist's cover: four of its songs' where it has four, else its first song's. */
@UnstableApi
@Composable
fun ListArt(songs: List<ListSong>, name: String, queue: Queue, size: Dp, radius: Dp = 6.dp) {
    val four = remember(songs, queue.tracks.size) {
        songs.asSequence().map { s -> queue.localNamed(s.title, s.artist)?.let { it.uri to queue.artOf(it) } ?: (s.art to s.art) }
            .filter { !it.second.isNullOrEmpty() }.distinctBy { it.second }.take(4).toList()
    }
    val px = if (size > 80.dp) 320 else 96
    if (four.size < 4) Art(four.firstOrNull()?.first, four.firstOrNull()?.second, px, name, Modifier.size(size), radius = radius)
    else Column(Modifier.size(size).clip(RoundedCornerShape(radius))) {
        for (r in 0..1) Row(Modifier.weight(1f)) {
            for (i in r * 2..r * 2 + 1) Art(four[i].first, four[i].second, px, "", Modifier.weight(1f).fillMaxHeight(), radius = 0.dp)
        }
    }
}

/** A playlist of the reader's own in a list of places: it opens, and its ⋯ or a long press has the rest. */
@OptIn(ExperimentalFoundationApi::class)
@UnstableApi
@Composable
fun MineRow(p: OwnList, queue: Queue, onOpen: () -> Unit) {
    val menu = { PlaylistMenu.open = p.id }
    val tv = tvRow()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tvRow(tv, menu)
        .combinedClickable(onClick = onOpen, onLongClick = menu, onLongClickLabel = "More for ${p.name}")
        .padding(start = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        ListArt(p.songs, p.name, queue, 44.dp)
        TwoLines(p.name, "${songs(p.songs.size)} · Mild Lyrics", Modifier.weight(1f).padding(start = 12.dp))
        MoreButton(Mild.t, p.name, tv, menu)
    }
}

/** Which of the playlists' sheets and questions is open; [PlaylistHost] shows it. */
object PlaylistMenu {
    /** The playlist whose menu is open. */
    var open by mutableStateOf<String?>(null)
    /** Songs being put into a playlist. */
    var adding by mutableStateOf<List<ListSong>?>(null)
    /** The playlist songs are being looked up for. */
    var filling by mutableStateOf<String?>(null)
    /** A name being asked for: a playlist's id, or "" for a new one, which starts with [starting]. */
    var naming by mutableStateOf<String?>(null)
    var starting: List<ListSong> = emptyList()

    fun new(with: List<ListSong> = emptyList()) { starting = with; naming = "" }
}

/** Songs into a playlist, saying how many went in, as the desktop's `add_rows`. */
private fun addTo(p: OwnList, rows: List<ListSong>) {
    val n = Mine.add(p.id, rows)
    Pills.say(when {
        n == 0 -> "Already in ${p.name}"
        rows.size == 1 -> "Added to ${p.name}"
        n < rows.size -> "Added ${songs(n)}, ${rows.size - n} already there"
        else -> "Added ${songs(n)} to ${p.name}"
    })
}

/** The playlists' menu, the list to pick one from, the songs to add, and the question for a name. */
@UnstableApi
@Composable
fun PlaylistHost(queue: Queue, nav: Nav, likes: Likes) {
    val ctx = LocalContext.current
    remember { Mine.load(ctx) }
    PlaylistMenu.open?.let { id ->
        val p = Mine.of(id)
        fun close() { PlaylistMenu.open = null }
        if (p == null) { close(); return@let }
        MildSheet(onClose = ::close, color = Mild.card, overWords = false) {
            Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                ListArt(p.songs, p.name, queue, 52.dp, 8.dp)
                TwoLines(p.name, songs(p.songs.size), Modifier.weight(1f).padding(start = 14.dp))
            }
            Column(Modifier.padding(bottom = 24.dp)) {
                if (p.songs.isNotEmpty()) {
                    SheetItem(Icons.playFill, "Play") { queue.playNamed(p.songs.map { it.named() }); close() }
                    SheetItem(Icons.shuffle, "Shuffle") { queue.playNamed(p.songs.map { it.named() }, shuffle = true); close() }
                    SheetItem(Icons.addQueue, "Add to queue") { queue.enqueueAll(p.songs.map { it.named() }); close() }
                }
                SheetItem(Icons.plus, "Add songs") { close(); PlaylistMenu.filling = p.id }
                SheetItem(Icons.pencil, "Rename") { close(); PlaylistMenu.naming = p.id }
                SheetItem(TRASH, "Delete this playlist") {
                    close(); nav.lib.removeAll { it == LibPage.Mine(p.id) }; Mine.delete(p.id)
                }
            }
        }
    }
    PlaylistMenu.adding?.let { rows ->
        fun close() { PlaylistMenu.adding = null }
        MildSheet(onClose = ::close, color = Mild.card, overWords = false) {
            Text("Add to playlist", color = Mild.t, fontSize = 20.sp, fontWeight = FontWeight.Black,
                 modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 8.dp))
            LazyColumn(Modifier.padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { close(); PlaylistMenu.new(rows) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)).background(Mild.t(0.10f)), contentAlignment = Alignment.Center) {
                            Glyph(Icons.plus, 20.dp, Mild.t)
                        }
                        Text("New playlist…", color = Mild.t, fontSize = 15.5.sp, fontWeight = FontWeight.Bold,
                             modifier = Modifier.padding(start = 12.dp))
                    }
                }
                items(Mine.lists, key = { it.id }) { p ->
                    val has = remember(p, rows) { p.songs.mapTo(HashSet()) { it.key }.let { have -> rows.all { it.key in have } } }
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { addTo(p, rows); close() }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ListArt(p.songs, p.name, queue, 44.dp)
                        TwoLines(p.name, songs(p.songs.size), Modifier.weight(1f).padding(start = 12.dp))
                        if (has) Glyph(Icons.check, 18.dp, Mild.t(0.7f), Modifier.padding(horizontal = 8.dp).semantics { contentDescription = "Already in it" })
                    }
                }
            }
        }
    }
    PlaylistMenu.filling?.let { id ->
        val p = Mine.of(id)
        if (p == null) PlaylistMenu.filling = null else AddSongs(p, queue, likes) { PlaylistMenu.filling = null }
    }
    PlaylistMenu.naming?.let { id ->
        val old = Mine.of(id)
        var name by remember(id) { mutableStateOf(old?.name.orEmpty()) }
        fun close() { PlaylistMenu.naming = null; PlaylistMenu.starting = emptyList() }
        fun done() {
            if (name.isBlank()) return
            if (old != null) Mine.rename(id, name)
            else {
                val with = PlaylistMenu.starting
                val p = Mine.create(name, with)
                Pills.say("Made “${p.name}”")
                // With a song put in from somewhere else, the reader stays where they are.
                if (with.isEmpty()) nav.open(LibPage.Mine(p.id))
            }
            close()
        }
        MildDialog(if (old != null) "Rename playlist" else "New playlist", if (old != null) "Rename" else "Make it",
                   onConfirm = ::done, onDismiss = ::close, enabled = name.isNotBlank()) {
            MildField(name, { name = it }, "Name", onDone = ::done, autoFocus = true)
        }
    }
}

@Composable
internal fun SheetItem(icon: ImageVector, label: String, sub: String = "", onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, 20.dp, Mild.t(0.8f))
        Column(Modifier.padding(start = 16.dp)) {
            Text(label, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (sub.isNotEmpty()) Text(sub, color = Mild.t(0.55f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/**
 * Songs for a playlist: what was liked and heard last until something is
 * typed, then the songs on this phone and on YouTube Music. A tap puts one in
 * and leaves the list open for the next; a tap on one that is in takes it out.
 */
@UnstableApi
@Composable
private fun AddSongs(p: OwnList, queue: Queue, likes: Likes, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    val query = q.trim()
    val offline = Offline.on(remember { lyrics.viewer.Settings(ctx) }.offline)
    val before = remember {
        val seen = HashSet<String>()
        (likes.named().map { (t, a, al) -> ListSong(t, a, al) } +
            Heard.get(ctx).recent().map { it.asSp() }.map { ListSong(it.title, it.artist, it.album, it.length, it.art) } +
            queue.tracks.map { it.ref().listSong(queue) }).filter { seen.add(it.key) }.take(200)
    }
    val here = remember(query, queue.tracks.size) {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) emptyList()
        else queue.tracks.filter { t -> val hay = "${t.title} ${t.artist} ${t.album}".lowercase(); words.all { it in hay } }
            .sortedBy { !it.title.lowercase().startsWith(words[0]) }.take(30).map { it.ref().listSong(queue) }
    }
    var online by remember { mutableStateOf<List<ListSong>>(emptyList()) }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(query, offline) {
        online = emptyList(); asking = false
        if (query.length < 2 || offline) return@LaunchedEffect
        asking = true
        delay(350)
        online = withContext(Dispatchers.IO) { runCatching { queue.searchOnline(query).take(25) }.getOrDefault(emptyList()) }
            .map { it.ref().listSong(queue) }
        asking = false
    }
    val shown = if (query.isEmpty()) before else remember(here, online) {
        val seen = HashSet<String>()
        (here + online).filter { seen.add(it.key) }
    }
    val have = remember(p) { p.songs.associateBy { it.key } }
    MildSheet(onClose = onClose, color = Mild.card, overWords = false) {
        Column(Modifier.fillMaxHeight(if (sideways()) 1f else 0.88f).imePadding()) {
            Row(Modifier.padding(start = 22.dp, end = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Add songs to ${p.name}", color = Mild.t, fontSize = 20.sp, fontWeight = FontWeight.Black, maxLines = 1,
                     overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                SmallButton("Done", primary = true, modifier = Modifier.padding(start = 10.dp), onClick = onClose)
            }
            MildField(q, { q = it }, "Songs or artists", Modifier.padding(horizontal = 20.dp))
            LazyColumn(Modifier.weight(1f).padding(horizontal = 14.dp), contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp)) {
                items(shown, key = { it.key }) { s ->
                    val has = have[s.key]
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = if (has != null) "Take it out" else "Add it") {
                            if (has != null) Mine.remove(p.id, has) else Mine.add(p.id, listOf(s))
                        }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SongArt(s, queue)
                        TwoLines(s.title, s.artist, Modifier.weight(1f).padding(start = 12.dp))
                        Glyph(if (has != null) Icons.check else Icons.plus, 20.dp, if (has != null) Mild.PINK else Mild.t(0.6f),
                              Modifier.padding(horizontal = 8.dp))
                    }
                }
                if (shown.isEmpty()) item {
                    Note(if (asking) "Searching…" else if (query.isEmpty()) "Type a song or an artist." else "Nothing found for “$query”")
                }
            }
        }
    }
}

@UnstableApi
@Composable
internal fun SongArt(s: ListSong, queue: Queue) {
    val here = remember(s, queue.tracks.size) { queue.localNamed(s.title, s.artist) }
    val art = here?.let { queue.artOf(it) } ?: s.art.ifEmpty { null }
    Art(here?.uri ?: art, art, 96, s.album.ifBlank { s.title }, Modifier.size(44.dp), radius = 6.dp)
}

/** A playlist of the reader's own: its songs, and with Edit on, its songs to drag about and take out. */
@OptIn(ExperimentalFoundationApi::class)
@UnstableApi
@Composable
fun MinePage(page: LibPage.Mine, queue: Queue, kinds: Kinds, nav: Nav, bottom: Dp) {
    val ctx = LocalContext.current
    remember { Mine.load(ctx) }
    val p = Mine.of(page.id)
    if (p == null) { LaunchedEffect(Unit) { nav.lib.removeAll { it == page } }; return }
    var edit by remember(page.id) { mutableStateOf(false) }
    val list = rememberLazyListState()
    // The rows in the order they are on screen: a drag moves them here first, and the playlist when it ends.
    var order by remember(p.songs) { mutableStateOf(p.songs) }
    val drag = remember(page.id) {
        RowDrag(list, at = { key -> order.indexOfFirst { it.row == key } }, size = { order.size },
                move = { from, to -> order = Lists.move(order, from, to) }, done = { Mine.put(page.id, order) })
    }
    drag.Scroller()
    // An imported song, or one added from another player, comes without its cover.
    LaunchedEffect(page.id, edit) {
        if (edit || Offline.on(lyrics.viewer.Settings(ctx).offline)) return@LaunchedEffect
        val bare = Mine.of(page.id)?.songs.orEmpty().filter { it.art.isEmpty() && queue.localNamed(it.title, it.artist) == null }
        for (some in bare.take(120).chunked(12)) {
            val got = withContext(Dispatchers.IO) {
                some.mapNotNull { s -> Catalogue.cover(s.title, s.artist)?.takeIf { it.isNotEmpty() }?.let { s.key to it } }.toMap()
            }
            if (got.isNotEmpty()) Mine.covers(got)
        }
    }
    fun play(i: Int, shuffle: Boolean = false) = queue.playNamed(p.songs.map { it.named() }, i, shuffle)
    val side = sideways()
    val save: @Composable () -> Unit = { DownloadButton(queue, nav, remember(p.songs) { p.songs.map { it.named() } }, p.name, small = true) }
    val changes: @Composable RowScope.() -> Unit = {
        if (!edit) SmallButton("Add songs", icon = Icons.plus) { PlaylistMenu.filling = p.id }
        if (p.songs.isNotEmpty() || edit) SmallButton(if (edit) "Done" else "Edit", primary = edit, icon = if (edit) Icons.check else Icons.pencil) { edit = !edit }
        if (edit || p.songs.isEmpty()) {
            SmallButton("Rename") { PlaylistMenu.naming = p.id }
            SmallButton("Delete", icon = TRASH) { nav.lib.removeAll { it == page }; Mine.delete(p.id) }
        }
    }
    val head: @Composable () -> Unit = {
        Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ListArt(p.songs, p.name, queue, if (side) 88.dp else 104.dp, 10.dp)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(p.name, color = Mild.t, fontSize = 24.sp, fontWeight = FontWeight.Black, lineHeight = 29.sp, maxLines = 3,
                     overflow = TextOverflow.Ellipsis)
                Text(listOf(songs(p.songs.size), lasting(p.songs)).filter { it.isNotEmpty() }.joinToString(" · "), color = Mild.t(0.62f),
                     fontSize = 14.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 3.dp))
                // On its side the buttons stand beside the cover, so the songs are still seen under them.
                if (side) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (p.songs.isNotEmpty() && !edit) {
                        SmallButton("Play", primary = true, icon = Icons.playFill) { play(0) }
                        SmallButton("Shuffle", icon = Icons.shuffle) { play(0, shuffle = true) }
                        save()
                    }
                    changes()
                }
            }
        }
        if (!side && p.songs.isNotEmpty() && !edit) Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 8.dp),
                                               horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("Play", primary = true, icon = Icons.playFill, modifier = Modifier.weight(1f)) { play(0) }
            SmallButton("Shuffle", icon = Icons.shuffle, modifier = Modifier.weight(1f)) { play(0, shuffle = true) }
            save()
        }
        if (!side) Row(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { changes() }
        if (edit && p.songs.isNotEmpty()) Text(if (isTv()) "OK on a handle picks the song up; up and down move it." else "Drag a song by its handle to move it.", color = Mild.t(0.55f), fontSize = 13.sp,
            fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp))
    }
    val rows: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        if (p.songs.isEmpty()) item { Note("Nothing in it yet. Tap Add songs, or hold any song and pick Add to playlist.") }
        else if (edit) items(order, key = { it.row }) { s -> EditRow(s, queue, drag) { Mine.remove(p.id, s) } }
        else rows(p.songs, side, key = { _, s -> s.row }) { i, s ->
            ListSongRow(s, queue, kinds, from = page.id to s) { play(i) }
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), state = list, contentPadding = PaddingValues(bottom = bottom)) {
        item(key = "head") { Column { head() } }
        rows()
    }
}

/** A song in a playlist being edited: its handle drags it, its × takes it out. */
@UnstableApi
@Composable
private fun LazyItemScope.EditRow(s: ListSong, queue: Queue, drag: RowDrag, onRemove: () -> Unit) {
    val held = drag.held == s.row
    Row(Modifier.then(if (held) Modifier.zIndex(3f) else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
        .graphicsLayer { translationY = if (held) drag.shift() else 0f }
        .then(if (held) Modifier.shadow(14.dp, RoundedCornerShape(10.dp)).background(Mild.card, RoundedCornerShape(10.dp)) else Modifier)
        .fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        var carried by remember { mutableStateOf(false) }
        Box(Modifier.size(44.dp).tvHandle(carried, { carried = it }) { drag.step(s.row, it) }
            .background(if (carried) Mild.t(0.16f) else Color.Transparent, RoundedCornerShape(10.dp)).pointerInput(s.row, drag) {
            detectDragGestures(onDragStart = { drag.start(s.row) }, onDragEnd = { drag.end() }, onDragCancel = { drag.end() }) { change, d ->
                change.consume(); drag.by(d.y)
            }
        }.semantics { contentDescription = "Move ${s.title}" }, contentAlignment = Alignment.Center) {
            Glyph(Icons.grip, 20.dp, Mild.t(0.6f))
        }
        SongArt(s, queue)
        TwoLines(s.title, s.artist, Modifier.weight(1f).padding(start = 12.dp))
        RoundIcon(Icons.closeBold, "Take ${s.title} out", size = 44.dp, glyph = 13.dp, tint = Mild.t(0.7f), onClick = onRemove)
    }
}

/**
 * A row of a long list dragged to another place in it. The row follows the
 * finger, the ones it passes step aside, and near the top or the bottom of
 * the screen the list scrolls under it. Rows to be moved are keyed by a Long;
 * anything else in the list (its head) stays where it is.
 */
@Stable
class RowDrag(private val list: LazyListState, private val at: (Long) -> Int, private val size: () -> Int,
              private val move: (Int, Int) -> Unit, private val done: () -> Unit) {
    var held by mutableStateOf<Long?>(null)
        private set
    /** The held row's top, on screen. */
    private var top by mutableFloatStateOf(0f)
    /** Where the held row stands in the order; the list's own answer trails it by a frame. */
    private var place = -1

    private fun mine() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == held }

    fun start(key: Long) {
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        held = key; top = row.offset.toFloat(); place = at(key)
    }

    fun by(dy: Float) { if (held != null) { top += dy; settle() } }

    fun end() {
        if (held == null) return
        held = null
        done()
    }

    /** One place up or down, by a remote. */
    fun step(key: Long, by: Int) {
        val from = at(key); val to = from + by
        if (from < 0 || to !in 0 until size()) return
        move(from, to)
        done()
    }

    /** How far the held row is drawn from the place the list gives it. */
    fun shift(): Float = mine()?.let { top - it.offset } ?: 0f

    private fun settle() {
        val key = held ?: return
        val shown = list.layoutInfo.visibleItemsInfo
        val me = shown.firstOrNull { it.key == key } ?: return
        val first = shown.firstOrNull { it.key is Long } ?: return
        // The list has not been laid out since the last move: its places are the old ones.
        if (me.index - first.index != place - at(first.key as Long)) return
        val mid = (top + me.size / 2f).toInt()
        val over = shown.firstOrNull { it.key is Long && it.key != key && mid >= it.offset && mid < it.offset + it.size } ?: return
        val to = at(over.key as Long)
        if (to < 0 || to == place || to >= size()) return
        // The list keeps its first row in sight, wherever that is moved to: held where it is instead.
        if (me.index == list.firstVisibleItemIndex || over.index == list.firstVisibleItemIndex)
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        move(place, to)
        place = to
    }

    @Composable
    fun Scroller() {
        if (held == null) return
        LaunchedEffect(held) {
            while (true) {
                withFrameNanos { }
                val info = list.layoutInfo
                val me = mine() ?: continue
                val edge = me.size * 1.2f
                val low = info.viewportEndOffset - info.afterContentPadding - (top + me.size)
                val high = top - info.viewportStartOffset
                val by = when {
                    high < edge -> -(1f - (high / edge).coerceIn(0f, 1f)) * me.size * 0.22f
                    low < edge -> (1f - (low / edge).coerceIn(0f, 1f)) * me.size * 0.22f
                    else -> 0f
                }
                if (by != 0f && list.scrollBy(by) != 0f) settle()
            }
        }
    }
}
