package lyrics.app

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import lyrics.player.Track
import lyrics.player.albumsOf
import lyrics.player.artistsOf

private val TABS = listOf("Top results", "Songs", "Local", "Artists", "Albums", "Lyrics", "YouTube")

/**
 * One search over the songs on this phone, the words this phone holds, and
 * -- where streaming is on -- YouTube Music. Chips narrow it down.
 */
@OptIn(ExperimentalLayoutApi::class)
@UnstableApi
@Composable
fun SearchTab(queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, onLyricHit: (Track) -> Unit, bottom: Dp) {
    val ctx = LocalContext.current
    val recentStore = remember { RecentSearches(ctx) }
    var q by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(TABS[0]) }
    var recents by remember { mutableStateOf(recentStore.all()) }
    val tracks = queue.tracks
    val query = q.trim()
    val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    fun hit(vararg f: String) = words.isNotEmpty() && words.all { w -> f.any { it.lowercase().contains(w) } }

    // A pasted or shared link is opened, never searched for as words.
    val link = remember(query) { lyrics.sources.findLink(query) }
    val isLink = link != null || lyrics.sources.isLink(query)
    LaunchedEffect(Pasted.shared) { Pasted.shared?.let { q = it; tab = TABS[0]; Pasted.shared = null } }

    // Best match first: the title itself, then a title that starts so, then
    // the words in the title, then by the artist, then anywhere.
    val songs = remember(query, tracks.size) {
        val ql = query.lowercase()
        fun rank(t: Track): Int {
            val title = t.title.lowercase()
            return when {
                title == ql -> 0
                title.startsWith(ql) -> 1
                words.all { title.contains(it) } -> 2
                words.all { w -> title.contains(w) || t.artist.lowercase().contains(w) } -> 3
                else -> 4
            }
        }
        tracks.filter { hit(it.title, it.artist, it.album) }.sortedBy { rank(it) }.take(100)
    }
    val albums = remember(query, tracks.size) { albumsOf(tracks).filter { hit(it.title, it.artist) }.take(30) }
    val artists = remember(query, tracks.size) { artistsOf(tracks).filter { hit(it.first) }.take(30) }
    val index = remember { LyricIndex(ctx) }
    var sung by remember { mutableStateOf<List<Pair<Track, String>>>(emptyList()) }
    LaunchedEffect(query) {
        sung = emptyList()
        if (query.length < 3 || isLink) return@LaunchedEffect
        delay(300)
        sung = withContext(Dispatchers.IO) { runCatching { index.search(tracks, query) }.getOrDefault(emptyList()) }
    }
    var online by remember { mutableStateOf<List<Track>>(emptyList()) }
    val ctxS = androidx.compose.ui.platform.LocalContext.current
    val keepHere = Offline.now
    LaunchedEffect(query, keepHere) {
        online = emptyList()
        if (query.length < 2 || keepHere || isLink) return@LaunchedEffect
        delay(350)
        online = withContext(Dispatchers.IO) { runCatching { queue.searchOnline(query).take(20) }.getOrDefault(emptyList()) }
    }
    // Artists and albums from the online catalogue, as the desktop's search
    // lists them next to its songs.
    var found by remember { mutableStateOf<Catalogue.Found?>(null) }
    LaunchedEffect(query, keepHere) {
        found = null
        if (query.length < 2 || keepHere || isLink) return@LaunchedEffect
        delay(350)
        found = withContext(Dispatchers.IO) { Catalogue.search(query) }
    }
    val webArtists = found?.artists.orEmpty()
    val webAlbums = found?.albums.orEmpty()
    fun fans(n: Int) = when {
        n >= 1_000_000 -> "Artist · %.1fM fans".format(n / 1e6)
        n >= 1_000 -> "Artist · %dK fans".format(n / 1000)
        else -> "Artist"
    }
    fun keep(kind: String) { recentStore.add(query, kind); recents = recentStore.all() }

    Column(Modifier.fillMaxSize()) {
        PageTitle("Search")
        // On its side the filters stand beside the field: with the keyboard up
        // there is height for the one row and a result or two, not for three.
        val side = sideways()
        val chips = androidx.compose.foundation.lazy.rememberLazyListState()
        val filters: @Composable (Modifier) -> Unit = { m ->
            androidx.compose.foundation.lazy.LazyRow(if (side) m.endFade({ chips.canScrollForward }) else m, state = chips,
                    contentPadding = PaddingValues(horizontal = if (side) 0.dp else 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(TABS) { t ->
                    val on = t == tab
                    Box(Modifier.heightIn(min = 34.dp).clip(RoundedCornerShape(9.dp)).background(if (on) Mild.t else Mild.t(0.10f))
                        .clickable { tab = t }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                        Text(t, color = if (on) Mild.on else Mild.t(0.75f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Row(Modifier.padding(start = 20.dp, end = 20.dp, top = if (side) 0.dp else 14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        // The field: 52 high, a faint fill, the magnifier and a round clear button.
        val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        Row(Modifier.weight(1f).height(if (side) 44.dp else 52.dp).tvRing(source)
            .clip(RoundedCornerShape(12.dp)).background(Mild.t(0.08f)).border(1.dp, Mild.t(0.14f), RoundedCornerShape(12.dp)),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.search, 20.dp, Mild.t(0.62f), Modifier.padding(start = 16.dp, end = 12.dp))
            Box(Modifier.weight(1f)) {
                if (q.isEmpty()) Text("Songs, artists, albums or a line you remember", color = Mild.t(0.45f),
                                      fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(q, { q = it }, singleLine = true, interactionSource = source, cursorBrush = SolidColor(Mild.PINK),
                    textStyle = TextStyle(color = Mild.t, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                                          fontFamily = lyrics.viewer.displayFamily()),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keep(if (tab == "Lyrics") "Lyrics" else "Search") }),
                    modifier = Modifier.fillMaxWidth().tvField())
            }
            if (q.isNotEmpty()) RoundIcon(Icons.closeBold, "Clear", size = 28.dp, glyph = 12.dp, bg = Mild.t(0.10f)) { q = "" }
            // Name the music playing around the phone, and follow its words.
            else RoundIcon(Icons.micPlain, "What's playing around you?", size = 36.dp, glyph = 20.dp) { Recognise.wanted++ }
            Spacer(Modifier.width(12.dp))
        }
        if (side && query.isNotEmpty() && !isLink) filters(Modifier.weight(1f))
        }

        if (query.isEmpty()) {
            Column(Modifier.then(if (side) Modifier.verticalScroll(rememberScrollState()).padding(bottom = bottom) else Modifier)
                .padding(start = 20.dp, end = 20.dp, top = if (side) 14.dp else 20.dp)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 18.dp).clip(RoundedCornerShape(12.dp)).background(Mild.t(0.06f))
                    .clickable { Recognise.wanted++ }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).background(Mild.PINK), contentAlignment = Alignment.Center) {
                        Glyph(Icons.micPlain, 20.dp, androidx.compose.ui.graphics.Color.White)
                    }
                    Text("What's playing around you?", color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                         maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 14.dp, end = 8.dp))
                    // Keep listening: each song heard followed by the next.
                    val on = Recognise.continuous
                    Text(if (on) "Listening" else "Keep listening", color = if (on) androidx.compose.ui.graphics.Color.White else Mild.t(0.8f),
                         fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                         modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Mild.PINK else Mild.t(0.10f))
                             .clickable { Recognise.continuous = !on; if (!on && Recognise.around == null) Recognise.wanted++ }
                             .padding(horizontal = 12.dp, vertical = 7.dp))
                }
                if (recents.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("RECENT SEARCHES", color = Mild.t(0.55f), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                         letterSpacing = 0.52.sp, modifier = Modifier.weight(1f))
                    Text("Clear", color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                         modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { recentStore.clear(); recents = recentStore.all() }
                             .padding(horizontal = 10.dp, vertical = 6.dp))
                }
                // Each row's press shape reaches past the icon and the words,
                // so the highlight is a box around the row, not an edge beside it.
                for ((rq, kind) in recents) Row(Modifier.fillMaxWidth().layout { m, c ->
                        val grow = 10.dp.roundToPx()
                        val p = m.measure(c.copy(minWidth = c.maxWidth + grow * 2, maxWidth = c.maxWidth + grow * 2))
                        layout(c.maxWidth, p.height) { p.place(-grow, 0) }
                    }.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                    .clickable { q = rq; tab = if (kind == "Lyrics") "Lyrics" else TABS[0] }.padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Icons.clock, 18.dp, Mild.t(0.55f))
                    Text(rq, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                         overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp))
                    Text(kind, color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    RoundIcon(Icons.closeBold, "Remove “$rq”", size = 40.dp, glyph = 12.dp, tint = Mild.t(0.55f)) {
                        recentStore.remove(rq); recents = recentStore.all()
                    }
                }
                if (recents.isEmpty()) Text("Search by title, artist, album, or by a line of the words, for songs whose lyrics are on this phone.",
                    color = Mild.t(0.55f), fontSize = 14.5.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
            }
            return@Column
        }
        if (isLink) {
            LinkResult(link, keepHere, queue, kinds, nav, { recentStore.add(it, "Link"); recents = recentStore.all() }, bottom)
            return@Column
        }

        // One scrolling row, not a block of buttons: seven filters wrapped
        // to three lines pushed the results half a screen down.
        if (!side) filters(Modifier.padding(top = 16.dp))
        LaunchedEffect(tab) { chips.animateScrollToItem(maxOf(0, TABS.indexOf(tab) - 1)) }

        // The results start at the top. Answers land one source at a time,
        // and a list keeps the row it showed in place when rows arrive above
        // it -- so a late artist row pushed the view down past the best
        // match. Until the reader scrolls, the list is held at its head.
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        var touched by remember { mutableStateOf(false) }
        LaunchedEffect(query, tab) { touched = false; list.scrollToItem(0) }
        LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) touched = true }
        LaunchedEffect(songs.size, online.size, found, sung.size, albums.size, artists.size) {
            if (!touched) list.scrollToItem(0)
        }
        // The phone's own lyrics, then songs found online by that line.
        val webLines = remember(found, sung) {
            val have = sung.map { lyrics.player.Autoplay.songKey(it.first.title, it.first.artist) }.toSet()
            found?.lines.orEmpty().filter { lyrics.player.Autoplay.songKey(it.title, it.artist) !in have }
                .map { l -> Triple(queue.trackFor(Queue.Named(l.title, l.artist, l.album, l.length, l.art)), l.line, l.sure) }.distinctBy { it.first.id }
        }
        val lyricHits = if (tab == "Top results") sung.take(3) + webLines.filter { it.third }.take(3).map { it.first to it.second }
                        else sung + webLines.map { it.first to it.second }
        val songRows = when (tab) { "Local" -> songs; "YouTube" -> online; "Songs" -> songs + online; else -> emptyList() }
        FadingColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(top = if (side) 10.dp else 16.dp, bottom = bottom), st = list) {
            when (tab) {
                "Top results" -> {
                    items(artists.take(1), key = { "a" + it.first }) { (name, ts) ->
                        PlaceRow(name, "Artist · On this phone", ts.first(), queue, round = true) { keep("Artist"); nav.open(LibPage.Artist(name)) }
                    }
                    // The catalogue's artist when the phone has none spelt so.
                    val webTop = webArtists.firstOrNull()?.takeIf { a ->
                        artists.none { lyrics.player.Autoplay.norm(it.first) == lyrics.player.Autoplay.norm(a.name) } &&
                            (artists.isEmpty() || lyrics.player.Autoplay.norm(a.name) == lyrics.player.Autoplay.norm(query))
                    }
                    items(listOfNotNull(webTop), key = { "wa" + it.id }) { a ->
                        PlaceRow(a.name, fans(a.fans), null, queue, round = true, artUrl = a.art) {
                            keep("Artist"); nav.open(LibPage.OnlineArtist(a.id, a.name))
                        }
                    }
                    items(songs.take(4), key = { "s" + it.id }) { t ->
                        SongRow(queue, t, kinds, likes, onPlay = { keep("Song"); queue.play(t) }, sub = "${t.artist} · ${t.album}", nav = nav)
                    }
                    items(lyricHits.distinctBy { it.first.id }, key = { "l" + it.first.id }) { (t, line) ->
                        LyricHit(queue, t, line, query) { keep("Lyrics"); onLyricHit(t) }
                    }
                    // Online alongside the phone's own, not only when it has none; a
                    // song the phone already has is not listed twice.
                    val have = songs.take(4).map { lyrics.player.Autoplay.songKey(it.title, it.artist) }.toSet()
                    val more = online.filter { lyrics.player.Autoplay.songKey(it.title, it.artist) !in have }
                    items(more.take(if (songs.isEmpty()) 8 else 4), key = { "o" + it.id }) { t ->
                        SongRow(queue, t, null, null, onPlay = { keep("Song"); queue.playStreamed(t) }, tag = "YouTube",
                                sub = if (t.album.isNotBlank()) "${t.artist} · ${t.album}" else t.artist,
                                streamRadio = { queue.startStreamRadio(seed = t) })
                    }
                    items(webAlbums.take(2), key = { "wal" + it.id }) { a ->
                        PlaceRow(a.title, listOf(if (a.type == "single" || a.type == "ep") a.type.replaceFirstChar { it.uppercase() } else "Album",
                                                 a.artist, a.year).filter { it.isNotEmpty() }.joinToString(" · "),
                                 null, queue, artUrl = a.art) { keep("Album"); nav.open(LibPage.OnlineAlbum(a.id, a.title)) }
                    }
                }
                "Artists" -> {
                    rows(artists, side, key = { _, it -> "a" + it.first }) { _, (name, ts) ->
                        PlaceRow(name, "Artist · On this phone", ts.first(), queue, round = true) { keep("Artist"); nav.open(LibPage.Artist(name)) }
                    }
                    rows(webArtists, side, key = { _, it -> "wa" + it.id }) { _, a ->
                        PlaceRow(a.name, fans(a.fans), null, queue, round = true, artUrl = a.art) {
                            keep("Artist"); nav.open(LibPage.OnlineArtist(a.id, a.name))
                        }
                    }
                }
                "Albums" -> {
                    rows(albums, side, key = { _, it -> "al" + it.id }) { _, a ->
                        PlaceRow(a.title, "Album · ${a.artist} · On this phone", a.tracks.first(), queue) { keep("Album"); nav.open(LibPage.Album(a.id)) }
                    }
                    rows(webAlbums, side, key = { _, it -> "wal" + it.id }) { _, a ->
                        PlaceRow(a.title, listOf(if (a.type == "single" || a.type == "ep") a.type.replaceFirstChar { it.uppercase() } else "Album",
                                                 a.artist, a.year).filter { it.isNotEmpty() }.joinToString(" · "),
                                 null, queue, artUrl = a.art) { keep("Album"); nav.open(LibPage.OnlineAlbum(a.id, a.title)) }
                    }
                }
                "Lyrics" -> items(lyricHits.distinctBy { it.first.id }, key = { "l" + it.first.id }) { (t, line) ->
                    LyricHit(queue, t, line, query) { keep("Lyrics"); onLyricHit(t) }
                }
                else -> rows(songRows, side, key = { _, it -> (if (it.id < 0) "o" else "s") + it.id }) { _, t ->
                    if (t.id < 0) SongRow(queue, t, null, null, onPlay = { keep("Song"); queue.playStreamed(t) }, tag = "YouTube",
                                sub = if (t.album.isNotBlank()) "${t.artist} · ${t.album}" else t.artist,
                                          streamRadio = { queue.startStreamRadio(seed = t) })
                    else SongRow(queue, t, kinds, likes, onPlay = { keep("Song"); queue.play(t) }, sub = "${t.artist} · ${t.album}", nav = nav)
                }
            }
            val empty = when (tab) {
                "Top results" -> artists.isEmpty() && songs.isEmpty() && lyricHits.isEmpty() && online.isEmpty() && found?.artists.isNullOrEmpty() && webAlbums.isEmpty()
                "Artists" -> artists.isEmpty() && webArtists.isEmpty(); "Albums" -> albums.isEmpty() && webAlbums.isEmpty(); "Lyrics" -> lyricHits.isEmpty()
                else -> songRows.isEmpty()
            }
            if (empty) item {
                Text(when (tab) {
                    "Lyrics" -> if (query.length < 3) "Type a few more letters of the line." else "No song found with that line."
                    "Local" -> "Nothing on this phone for “$query”."
                    else -> "Nothing found for “$query”"
                }, color = Mild.t(0.62f), fontSize = 17.sp, fontWeight = FontWeight.Bold,
                     modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp))
            }
        }
    }
}

/** A song found by a line of it, with the matched words marked. */
@UnstableApi
@Composable
private fun LyricHit(queue: Queue, t: Track, line: String, query: String, onClick: () -> Unit) {
    val text = line.trim()
    val k = text.lowercase().indexOf(query.lowercase())
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Art(t.uri, queue.artOf(t), 96, t.album, Modifier.size(44.dp), radius = 6.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(t.title, color = Mild.t, fontSize = 15.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(buildAnnotatedString {
                if (k < 0) append(text) else {
                    append(text.substring(0, k))
                    pushStyle(SpanStyle(color = Mild.t, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline,
                                        background = Mild.PINK.copy(alpha = 0.22f)))
                    append(text.substring(k, k + query.length))
                    pop()
                    append(text.substring(k + query.length))
                }
            }, color = Mild.t(0.75f), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(t.artist, color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
