package lyrics.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import lyrics.player.Track
import lyrics.viewer.LocalInkLight
import lyrics.viewer.Settings

/** The Now Playing sheet's state, held by the screen so keys and sheets can move it too. */
class NpState {
    var open by mutableStateOf(false)
    var mode by mutableStateOf(NpMode.COVER)
    fun show(m: NpMode) { mode = m; open = true }
    /** Bumped to open the song page under the cover, scrolled to it. */
    var songFocus by mutableIntStateOf(0)
    fun showSong() { mode = NpMode.COVER; open = true; songFocus++ }
}

/**
 * The app around the words: four tabs, the mini player over the bar, and Now
 * Playing as a sheet that rises over all of it.
 */
@UnstableApi
@Composable
fun Shell(
    nav: Nav,
    np: NpState,
    set: Settings,
    queue: Queue,
    kinds: Kinds,
    likes: Likes,
    offsets: Offsets,
    now: NowInfo,
    act: NowActions,
    full: Boolean,
    canRead: Boolean,
    canFollow: Boolean,
    onAllowLibrary: () -> Unit,
    onAllowFollow: () -> Unit,
    background: @Composable () -> Unit,
    lyrics: @Composable (Modifier) -> Unit,
    motion: (@Composable (Modifier) -> Unit)?,
    reviewCount: Int,
    onReview: () -> Unit,
    page: SongPage,
    onSourcesChanged: () -> Unit,
    onSetup: () -> Unit,
) {
    BackHandler(enabled = np.open) { if (full) act.full(false) else np.open = false }
    val canBack = (nav.tab == Tab.LIBRARY && nav.lib.isNotEmpty()) ||
        (nav.tab == Tab.SETTINGS && nav.settingsPage != null) || nav.tab != Tab.HOME
    BackHandler(enabled = !np.open && canBack) { nav.back() }
    nav.nowTitle = if (now.has) now.title else ""
    nav.openLyrics = { np.show(NpMode.LYRICS) }

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom: Dp = 64.dp + navInset + (if (now.has) 70.dp else 0.dp) + 16.dp
    val washOn = set.bg != "solid"
    @Suppress("UNUSED_EXPRESSION") set.changed

    // Behind a sheet that covers it whole, the app is taken out of the frame
    // loop: everything under Now Playing was being rebuilt and redrawn with
    // the song's clock, every frame, to be painted over. Its remembered state
    // (scroll positions, the search box) is kept and comes back with it.
    val sheet = remember { MutableTransitionState(false) }
    sheet.targetState = np.open
    val covered = sheet.currentState && sheet.targetState && sheet.isIdle
    val keep = rememberSaveableStateHolder()

    // What scrolls under the tab bar and the mini player is blurred there, not
    // just dimmed: the bar's own colour alone let a heading read through it.
    val haze = remember { dev.chrisbanes.haze.HazeState() }
    Box(Modifier.fillMaxSize().then(if (covered) Modifier else Modifier.ground(now.palette, washOn))) {
        if (!covered) keep.SaveableStateProvider("tabs") {
        Box(Modifier.fillMaxSize().haze(haze).windowInsetsPadding(WindowInsets.statusBars)) {
            when (nav.tab) {
                Tab.HOME -> HomeTab(queue, kinds, nav, now.title.takeIf { now.has }.orEmpty(), now.artist.takeIf { now.has }.orEmpty(), canRead, canFollow,
                                    onAllowLibrary, onAllowFollow, bottom)
                Tab.SEARCH -> SearchTab(queue, kinds, likes, nav, onLyricHit = { t -> queue.play(t); np.show(NpMode.LYRICS) }, bottom)
                Tab.LIBRARY -> LibraryTab(queue, kinds, likes, nav, canRead, onAllowLibrary, bottom)
                Tab.SETTINGS -> SettingsTab(set, nav, queue, offsets, kinds, onStyle = act.style,
                                            onSourcesChanged = onSourcesChanged, onSetup = onSetup, bottom = bottom)
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            if (now.has) MiniPlayer(now, act, haze, onLyrics = { np.show(NpMode.LYRICS) }, onSong = { np.showSong() },
                                    onArtist = { openArtist(nav, queue, now.artist) },
                                    onAlbum = { openAlbum(nav, queue, now.album.ifBlank { now.title }, now.artist) })
            BottomBar(nav, haze)
        }
        }

        AnimatedVisibility(sheet, enter = slideInVertically(tween(400)) { it }, exit = slideOutVertically(tween(320)) { it }) {
            CompositionLocalProvider(LocalInkLight provides false) {
                NowSheet(now, act, np.mode, onMode = { np.mode = it }, full = full, onClose = { act.full(false); np.open = false },
                         onStyle = act.style,
                         queue = queue, set = set, background = background, lyrics = lyrics, motion = motion,
                         reviewCount = reviewCount, onReview = onReview, page = page, songFocus = np.songFocus, onSongFocused = { np.songFocus = 0 })
            }
        }
        SongMenuHost(queue, nav, likes, set.playIn, if (now.has) now.title else "", if (now.has) now.artist else "") {
            np.show(NpMode.LYRICS)
        }
        // Over everything, above the bar and mini player -- or above Now
        // Playing's transport when that is up.
        UndoHost(if (np.open) navInset + 120.dp else bottom - 8.dp, Modifier.align(Alignment.BottomCenter))
        UpdateHost(set)
        PillHost(Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars))
    }
}

/**
 * The desktop's now-playing card, as a bar over the tabs. Each part goes
 * somewhere of its own: the cover to the album, the title to the song's page,
 * the artist to theirs -- and anywhere else straight to the words.
 */
@Composable
private fun MiniPlayer(now: NowInfo, act: NowActions, haze: dev.chrisbanes.haze.HazeState, onLyrics: () -> Unit, onSong: () -> Unit,
                       onArtist: () -> Unit, onAlbum: () -> Unit) {
    val h = hueOf(now.palette)
    val quiet = remember { MutableInteractionSource() }
    Box(Modifier.padding(horizontal = 10.dp).padding(bottom = 8.dp).fillMaxWidth().height(60.dp)
        .shadow(12.dp, RoundedCornerShape(10.dp), ambientColor = Color.Black, spotColor = Color.Black)
        .clip(RoundedCornerShape(10.dp))
        .hazeChild(haze, style = dev.chrisbanes.haze.HazeStyle(backgroundColor = Mild.card.copy(alpha = 1f),
            tint = dev.chrisbanes.haze.HazeTint(Mild.card.copy(alpha = 0.78f)), blurRadius = 24.dp, noiseFactor = 0f))
        .border(1.dp, Mild.t(0.10f), RoundedCornerShape(10.dp))
        .clickable(onClick = onLyrics).semantics { contentDescription = "Now playing: ${now.title} by ${now.artist}. Open the lyrics." }) {
        Row(Modifier.fillMaxSize().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BitmapArt(now.cover, now.album, Modifier.size(58.dp).clickable(onClick = onAlbum)
                .semantics { contentDescription = "Open the album ${now.album.ifBlank { now.title }}" }, radius = 0.dp, hue = h)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                // Only as wide as the words: the rest of the row is the bar's,
                // and opens the lyrics.
                Text(now.title, color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                     overflow = TextOverflow.Ellipsis,
                     modifier = Modifier.clickable(quiet, indication = null, onClick = onSong)
                         .semantics { contentDescription = "Open the song page for ${now.title}" })
                Text(now.artist, color = Mild.t(0.62f), fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                     overflow = TextOverflow.Ellipsis,
                     modifier = Modifier.clickable(quiet, indication = null, onClick = onArtist)
                         .semantics { contentDescription = "Open the artist ${now.artist}" })
            }
            RoundIcon(if (now.playing) Icons.pauseFill else Icons.playFill, if (now.playing) "Pause" else "Play",
                      size = 44.dp, glyph = 24.dp, onClick = act.toggle)
            RoundIcon(Icons.forward, "Next", size = 44.dp, glyph = 26.dp, onClick = act.next)
        }
        // A quarter-second step: the line under the mini player redraws four
        // times a second, not every frame.
        val quarter by remember(now.clock) { derivedStateOf { Math.floor(now.clock() * 4) / 4 } }
        val frac = if (now.length > 0) (quarter / now.length).toFloat() else 0f
        Hairline(frac, Modifier.align(Alignment.BottomStart).padding(start = 58.dp), track = Mild.t(0.10f), fill = Mild.t)
    }
}

/** An artist's page by name: the online one, which also lists their songs on this phone. */
fun openArtist(nav: Nav, queue: Queue, artist: String) {
    val lead = artist.split(Regex("\\s*(?:,|&| feat\\.? | ft\\.? | x )\\s*")).first().trim().ifEmpty { artist }
    if (lead.isBlank()) return
    nav.open(LibPage.OnlineArtist(0, lead))
}

/** An album's page by name: the phone's own copy where it has one, else the catalogue's. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun openAlbum(nav: Nav, queue: Queue, album: String, artist: String) {
    if (album.isBlank()) return
    val a = album.trim().lowercase()
    val lead = artist.substringBefore(",").trim().lowercase()
    val local = queue.tracks.firstOrNull { it.album.trim().lowercase() == a &&
        (lead.isEmpty() || it.artist.lowercase().contains(lead)) }
    nav.open(if (local != null) LibPage.Album(local.albumId) else LibPage.OnlineAlbum(0, album, artist))
}

@Composable
private fun BottomBar(nav: Nav, haze: dev.chrisbanes.haze.HazeState) {
    val tint = Mild.bar.copy(alpha = 0.72f)
    Column(Modifier.fillMaxWidth().hazeChild(haze, style = dev.chrisbanes.haze.HazeStyle(
        backgroundColor = Mild.bar.copy(alpha = 1f), tint = dev.chrisbanes.haze.HazeTint(tint), blurRadius = 24.dp, noiseFactor = 0f))) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Mild.t(0.08f)))
        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).height(64.dp).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (tab in Tab.entries) {
                val on = nav.tab == tab
                val color = if (on) Mild.t else Mild.t(0.62f)
                Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(9.dp))
                    .clickable {
                        if (nav.tab == tab) { if (tab == Tab.LIBRARY) nav.lib.clear(); if (tab == Tab.SETTINGS) nav.settingsPage = null }
                        nav.tab = tab
                    }
                    .semantics { role = Role.Tab; selected = on; contentDescription = tab.label },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Box(Modifier.size(56.dp, 30.dp).clip(RoundedCornerShape(15.dp)).background(if (on) Mild.t(0.13f) else Color.Transparent),
                        contentAlignment = Alignment.Center) {
                        Glyph(when (tab) { Tab.HOME -> Icons.home; Tab.SEARCH -> Icons.search; Tab.LIBRARY -> Icons.library; Tab.SETTINGS -> Icons.settings },
                              20.dp, color)
                    }
                    Text(tab.label, color = color, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
    }
}
