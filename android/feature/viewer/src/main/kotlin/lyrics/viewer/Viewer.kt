package lyrics.viewer

import androidx.compose.foundation.verticalScroll
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.syllables.Row

/**
 * The lyrics screen.
 *
 * Edge to edge, with the background drawn UNDER the cutout and everything that
 * says anything kept inside `safeDrawing`. That is the look the plan asks for
 * and it is also the only arrangement that is right on both a phone with a
 * notch and one without: the artwork bleeds, the words never do.
 *
 * The layout follows the width. Compact -- a phone held upright -- stacks the
 * header over the column, which is the arrangement the brief asks for by name.
 * Anything wider puts the cover panel beside the words, which is the desktop's
 * own layout and the reason `panel` and `art_side` are settings at all.
 */
@Composable
fun Viewer(
    rows: List<Row>,
    position: Double,
    set: Settings,
    title: String,
    artist: String,
    featured: String = "",
    length: Double = 0.0,
    cover: Bitmap? = null,
    wall: Bitmap? = null,
    credits: List<String> = emptyList(),
    trackId: String = "",
    now: Double = 0.0,
    palette: List<androidx.compose.ui.graphics.Color> = FALLBACK_PALETTE,
    onSeek: ((Double) -> Unit)? = null,
    onToggle: (() -> Unit)? = null,
    onLongPress: ((Int, String) -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
    /** Opens the sheet that holds everything which is not the song. */
    onMore: (() -> Unit)? = null,
    /**
     * What to say when there are no words, and why there are none.
     *
     * The desktop puts "Loading lyrics…" on the screen while it walks and says
     * so plainly when nobody has the song. The port used to stand a bundled
     * TTML in the gap instead, which looks exactly like a song the reader did
     * not ask for and says nothing about what is happening.
     */
    saying: String = "",
    why: String = "",
    /** What the reader can DO about an empty screen: retry, search by hand, import. */
    actions: (@Composable () -> Unit)? = null,
    /** "+0.20 s here" when this song or this output has its own offset. */
    offsetNote: String = "",
    /** Each credited person's round picture, by name, for beside their credit. */
    creditFaces: List<Pair<String, Bitmap>> = emptyList(),
    /** Each credit's links as (text, page), by credit. */
    creditLinks: List<List<Pair<String, String>>> = emptyList(),
    /** Review marks are on: draw with the review renderer where one is set. */
    reviewing: Boolean = false,
    /** The record's animated cover, where there is one and it is wanted. */
    motion: (@Composable (Modifier) -> Unit)? = null,
) {
    val drawAs = if (reviewing && set.reviewRenderer != "keep") set.reviewRenderer else null
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val calmNow = androidx.compose.runtime.remember(ctx) { reducedMotion(ctx) }

    Box(Modifier.fillMaxSize()) {
        // Under the cutout on purpose.
        Background(
            mode = set.bg, cover = cover, wall = wall,
            dim = set.bgDim, motion = if (calmNow) 0f else set.bgMotion, now = now,
            mesh = MeshLook(set.meshStyle, set.meshTint, set.meshSpread,
                            palette.take(set.meshColors.coerceAtLeast(1))),
            fade = if (calmNow) 0f else set.bgFade,
        )

        val inside = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp)

        if (wide && set.panel) {
            Row(inside) {
                val panel: @Composable () -> Unit = {
                    Column(Modifier.width(280.dp).padding(end = 20.dp)) {
                        NowPlayingHeader(title, artist, featured, cover,
                                         position, length, onScrub = onSeek,
                                         onMore = onMore, halo = set.artHalo,
                                         offsetNote = offsetNote,
                                         compact = set.viewMode == "compact",
                                         volume = set.volumeBar, motion = motion)
                        header?.invoke()
                    }
                }
                if (set.artSide == "left") panel()
                Box(Modifier.weight(1f)) {
                    if (saying.isNotEmpty()) Saying(saying, why, actions)
                    else LyricColumn(rows, position, set, palette,
                                     modifier = Modifier.fillMaxSize(),
                                     credits = credits, trackId = trackId,
                                     onSeek = onSeek, onToggle = onToggle,
                                     onLongPress = onLongPress, creditFaces = creditFaces, creditLinks = creditLinks,
                                     renderer = drawAs)
                }
                if (set.artSide != "left") panel()
            }
        } else {
            Column(inside) {
                NowPlayingHeader(title, artist, featured, cover, position,
                                 length, onScrub = onSeek, onMore = onMore,
                                 halo = set.artHalo, offsetNote = offsetNote,
                                 compact = set.viewMode == "compact",
                                 volume = set.volumeBar, motion = motion)
                header?.invoke()
                Spacer(Modifier.height(8.dp))
                if (saying.isNotEmpty()) Saying(saying, why, actions)
                else LyricColumn(rows, position, set, palette,
                                 modifier = Modifier.fillMaxSize(),
                                 credits = credits, trackId = trackId,
                                 onSeek = onSeek, onToggle = onToggle,
                                 onLongPress = onLongPress, creditFaces = creditFaces, creditLinks = creditLinks,
                                     renderer = drawAs)
            }
        }
    }
}

/**
 * The words' place when there are no words.
 *
 * Set in the lyric face and roughly where the first line would be, so the
 * screen does not rearrange itself the moment the document lands.
 */
@Composable
private fun Saying(saying: String, why: String, actions: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxSize().padding(top = 40.dp)
            .verticalScroll(androidx.compose.foundation.rememberScrollState()),
    ) {
        androidx.compose.material3.Text(
            saying,
            color = androidx.compose.ui.graphics.Color(0xFFEAEAEA).copy(alpha = 0.72f),
            fontSize = 22.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
        )
        // Selectable: it can carry Spotify ids worth copying out.
        if (why.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer {
            androidx.compose.material3.Text(
                why,
                color = androidx.compose.ui.graphics.Color(0xFFEAEAEA).copy(alpha = 0.38f),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (actions != null) Box(Modifier.padding(top = 18.dp)) { actions() }
    }
}
