package lyrics.app

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import lyrics.viewer.Settings
import kotlin.math.roundToInt

/** What is playing, as every part of the shell draws it -- whichever player it is in. */
data class NowInfo(
    val has: Boolean,
    val title: String,
    val artist: String,
    val album: String,
    val length: Double,
    /** Where the song is, read only by what moves with it every frame. */
    val clock: () -> Double,
    val playing: Boolean,
    val cover: Bitmap?,
    val palette: List<Color>,
    /** "Following Spotify", "Playing here", or "Nothing playing". */
    val from: String,
    /** Whether the followed player is this app's own, so shuffle, repeat and the queue are ours to drive. */
    val own: Boolean,
    val liked: Boolean,
    /** Shuffle and repeat of the followed player, ours or another's, and whether it takes them. */
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val canShuffle: Boolean = false,
    val canRepeat: Boolean = false,
    /** What its sound really is ("FLAC  24-bit / 96 kHz"), or empty. */
    val quality: String = "",
    /** The seek bar as the song's waveform (`home_seek_wave`): the file it is read from, or empty. */
    val waveOf: String = "",
)

/** What the shell can ask the followed player and the screen around it to do. */
class NowActions(
    val toggle: () -> Unit,
    val next: () -> Unit,
    val previous: () -> Unit,
    /** Seek the PLAYER to this many seconds in. */
    val seek: (Double) -> Unit,
    /** Whether the player will take a seek (Spotify Free won't), so the bar is left still. */
    val canSeek: () -> Boolean = { true },
    val like: () -> Unit,
    /** The sheet behind ⋯: the followed player, the sources' answers, edit, search, report. */
    val more: () -> Unit,
    /** The lyrics panel, at Timing. */
    val quick: () -> Unit,
    /** The lyrics panel, at Look: style, size, romanisation, colours. */
    val style: () -> Unit,
    val full: (Boolean) -> Unit,
    val shuffle: () -> Unit,
    val repeat: () -> Unit,
    /** Mild Connect's devices: where the song plays, and moving it. */
    val devices: () -> Unit = {},
    /** The mini player over other apps, this app sent to the back. */
    val mini: () -> Unit = {},
)

enum class NpMode { COVER, LYRICS, QUEUE }

/**
 * What the song page under the cover shows -- the desktop's song page: the
 * words with the sung line lit, where they came from, the credits, how often
 * it was played, and more by the same artist.
 */
data class SongPage(
    val lines: List<lyrics.syllables.Row> = emptyList(),
    /** Seconds the words' times are behind the player's (offsets), so the lit line is the one being sung. */
    val shift: Double = 0.0,
    val source: String = "",
    val kind: String = "",
    /** The lyric file's own credit lines: its source, who synced it. */
    val credits: CreditBlock = CreditBlock(),
    /** Who wrote, produced, played on and engineered it -- the desktop's Credits card; null while unknown. */
    val song: lyrics.sources.SongCredits? = null,
    val onPerson: (lyrics.sources.Credit) -> Unit = {},
    val onArtist: () -> Unit = {},
    val onAlbum: () -> Unit = {},
    val plays: Int = 0,
    val more: List<SpTrack> = emptyList(),
    /** Each of [more]'s cover: the track's own uri and its art's, as [Art] takes them; empty where none is known. */
    val moreArt: List<Pair<String, String>> = emptyList(),
    val playMore: (List<SpTrack>, Int) -> Unit = { _, _ -> },
    val copy: () -> Unit = {},
)

/**
 * Now Playing, as the design draws it: one sheet over the tabs, in three
 * modes that share the transport -- the cover large, the words, or what is
 * next. The words fill it to the edges in full screen.
 *
 * Dark in either theme: everything here sits on the cover's own colours.
 */
@UnstableApi
@Composable
fun NowSheet(
    now: NowInfo,
    act: NowActions,
    mode: NpMode,
    onMode: (NpMode) -> Unit,
    full: Boolean,
    onClose: () -> Unit,
    onStyle: () -> Unit,
    queue: Queue,
    set: Settings,
    background: @Composable () -> Unit,
    lyrics: @Composable (Modifier) -> Unit,
    /** Drawn over the lyrics, top left, outside their fade (the debug overlay). */
    hud: @Composable (Modifier) -> Unit = {},
    /** The record's animated cover, where there is one and it is wanted. */
    motion: (@Composable (Modifier) -> Unit)?,
    /** Visualiser on cover: drawn where the cover would be, in its place. */
    coverViz: (@Composable (Modifier) -> Unit)? = null,
    reviewCount: Int,
    onReview: () -> Unit,
    page: SongPage = SongPage(),
    /** Bumped to scroll the cover view down to the song page. */
    songFocus: Int = 0,
    onSongFocused: () -> Unit = {},
    /** Told when the remote stands on the words and when it leaves them. */
    onWords: (Boolean) -> Unit = {},
) {
    val h = hueOf(now.palette)
    val tv = isTv()
    // On a TV the remote starts on Play, with every control a press away; full
    // screen is nothing but the words, so there it starts on them.
    val playFocus = remember { FocusRequester() }
    val wordsFocus = remember { FocusRequester() }
    LaunchedEffect(tv, full) {
        if (!tv) return@LaunchedEffect
        withFrameNanos { }
        runCatching { (if (full && mode == NpMode.LYRICS) wordsFocus else playFocus).requestFocus() }
    }
    if (tv) DisposableEffect(Unit) { onDispose { onWords(false) } }
    /** To the line before or after; false where there is none, and the key moves the remote on. */
    fun line(step: Int): Boolean {
        val starts = page.lines.filter { !it.background }.mapNotNull { it.start }.distinct().sorted()
        val here = now.clock() - page.shift
        val to = (if (step > 0) starts.firstOrNull { it > here + 0.05 } else starts.lastOrNull { it < here - 1.0 }) ?: return false
        if (act.canSeek()) act.seek(to + page.shift)
        return true
    }
    // Up and down go line by line, OK plays and pauses, left and right go to
    // what is beside the words. With no words there are buttons in their
    // place, and those are what it stands on.
    val onWordsKeys = if (!tv || page.lines.isEmpty()) Modifier else Modifier.focusRequester(wordsFocus).onFocusChanged { onWords(it.isFocused) }
        .onKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
            when {
                ev.key == Key.DirectionUp -> line(-1)
                ev.key == Key.DirectionDown -> line(1)
                ev.isOk -> { act.toggle(); true }
                else -> false
            }
        }.focusable()
    var pull by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize().graphicsLayer { translationY = pull.coerceAtLeast(0f) }
        .background(Mild.BASE)) {
        background()
        // A phone on its side: the controls down the left, the words (or
        // the queue, or the cover and the song's page) the whole height of
        // the right -- stacked, the header and the transport left the lyrics
        // a sliver.
        val landscape = sideways()
        if (full && mode == NpMode.LYRICS) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                // On its side no row is kept for the close button: it floats in the corner, past the ends of the lines.
                val gap = if (landscape) 28.dp else 12.dp
                Box(Modifier.fillMaxSize().padding(top = if (landscape) 0.dp else 56.dp)) {
                    Fade(Modifier.fillMaxSize()) {
                        lyrics(Modifier.fillMaxSize().padding(start = gap, end = if (landscape) 60.dp else gap).then(onWordsKeys))
                    }
                    hud(Modifier.align(Alignment.TopStart).padding(horizontal = gap))
                }
                Box(Modifier.align(Alignment.TopEnd).padding(14.dp)) {
                    RoundIcon(Icons.closeBold, "Leave full screen", glyph = 16.dp, tint = Mild.INK,
                              bg = Color(16, 16, 21).copy(alpha = 0.45f)) { act.full(false) }
                }
            }
            return@Box
        }
        val art: @Composable (Dp) -> Unit = { round ->
            if (coverViz != null) coverViz(Modifier.fillMaxSize())
            else {
                BitmapArt(now.cover, now.album.ifBlank { now.title }, Modifier.fillMaxSize(), radius = round, hue = h)
                // The animated cover on the small ones too, not only on the song page.
                motion?.invoke(Modifier.fillMaxSize().clip(RoundedCornerShape(round)))
            }
        }
        val sound: @Composable () -> Unit = {
            if (now.quality.isNotEmpty()) Text(now.quality, color = Mild.INK.copy(alpha = 0.45f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                                               maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val review: @Composable (Modifier) -> Unit = { m ->
            if (reviewCount >= 0) Box(m.clickable(onClick = onReview)) {
                Badge(if (reviewCount == 0) "Clean" else "$reviewCount to review", dark = true)
            }
        }
        val songMenu: @Composable () -> Unit = {
            MoreButton(Mild.INK, now.title) {
                SongMenu.open = (queue.playing?.takeIf { it.title.equals(now.title, ignoreCase = true) }?.ref(queue.artOf(queue.playing!!))
                    ?: SongRef(now.title, now.artist, now.album, null, now.length))
            }
        }
        val header: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(onDragEnd = {
                            if (pull > with(density) { 120.dp.toPx() }) onClose()
                            pull = 0f
                        }, onDragCancel = { pull = 0f }) { _, dy -> pull += dy }
                    },
                    verticalAlignment = Alignment.CenterVertically) {
                    RoundIcon(Icons.chevronDown, "Close", glyph = 22.dp, tint = Mild.INK, onClick = onClose)
                    // Playing on another device: said here, and a tap lists the devices. Playing here
                    // needs no saying; the foot's devices button is always there.
                    Row(Modifier.weight(1f).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (now.from.startsWith("Playing on ")) Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = act.devices)
                            .padding(vertical = 6.dp, horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(if (now.playing) Mild.GREEN else Mild.INK.copy(alpha = 0.35f)))
                            Text(now.from, color = Mild.INK.copy(alpha = 0.75f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                                 maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    if (mode == NpMode.LYRICS) {
                        // On its side this row is the controls' width: the badge sits over the words instead.
                        if (!landscape) review(Modifier.padding(end = 4.dp))
                        Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onStyle)
                            .semantics { contentDescription = "Lyric style" }, contentAlignment = Alignment.Center) {
                            Text("Aa", color = Mild.INK, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        }
                        RoundIcon(Icons.expand, "Full screen", glyph = 18.dp, tint = Mild.INK) { act.full(true) }
                    }
                    RoundIcon(Icons.mini, "Mini player", glyph = 19.dp, tint = Mild.INK, onClick = act.mini)
                    RoundIcon(Icons.more, "More", glyph = 20.dp, tint = Mild.INK, onClick = act.more)
                }

        }
        val body: @Composable ColumnScope.(Boolean) -> Unit = { showTitle ->
                when (mode) {
                    NpMode.COVER -> {
                        // The cover, and the song's own page under it: scrolled
                        // up past the art, as the desktop's song page reads.
                        val scroll = rememberScrollState()
                        var titleY by remember { mutableIntStateOf(0) }
                        LaunchedEffect(songFocus) {
                            if (songFocus == 0) return@LaunchedEffect
                            kotlinx.coroutines.delay(60)       // laid out first
                            scroll.animateScrollTo((scroll.value + titleY).coerceAtLeast(0))
                            onSongFocused()
                        }
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                            // On its side the cover is as large as is seen whole, with the page's first line under it.
                            val artMax = minOf(maxHeight - 76.dp, maxWidth - 56.dp).coerceAtLeast(120.dp)
                            Fade(Modifier.fillMaxSize(), top = scroll.value > 0) { Column(Modifier.fillMaxSize().tvScroll(scroll).verticalScroll(scroll)) {
                                val shrink by animateFloatAsState(if (now.playing || !now.has) 1f else 0.88f,
                                    spring(dampingRatio = 0.55f, stiffness = 300f), label = "cover")
                                // On a TV it stands over the controls already.
                                if (!tv) { Box((if (showTitle) Modifier.padding(start = 28.dp, end = 28.dp, top = 16.dp) else Modifier.padding(top = 16.dp)).then(
                                        if (showTitle) Modifier.fillMaxWidth() else Modifier.align(Alignment.CenterHorizontally).width(artMax))
                                    .aspectRatio(1f)
                                    .graphicsLayer { scaleX = shrink; scaleY = shrink }
                                    .then(if (coverViz != null) Modifier else
                                        Modifier.shadow(30.dp, RoundedCornerShape(12.dp), ambientColor = Color.Black, spotColor = Color.Black))
                                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { act.toggle() }, onTap = { onMode(NpMode.LYRICS) }) }) {
                                    art(12.dp)
                                }
                                }
                                if (!showTitle) Spacer(Modifier.height(16.dp).onGloballyPositioned { titleY = it.positionInParent().y.toInt() })
                                else Row(Modifier.padding(start = 28.dp, end = 28.dp, top = 28.dp, bottom = 6.dp)
                                    .onGloballyPositioned { titleY = it.positionInParent().y.toInt() },
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(now.title, color = Mild.INK, fontSize = 24.sp, fontWeight = FontWeight.Black,
                                             maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 30.sp)
                                        Text(now.artist, color = Mild.INK.copy(alpha = 0.62f), fontSize = 17.sp, fontWeight = FontWeight.Medium,
                                             maxLines = 1, overflow = TextOverflow.Ellipsis,
                                             modifier = Modifier.clickable(onClick = page.onArtist)
                                                 .semantics { contentDescription = "Open the artist ${now.artist}" })
                                        sound()
                                    }
                                    if (now.has) Heart(now.liked, h, 22.dp, act.like)
                                    if (now.has) songMenu()
                                }
                                if (now.has) SongPageBody(now, page, h, centred = !showTitle) { onMode(NpMode.LYRICS) }
                            } }
                        }
                    }
                    else -> {
                        if (showTitle) Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 12.dp)
                            .clickable { onMode(NpMode.COVER) }, verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(52.dp)) {
                                art(6.dp)
                            }
                            TwoLines(now.title, now.artist, Modifier.weight(1f).padding(start = 12.dp), Mild.INK,
                                     Mild.INK.copy(alpha = 0.62f), 16.sp, 13.5.sp)
                            if (now.has) Heart(now.liked, h, 20.dp, act.like)
                        }
                        if (mode == NpMode.LYRICS)
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                Fade(Modifier.fillMaxSize()) { lyrics(Modifier.fillMaxSize().padding(horizontal = 12.dp).then(onWordsKeys)) }
                                hud(Modifier.align(Alignment.TopStart).padding(horizontal = 12.dp))
                                if (landscape) review(Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 12.dp))
                            }
                        else Box(Modifier.weight(1f).fillMaxWidth()) { QueuePane(queue, set, now) }
                    }
                }

        }
        if (landscape) Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 4.dp)) {
            // The same controls in the same places whichever of the three is open beside them.
            Column(Modifier.fillMaxHeight().fillMaxWidth(CONTROLS_SHARE)) {
                header()
                // A TV has the room for the cover itself here, whichever of the three is beside it.
                if (tv) Column(Modifier.weight(1f).fillMaxWidth(), Arrangement.Center, Alignment.CenterHorizontally) {
                    BoxWithConstraints(Modifier.weight(1f, fill = false)) {
                        Box(Modifier.size(minOf(maxHeight, maxWidth - 40.dp, 420.dp)).clip(RoundedCornerShape(12.dp))
                            .clickable { onMode(if (mode == NpMode.COVER) NpMode.LYRICS else NpMode.COVER) }
                            .semantics { contentDescription = if (mode == NpMode.COVER) "Lyrics" else "Song page" }) { art(12.dp) }
                    }
                    Row(Modifier.padding(start = 24.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(now.title, color = Mild.INK, fontSize = 20.sp, fontWeight = FontWeight.Black, maxLines = 1,
                                 overflow = TextOverflow.Ellipsis, lineHeight = 25.sp)
                            Text(now.artist, color = Mild.INK.copy(alpha = 0.62f), fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                 maxLines = 1, overflow = TextOverflow.Ellipsis,
                                 modifier = Modifier.clickable(onClick = page.onArtist)
                                     .semantics { contentDescription = "Open the artist ${now.artist}" })
                            if (mode == NpMode.COVER) sound()
                        }
                        if (now.has) Heart(now.liked, h, 20.dp, act.like)
                        if (now.has) songMenu()
                    }
                } else Row(Modifier.weight(1f).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // The small cover leads back to the large one; beside the large one there is only the name.
                    val cover = mode == NpMode.COVER
                    if (!cover) Box(Modifier.size(56.dp).clickable { onMode(NpMode.COVER) }.semantics { contentDescription = "Cover" }) {
                        art(6.dp)
                    }
                    Column(Modifier.weight(1f).padding(start = if (cover) 0.dp else 12.dp)) {
                        Text(now.title, color = Mild.INK, fontSize = if (cover) 21.sp else 17.sp, fontWeight = FontWeight.Black,
                             maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = if (cover) 25.sp else 21.sp,
                             modifier = Modifier.clickable { onMode(NpMode.COVER) })
                        Text(now.artist, color = Mild.INK.copy(alpha = 0.62f), fontSize = if (cover) 15.5.sp else 14.sp,
                             fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                             modifier = Modifier.clickable(onClick = page.onArtist)
                                 .semantics { contentDescription = "Open the artist ${now.artist}" })
                        if (cover) sound()
                    }
                    if (now.has) Heart(now.liked, h, 20.dp, act.like)
                    if (now.has && cover) songMenu()
                }
                Transport(now, act, h, queue, mode, onMode, compact = true, playFocus = playFocus)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) { body(false) }
        } else Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 8.dp)) {
            // The header: down to close, who is being followed, and in lyrics mode the style and full screen.
            header()
            body(true)
            Transport(now, act, h, queue, mode, onMode)
        }
    }
}

/** The lyrics, fading out at the top and the foot as the design masks them. */
@Composable
private fun Fade(modifier: Modifier, top: Boolean = true, content: @Composable () -> Unit) {
    Box(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(Brush.verticalGradient(0f to (if (top) Color.Transparent else Color.Black), 0.08f to Color.Black,
                                            0.93f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
        }) { content() }
}

@Composable
private fun Heart(on: Boolean, hue: Float, size: Dp, toggle: () -> Unit) =
    RoundIcon(if (on) Icons.heartFilled else Icons.heart, if (on) "Unlike" else "Like", glyph = size,
              tint = if (on) accLight(hue) else Mild.INK.copy(alpha = 0.45f), onClick = toggle)

/** The scrub bar, the times, the five transport buttons, and the row under them. */
@UnstableApi
@Composable
private fun Transport(now: NowInfo, act: NowActions, h: Float, queue: Queue, mode: NpMode,
                      onMode: (NpMode) -> Unit, compact: Boolean = false, playFocus: FocusRequester? = null) {
    var scrub by remember { mutableStateOf<Float?>(null) }
    val len = now.length.coerceAtLeast(0.0)
    val position = now.clock()
    val frac = scrub ?: if (len > 0) (position / len).toFloat().coerceIn(0f, 1f) else 0f
    // On its side the buttons come down a size: the column is a third of the height it has upright.
    val k = if (compact) 0.8f else 1f
    Column(Modifier.padding(start = if (compact) 20.dp else 28.dp, end = if (compact) 12.dp else 28.dp, top = if (compact) 6.dp else 14.dp)) {
        var widthPx by remember { mutableFloatStateOf(1f) }
        Box(Modifier.fillMaxWidth().height(20.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(len) {
                detectTapGestures { o -> if (len > 0) act.seek((o.x / widthPx).coerceIn(0f, 1f) * len) }
            }
            .pointerInput(len) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> if (act.canSeek()) scrub = (o.x / widthPx).coerceIn(0f, 1f) },
                    onDragEnd = { scrub?.let { if (len > 0) act.seek(it * len) }; scrub = null },
                    onDragCancel = { scrub = null },
                ) { change, _ -> if (scrub != null) scrub = (change.position.x / widthPx).coerceIn(0f, 1f) }
            }
            // Five seconds a press on a remote.
            .tvKeys { ev ->
                val by = when (ev.key) { Key.DirectionLeft -> -5.0; Key.DirectionRight -> 5.0; else -> return@tvKeys false }
                if (len > 0 && act.canSeek()) act.seek((now.clock() + by).coerceIn(0.0, len))
                true
            }
            .semantics { contentDescription = "Position in the song" }) {
            val wave = rememberSeekWave(now.waveOf)
            if (wave != null) {
                // One bar every 3 dp, the played part in full ink (seek_wave).
                val ink = Mild.INK
                androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                    val step = 3.dp.toPx(); val bw = 2.dp.toPx()
                    val n = (size.width / step).toInt().coerceAtLeast(1)
                    for (k in 0 until n) {
                        val v = wave[(k * wave.size / n).coerceIn(0, wave.size - 1)]
                        val h = (size.height * (0.12f + 0.88f * v)).coerceAtLeast(2f)
                        val x = k * step
                        drawRoundRect(if (x / size.width <= frac) ink else ink.copy(alpha = 0.22f),
                            topLeft = androidx.compose.ui.geometry.Offset(x, (size.height - h) / 2),
                            size = androidx.compose.ui.geometry.Size(bw, h),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(bw / 2))
                    }
                }
            } else {
            Box(Modifier.align(Alignment.Center).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                .background(Mild.INK.copy(alpha = 0.16f)))
            Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(frac).height(4.dp).clip(RoundedCornerShape(2.dp))
                .background(Mild.INK))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            val at = scrub?.let { it * len } ?: position
            Text(mmss(at), color = Mild.INK.copy(alpha = 0.55f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text("-" + mmss((len - at).coerceAtLeast(0.0)), color = Mild.INK.copy(alpha = 0.55f), fontSize = 12.5.sp,
                 fontWeight = FontWeight.SemiBold)
        }
        Row(Modifier.fillMaxWidth().height(84.dp * k), verticalAlignment = Alignment.CenterVertically) {
            val light = accLight(h)
            Cell(1f) {
                RoundIcon(Icons.shuffle, "Shuffle " + if (now.shuffle) "on" else "off", glyph = 20.dp,
                          tint = if (now.shuffle) light else Mild.INK.copy(alpha = 0.7f), enabled = now.canShuffle, onClick = act.shuffle)
            }
            Cell(1.2f) { RoundIcon(Icons.backward, "Previous", size = 64.dp * k, glyph = 40.dp * k, tint = Mild.INK, onClick = act.previous) }
            Cell(1.2f) {
                RoundIcon(if (now.playing) Icons.pauseFill else Icons.playFill, if (now.playing) "Pause" else "Play",
                          size = 72.dp * k, glyph = 48.dp * k, tint = Mild.INK,
                          modifier = if (playFocus != null) Modifier.focusRequester(playFocus) else Modifier, onClick = act.toggle)
            }
            Cell(1.2f) { RoundIcon(Icons.forward, "Next", size = 64.dp * k, glyph = 40.dp * k, tint = Mild.INK, onClick = act.next) }
            Cell(1f) {
                val r = now.repeat
                RoundIcon(if (r == Player.REPEAT_MODE_ONE) Icons.repeat1 else Icons.repeat,
                          when (r) { Player.REPEAT_MODE_ONE -> "Repeat one"; Player.REPEAT_MODE_ALL -> "Repeat all"; else -> "Repeat off" },
                          glyph = 20.dp, tint = if (r != Player.REPEAT_MODE_OFF) light else Mild.INK.copy(alpha = 0.7f),
                          enabled = now.canRepeat, onClick = act.repeat)
            }
        }
        // Apple Music's foot: the words at one end, what is next at the other,
        // plain glyphs that take a soft tile when their view is the one open.
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            FootButton(Icons.lyricsBubble, "Lyrics", mode == NpMode.LYRICS) { onMode(if (mode == NpMode.LYRICS) NpMode.COVER else NpMode.LYRICS) }
            Spacer(Modifier.weight(1f))
            FootButton(Icons.devices, "Devices", false, act.devices)
            Spacer(Modifier.weight(1f))
            FootButton(Icons.queue, "Up next", mode == NpMode.QUEUE) { onMode(if (mode == NpMode.QUEUE) NpMode.COVER else NpMode.QUEUE) }
        }
    }
}

@Composable
private fun FootButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val bg by androidx.compose.animation.animateColorAsState(if (on) Mild.INK.copy(alpha = 0.16f) else Color.Transparent, label = "foot")
    val tint by androidx.compose.animation.animateColorAsState(if (on) Mild.INK else Mild.INK.copy(alpha = 0.62f), label = "footTint")
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(bg).clickable(onClick = onClick)
        .semantics { contentDescription = label; stateDescription = if (on) "Open" else "" },
        contentAlignment = Alignment.Center) { Glyph(icon, 22.dp, tint) }
}

/** The song page's cards, under the cover's title. */
@Composable
private fun SongPageBody(now: NowInfo, page: SongPage, h: Float, centred: Boolean = false, openLyrics: () -> Unit) {
    val card = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(Color.Black.copy(alpha = 0.16f))
    // The facts line: album, length, plays.
    val facts = listOfNotNull(now.album.takeIf { it.isNotBlank() }, now.length.takeIf { it > 0 }?.let { mmss(it) },
        page.plays.takeIf { it > 0 }?.let { "you’ve played it $it time" + if (it == 1) "" else "s" })
    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), color = Mild.INK.copy(alpha = 0.55f), fontSize = 13.5.sp,
        fontWeight = FontWeight.Medium, textAlign = if (centred) androidx.compose.ui.text.style.TextAlign.Center else null,
        modifier = Modifier.then(if (centred) Modifier.fillMaxWidth() else Modifier).padding(start = 28.dp, end = 28.dp, top = 2.dp)
            .clickable(enabled = now.album.isNotBlank(), onClick = page.onAlbum))

    val song = page.song
    if (song != null || page.credits.rows.isNotEmpty()) Column(card.padding(vertical = 16.dp)) {
        Row(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
            Text("Credits", color = Mild.INK, fontSize = 19.sp, fontWeight = FontWeight.Black)
            if (song != null) Text("from ${song.from}", color = Mild.INK.copy(alpha = 0.45f), fontSize = 12.5.sp,
                                   fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 10.dp, bottom = 2.dp))
        }
        // As Roon and Tidal lay them out: the role, then the people, each of
        // whom opens what else they wrote.
        for ((label, people) in song?.groups.orEmpty()) {
            Text(label.uppercase(), color = Mild.INK.copy(alpha = 0.5f), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                 letterSpacing = 0.6.sp, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 2.dp))
            for (c in people) Column(Modifier.fillMaxWidth().clickable { page.onPerson(c) }
                .padding(horizontal = 18.dp, vertical = 6.dp)
                .semantics { contentDescription = "${c.name}${if (c.role.isNotEmpty()) ", ${c.role}" else ""}. Songs they wrote." }) {
                Text(c.name, color = Mild.INK, fontSize = 15.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (c.role.isNotEmpty()) Text(c.role, color = Mild.INK.copy(alpha = 0.55f), fontSize = 13.sp,
                                              fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (page.credits.rows.isNotEmpty()) Column(Modifier.padding(start = 18.dp, end = 18.dp, top = if (song != null) 12.dp else 2.dp)) {
            if (song != null) Text("LYRICS", color = Mild.INK.copy(alpha = 0.5f), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                   letterSpacing = 0.6.sp, modifier = Modifier.padding(bottom = 2.dp))
            for ((n, c) in page.credits.rows.withIndex()) Text(linkedCredit(c, page.credits.links.getOrNull(n).orEmpty()), color = Mild.INK.copy(alpha = 0.7f), fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                         lineHeight = 19.sp, modifier = Modifier.padding(vertical = 3.dp))
        }
    }

    if (page.more.isNotEmpty()) Column(card.padding(vertical = 12.dp)) {
        Text("More by ${now.artist.split(Regex("\\s*(?:,|&| feat\\.? )\\s*")).first()}", color = Mild.INK, fontSize = 19.sp,
             fontWeight = FontWeight.Black, modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp))
        page.more.forEachIndexed { i, t ->
            Row(Modifier.fillMaxWidth().clickable { page.playMore(page.more, i) }.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val (song, art) = page.moreArt.getOrNull(i) ?: (t.art to t.art)
                Art(song.ifEmpty { art }.ifEmpty { null }, art.ifEmpty { null }, 96, t.album, Modifier.size(44.dp), radius = 6.dp)
                TwoLines(t.title, t.album.ifBlank { t.artist }, Modifier.weight(1f).padding(start = 12.dp), Mild.INK,
                         Mild.INK.copy(alpha = 0.55f))
            }
        }
    }
    // Clear of the fade at the foot, so the last credit can be read whole.
    Spacer(Modifier.height(96.dp))
}

@Composable
private fun RowScope.Cell(w: Float, content: @Composable () -> Unit) =
    Box(Modifier.weight(w), contentAlignment = Alignment.Center) { content() }

// ---------------------------------------------------------------- the queue

/**
 * "Next up" -- what the reader queued, to drag into order -- and "Autoplay",
 * what the radio added after it and why. Both are the built-in player's: a
 * queue in somebody else's app is not one this app can read.
 */
@UnstableApi
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun QueuePane(queue: Queue, set: Settings, now: NowInfo) {
    // Another paired device plays: its queue, as it sent it, steered from here.
    ConnectHost.current?.let { host ->
        @Suppress("UNUSED_EXPRESSION") host.version
        host.playing()?.let { p -> RemoteQueue(host, p); return }
    }
    @Suppress("UNUSED_EXPRESSION") queue.version
    val rows = queue.upNext
    val mine = rows.withIndex().filter { !queue.isAuto(it.value.id) }
    val auto = rows.withIndex().filter { queue.isAuto(it.value.id) }
    var autoplay by remember { mutableStateOf(set.autoplay) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            ShelfTitle("Next up", Modifier.weight(1f), Mild.INK)
            Text(if (mine.isEmpty()) "Nothing queued" else "${mine.size} song" + if (mine.size == 1) "" else "s",
                 color = Mild.INK.copy(alpha = 0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                 modifier = Modifier.padding(bottom = 4.dp))
        }
        if (!now.own && rows.isEmpty())
            Text("${now.from.removePrefix("Following ")}'s own queue can't be read from here. What you queue in " +
                 "Mild Lyrics plays in its own player.", color = Mild.INK.copy(alpha = 0.55f), fontSize = 13.5.sp,
                 modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
        Reorderable(mine.map { it.index }, rowHeight = 64.dp, dragBg = Color(40, 40, 46),
            onMove = { from, to -> queue.moveUpNext(mine[from].index, mine[to].index) }) { at, handle ->
            val t = rows[at]
            Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).tvHeld { SongMenu.open = t.ref(queue.artOf(t)) }.combinedClickable(onClick = { queue.skipTo(at) }, onLongClick = { SongMenu.open = t.ref(queue.artOf(t)) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Art(t.uri, queue.artOf(t), 96, t.album, Modifier.size(44.dp), radius = 6.dp)
                    TwoLines(t.title, if (queue.isGuest(t.id)) "${t.artist} · Added by a listener" else t.artist,
                             Modifier.weight(1f).padding(start = 12.dp), Mild.INK, Mild.INK.copy(alpha = 0.55f))
                }
                Box(handle.size(48.dp, 64.dp).semantics { contentDescription = "Drag ${t.title}" },
                    contentAlignment = Alignment.Center) { Glyph(Icons.grip, 18.dp, Mild.INK.copy(alpha = 0.45f)) }
            }
        }
        Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ShelfTitle("Autoplay", Modifier.weight(1f), Mild.INK)
            MildSwitch(autoplay, "Autoplay", dark = true) { autoplay = it; set.autoplay = it; queue.autoplay = it }
        }
        Column(Modifier.graphicsLayer { alpha = if (autoplay) 1f else 0.4f }) {
            if (auto.isEmpty()) Text(if (autoplay) "Similar songs are added here as the queue runs out."
                                     else "When the queue runs out, playing stops.",
                color = Mild.INK.copy(alpha = 0.5f), fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 4.dp))
            for ((at, t) in auto) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tvHeld { SongMenu.open = t.ref(queue.artOf(t)) }
                    .combinedClickable(onClick = { queue.skipTo(at) }, onLongClick = { SongMenu.open = t.ref(queue.artOf(t)) }).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Art(t.uri, queue.artOf(t), 96, t.album, Modifier.size(44.dp), radius = 6.dp)
                    TwoLines(t.title, t.artist, Modifier.weight(1f).padding(start = 12.dp), Mild.INK, Mild.INK.copy(alpha = 0.55f))
                }
            }
        }
        // The queues this one replaced, to go back to.
        val earlier = queue.earlier
        if (earlier.isNotEmpty()) {
            ShelfTitle("Earlier queues", Modifier.padding(start = 4.dp, top = 22.dp, bottom = 8.dp), Mild.INK)
            for (e in earlier) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { queue.restore(e) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Icons.queue, 20.dp, Mild.INK.copy(alpha = 0.7f), Modifier.padding(end = 14.dp))
                    TwoLines(e.title.ifEmpty { "A queue" }, "${e.ids.size} songs \u00b7 " +
                        android.text.format.DateUtils.getRelativeTimeSpanString(e.savedAt), Modifier.weight(1f),
                        Mild.INK, Mild.INK.copy(alpha = 0.55f))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** The queue of the device that plays (Mild Connect's `que`); a tap jumps there. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun RemoteQueue(host: ConnectHost, p: lyrics.connect.Playing) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            ShelfTitle("Next up", Modifier.weight(1f), Mild.INK)
            val mine = p.queue.count { !it.auto }
            Text(if (mine == 0) "Nothing queued" else "$mine song" + if (mine == 1) "" else "s",
                 color = Mild.INK.copy(alpha = 0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                 modifier = Modifier.padding(bottom = 4.dp))
        }
        Text("On ${p.device}", color = Mild.INK.copy(alpha = 0.55f), fontSize = 13.5.sp,
             modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp))
        for ((at, r) in p.queue.withIndex()) {
            if (r.auto && p.queue.getOrNull(at - 1)?.auto != true)
                ShelfTitle("Autoplay", Modifier.padding(start = 4.dp, top = 22.dp, bottom = 8.dp), Mild.INK)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .clickable { host.session.command("jump", at.toDouble(), p.queueKey) }.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Art(r.art.ifEmpty { null }, r.art.ifEmpty { null }, 96, r.album, Modifier.size(44.dp), radius = 6.dp)
                TwoLines(r.title, r.artist, Modifier.weight(1f).padding(start = 12.dp), Mild.INK, Mild.INK.copy(alpha = 0.55f))
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/**
 * A short list whose rows are dragged into order by a handle. The order moves
 * on screen as the finger does; [onMove] is told once, when it lets go -- so a
 * player that takes a moment to reorder never sees a half-finished drag.
 *
 * Rows are given by an opaque Int each; [row] receives that and the modifier
 * to put on its handle.
 */
@Composable
fun Reorderable(items: List<Int>, rowHeight: Dp, dragBg: Color, onMove: (Int, Int) -> Unit,
                row: @Composable (Int, Modifier) -> Unit) {
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }
    var order by remember(items) { mutableStateOf(items) }
    var held by remember { mutableStateOf<Int?>(null) }      // the item being dragged
    var start by remember { mutableIntStateOf(-1) }
    var dy by remember { mutableFloatStateOf(0f) }
    // The place a remote has picked up.
    var carried by remember { mutableIntStateOf(-1) }
    val spots = remember(items.size) { List(items.size) { FocusRequester() } }
    Column {
        for (item in order) key(item) {
            val dragging = held == item || carried == order.indexOf(item)
            Box(Modifier.fillMaxWidth().zIndex(if (dragging) 3f else 1f)
                .graphicsLayer { translationY = if (dragging) dy else 0f }
                .then(if (dragging) Modifier.shadow(14.dp, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(dragBg) else Modifier)) {
                val place = order.indexOf(item)
                val handle = Modifier.focusRequester(spots[place]).tvHandle(carried == place, { carried = if (it) place else if (carried == place) -1 else carried }) { by ->
                    val to = place + by
                    // The rows are places: the remote goes to the place the song went to.
                    if (to in items.indices) { carried = to; onMove(place, to); runCatching { spots[to].requestFocus() } }
                }.pointerInput(item, items) {
                    detectDragGestures(
                        onDragStart = { held = item; start = order.indexOf(item); dy = 0f },
                        onDragEnd = {
                            val end = order.indexOf(item)
                            if (start >= 0 && end != start) onMove(start, end)
                            // Back to the caller's order, which now has the move in it.
                            order = items; held = null; dy = 0f
                        },
                        onDragCancel = { order = items; held = null; dy = 0f },
                    ) { change, drag ->
                        change.consume()
                        dy += drag.y
                        val cur = order.indexOf(item)
                        val to = (cur + (dy / rowPx).roundToInt()).coerceIn(0, order.size - 1)
                        if (to != cur) {
                            order = order.toMutableList().apply { removeAt(cur); add(to, item) }
                            dy -= (to - cur) * rowPx
                        }
                    }
                }
                row(item, handle)
            }
        }
    }
}

// ---------------------------------------------------------------- the style sheet

/** The eight renderers, by the names the design gives them. */
val STYLES = listOf("flow" to "flow", "snap" to "snap", "amll" to "amll", "spotlight" to "spotlight",
                    "karaoke" to "karaoke", "word" to "word", "cards" to "cards", "spicy" to "Spicy Lyrics",
                    "braccato" to "Braccato")

fun styleName(id: String) = STYLES.firstOrNull { it.first == id }?.second ?: id

/** Text size as the design's three steps. */
fun sizeStep(scale: Float) = when { scale < 0.91f -> "S"; scale > 1.1f -> "L"; else -> "M" }
val SIZE_SCALE = mapOf("S" to 0.82f, "M" to 1.0f, "L" to 1.2f)

/**
 * One credit row with its names that have a page underlined and opening it,
 * as the lyric column's credits do.
 */
private fun linkedCredit(row: String, links: List<Pair<String, String>>): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        // The picture's room after a name means nothing without the picture.
        val text = row.replace(lyrics.render.FACE_GAP, "")
        append(text)
        val style = androidx.compose.ui.text.TextLinkStyles(androidx.compose.ui.text.SpanStyle(
            color = Mild.INK, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
        for ((name, url, cut) in lyrics.render.linkCuts(text, links)) {
            if (!url.startsWith("https://") && !url.startsWith("http://")) continue
            addLink(androidx.compose.ui.text.LinkAnnotation.Url(url, style), cut, cut + name.length)
        }
    }
