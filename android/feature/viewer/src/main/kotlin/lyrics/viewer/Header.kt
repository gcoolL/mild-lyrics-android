package lyrics.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Artwork, title and artist, above the words.
 *
 * Ported from `_paint_header` in `aligner/lyrics_gui.py`: a rounded-rect
 * thumbnail, the title in ExtraBold, the artist in Medium, featured artists
 * under that, a 3px progress bar and a scrim over the top of the column.
 *
 * The desktop's marquee -- `_scroll_text`, which holds 1.7s at each end -- is
 * not here. A phone header is one line of a song title at a size a phone sets
 * it at, and it ellipsizes; the marquee exists because the desktop puts the
 * title in a box half the window wide next to a cover panel.
 */
@Composable
fun NowPlayingHeader(
    title: String,
    artist: String,
    featured: String,
    cover: Bitmap?,
    position: Double,
    length: Double,
    modifier: Modifier = Modifier,
    onScrub: ((Double) -> Unit)? = null,
    /**
     * Where everything that is not the song goes.
     *
     * The desktop keeps which player it follows, which renderer is drawing and
     * what every source said behind a menu, and shows a cover, a title and a
     * bar. The port had all of it stacked down the screen in blue text, which
     * is four lines of diagnostics between the reader and the words.
     */
    onMore: (() -> Unit)? = null,
    /** A soft glow around the cover -- `art_halo`. */
    halo: Boolean = false,
    /** Seconds this song is drawn early or late on this phone, shown as a chip when not zero. */
    offsetNote: String = "",
    /** `view_mode` compact: a small cover and no progress row, for more words on screen. */
    compact: Boolean = false,
    /** `volume_bar`: a slim volume slider under the progress bar. */
    volume: Boolean = false,
    /** The record's animated cover, drawn over the still one while it plays. */
    motion: (@Composable (Modifier) -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (cover != null) {
                Box {
                Image(
                    bitmap = cover.asImageBitmap(),
                    contentDescription = "Album cover",
                    contentScale = ContentScale.Crop,
                    // Bigger than a notification's thumbnail on purpose: the
                    // desktop gives the cover a whole panel, and on a phone
                    // the artwork is most of what makes the screen the song's
                    // rather than the app's.
                    modifier = Modifier
                        .size(if (compact) 44.dp else 72.dp)
                        .then(if (halo) Modifier.shadow(18.dp, RoundedCornerShape(10.dp),
                            ambientColor = Color.White, spotColor = Color.White) else Modifier)
                        .clip(RoundedCornerShape(10.dp)),
                )
                motion?.invoke(Modifier.matchParentSize().clip(RoundedCornerShape(10.dp)))
                }
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title.ifEmpty { "Nothing playing" },
                    color = Color(0xFFEAEAEA),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (artist.isNotEmpty()) Text(
                    text = artist,
                    color = Color(0xFFEAEAEA).copy(alpha = 0.52f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (featured.isNotEmpty()) Text(
                    text = featured,
                    color = Color(0xFFEAEAEA).copy(alpha = 0.38f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (offsetNote.isNotEmpty()) Text(
                    text = offsetNote,
                    color = Color(0xFF7FD1FF).copy(alpha = 0.8f),
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
            if (onMore != null) Text(
                "\u22ef",
                color = Color(0xFFEAEAEA).copy(alpha = 0.55f),
                fontSize = 22.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(onClickLabel = "More: player, sources, settings, library") { onMore() }
                    // 48dp of target for a glyph a third of that, which is
                    // Android's minimum and not negotiable on a phone.
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        if (!compact) {
            Spacer(Modifier.height(8.dp))
            ProgressBar(position, length, onScrub)
        }
        if (volume) VolumeBar()
    }
}

/**
 * The phone's media volume, as a slim bar -- the desktop's volume slider. It
 * follows the hardware buttons too, read back a few times a second.
 */
@Composable
private fun VolumeBar() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val audio = remember { ctx.getSystemService(android.media.AudioManager::class.java) }
    val max = remember { audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var level by remember { mutableStateOf(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)) }
    LaunchedEffect(Unit) {
        while (true) {
            level = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            kotlinx.coroutines.delay(500)
        }
    }
    androidx.compose.material3.Slider(
        value = level.toFloat() / max,
        onValueChange = {
            level = (it * max).toInt()
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, level, 0)
        },
        modifier = Modifier.fillMaxWidth().height(24.dp)
            .semantics { contentDescription = "Volume" },
        colors = androidx.compose.material3.SliderDefaults.colors(
            thumbColor = Color(0xFFEAEAEA), activeTrackColor = Color(0xFFEAEAEA).copy(alpha = 0.6f),
            inactiveTrackColor = Color(0xFFEAEAEA).copy(alpha = 0.15f)),
    )
}

/**
 * The 3px bar, and a drag along it that scrubs.
 *
 * Committed on release rather than continuously, as the desktop's
 * `mouseReleaseEvent` does: a player asked to seek sixty times a second while
 * a finger moves spends the whole drag flushing its pipeline.
 */
@Composable
private fun ProgressBar(position: Double, length: Double,
                        onScrub: ((Double) -> Unit)?) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    var width by remember { mutableStateOf(1f) }
    val frac = if (length > 0) (position / length).coerceIn(0.0, 1.0).toFloat() else 0f
    val shown = dragging ?: frac

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp)
            .then(
                if (onScrub == null) Modifier
                else Modifier.scrubbable(
                    onWidth = { width = it },
                    onMove = { dragging = (it / width).coerceIn(0f, 1f) },
                    onDone = {
                        dragging?.let { onScrub(it * length) }
                        dragging = null
                    },
                )
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(3.dp)
            .background(Color(0xFFEAEAEA).copy(alpha = 0.18f)))
        Box(Modifier.fillMaxWidth(shown).height(3.dp)
            .background(Color(0xFFEAEAEA).copy(alpha = 0.82f)))
    }
}

/** The scrim under the header, so the column can scroll beneath it. */
fun headerScrim(): Brush = Brush.verticalGradient(
    0f to Color(0xFF07070A).copy(alpha = 0.82f),
    1f to Color(0xFF07070A).copy(alpha = 0f),
)
