package lyrics.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.player.Track

/** Where the shell is: which tab, and what is open inside it. */
enum class Tab(val label: String) { HOME("Home"), SEARCH("Search"), LIBRARY("Library"), SETTINGS("Settings") }

/** A page inside the Library tab. */
sealed interface LibPage {
    data class Album(val id: Long) : LibPage
    data class Artist(val name: String) : LibPage
    /** Every song on this phone by an artist, from their page's "See all". */
    data class ArtistSongs(val name: String) : LibPage
    data class Shelf(val title: String, val kind: String, val ids: List<Long>) : LibPage
    /** An album ([title], [by] its artist) as far as it is on this phone; with no title, an artist's songs here. */
    data class Here(val title: String, val by: String) : LibPage
    /** A playlist of the reader's own, by its id. */
    data class Mine(val id: String) : LibPage
    /** A playlist that fills itself from rules, by its id. */
    data class Smart(val id: String) : LibPage
    data object Liked : LibPage
    data object Stats : LibPage
    data object Radio : LibPage
    /** Songs that are on this phone more than once. */
    data object Tidy : LibPage
    /** A Spotify playlist, album, or the reader's Liked Songs there. */
    data class Spotify(val uri: String, val title: String, val sub: String = "") : LibPage
    /** An artist from the online catalogue (Deezer); [id] 0 is looked up by [name]. */
    data class OnlineArtist(val id: Long, val name: String) : LibPage
    /** An album from the online catalogue (Deezer); [id] 0 is looked up by [title] and [artist]. */
    data class OnlineAlbum(val id: Long, val title: String, val artist: String = "") : LibPage
    /** The songs someone wrote, from a song's credits. */
    data class Person(val name: String, val mbid: String = "") : LibPage
}

/** The shell's navigation, shared so Home and Search can open a page in the Library. */
class Nav {
    var tab by mutableStateOf(Tab.HOME)
    val lib = mutableStateListOf<LibPage>()
    /** Inside Settings: null, "sources" or "all". */
    var settingsPage by mutableStateOf<String?>(null)
    var libTab by mutableStateOf("Songs")
    /** Which songs On this phone lists. */
    var hereKind by mutableStateOf("All")
    /** Each Library tab's sort, by tab name, for as long as the app is open. */
    val libSort = mutableStateMapOf<String, String>()
    /** Plays a Spotify song, wherever it can be played; set by the screen that knows the players. */
    var playSpotify: (List<SpTrack>, Int) -> Unit = { _, _ -> }

    fun open(page: LibPage) { tab = Tab.LIBRARY; lib.add(page) }

    /** The song playing, for a page's way back to its words; "" when nothing is. */
    var nowTitle by mutableStateOf("")
    /** Opens Now Playing on the words; set by the shell. */
    var openLyrics: () -> Unit = {}

    /** One step back; false when there is nowhere left to go but out. */
    fun back(): Boolean = when {
        tab == Tab.LIBRARY && lib.isNotEmpty() -> { lib.removeAt(lib.size - 1); true }
        tab == Tab.SETTINGS && settingsPage != null -> { settingsPage = null; true }
        tab != Tab.HOME -> { tab = Tab.HOME; true }
        else -> false
    }
}

/**
 * Where the rows' lyric badges are worked out: two at a time. Each reads and
 * parses a saved lyric file, and a fling through the library started one for
 * every row at once.
 */
val KindLane = Dispatchers.IO.limitedParallelism(2)

/** How a song that will not play offline is drawn. */
const val AWAY = 0.35f

/** What a library row says about its words, read off the main thread. */
@Composable
fun kindOf(kinds: Kinds, t: Track): String {
    // Set afresh for each track: a produceState re-keyed to another song
    // keeps the last one's value until told otherwise.
    val q by produceState(kinds.peek(t), t.id) {
        value = kinds.peek(t) ?: if (t.id >= 0) withContext(KindLane) { kinds.of(t) } else null
    }
    return Kinds.label(q)
}

/**
 * One song in a list: cover, title, artist, and a tag. A long press gives
 * the rest -- play next, the album, a radio from here, a heart.
 */
@OptIn(ExperimentalFoundationApi::class)
@UnstableApi
@Composable
fun SongRow(queue: Queue, t: Track, kinds: Kinds?, likes: Likes?, onPlay: () -> Unit,
            sub: String = t.artist, tag: String? = null, lead: String? = null,
            dark: Boolean = false, nav: Nav? = null, streamRadio: (() -> Unit)? = null) {
    val ink = if (dark) Mild.INK else Mild.t
    val nowId = queue.playing?.id
    val label = tag ?: kinds?.let { kindOf(it, t) }.orEmpty()
    val away = remember(t, Offline.now, Offline.kept, queue.tracks.size) { Offline.away(t) }
    val tv = tvRow()
    Box(Modifier.alpha(if (away) AWAY else 1f)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .tvRow(tv) { SongMenu.open = t.ref(queue.artOf(t)) }
            .combinedClickable(onClick = onPlay, onLongClick = { SongMenu.open = t.ref(queue.artOf(t)) },
                               onLongClickLabel = "More for ${t.title}")
            .padding(start = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (lead != null) Text(lead, color = ink.copy(alpha = 0.55f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                                   modifier = Modifier.width(30.dp))
            Art(t.uri, queue.artOf(t), 96, t.album, Modifier.size(44.dp), radius = 6.dp)
            TwoLines(t.title, sub, Modifier.weight(1f).padding(start = 12.dp),
                     titleColor = if (nowId == t.id) Mild.PINK else ink, subColor = ink.copy(alpha = 0.55f))
            if (label.isNotEmpty()) Badge(label, dark, Modifier.padding(start = 8.dp))
            MoreButton(ink, t.title, tv) { SongMenu.open = t.ref(queue.artOf(t)) }
        }
        // The song's actions: the long press, or this. (The desktop's
        // right-click menu.)
    }
}

/** A row that is not a song: an artist, an album, a playlist. */
@UnstableApi
@Composable
fun PlaceRow(title: String, sub: String, art: Track?, queue: Queue?, round: Boolean = false,
             heart: Boolean = false, tile: Color? = null, artUrl: String = "", onLong: (() -> Unit)? = null, onOpen: () -> Unit) {
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
        .then(if (onLong != null) Modifier.tvHeld(onLong).combinedClickable(onClick = onOpen, onLongClick = onLong) else Modifier.clickable(onClick = onOpen))
        .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        when {
            heart -> Box(Modifier.size(44.dp).clip(RoundedCornerShape(6.dp))
                .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(106, 74, 176), Color(150, 170, 220)))),
                contentAlignment = Alignment.Center) { Glyph(Icons.heartFilled, 18.dp, Mild.INK) }
            tile != null -> Box(Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)).background(tile))
            artUrl.isNotEmpty() -> Art(artUrl, artUrl, 96, title, Modifier.size(44.dp), radius = 6.dp,
                                       initial = if (round) title else "", round = round)
            else -> Art(art?.uri.takeIf { !round }, art?.let { queue?.artOf(it) }.takeIf { !round }, 96,
                        art?.album ?: title, Modifier.size(44.dp), radius = 6.dp,
                        initial = if (round) title else "", round = round)
        }
        TwoLines(title, sub, Modifier.weight(1f).padding(start = 12.dp))
    }
}

/** A square tile with the name under it, for the grids on Home and in Albums. */
@UnstableApi
@Composable
fun Tile(queue: Queue, t: Track?, album: String, title: String, sub: String, why: String = "",
         titleSize: androidx.compose.ui.unit.TextUnit = 15.5.sp, badge: String = "", artUrl: String = "",
         modifier: Modifier, onClick: () -> Unit) {
    // Room under the last line: the rounded clip otherwise cut into the
    // reason line's descenders ("Same artist", "… · not played yet").
    Column(modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(bottom = 6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            if (t == null && artUrl.isNotEmpty()) Art(artUrl, artUrl, 320, album, Modifier.fillMaxSize(), radius = 8.dp)
            else Art(t?.uri, t?.let { queue.artOf(it) }, 320, album,
                Modifier.fillMaxSize(), radius = 8.dp)
            if (badge.isNotEmpty()) Row(Modifier.padding(8.dp).heightIn(min = 20.dp).clip(RoundedCornerShape(6.dp))
                .background(Color(16, 16, 21).copy(alpha = 0.75f)).padding(start = 6.dp, end = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(Icons.micSmall, 12.dp, Mild.INK)
                Text(badge, color = Mild.INK, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 3.dp))
            }
        }
        Text(title, color = Mild.t, fontSize = titleSize, fontWeight = FontWeight.Bold, maxLines = 1,
             overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(sub, color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1,
             overflow = TextOverflow.Ellipsis)
        // Not trimmed at the top: under a line height tighter than the font's
        // own, the first line's capitals lost their tops.
        // The font's own line height: a fixed 16 sp was shorter than some
        // typefaces' glyphs, and the clip above cut what stuck out.
        if (why.isNotEmpty()) Text(why, color = Mild.t(0.5f), fontSize = 12.sp, fontWeight = FontWeight.Medium,
             modifier = Modifier.padding(top = 4.dp))
    }
}

/** A card the design does not have, for the few things a phone must ask first. */
@Composable
fun AskCard(title: String, sub: String, button: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mild.t(0.06f))
        .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp)
        }
        SmallButton(button, primary = true, onClick = onClick)
    }
}

internal fun mmss(sec: Double): String {
    val s = sec.coerceAtLeast(0.0).toInt()
    return "%d:%02d".format(s / 60, s % 60)
}

/** A Spotify song in a list: its cover from Spotify, and what this phone holds for its words. */
@Composable
@OptIn(ExperimentalFoundationApi::class, UnstableApi::class)
fun SpRow(t: SpTrack, kinds: Kinds?, lead: String? = null, onPlay: () -> Unit) {
    val away = remember(t, Offline.now, Offline.kept, Offline.spotifyPlays) {
        !(Offline.spotifyPlays && t.uri.startsWith("spotify:")) && Offline.away(Offline.named(t.title, t.artist, t.length))
    }
    val kind = kinds?.let {
        val q by produceState<String?>(null, t.uri) { value = withContext(KindLane) { it.ofNames(t.title, t.artist, t.uri.substringAfterLast(':')) } }
        // Only what IS here: "No lyrics" on a chart song would claim the sources have none.
        if (q == "syllable" || q == "line") Kinds.label(q) else ""
    }.orEmpty()
    val tv = tvRow()
    Row(Modifier.fillMaxWidth().alpha(if (away) AWAY else 1f).clip(RoundedCornerShape(8.dp))
        .tvRow(tv) { SongMenu.open = t.ref() }
        .combinedClickable(onClick = onPlay, onLongClick = { SongMenu.open = t.ref() }, onLongClickLabel = "More for ${t.title}")
        .padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (lead != null) Text(lead, color = Mild.t(0.55f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                               modifier = Modifier.width(30.dp))
        Art(t.art.ifEmpty { null }, t.art.ifEmpty { null }, 96, t.album, Modifier.size(44.dp), radius = 6.dp)
        TwoLines(t.title, t.artist, Modifier.weight(1f).padding(start = 12.dp))
        if (kind.isNotEmpty()) Badge(kind, modifier = Modifier.padding(start = 8.dp))
        MoreButton(Mild.t, t.title, tv) { SongMenu.open = t.ref() }
    }
}

/** The ⋯ at a song row's end: the song's actions. */
@Composable
fun MoreButton(ink: Color, title: String, tv: TvRow? = null, onClick: () -> Unit) =
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).tvMore(tv).clickable(onClick = onClick)
        .semantics { contentDescription = "More for $title" }, contentAlignment = Alignment.Center) {
        Glyph(Icons.more, 18.dp, ink.copy(alpha = 0.55f))
    }
