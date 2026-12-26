package lyrics.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
    hud: @Composable (Modifier) -> Unit = {},
    motion: (@Composable (Modifier) -> Unit)?,
    coverViz: (@Composable (Modifier) -> Unit)? = null,
    reviewCount: Int,
    onReview: () -> Unit,
    page: SongPage,
    onSourcesChanged: () -> Unit,
    onSetup: () -> Unit,
    onWords: (Boolean) -> Unit = {},
) {
    BackHandler(enabled = np.open) { if (full) act.full(false) else np.open = false }
    val canBack = (nav.tab == Tab.LIBRARY && nav.lib.isNotEmpty()) ||
        (nav.tab == Tab.SETTINGS && nav.settingsPage != null) || nav.tab != Tab.HOME
    BackHandler(enabled = !np.open && canBack) { nav.back() }
    nav.nowTitle = if (now.has) now.title else ""
    nav.openLyrics = { np.show(NpMode.LYRICS) }

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // On its side the tabs stand beside the page, and only the mini player, a size down, is under it.
    val tv = isTv()
    val side = !tv && sideways()
    // A TV's rail folds to its icons. The song is at its foot, or over the page while it is folded:
    // under the page a remote would have to go through all of it to get there.
    var railOpen by rememberSaveable { mutableStateOf(true) }
    val railWidth by animateDpAsState(if (railOpen) 184.dp else 68.dp, label = "rail")
    val miniGap = if (side) maxOf(navInset, 8.dp) else 8.dp
    val bottom: Dp = if (tv) navInset + 20.dp
                     else if (side) miniGap + (if (now.has) 52.dp else 0.dp) + 12.dp
                     else 64.dp + navInset + (if (now.has) 70.dp else 0.dp) + 16.dp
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
        val mini: @Composable (Boolean) -> Unit = { inRail ->
            MiniPlayer(now, act, haze, if (side) 52.dp else 60.dp, miniGap, onLyrics = { np.show(NpMode.LYRICS) }, onSong = { np.showSong() },
                       onArtist = { openArtist(nav, queue, now.artist) },
                       onAlbum = { openAlbum(nav, queue, now.album.ifBlank { now.title }, now.artist) }, inRail = inRail)
        }
        // OK and Back can take away the very thing the remote is on (a page opened, a row removed), and
        // Android then puts it at the top of the rail: it is kept in the page. An arrow leaves the page by itself.
        val pageFocus = remember { FocusRequester() }
        var inPage by remember { mutableStateOf(false) }
        var lost by remember { mutableIntStateOf(0) }
        val lastKey = remember { arrayOf(Key.Unknown) }
        LaunchedEffect(lost, Undo.now == null) {
            if (lost == 0 || Undo.now != null) return@LaunchedEffect
            repeat(2) { withFrameNanos { } }
            if (!inPage && !np.open) runCatching { pageFocus.requestFocus() }
            lost = 0
        }
        val left: (Boolean) -> Unit = { has ->
            if (inPage && !has && lastKey[0] !in ARROWS) lost++
            inPage = has
        }
        Row(Modifier.fillMaxSize().then(if (tv) Modifier.onPreviewKeyEvent { lastKey[0] = it.key; false } else Modifier)) {
        if (side) SideBar(nav)
        if (tv) TvRail(nav, railOpen, railWidth, { railOpen = !railOpen }) {
            if (now.has) mini(true)
        }
        // Clear of the cutout and a side navigation bar; the rail keeps its own side clear.
        Box(Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(
                edges.only(if (side || tv) WindowInsetsSides.End else WindowInsetsSides.Horizontal))) {
        // The keyboard takes over half the height of a phone on its side: the page ends where it starts.
        val over = tv && !railOpen && now.has
        Box(Modifier.fillMaxSize().haze(haze).windowInsetsPadding(WindowInsets.statusBars)
            .then(if (side) Modifier.imePadding() else Modifier)
            .then(if (tv) Modifier.padding(top = if (over) 76.dp else 0.dp).onFocusChanged { left(it.hasFocus) }.focusRequester(pageFocus).focusGroup() else Modifier)) {
            when (nav.tab) {
                Tab.HOME -> HomeTab(queue, kinds, likes, nav, now.title.takeIf { now.has }.orEmpty(), now.artist.takeIf { now.has }.orEmpty(), canRead, canFollow,
                                    onAllowLibrary, onAllowFollow, bottom)
                Tab.SEARCH -> SearchTab(queue, kinds, likes, nav, onLyricHit = { t -> queue.play(t); np.show(NpMode.LYRICS) }, bottom)
                Tab.LIBRARY -> LibraryTab(queue, kinds, likes, nav, canRead, onAllowLibrary, bottom)
                Tab.SETTINGS -> SettingsTab(set, nav, queue, offsets, kinds, onStyle = act.style,
                                            onSourcesChanged = onSourcesChanged, onSetup = onSetup, bottom = bottom)
            }
        }
        if (over) Box(Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars).padding(top = 8.dp)) { mini(false) }
        if (!tv) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            if (now.has) mini(false)
            if (!side) BottomBar(nav, haze)
        }
        }
        }
        }

        AnimatedVisibility(sheet, enter = slideInVertically(tween(400)) { it }, exit = slideOutVertically(tween(320)) { it }) {
            CompositionLocalProvider(LocalInkLight provides false) {
                NowSheet(now, act, np.mode, onMode = { np.mode = it }, full = full, onClose = { act.full(false); np.open = false },
                         onStyle = act.style,
                         queue = queue, set = set, background = background, lyrics = lyrics, hud = hud, motion = motion, coverViz = coverViz,
                         reviewCount = reviewCount, onReview = onReview, page = page, songFocus = np.songFocus, onSongFocused = { np.songFocus = 0 }, onWords = onWords)
            }
        }
        SongMenuHost(queue, kinds, nav, likes, set.playIn, if (now.has) now.title else "", if (now.has) now.artist else "") {
            np.show(NpMode.LYRICS)
        }
        // Beside a TV's rail, not over it.
        val clear = if (tv && !np.open) Modifier.padding(start = railWidth) else Modifier
        // Over everything, above the bar and mini player -- or above Now
        // Playing's transport when that is up.
        UndoHost(if (np.open) navInset + (if (side || tv) 16.dp else 120.dp) else bottom - 8.dp, Modifier.align(Alignment.BottomCenter).then(clear))
        SuggestHost(ListenAlong.get(androidx.compose.ui.platform.LocalContext.current),
                    if (np.open) navInset + (if (side || tv) 16.dp else 120.dp) else bottom - 8.dp, Modifier.align(Alignment.BottomCenter).then(clear))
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
private fun MiniPlayer(now: NowInfo, act: NowActions, haze: dev.chrisbanes.haze.HazeState, tall: Dp, gap: Dp,
                       onLyrics: () -> Unit, onSong: () -> Unit, onArtist: () -> Unit, onAlbum: () -> Unit, inRail: Boolean = false) {
    val h = hueOf(now.palette)
    val quiet = remember { MutableInteractionSource() }
    val tv = isTv()
    // The names show no press of their own; a remote's ring they do.
    val named: Modifier.(() -> Unit) -> Modifier = { go -> if (tv) clickable(onClick = go) else clickable(quiet, indication = null, onClick = go) }
    // A quarter-second step: the line under the mini player redraws four
    // times a second, not every frame.
    val quarter by remember(now.clock) { derivedStateOf { Math.floor(now.clock() * 4) / 4 } }
    val frac = if (now.length > 0) (quarter / now.length).toFloat() else 0f
    // At the foot of a TV's rail, too narrow for the row: the cover and names over the buttons.
    if (inRail) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Mild.t(0.07f))
            .border(1.dp, Mild.t(0.10f), RoundedCornerShape(10.dp)).clickable(onClick = onLyrics)
            .semantics { contentDescription = "Now playing: ${now.title} by ${now.artist}. Open the lyrics." }) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BitmapArt(now.cover, now.album, Modifier.size(40.dp).clickable(onClick = onAlbum)
                    .semantics { contentDescription = "Open the album ${now.album.ifBlank { now.title }}" }, radius = 6.dp, hue = h)
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(now.title, color = Mild.t, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                         modifier = Modifier.named(onSong).semantics { contentDescription = "Open the song page for ${now.title}" })
                    Text(now.artist, color = Mild.t(0.62f), fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                         modifier = Modifier.named(onArtist).semantics { contentDescription = "Open the artist ${now.artist}" })
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                RoundIcon(if (now.playing) Icons.pauseFill else Icons.playFill, if (now.playing) "Pause" else "Play",
                          size = 36.dp, glyph = 20.dp, onClick = act.toggle)
                RoundIcon(Icons.forward, "Next", size = 36.dp, glyph = 20.dp, onClick = act.next)
            }
            Hairline(frac, Modifier.fillMaxWidth(), track = Mild.t(0.10f), fill = Mild.t)
        }
        return
    }
    Box(Modifier.padding(horizontal = 10.dp).padding(bottom = gap).fillMaxWidth().height(tall)
        .shadow(12.dp, RoundedCornerShape(10.dp), ambientColor = Color.Black, spotColor = Color.Black)
        .clip(RoundedCornerShape(10.dp))
        .hazeChild(haze, style = dev.chrisbanes.haze.HazeStyle(backgroundColor = Mild.card.copy(alpha = 1f),
            tint = dev.chrisbanes.haze.HazeTint(Mild.card.copy(alpha = 0.78f)), blurRadius = 24.dp, noiseFactor = 0f))
        .border(1.dp, Mild.t(0.10f), RoundedCornerShape(10.dp))
        .clickable(onClick = onLyrics).semantics { contentDescription = "Now playing: ${now.title} by ${now.artist}. Open the lyrics." }) {
        Row(Modifier.fillMaxSize().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BitmapArt(now.cover, now.album, Modifier.size(tall - 2.dp).clickable(onClick = onAlbum)
                .semantics { contentDescription = "Open the album ${now.album.ifBlank { now.title }}" }, radius = 0.dp, hue = h)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                // Only as wide as the words: the rest of the row is the bar's,
                // and opens the lyrics.
                Text(now.title, color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                     overflow = TextOverflow.Ellipsis,
                     modifier = Modifier.named(onSong)
                         .semantics { contentDescription = "Open the song page for ${now.title}" })
                Text(now.artist, color = Mild.t(0.62f), fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                     overflow = TextOverflow.Ellipsis,
                     modifier = Modifier.named(onArtist)
                         .semantics { contentDescription = "Open the artist ${now.artist}" })
            }
            RoundIcon(if (now.playing) Icons.pauseFill else Icons.playFill, if (now.playing) "Pause" else "Play",
                      size = 44.dp, glyph = 24.dp, onClick = act.toggle)
            RoundIcon(Icons.forward, "Next", size = 44.dp, glyph = 26.dp, onClick = act.next)
        }
        Hairline(frac, Modifier.align(Alignment.BottomStart).padding(start = tall - 2.dp), track = Mild.t(0.10f), fill = Mild.t)
    }
}

/** An artist's page by name: the online one, which also lists their songs on this phone. */
fun openArtist(nav: Nav, queue: Queue, artist: String) {
    if (artist.isBlank()) return
    val lead = lyrics.player.artistNames(artist).first()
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
            for (tab in Tab.entries) TabKey(nav, tab, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** The tab bar of a phone on its side: the same four down the left edge, out of the page's way. */
@Composable
private fun SideBar(nav: Nav) {
    Row(Modifier.fillMaxHeight().background(Mild.bar.copy(alpha = 0.72f))) {
        Column(Modifier.windowInsetsPadding(edges.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
            .width(76.dp).fillMaxHeight().padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
            for (tab in Tab.entries) TabKey(nav, tab, Modifier.fillMaxWidth().height(64.dp))
        }
        Box(Modifier.fillMaxHeight().width(1.dp).background(Mild.t(0.08f)))
    }
}

/** What moves a remote from one thing to the next. */
private val ARROWS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** A TV's tabs, down the side with their names, or folded to their glyphs; [foot] is the song, while they stand open. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun TvRail(nav: Nav, open: Boolean, width: Dp, onFold: () -> Unit, foot: @Composable () -> Unit) {
    // On a TV the remote starts here, on the page that is open.
    val here = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { here.requestFocus() } }
    @Composable
    fun Stop(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, m: Modifier, onClick: () -> Unit) =
        Row(m.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(9.dp)).background(if (on) Mild.t(0.13f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, 20.dp, if (on) Mild.t else Mild.t(0.62f))
            if (open) Text(label, color = if (on) Mild.t else Mild.t(0.62f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                           softWrap = false, modifier = Modifier.padding(start = 12.dp))
        }
    Row(Modifier.fillMaxHeight().background(Mild.bar.copy(alpha = 0.72f))
        // From the page it is entered at the tab that is open, whatever row it was left from.
        .focusProperties { enter = { if (it == FocusDirection.Left) here else FocusRequester.Default } }.focusGroup()) {
        Column(Modifier.windowInsetsPadding(edges.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
            .width(width).fillMaxHeight().padding(horizontal = 10.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Stop(if (open) Icons.chevronLeft else Icons.chevronRight, "Fold", false,
                 Modifier.semantics { contentDescription = if (open) "Fold the menu" else "Open the menu" }, onFold)
            for (tab in Tab.entries) Stop(iconOf(tab), tab.label, nav.tab == tab,
                (if (nav.tab == tab) Modifier.focusRequester(here) else Modifier)
                    .semantics { role = Role.Tab; selected = nav.tab == tab; contentDescription = tab.label }) { go(nav, tab) }
            Spacer(Modifier.weight(1f))
            if (open) foot()
        }
        Box(Modifier.fillMaxHeight().width(1.dp).background(Mild.t(0.08f)))
    }
}

private fun iconOf(tab: Tab) = when (tab) { Tab.HOME -> Icons.home; Tab.SEARCH -> Icons.search; Tab.LIBRARY -> Icons.library; Tab.SETTINGS -> Icons.settings }

/** To a tab, or back to its first page when it is the one open. */
private fun go(nav: Nav, tab: Tab) {
    if (nav.tab == tab) { if (tab == Tab.LIBRARY) nav.lib.clear(); if (tab == Tab.SETTINGS) nav.settingsPage = null }
    nav.tab = tab
}

/** One tab: its glyph on a pill where it is the one open, and its name. */
@Composable
private fun TabKey(nav: Nav, tab: Tab, modifier: Modifier) {
    val on = nav.tab == tab
    val color = if (on) Mild.t else Mild.t(0.62f)
    Column(modifier.clip(RoundedCornerShape(9.dp))
        .clickable { go(nav, tab) }
        .semantics { role = Role.Tab; selected = on; contentDescription = tab.label },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(56.dp, 30.dp).clip(RoundedCornerShape(15.dp)).background(if (on) Mild.t(0.13f) else Color.Transparent),
            contentAlignment = Alignment.Center) {
            Glyph(iconOf(tab), 20.dp, color)
        }
        Text(tab.label, color = color, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 3.dp))
    }
}
