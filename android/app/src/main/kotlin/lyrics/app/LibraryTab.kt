package lyrics.app

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.player.Shelf
import lyrics.player.Track
import lyrics.player.albumsOf
import lyrics.player.artistsOf

private val LIB_TABS = listOf("Songs", "Playlists", "Artists", "Albums", "Saved lyrics", "On this phone")

/** The orders each sortable tab offers, its first the one it opens in. */
private val LIB_SORTS = mapOf(
    "Songs" to listOf("Recent", "A–Z", "Artist"),
    "Artists" to listOf("Most played", "A–Z"),
    "Albums" to listOf("Artist", "A–Z", "Year"),
)

/** Whether every word of [query] is somewhere in [fields], whatever the case. */
private fun hits(query: String, vararg fields: String): Boolean {
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return true
    val hay = fields.joinToString(" ").lowercase()
    return words.all { it in hay }
}

/**
 * The library, as the desktop lays it out: the songs liked and heard in any
 * player, playlists, artists, albums, the saved lyrics -- and the music files
 * on this phone as a tab of their own, not the whole of it.
 */
@UnstableApi
@Composable
fun LibraryTab(queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, canRead: Boolean, onAllow: () -> Unit, bottom: Dp) {
    @Suppress("UNUSED_EXPRESSION") queue.scanned
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tracks = queue.tracks
    when (val page = nav.lib.lastOrNull()) {
        null -> {}
        else -> { LibPageView(queue, kinds, likes, nav, page, tracks, bottom); return }
    }
    val tab = nav.libTab.takeIf { it in LIB_TABS } ?: "Songs"
    Column(Modifier.fillMaxSize()) {
        PageTitle("Library")
        // On its side the order and the filter stand at the end of the tabs' own row.
        val side = sideways()
        val tabs: @Composable (Modifier) -> Unit = { m ->
        val along = rememberScrollState()
        Row((if (side) m.endFade({ along.canScrollForward }) else m).horizontalScroll(along).padding(start = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in LIB_TABS) {
                val on = t == tab
                Box(Modifier.inSight(on).heightIn(min = 34.dp).clip(RoundedCornerShape(17.dp)).background(if (on) Mild.t else Mild.t(0.08f))
                    .clickable { nav.libTab = t }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text(t, color = if (on) Mild.on else Mild.t(0.8f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        }
        val sorts = LIB_SORTS[tab]
        val sort = sorts?.let { o -> nav.libSort[tab]?.takeIf { it in o } ?: o.first() }.orEmpty()
        var query by remember(tab) { mutableStateOf("") }
        if (!side) tabs(Modifier.fillMaxWidth().padding(top = 14.dp))
        // On its side the one bar holds the tabs whether there is an order or not, so a remote stays on the tab it pressed.
        if (side || sorts != null) SortBar(sorts, sort, { nav.libSort[tab] = it }, query, { query = it }, if (side) tabs else null)
        val needsFiles = tab in setOf("Albums", "Saved lyrics", "On this phone")
        if (needsFiles && !canRead) {
            Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)) {
                AskCard("Music on this phone", "Mild Lyrics plays the songs on this phone with the words in time.", "Allow", onAllow)
            }
            return@Column
        }
        if (needsFiles && !queue.libraryReady) { Note("Reading the library…"); return@Column }
        when (tab) {
            "Songs" -> {
                val heard = remember { Heard.get(ctx) }
                @Suppress("UNUSED_EXPRESSION") heard.version
                @Suppress("UNUSED_EXPRESSION") likes.version
                val songs = remember(heard.version, likes.version, tracks.size) {
                    val seen = HashSet<String>()
                    // Likes (named, and the older ones kept by key only, which
                    // only the phone's own files can put a name to), then
                    // everything heard, then this phone's own player's history.
                    val own = queue.stationRef.plays.recent().mapNotNull { queue.stationRef.trackOf(it) }
                    (likes.named().map { (t, a, al) -> SpTrack("", t, a, al, "", 0.0) } +
                        likes.among(tracks).map { SpTrack("", it.title, it.artist, it.album, "", it.length) } +
                        heard.recent().map { it.asSp() } +
                        own.map { SpTrack("", it.title, it.artist, it.album, "", it.length) })
                        .filter { seen.add((it.title + "|" + it.artist).lowercase()) }
                }
                val shown = remember(songs, sort, query) {
                    songs.filter { hits(query, it.title, it.artist, it.album) }.let { l ->
                        when (sort) {
                            "A–Z" -> l.sortedBy { it.title.lowercase() }
                            "Artist" -> l.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
                            else -> l
                        }
                    }
                }
                if (songs.isEmpty()) Note("Liked songs and everything you play, in any player, land here.")
                else if (shown.isEmpty()) Note("No songs match.")
                else FadingColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(top = 10.dp, bottom = bottom)) {
                    // Not while filtering on its side: over the keyboard there is height for one row and no more.
                    if (!side || query.isBlank()) item {
                        Text("Liked songs and everything you have played", color = Mild.t(0.55f), fontSize = 13.5.sp,
                             fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp, bottom = 6.dp))
                    }
                    rows(shown, side, key = { i, t -> "$i|${t.title}|${t.artist}" }) { i, t ->
                        val local = remember(t, tracks.size) { queue.localNamed(t.title, t.artist) }
                        if (local != null) SongRow(queue, local, kinds, likes, onPlay = { nav.playSpotify(shown, i) }, nav = nav)
                        else SpRow(t, kinds) { nav.playSpotify(shown, i) }
                    }
                }
            }
            "Albums" -> {
                // With no connection, the albums as far as they are here: downloads and songs kept once heard with the files.
                if (Offline.now) { HereAlbums(queue, nav, query, sort, bottom); return@Column }
                val all = remember(tracks) { albumsOf(tracks) }
                val albums = remember(all, sort, query) {
                    all.filter { hits(query, it.title, it.artist) }.let { l ->
                        when (sort) {
                            "A–Z" -> l.sortedBy { it.title.lowercase() }
                            "Year" -> l.sortedWith(compareByDescending<lyrics.player.Album> { it.year }.thenBy { it.title.lowercase() })
                            else -> l
                        }
                    }
                }
                if (all.isEmpty()) Note("Albums on this phone show here.")
                else if (albums.isEmpty()) Note("No albums match.")
                else FadingGrid(GridCells.Adaptive(if (isTv()) tvCard() else if (side) 132.dp else 160.dp), Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = bottom),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(albums, key = { it.id }) { a ->
                        Tile(queue, a.tracks.first(), a.title, a.title,
                             if (sort == "Year" && a.year > 0) "${a.year} · ${a.artist}" else a.artist, modifier = Modifier) { nav.open(LibPage.Album(a.id)) }
                    }
                }
            }
            "Artists" -> {
                val heard = remember { Heard.get(ctx) }
                val artists = remember(tracks, heard.version) {
                    val local = artistsOf(tracks).associate { it.first.lowercase() to it }
                    val out = mutableListOf<Triple<String, String, Track?>>()
                    val have = HashSet<String>()
                    for ((name, n) in heard.topArtists()) if (have.add(name.lowercase()))
                        out.add(Triple(name, "$n play" + if (n == 1) "" else "s", local[name.lowercase()]?.second?.firstOrNull()))
                    for ((name, ts) in artistsOf(tracks)) if (have.add(name.lowercase()))
                        out.add(Triple(name, "${ts.size} song" + (if (ts.size == 1) "" else "s") + " on this phone", ts.first()))
                    out
                }
                val shown = remember(artists, sort, query) {
                    artists.filter { hits(query, it.first) }.let { l -> if (sort == "A–Z") l.sortedBy { it.first.lowercase() } else l }
                }
                if (artists.isEmpty()) Note("Play some songs and their artists show here.")
                else if (shown.isEmpty()) Note("No artists match.")
                else FadingColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(top = 14.dp, bottom = bottom)) {
                    rows(shown, side, key = { _, it -> it.first.lowercase() }) { _, (name, sub, art) ->
                        PlaceRow(name, sub, art, queue, round = true, artUrl = rememberArtistArt(name)) { nav.open(LibPage.Artist(name)) }
                    }
                }
            }
            "Playlists" -> Playlists(queue, likes, nav, bottom)
            "Saved lyrics" -> {
                val saved by produceState<List<Pair<Track, String>>?>(null, tracks.size) {
                    value = withContext(Dispatchers.IO) { tracks.map { it to kinds.of(it) }.filter { it.second != "none" } }
                }
                val got = saved
                if (got == null) Note("Looking through the lyrics on this phone…")
                else if (got.isEmpty()) Note("No lyrics saved yet. Songs keep their words once they've played with them.")
                else FadingColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(top = 14.dp, bottom = bottom)) {
                    rows(got, side, key = { _, p -> p.first.id }) { i, (t, q) ->
                        SongRow(queue, t, null, likes, onPlay = { queue.playList(got.map { it.first }, i) },
                                tag = Kinds.label(q), nav = nav)
                    }
                }
            }
            else -> HereTab(queue, kinds, likes, nav, bottom)
        }
    }
}

/** A tab's order, a tap to the next, and a filter that opens under the search glyph. */
@Composable
private fun SortBar(options: List<String>?, chosen: String, onSort: (String) -> Unit, query: String, onQuery: (String) -> Unit,
                    lead: (@Composable (Modifier) -> Unit)? = null) {
    var open by remember(options) { mutableStateOf(query.isNotEmpty()) }
    Column(Modifier.padding(start = if (lead != null) 0.dp else 20.dp, end = if (options != null) 20.dp else 0.dp, top = if (lead != null) 0.dp else 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // In one row with the tabs, an open filter takes their place.
            if (lead != null) { if (open) MildField(query, onQuery, "Filter", Modifier.weight(1f).padding(start = 20.dp, end = 12.dp), autoFocus = query.isEmpty())
                                else lead(Modifier.weight(1f)) }
            if (options == null) return@Row
            Row(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).background(Mild.t(0.06f))
                .clickable { onSort(options[(options.indexOf(chosen) + 1) % options.size]) }
                .padding(start = 12.dp, end = 10.dp)
                .semantics { contentDescription = "Sorted by $chosen; tap for the next order" },
                verticalAlignment = Alignment.CenterVertically) {
                Text(chosen, color = Mild.t(0.8f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Glyph(Icons.chevronDown, 14.dp, Mild.t(0.6f), Modifier.padding(start = 4.dp))
            }
            if (lead == null) Spacer(Modifier.weight(1f)) else Spacer(Modifier.width(8.dp))
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).background(if (open) Mild.t(0.12f) else Mild.t(0f))
                .clickable { open = !open; if (!open) onQuery("") }
                .semantics { contentDescription = if (open) "Close the filter" else "Filter" },
                contentAlignment = Alignment.Center) {
                Glyph(if (open) Icons.close else Icons.search, 18.dp, Mild.t(0.75f))
            }
        }
        if (open && lead == null) MildField(query, onQuery, "Filter", Modifier.padding(top = 8.dp), autoFocus = query.isEmpty())
    }
}

@UnstableApi
@Composable
private fun Playlists(queue: Queue, likes: Likes, nav: Nav, bottom: Dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val station = queue.stationRef
    var shelves by remember { mutableStateOf<List<Pair<Shelf, String>>?>(null) }
    LaunchedEffect(Unit) {
        shelves = withContext(Dispatchers.IO) {
            runCatching { queue.playlists().map { it to "Playlist" } + queue.genres().map { it to "Genre" } }.getOrDefault(emptyList())
        }
    }
    val top = remember(queue.version) { Suggest.top(station, 50) }
    val spotify = remember { lyrics.viewer.Settings(ctx) }.let { it.changed; SpotifyLib.loggedIn(ctx) }
    val mixes = remember(queue.version) { Suggest.mixes(station) }
    remember { Mine.load(ctx); Smarts.load(ctx); true }
    FadingColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(top = 14.dp, bottom = bottom)) {
        item {
            @Suppress("UNUSED_EXPRESSION") likes.version
            val n = likes.among(queue.tracks).size
            PlaceRow("Liked songs", "$n song" + if (n == 1) "" else "s", null, queue, heart = true) { nav.open(LibPage.Liked) }
        }
        if (spotify) item {
            PlaceRow("Liked Songs on Spotify", "Your Spotify library", null, queue, heart = true) {
                nav.open(LibPage.Spotify(SpotifyLib.LIKED, "Liked Songs", "Spotify"))
            }
        }
        // The reader's own, the newest first.
        items(Mine.lists, key = { "mine" + it.id }) { p -> MineRow(p, queue) { nav.open(LibPage.Mine(p.id)) } }
        item {
            PlaceRow("New playlist", "Of songs from this phone and online", null, queue, tile = placeholderOf(285f)) { PlaylistMenu.new() }
        }
        items(Smarts.lists, key = { "smart" + it.id }) { s -> SmartRow(s) { nav.open(LibPage.Smart(s.id)) } }
        item {
            PlaceRow("New smart playlist", "Fills itself from rules", null, queue, tile = placeholderOf(265f)) { Smarts.editing = "" }
        }
        if (top.isNotEmpty()) item {
            PlaceRow("On Repeat", "The songs you have played most this month", null, queue,
                     tile = placeholderOf(345f).copy(alpha = 1f)) {
                nav.open(LibPage.Shelf("On Repeat", "Playlist", top.map { it.first.id }))
            }
        }
        items(mixes, key = { "mix" + it.name }) { m ->
            PlaceRow(m.name, m.sub, m.tracks.firstOrNull(), queue) { nav.open(LibPage.Shelf(m.name, "Mix", m.tracks.map { it.id })) }
        }
        item {
            PlaceRow("Your listening", "Minutes, top songs and artists", null, queue, tile = placeholderOf(225f)) { nav.open(LibPage.Stats) }
        }
        item {
            PlaceRow("Radio", "Stations from all over, with the lyrics of what they play", null, queue, tile = placeholderOf(25f)) {
                nav.open(LibPage.Radio)
            }
        }
        item {
            val importer = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                val got = Mine.import(ctx, uri, queue.tracks)
                android.widget.Toast.makeText(ctx, got.fold({ "Imported ${it.name}: ${it.songs.size} songs" },
                    { "Could not read that playlist: ${it.message}" }), android.widget.Toast.LENGTH_LONG).show()
            }
            PlaceRow("Import a playlist", "An .m3u, or a .csv from Exportify or TuneMyMusic", null, queue, tile = placeholderOf(205f)) {
                importer.pick(ctx, arrayOf("audio/x-mpegurl", "audio/mpegurl", "text/csv", "text/comma-separated-values", "text/*", "*/*"))
            }
        }
        item {
            PlaceRow("Top 50", "Spotify · Global", null, queue, tile = placeholderOf(145f)) {
                nav.open(LibPage.Spotify(SpotifyLib.GLOBAL_TOP, "Top 50", "Spotify · Global"))
            }
        }
        val got = shelves
        if (got == null) item { Note("Reading…") }
        else items(got, key = { "${it.second}${it.first.id}" }) { (s, kind) ->
            PlaceRow(s.name, "$kind · ${s.trackIds.size} song" + if (s.trackIds.size == 1) "" else "s",
                     queue.byIds(s.trackIds.take(1)).firstOrNull(), queue) {
                nav.open(LibPage.Shelf(s.name, kind, s.trackIds))
            }
        }
    }
}

/** An album, an artist, a playlist, the liked songs, or the stats. */
@UnstableApi
@Composable
private fun LibPageView(queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, page: LibPage, tracks: List<Track>, bottom: Dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Albums have a frame of their own: the cover's colours, from the top of the screen.
    if (page is LibPage.Album) { LocalAlbumPage(page, queue, kinds, likes, nav, tracks, bottom); return }
    if (page is LibPage.OnlineAlbum) { OnlineAlbumPage(page, queue, kinds, nav, bottom); return }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp)) {
            Row(Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(9.dp)).clickable { nav.back() }.padding(start = 8.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(Icons.chevronLeft, 18.dp, Mild.t)
                Text(if (nav.lib.size > 1) "Back" else "Library", color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                     modifier = Modifier.padding(start = 6.dp))
            }
            Spacer(Modifier.weight(1f))
            // The words of what is playing, one tap from any page.
            if (nav.nowTitle.isNotEmpty()) Row(Modifier.padding(end = 12.dp).heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp))
                .background(Mild.t(0.10f)).clickable { nav.openLyrics() }.padding(start = 12.dp, end = 14.dp)
                .semantics { contentDescription = "Lyrics of ${nav.nowTitle}" },
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(Icons.lyricsBubble, 16.dp, Mild.t)
                Text("Lyrics", color = Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
            }
        }
        if (page is LibPage.Stats) { Box(Modifier.padding(top = 8.dp)) { StatsPage(queue) }; return@Column }
        if (page is LibPage.Radio) { RadioPage(queue, bottom); return@Column }
        if (page is LibPage.Here) { HerePage(page, queue, kinds, likes, nav, bottom); return@Column }
        if (page is LibPage.Tidy) { TidyPage(queue, bottom); return@Column }
        if (page is LibPage.Smart) { SmartPage(page, queue, kinds, likes, nav, bottom); return@Column }
        if (page is LibPage.Mine) { MinePage(page, queue, kinds, nav, bottom); return@Column }
        if (page is LibPage.Spotify) { SpotifyPage(page, queue, kinds, nav, bottom); return@Column }
        if (page is LibPage.OnlineArtist) { OnlineArtistPage(page, queue, kinds, likes, nav, bottom); return@Column }
        if (page is LibPage.Person) { PersonPage(page, kinds, nav, bottom); return@Column }
        if (page is LibPage.Artist) { LocalArtistPage(page, queue, kinds, likes, nav, bottom); return@Column }
        if (page is LibPage.ArtistSongs) { ArtistSongsPage(page, queue, kinds, likes, nav, bottom); return@Column }
        val (title, sub, list) = when (page) {
            is LibPage.Album -> albumsOf(tracks).firstOrNull { it.id == page.id }?.let {
                Triple(it.title, it.artist + if (it.year > 0) " · ${it.year}" else "", it.tracks)
            } ?: Triple("Album", "", emptyList())
            is LibPage.Shelf -> queue.byIds(page.ids).let { Triple(page.title, page.kind, it) }
            LibPage.Liked -> likes.among(tracks).let { Triple("Liked songs", "${it.size} songs", it) }
            LibPage.Stats, LibPage.Radio, is LibPage.Spotify, is LibPage.OnlineArtist, is LibPage.OnlineAlbum, is LibPage.Person,
            is LibPage.Artist, is LibPage.ArtistSongs, is LibPage.Mine, is LibPage.Smart, is LibPage.Tidy, is LibPage.Here -> Triple("", "", emptyList())
        }
        val side = sideways()
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
            item {
                if (page !is LibPage.Album || list.isEmpty()) Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp)) {
                    Text(title, color = Mild.t, fontSize = 26.sp, fontWeight = FontWeight.Black, lineHeight = 32.sp)
                    if (sub.isNotEmpty()) Text(sub, color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                }
                if (list.isNotEmpty()) Box(Modifier.layout { m, c ->
                    val pad = 14.dp.roundToPx()
                    val pl = m.measure(c.copy(maxWidth = c.maxWidth + 2 * pad, minWidth = 0))
                    layout(c.maxWidth, pl.height) { pl.place(-pad, 0) }
                }) { PlayShuffle({ queue.playList(list) }, { queue.playList(list, shuffle = true) }, Modifier.padding(bottom = 6.dp)) }
            }
            rows(list, side, key = { _, t -> t.id }) { i, t ->
                SongRow(queue, t, kinds, likes, onPlay = { queue.playList(list, i) },
                        lead = if (page is LibPage.Album && t.trackNo > 0) "${t.trackNo % 1000}" else null,
                        sub = if (page is LibPage.Album) t.artist else "${t.artist} · ${t.album}", nav = nav)
            }
            if (list.isEmpty())
                item { Note(if (page == LibPage.Liked) "Tap the heart on Now Playing to keep a song here." else "Nothing here.") }
        }
    }
}

/** An artist's songs on this phone, ordered by how often they were played here and in other players; album order breaks ties. */
@UnstableApi
@Composable
private fun rememberMostPlayed(queue: Queue, songs: List<Track>): List<Track> {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val heard = remember { Heard.get(ctx) }
    @Suppress("UNUSED_EXPRESSION") heard.version
    return remember(songs, heard.version, queue.version) {
        val elsewhere = heard.since(3650).groupingBy { (it.title + "|" + it.artist).lowercase() }.eachCount()
        val here = queue.stationRef.plays.all().filter { !it.skipped }.groupingBy { it.trackId }.eachCount()
        songs.withIndex().sortedWith(compareByDescending<IndexedValue<Track>> { (_, t) ->
            (elsewhere[(t.title + "|" + t.artist).lowercase()] ?: 0) + (here[t.id] ?: 0)
        }.thenBy { it.index }).map { it.value }
    }
}

/** An artist's albums, one shelf: covers in a row, the newest first. */
@UnstableApi
@Composable
private fun AlbumShelf(title: String, albums: List<lyrics.player.Album>, queue: Queue, nav: Nav, sub: (lyrics.player.Album) -> String) {
    ShelfTitle(title, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp))
    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(albums, key = { it.id }) { a ->
            Tile(queue, a.tracks.first(), a.title, a.title, sub(a), modifier = Modifier.width(150.dp)) { nav.open(LibPage.Album(a.id)) }
        }
    }
}

/**
 * An artist in the library, the desktop's artist page in this phone's terms:
 * their most played songs, their albums, their singles and EPs, the records
 * they are only on, what was heard of theirs in other players, and the way to
 * the rest of them online. A song by "A feat. B" is A's and B's.
 */
@UnstableApi
@Composable
private fun LocalArtistPage(page: LibPage.Artist, queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, bottom: Dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tracks = queue.tracks
    val name = page.name
    val songs = remember(name, tracks.size) {
        lyrics.player.songsBy(tracks, name).sortedWith(compareBy({ it.album.lowercase() }, { it.place }))
    }
    val top = rememberMostPlayed(queue, songs).take(5)
    // Each record of theirs whole, to tell their own from the ones they are on.
    val (own, appears) = remember(songs, tracks.size) {
        val ids = songs.map { it.albumId }.toSet()
        albumsOf(tracks.filter { it.albumId in ids }).sortedByDescending { it.year }.partition { a ->
            lyrics.player.artistNames(a.artist).first().equals(name, ignoreCase = true)
        }
    }
    // Album or single as the catalogue files it: this phone may hold two
    // songs of a whole album. By the count of songs here only where the
    // catalogue does not know the record, or was not reached.
    val types by produceState<Map<String, String>>(emptyMap(), name) {
        value = withContext(Dispatchers.IO) {
            val id = Catalogue.findArtist(name)
                ?.takeIf { lyrics.player.Autoplay.norm(it.name) == lyrics.player.Autoplay.norm(name) }?.id ?: 0L
            (if (id > 0) Catalogue.artist(id, songs.flatMap { listOf(it.title, it.album) }) else null)?.albums.orEmpty()
                .associate { lyrics.player.Autoplay.norm(it.title) to it.type }
        }
    }
    val (albums, singles) = remember(own, types) {
        own.partition { a ->
            val k = lyrics.player.Autoplay.norm(a.title)
            // "Meteora 20" is the catalogue's "Meteora 20th Anniversary Edition".
            val t = types[k] ?: types.entries.firstOrNull { (c, _) ->
                k.length >= 4 && c.length >= 4 && (c.startsWith("$k ") || k.startsWith("$c ") || c.startsWith(k))
            }?.value
            if (t.isNullOrEmpty()) a.tracks.size > 3 else t == "album" || t == "compile"
        }
    }
    val heard = remember { Heard.get(ctx) }
    @Suppress("UNUSED_EXPRESSION") heard.version
    // Heard in other players and not on this phone: still this artist's.
    val elsewhere = remember(name, heard.version, songs) {
        val n = name.lowercase()
        heard.recent().filter { r ->
            lyrics.player.artistNames(r.artist).any { it.lowercase() == n } && songs.none { it.title.equals(r.title, ignoreCase = true) }
        }.take(20).map { it.asSp() }
    }
    val art = rememberArtistArt(name)
    val side = sideways()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom)) {
        item {
            Box(Modifier.padding(horizontal = 14.dp)) {
                PageHead(art, name, listOfNotNull(
                    albums.size.takeIf { it > 0 }?.let { "$it album" + if (it == 1) "" else "s" },
                    singles.size.takeIf { it > 0 }?.let { "$it single" + if (it == 1) "" else "s" },
                    songs.size.takeIf { it > 0 }?.let { "$it song" + if (it == 1) "" else "s" }).joinToString(" · "), round = true) {
                    if (songs.isNotEmpty() || elsewhere.isNotEmpty()) Row(Modifier.padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Play", primary = true, icon = Icons.playFill) {
                            if (songs.isNotEmpty()) queue.playList(songs) else nav.playSpotify(elsewhere, 0)
                        }
                        SmallButton("Shuffle", icon = Icons.shuffle) {
                            if (songs.isNotEmpty()) queue.playList(songs, shuffle = true) else nav.playSpotify(elsewhere.shuffled(), 0)
                        }
                    }
                }
            }
        }
        if (top.isNotEmpty()) {
            item {
                val more = songs.size > top.size
                Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 18.dp, bottom = 6.dp).clip(RoundedCornerShape(8.dp))
                    .then(if (more) Modifier.clickable { nav.open(LibPage.ArtistSongs(name)) } else Modifier)
                    .padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    ShelfTitle("Songs")
                    if (more) Glyph(Icons.chevronRight, 18.dp, Mild.t(0.55f), Modifier.padding(start = 4.dp))
                }
            }
            rows(top, side, key = { _, t -> "s" + t.id }) { i, t ->
                Box(Modifier.padding(horizontal = 14.dp)) {
                    SongRow(queue, t, kinds, likes, onPlay = { queue.playList(top, i) }, lead = "${i + 1}", sub = t.album, nav = nav)
                }
            }
            if (songs.size > top.size) item {
                Text("See all ${songs.size} songs", color = Mild.t(0.75f), fontSize = 14.5.sp, fontWeight = FontWeight.Bold,
                     modifier = Modifier.padding(start = 14.dp, top = 2.dp).clip(RoundedCornerShape(8.dp))
                         .clickable { nav.open(LibPage.ArtistSongs(name)) }.padding(horizontal = 8.dp, vertical = 10.dp))
            }
        }
        fun albumLine(a: lyrics.player.Album) = listOfNotNull(a.year.takeIf { it > 0 }?.toString(),
            "${a.tracks.size} song" + if (a.tracks.size == 1) "" else "s").joinToString(" · ")
        if (albums.isNotEmpty()) item(key = "albums") { AlbumShelf("Albums", albums, queue, nav, ::albumLine) }
        if (singles.isNotEmpty()) item(key = "singles") { AlbumShelf("Singles and EPs", singles, queue, nav, ::albumLine) }
        if (appears.isNotEmpty()) item(key = "appears") { AlbumShelf("Appears on", appears, queue, nav) { it.artist } }
        if (elsewhere.isNotEmpty()) {
            item { ShelfTitle("Heard elsewhere", Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp)) }
            rows(elsewhere, side, key = { i, t -> "el$i${t.title}" }) { i, t ->
                Box(Modifier.padding(horizontal = 14.dp)) { SpRow(t, kinds) { nav.playSpotify(elsewhere, i) } }
            }
        }
        if (name != "Unknown artist") item {
            Box(Modifier.padding(start = 14.dp, end = 14.dp, top = 18.dp)) {
                PlaceRow("More online", "Top songs, albums and artists like them", null, null, round = true, artUrl = art,
                         tile = if (art.isEmpty()) placeholderOf(165f) else null) {
                    nav.open(LibPage.OnlineArtist(0, name))
                }
            }
        }
    }
}

/** Every song on this phone by an artist, record by record. */
@UnstableApi
@Composable
private fun ArtistSongsPage(page: LibPage.ArtistSongs, queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, bottom: Dp) {
    val songs = remember(page.name, queue.tracks.size) {
        lyrics.player.songsBy(queue.tracks, page.name).sortedWith(compareBy({ it.album.lowercase() }, { it.place }))
    }
    val side = sideways()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
        item {
            PageHead("", page.name, "${songs.size} song" + if (songs.size == 1) "" else "s", round = true)
            if (songs.isNotEmpty()) Row(Modifier.padding(start = 6.dp, top = 6.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Play", primary = true, icon = Icons.playFill) { queue.playList(songs) }
                SmallButton("Shuffle", icon = Icons.shuffle) { queue.playList(songs, shuffle = true) }
            }
        }
        rows(songs, side, key = { _, t -> t.id }) { i, t ->
            SongRow(queue, t, kinds, likes, onPlay = { queue.playList(songs, i) }, sub = "${t.artist} · ${t.album}", nav = nav)
        }
        if (songs.isEmpty()) item { Note("Nothing here.") }
    }
}

@Composable
internal fun Note(text: String) =
    Text(text, color = Mild.t(0.62f), fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp,
         modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))

/** A radio that plays only from YouTube Music, from whatever the reader types. */
/** A Spotify playlist, album or Liked Songs, read from Spotify; a song plays wherever it can. */
@Composable
private fun SpotifyPage(page: LibPage.Spotify, queue: Queue, kinds: Kinds, nav: Nav, bottom: Dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val list by produceState<List<SpTrack>?>(null, page.uri) {
        value = withContext(Dispatchers.IO) { SpotifyLib.tracks(ctx, page.uri) } ?: emptyList()
    }
    val side = sideways()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
        item {
            Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 14.dp)) {
                Text(page.title, color = Mild.t, fontSize = 26.sp, fontWeight = FontWeight.Black, lineHeight = 32.sp)
                if (page.sub.isNotEmpty()) Text(page.sub, color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.Medium,
                                                maxLines = 2)
                // A chart is a list to pick from, not a playlist to put on.
                val got = list
                if (!got.isNullOrEmpty() && page.uri != SpotifyLib.GLOBAL_TOP)
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Play", primary = true, icon = Icons.playFill) { nav.playSpotify(got, 0) }
                        SmallButton("Shuffle", icon = Icons.shuffle) { nav.playSpotify(got.shuffled(), 0) }
                        DownloadButton(queue, nav, remember(got) { got.map { it.named() } }, page.title)
                    }
            }
        }
        val got = list
        when {
            got == null -> item { Note(if (Offline.now) Offline.say("It shows") else "Asking Spotify…") }
            got.isEmpty() && Offline.now -> item { Note(Offline.say("It shows")) }
            got.isEmpty() -> item { Note(if (page.uri == SpotifyLib.LIKED) "Spotify didn't hand over your Liked Songs. Log in again in Settings → Accounts."
                                         else "Spotify didn't answer. Try again in a moment.") }
            else -> {
                val album = page.uri.startsWith("spotify:album:")
                val heads = if (album) discHeads(got.map { it.disc }) else emptyMap()
                if (side && !album) rows(got, true, key = { i, t -> "$i${t.uri}" }) { i, t ->
                    SpRow(t, kinds, lead = if (page.uri == SpotifyLib.GLOBAL_TOP) "${i + 1}" else null) { nav.playSpotify(got, i) }
                }
                else for ((i, t) in got.withIndex()) {
                    heads[i]?.let { d -> item(key = "disc$d") { DiscHead(d) } }
                    item(key = "$i${t.uri}") {
                        SpRow(t, kinds, lead = when {
                            page.uri == SpotifyLib.GLOBAL_TOP -> "${i + 1}"
                            album -> "${if (t.no > 0) t.no else i + 1}"
                            else -> null
                        }) { nav.playSpotify(got, i) }
                    }
                }
            }
        }
    }
}


/** A big round picture over an artist's or a person's name, and its [buttons] under that. */
@Composable
private fun PageHead(art: String, title: String, sub: String, round: Boolean, buttons: @Composable () -> Unit = {}) {
    // On its side the picture stands beside the name, not a screen's height over it.
    if (sideways()) Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (art.isNotEmpty()) Art(art, art, 320, title, Modifier.padding(end = 16.dp).size(104.dp), radius = 12.dp, round = round)
        Column(Modifier.weight(1f)) {
            Text(title, color = Mild.t, fontSize = 26.sp, fontWeight = FontWeight.Black, lineHeight = 32.sp)
            if (sub.isNotEmpty()) Text(sub, color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.Medium, maxLines = 2)
            buttons()
        }
    } else Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
        if (art.isNotEmpty()) Art(art, art, 640, title, Modifier.fillMaxWidth(0.62f).padding(bottom = 14.dp).aspectRatio(1f),
                                  radius = 12.dp, round = round)
        Text(title, color = Mild.t, fontSize = 26.sp, fontWeight = FontWeight.Black, lineHeight = 32.sp)
        if (sub.isNotEmpty()) Text(sub, color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.Medium, maxLines = 2)
        buttons()
    }
}
/** "Asking…" until an answer, then "didn't answer" after ten seconds of none. */
@Composable
private fun <T> slow(got: T?, key: Any): Boolean {
    var late by remember(key) { mutableStateOf(false) }
    LaunchedEffect(got, key) { if (got == null) { kotlinx.coroutines.delay(10_000); late = true } }
    return late
}

/** An artist from the online catalogue: their songs on this phone, top songs, albums and singles, and artists like them. */
@UnstableApi
@Composable
private fun OnlineArtistPage(page: LibPage.OnlineArtist, queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, bottom: Dp) {
    val got by produceState<Catalogue.ArtistPage?>(null, page.id, page.name) {
        value = withContext(Dispatchers.IO) {
            val id = page.id.takeIf { it > 0 } ?: Catalogue.findArtist(page.name)?.id ?: 0L
            val who = lyrics.player.Autoplay.norm(page.name)
            val heard = queue.tracks.filter { lyrics.player.Autoplay.artistOf(it.artist) == who }.flatMap { listOf(it.title, it.album) }
            if (id > 0) Catalogue.artist(id, heard) else null
        }
    }
    val late = slow(got, page)
    val mine = remember(page.name, queue.tracks.size) {
        val who = lyrics.player.Autoplay.norm(page.name)
        queue.tracks.filter { t -> t.artist.split(Regex("\\s*(?:,|&| feat\\.? | ft\\.? )\\s*")).any { lyrics.player.Autoplay.norm(it) == who } }
            .sortedWith(compareBy({ it.album.lowercase() }, { it.place }))
    }
    val side = sideways()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
        val p = got
        item {
            val all = p?.top.orEmpty()
            PageHead(p?.artist?.art.orEmpty(), p?.artist?.name ?: page.name,
                     p?.artist?.fans?.takeIf { it > 0 }?.let { "%,d fans".format(it) }.orEmpty(), round = true) {
            if (all.isNotEmpty() || mine.isNotEmpty()) Row(Modifier.padding(top = 12.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Play", primary = true, icon = Icons.playFill) { if (all.isNotEmpty()) nav.playSpotify(all, 0) else queue.playList(mine) }
                SmallButton("Shuffle", icon = Icons.shuffle) { if (all.isNotEmpty()) nav.playSpotify(all.shuffled(), 0) else queue.playList(mine, shuffle = true) }
            }
            }
        }
        if (mine.isNotEmpty()) {
            item { ShelfTitle("On this phone", Modifier.padding(start = 6.dp, top = 12.dp, bottom = 6.dp)) }
            rows(mine.take(10), side, key = { _, t -> "m" + t.id }) { i, t ->
                SongRow(queue, t, kinds, likes, onPlay = { queue.playList(mine, i) }, sub = t.album, nav = nav)
            }
        }
        if (p == null) {
            item { Note(if (late) "Couldn't find ${page.name} online. Try again in a moment." else "Loading…") }
            return@LazyColumn
        }
        if (p.top.isNotEmpty()) {
            item { ShelfTitle("Top songs", Modifier.padding(start = 6.dp, top = 12.dp, bottom = 6.dp)) }
            rows(p.top, side, key = { i, t -> "t$i${t.title}" }) { i, t -> SpRow(t, kinds, lead = "${i + 1}") { nav.playSpotify(p.top, i) } }
        }
        for ((name, kind) in listOf("Albums" to "album", "Singles and EPs" to "single")) {
            val list = p.albums.filter { if (kind == "album") it.type == "album" || it.type.isEmpty() else it.type != "album" && it.type.isNotEmpty() }
            if (list.isEmpty()) continue
            item { ShelfTitle(name, Modifier.padding(start = 6.dp, top = 18.dp, bottom = 6.dp)) }
            rows(list, side, key = { _, it -> "al" + it.id }) { _, a ->
                PlaceRow(a.title, listOf(a.year, a.type.replaceFirstChar { it.uppercase() }).filter { it.isNotEmpty() }.joinToString(" · "),
                         null, null, artUrl = a.art) { nav.open(LibPage.OnlineAlbum(a.id, a.title, a.artist)) }
            }
        }
        if (p.related.isNotEmpty()) {
            item { ShelfTitle("Fans also like", Modifier.padding(start = 6.dp, top = 18.dp, bottom = 6.dp)) }
            rows(p.related, side, key = { _, it -> "ar" + it.id }) { _, a ->
                PlaceRow(a.name, "Artist", null, null, round = true, artUrl = a.art) { nav.open(LibPage.OnlineArtist(a.id, a.name)) }
            }
        }
    }
}

/** An album on this phone: its songs in order, under its cover, in its colours. */
@UnstableApi
@Composable
private fun LocalAlbumPage(page: LibPage.Album, queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, tracks: List<Track>, bottom: Dp) {
    val al = remember(page.id, tracks.size) { albumsOf(tracks).firstOrNull { it.id == page.id } }
    val list = al?.tracks.orEmpty()
    val first = list.firstOrNull()
    val colors = rememberAlbumColors(first?.uri, first?.let { queue.artOf(it) })
    // The whole record, not only the songs this phone happens to hold: the
    // catalogue's track list, each song this phone has played from its file
    // and the rest by name, as any named song is.
    var asked by remember(al?.title) { mutableStateOf(false) }
    val full by produceState<Catalogue.AlbumPage?>(null, al?.title, first?.artist) {
        value = if (al == null || first == null) null else withContext(Dispatchers.IO) {
            Catalogue.findAlbum(al.title, first.artist)?.let { Catalogue.album(it.id) }
        }
        asked = true
    }
    // (song, its number, its disc): the disc from the catalogue where it has
    // the album, else from the file's own tag.
    val whole = remember(list, full) {
        val cat = full?.tracks.orEmpty()
        if (cat.isEmpty() || al == null) list.map { Triple(it, if (it.trackNo > 0) "${it.trackNo % 1000}" else null, it.disc) }
        else {
            fun key(t: String) = lyrics.player.Autoplay.titleOf(t)
            val mine = list.groupBy { key(it.title) }
            val used = HashSet<Any>()
            val out = cat.mapIndexed { i, c ->
                val have = mine[key(c.title)]?.firstOrNull { it.id !in used }
                Triple(have?.also { used.add(it.id) } ?: queue.trackFor(Queue.Named(c.title, c.artist, al.title, c.length, c.art)),
                       "${if (c.no > 0) c.no else i + 1}", c.disc)
            }
            out + list.filter { it.id !in used }.map { Triple(it, null, -1) }
        }
    }
    val songs = whole.map { it.first }
    val heads = remember(whole) { discHeads(whole.map { it.third }) }
    AlbumFrame(colors, nav) { top ->
        AlbumPanes(top, bottom, head = {
                if (al == null || first == null) { Spacer(Modifier.height(top)); Note("Nothing here.") }
                else {
                    val who = first.artist
                    val year = al.year.takeIf { it > 0 }?.toString() ?: full?.album?.year?.takeIf { it.isNotEmpty() }
                    val rest = listOfNotNull(year, "${songs.size} song" + if (songs.size == 1) "" else "s")
                        .joinToString(" · ")
                    AlbumHero(al.title, who, rest, onArtist = { openArtist(nav, queue, who) }, top = top, colors = colors) { m ->
                        Art(first.uri, queue.artOf(first), 640, al.title, m, radius = 12.dp)
                    }
                    PlayShuffle({ queue.playList(songs) }, { queue.playList(songs, shuffle = true) }, Modifier.padding(bottom = 6.dp), colors)
                }
        }) {
            for ((i, row) in whole.withIndex()) {
                heads[i]?.let { d -> item(key = "disc$d") { DiscHead(d) } }
                val (t, lead) = row
                item(key = t.id) {
                    Box(Modifier.padding(horizontal = 14.dp)) {
                        SongRow(queue, t, kinds, likes, onPlay = { queue.playList(songs, i) }, lead = lead, sub = t.artist, nav = nav)
                    }
                }
            }
            if (!asked) item { Text("Looking up the rest of the album…", color = Mild.t(0.45f), fontSize = 13.sp,
                fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 26.dp, vertical = 12.dp)) }
            full?.label?.takeIf { it.isNotEmpty() }?.let { label -> item {
                Text(label, color = Mild.t(0.45f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                     modifier = Modifier.padding(horizontal = 26.dp, vertical = 14.dp))
            } }
        }
    }
}

/**
 * Where an album's "Disc N" headings go, by row: only on an album of more
 * than one disc, as Apple Music shows them, above each disc's first song.
 * A disc of 0 or less (unknown, or a song of this phone's not on the
 * catalogue's list) starts no heading.
 */
internal fun discHeads(discs: List<Int>): Map<Int, Int> {
    if (discs.filter { it > 0 }.distinct().size < 2) return emptyMap()
    val out = HashMap<Int, Int>()
    val seen = HashSet<Int>()
    for ((i, d) in discs.withIndex()) if (d > 0 && seen.add(d)) out[i] = d
    return out
}

@Composable
private fun DiscHead(disc: Int) {
    Text("Disc $disc", color = Mild.t(0.55f), fontSize = 15.sp, fontWeight = FontWeight.Bold,
         modifier = Modifier.padding(start = 26.dp, end = 26.dp, top = 18.dp, bottom = 4.dp))
}

/** An album from the online catalogue: its songs in order, each playing by name. */
@Composable
private fun OnlineAlbumPage(page: LibPage.OnlineAlbum, queue: Queue, kinds: Kinds, nav: Nav, bottom: Dp) {
    val got by produceState<Catalogue.AlbumPage?>(null, page.id, page.title) {
        value = withContext(Dispatchers.IO) {
            val id = page.id.takeIf { it > 0 } ?: Catalogue.findAlbum(page.title, page.artist)?.id ?: 0L
            if (id > 0) Catalogue.album(id) else null
        }
    }
    val late = slow(got, page)
    val colors = rememberAlbumColors(null, got?.album?.art)
    AlbumFrame(colors, nav) { top ->
    val p = got
    AlbumPanes(top, bottom, head = {
            val a = p?.album
            val who = a?.artist ?: page.artist
            AlbumHero(a?.title ?: page.title, who,
                      listOfNotNull(a?.year?.takeIf { it.isNotEmpty() }, p?.tracks?.size?.let { "$it song" + if (it == 1) "" else "s" }).joinToString(" · "),
                      onArtist = if (a != null && a.artistId > 0) ({ nav.open(LibPage.OnlineArtist(a.artistId, a.artist)) })
                                 else if (who.isNotBlank()) ({ nav.open(LibPage.OnlineArtist(0, who.substringBefore(",").trim())) }) else null,
                      top = top, colors = colors) { m ->
                if (a != null && a.art.isNotEmpty()) Art(a.art, a.art, 640, a.title, m, radius = 12.dp)
            }
            if (p != null && p.tracks.isNotEmpty())
                PlayShuffle({ nav.playSpotify(p.tracks, 0) }, { nav.playSpotify(p.tracks.shuffled(), 0) }, Modifier.padding(bottom = 6.dp), colors) {
                    DownloadButton(queue, nav, remember(p) { p.tracks.map { it.named() } }, page.title, small = true, tint = colors?.accent)
                }
    }) {
        when {
            p == null -> item { Note(if (Offline.now) Offline.say("This album shows") else if (late) "Couldn't find this album online. Try again in a moment." else "Loading…") }
            else -> {
                val heads = discHeads(p.tracks.map { it.disc })
                for ((i, t) in p.tracks.withIndex()) {
                    heads[i]?.let { d -> item(key = "disc$d") { DiscHead(d) } }
                    item(key = "t$i${t.title}") {
                        Box(Modifier.padding(horizontal = 14.dp)) {
                            SpRow(t, kinds, lead = "${if (t.no > 0) t.no else i + 1}") { nav.playSpotify(p.tracks, i) }
                        }
                    }
                }
            }
        }
        if (p != null && p.label.isNotEmpty()) item {
            Text(p.label, color = Mild.t(0.45f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                 modifier = Modifier.padding(horizontal = 26.dp, vertical = 14.dp))
        }
    }
    }
}

/**
 * The songs someone wrote, from a song's credits: the most recorded first,
 * each played by name as its likeliest performer (MusicBrainz lists a work's
 * writers, not who sings it).
 */
@Composable
private fun PersonPage(page: LibPage.Person, kinds: Kinds, nav: Nav, bottom: Dp) {
    val got by produceState<lyrics.sources.Songwriter?>(null, page) {
        value = withContext(Dispatchers.IO) { Writers.of(page.name, page.mbid) }
    }
    val late = slow(got, page)
    val songs = remember(got) { got?.songs.orEmpty().map { SpTrack("", it.title, it.by, "", "", 0.0) } }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
        item {
            PageHead("", got?.name ?: page.name, if (got != null) "Songwriter · ${songs.size} songs" else "Songwriter", round = true)
            if (songs.isNotEmpty()) Row(Modifier.padding(start = 6.dp, top = 6.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Play", primary = true, icon = Icons.playFill) { nav.playSpotify(songs, 0) }
                SmallButton("Shuffle", icon = Icons.shuffle) { nav.playSpotify(songs.shuffled(), 0) }
            }
        }
        val p = got
        when {
            p == null -> item { Note(if (late) "MusicBrainz doesn't know ${page.name}, or didn't answer." else "Asking MusicBrainz…") }
            p.songs.isEmpty() -> item { Note("No songs written by ${p.name} are listed.") }
            else -> itemsIndexed(p.songs, key = { i, w -> "w$i${w.title}" }) { i, w ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { nav.playSpotify(songs, i) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Art(null, null, 96, w.title, Modifier.size(44.dp), radius = 6.dp)
                    TwoLines(w.title, if (w.with.isEmpty()) "Written alone" else "With " + w.with.take(3).joinToString(", "),
                             Modifier.weight(1f).padding(start = 12.dp))
                }
            }
        }
        item {
            Text("From MusicBrainz", color = Mild.t(0.45f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                 modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp))
        }
    }
}
