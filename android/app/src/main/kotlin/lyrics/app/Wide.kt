package lyrics.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A phone on its side: plenty of width and some 330 dp of height, so what is
 * stacked upright goes side by side. A tablet has the height to stack, and a
 * narrow split-screen window has not the width to put anything beside. A TV
 * takes the same layouts whatever size it says it is.
 */
@Composable
@ReadOnlyComposable
fun sideways(): Boolean {
    if (isTv()) return true
    val c = LocalConfiguration.current
    return c.screenWidthDp > c.screenHeightDp && c.screenHeightDp < 600 && c.screenWidthDp >= 480
}

/** How much of Now Playing its controls take on a phone on its side; the rest is the words'. */
const val CONTROLS_SHARE = 0.42f

/** The system bars and the cutout, without the keyboard: what a fixed bar or a page's edge keeps clear of. */
val edges: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** A sliding row's far end fades out while there is more past it, instead of being cut off against what stands beside it. */
fun Modifier.endFade(more: () -> Boolean, band: Dp = 32.dp): Modifier =
    this.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (more()) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - band.toPx(), endX = size.width),
                                 blendMode = BlendMode.DstIn)
        }

/**
 * A list's rows: one under another, or [two] abreast on a phone on its side,
 * where each is then as wide as it is upright. Read across, then down.
 */
fun <T> LazyListScope.rows(list: List<T>, two: Boolean, key: (Int, T) -> Any, row: @Composable (Int, T) -> Unit) {
    if (!two) { itemsIndexed(list, key = key) { i, t -> row(i, t) }; return }
    items((list.size + 1) / 2, key = { key(it * 2, list[it * 2]) }) { r ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            for (i in r * 2..r * 2 + 1) Box(Modifier.weight(1f)) { list.getOrNull(i)?.let { row(i, it) } }
        }
    }
}

/**
 * An album's page: its cover and buttons over its songs, or on a phone on its
 * side beside them, so the songs are there without scrolling a cover away.
 * [top] is how far the page's back row reaches down the screen.
 */
@Composable
fun AlbumPanes(top: Dp, bottom: Dp, head: @Composable () -> Unit, songs: LazyListScope.() -> Unit) {
    if (!sideways()) LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom)) {
        item { head() }
        songs()
    } else Row(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth(0.4f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = bottom)) { head() }
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(top = top, bottom = bottom), content = songs)
    }
}
