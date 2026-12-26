package lyrics.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withContext

/**
 * An album page's colours, from its cover, as Apple Music takes them: the
 * page is the cover's own ground ([base]), dark in the dark theme and pale
 * in the light one so the app's ink still reads on it, and [accent] is its
 * liveliest colour, for the artist's name and Play.
 */
data class AlbumColors(val base: Color, val accent: Color, val onAccent: Color)

@Composable
fun rememberAlbumColors(trackUri: String?, artUri: String?): AlbumColors? {
    val ctx = LocalContext.current
    val light = Mild.light
    val pal by produceState<List<Color>?>(null, trackUri, artUri) {
        value = if (artUri.isNullOrEmpty()) null else withContext(Thumbs.lane) {
            Thumbs.load(ctx, trackUri.orEmpty(), artUri, 128)?.let { b ->
                // A hardware bitmap cannot be read pixel by pixel.
                val soft = if (b.config == android.graphics.Bitmap.Config.HARDWARE) b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else b
                runCatching { lyrics.viewer.paletteOf(soft) }.getOrNull()
            }
        }
    }
    val p = pal ?: return null
    return remember(p, light) {
        fun hsl(c: Color): FloatArray = FloatArray(3).also {
            androidx.core.graphics.ColorUtils.colorToHSL(android.graphics.Color.rgb(
                (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt()), it)
        }
        fun of(h: FloatArray, s: Float, l: Float) = Color(androidx.core.graphics.ColorUtils.HSLToColor(floatArrayOf(h[0], s, l)))
        val first = hsl(p.first())
        val lively = p.map { hsl(it) }.maxByOrNull { it[1] * (1f - Math.abs(it[2] - 0.5f)) } ?: first
        val base = if (light) of(first, minOf(first[1], 0.45f), 0.90f) else of(first, minOf(first[1], 0.55f), 0.15f)
        val accent = if (light) of(lively, maxOf(lively[1], 0.45f).coerceAtMost(0.8f), 0.40f)
                     else of(lively, maxOf(lively[1], 0.40f).coerceAtMost(0.75f), 0.72f)
        AlbumColors(base, accent, if (accent.luminance() > 0.45f) Color(16, 16, 20) else Color.White)
    }
}

/**
 * An album page's frame: the cover's ground over the whole page and up under
 * the status bar, the page's list from the very top of the screen (so the
 * moving cover can fill it), and Back and Lyrics floating over it.
 */
@Composable
fun AlbumFrame(colors: AlbumColors?, nav: Nav, content: @Composable (top: Dp) -> Unit) {
    val density = LocalDensity.current
    val status = WindowInsets.statusBars.getTop(density)
    val statusDp = with(density) { status.toDp() }
    val ground = colors?.base ?: Color.Transparent
    // Out past the tabs' status-bar padding: the page is laid out that much
    // taller and drawn that much higher, so its top is the screen's top.
    Box(Modifier.fillMaxSize().layout { m, c ->
        val pl = m.measure(c.copy(maxHeight = c.maxHeight + status, minHeight = c.minHeight + status))
        layout(c.maxWidth, c.maxHeight) { pl.place(0, -status) }
    }.drawBehind { if (colors != null) drawRect(ground, Offset.Zero, Size(size.width, size.height)) }) {
        content(statusDp + 52.dp)
        Row(Modifier.padding(start = 12.dp, end = 12.dp, top = statusDp + 8.dp).fillMaxWidth()) {
            val pill = Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp))
                .background(if (colors != null) colors.base.copy(alpha = 0.72f) else Mild.t(0.10f))
            // On its side the cover stands right beside it: the arrow alone, clear of it.
            val bare = sideways()
            Row(pill.clickable { nav.back() }.padding(start = if (bare) 9.dp else 8.dp, end = if (bare) 9.dp else 14.dp)
                .then(if (bare) Modifier.semantics { contentDescription = "Back" } else Modifier), verticalAlignment = Alignment.CenterVertically) {
                Glyph(Icons.chevronLeft, 18.dp, Mild.t)
                if (!bare) Text(if (nav.lib.size > 1) "Back" else "Library", color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                     modifier = Modifier.padding(start = 6.dp))
            }
            Spacer(Modifier.weight(1f))
            if (nav.nowTitle.isNotEmpty()) Row(pill.clickable { nav.openLyrics() }.padding(start = 12.dp, end = 14.dp)
                .semantics { contentDescription = "Lyrics of ${nav.nowTitle}" }, verticalAlignment = Alignment.CenterVertically) {
                Glyph(Icons.lyricsBubble, 16.dp, Mild.t)
                Text("Lyrics", color = Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

/**
 * An album's head. With a moving cover: the video edge to edge from the top
 * of the screen, under Back, melting into the page's own colour at its foot,
 * with the title set over that foot. Without: the still cover, centred, under
 * the back row. [top] is how far the back row reaches down the screen.
 */
@Composable
fun AlbumHero(title: String, artist: String, rest: String, onArtist: (() -> Unit)?, top: Dp, colors: AlbumColors?,
              still: @Composable (Modifier) -> Unit) {
    val ctx = LocalContext.current
    val set = remember { lyrics.viewer.Settings(ctx) }
    val motion = rememberMotionCover(set.motionArt && lyrics.viewer.Power.kept(set.batteryMotionArt),
                                     artist.substringBefore(",").trim(), title, title)
    val names: @Composable (Modifier) -> Unit = { m ->
        Column(m.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // On its side a size down and two lines at most, so Play is over the mini player whatever the album is called.
            val low = sideways()
            Text(title, color = Mild.t, fontSize = if (low) 20.sp else 26.sp, fontWeight = FontWeight.Black, lineHeight = if (low) 25.sp else 32.sp,
                 textAlign = TextAlign.Center, maxLines = if (low) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (artist.isNotBlank()) Text(artist, color = if (onArtist != null) colors?.accent ?: Mild.PINK else Mild.t(0.72f),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).then(if (onArtist != null) Modifier.clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onArtist).semantics { contentDescription = "Open the artist $artist" } else Modifier))
                if (rest.isNotEmpty()) Text((if (artist.isNotBlank()) " · " else "") + rest, color = Mild.t(0.62f), fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
    // On its side: a cover the height leaves room for, its name and the
    // buttons under it, all in the left pane without scrolling. The moving
    // cover plays in the same place, rounded as the still one.
    if (sideways()) Column(Modifier.fillMaxWidth().padding(top = top - 44.dp, bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(116.dp)) {
            still(Modifier.fillMaxSize())
            motion?.invoke(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)))
        }
        names(Modifier.padding(top = 8.dp))
    } else if (motion != null) Box(Modifier.fillMaxWidth()) {
        // A little taller than wide, as Apple's: the foot it fades out over
        // is where the title sits.
        motion(Modifier.fillMaxWidth().aspectRatio(0.84f)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.55f to Color.Black, 0.97f to Color.Transparent), blendMode = BlendMode.DstIn)
            })
        names(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp))
    } else Column(Modifier.fillMaxWidth().padding(top = top + 6.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        still(Modifier.fillMaxWidth(0.62f).aspectRatio(1f).padding(bottom = 16.dp))
        names(Modifier)
    }
}

/** Play and Shuffle, side by side and even, as Apple Music puts them under an album -- in the cover's colour where there is one. */
@Composable
fun PlayShuffle(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier, colors: AlbumColors? = null, more: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (colors == null) {
            SmallButton("Play", primary = true, icon = Icons.playFill, modifier = Modifier.weight(1f), onClick = onPlay)
            SmallButton("Shuffle", icon = Icons.shuffle, modifier = Modifier.weight(1f), onClick = onShuffle)
        } else {
            Tinted("Play", Icons.playFill, colors.accent, colors.onAccent, Modifier.weight(1f), onPlay)
            Tinted("Shuffle", Icons.shuffle, colors.accent.copy(alpha = 0.16f), colors.accent, Modifier.weight(1f), onShuffle)
        }
        more()
    }
}

@Composable
private fun Tinted(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, bg: Color, ink: Color, modifier: Modifier,
                   onClick: () -> Unit) =
    Row(modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(bg).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Glyph(icon, 16.dp, ink, Modifier.padding(end = 7.dp))
        Text(label, color = ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
