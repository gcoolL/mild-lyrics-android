package lyrics.app

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A sheet from the bottom, in place of Material's: that one handed a scroll to
 * the sheet whenever the sheet was still moving (so the list would not move),
 * closed once it had been dragged 56 dp down even when it was being pulled back
 * up at the release, and settled a quick flick back open.
 *
 * Here the list always scrolls when the sheet is still; a drag down from the
 * list's top, or anywhere outside a list, moves the sheet. At the release the
 * finger's last direction decides: moving up keeps it, a flick down closes it,
 * and a slow release closes it only past a third of its height.
 *
 * On a phone on its side it is a panel the whole height of a side instead,
 * dragged back out the way it came: from the bottom it had five rows' room and
 * covered everything. [overWords]: from the left, over Now Playing's controls,
 * so the words beside them stay in sight; else from the right.
 */
@Composable
fun MildSheet(onClose: () -> Unit, color: Color = Mild.sheet, overWords: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val side = sideways()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // Its size along the way it moves: its height, or its width as a side panel.
    var height by remember { mutableIntStateOf(0) }
    // How far out of its open place the sheet is, in px; it starts out of sight.
    var off by remember { mutableFloatStateOf(Float.NaN) }
    var moving by remember { mutableStateOf<Job?>(null) }
    var closing by remember { mutableStateOf(false) }
    val flick = with(density) { 500.dp.toPx() }
    val back = with(density) { 150.dp.toPx() }

    fun glide(to: Float, v: Float, then: () -> Unit = {}) {
        moving?.cancel()
        moving = scope.launch {
            animate(off, to, v, spring(dampingRatio = 1f, stiffness = if (to > 0f) Spring.StiffnessMediumLow else 500f)) { x, _ -> off = x }
            then()
        }
    }
    fun hide(v: Float) {
        if (closing) return
        closing = true
        glide(height.toFloat(), v.coerceAtLeast(0f)) { onClose() }
    }
    fun hide() = hide(0f)
    fun settle(v: Float) {
        if (closing || off.isNaN()) return
        when {
            v < -back -> glide(0f, v)
            v > flick -> hide(v)
            off > height / 3f -> hide(v)
            else -> glide(0f, v)
        }
    }
    fun drag(d: Float): Float {
        if (closing || off.isNaN()) return 0f
        moving?.cancel(); moving = null
        val was = off
        off = (off + d).coerceIn(0f, height.toFloat())
        return off - was
    }

    val nested = remember {
        object : NestedScrollConnection {
            // Pulled back up: the sheet returns to its place before the list scrolls.
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0f && off > 0f && source == NestedScrollSource.UserInput) Offset(0f, drag(available.y)) else Offset.Zero
            // Pulled down past the list's top: the sheet follows the finger.
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y > 0f && source == NestedScrollSource.UserInput) Offset(0f, drag(available.y)) else Offset.Zero
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (off > 0.5f) { settle(available.y); return available }
                return Velocity.Zero
            }
        }
    }

    if (side) {
        val panel = @Composable {
            Box(Modifier.fillMaxSize()) {
                val shown = if (off.isNaN() || height == 0) 0f else 1f - off / height
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown }.background(Color.Black.copy(alpha = 0.42f))
                    .noFocus().clickable(remember { MutableInteractionSource() }, indication = null) { hide() })
                val out = if (overWords) -1f else 1f
                val inner = if (overWords) RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)
                            else RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
                Box(Modifier.align(if (overWords) Alignment.CenterStart else Alignment.CenterEnd).fillMaxHeight()
                    .onSizeChanged { s ->
                        val first = height == 0
                        height = s.width
                        if (first && off.isNaN()) { off = s.width.toFloat(); glide(0f, 0f) }
                    }
                    .graphicsLayer { translationX = out * if (off.isNaN()) size.width else off }
                    .clip(inner).background(color)
                    // The panel is not the shade behind it: a tap on it goes no further.
                    .noFocus().clickable(remember { MutableInteractionSource() }, indication = null) {}
                    .draggable(rememberDraggableState { d -> drag(d * out) }, Orientation.Horizontal,
                               onDragStopped = { v -> settle(v * out) })
                    .windowInsetsPadding(edges.only(WindowInsetsSides.Vertical +
                        if (overWords) WindowInsetsSides.Start else WindowInsetsSides.End))) {
                    Column(Modifier.width(344.dp).fillMaxHeight().imePadding().padding(top = 14.dp)) { content() }
                    // The handle, on the edge it is pulled by.
                    Box(Modifier.align(if (overWords) Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = 5.dp)
                        .size(4.dp, 32.dp).clip(RoundedCornerShape(2.dp)).background(Mild.t(0.25f)))
                }
            }
        }
        // Drawn in the app's own window, as the Look panel is: a dialog's is
        // measured without the cutout and the bars on older Androids, and a
        // panel on the right stopped short of the edge. A TV has neither, and
        // in a window of its own the remote stays in the panel, and is back
        // where it was when it closes.
        if (isTv()) OwnWindow(::hide) { panel() }
        else { androidx.activity.compose.BackHandler { hide() }; panel() }
        return
    }

    OwnWindow(::hide) {
        Box(Modifier.fillMaxSize()) {
            val shown = if (off.isNaN() || height == 0) 0f else 1f - off / height
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown }.background(Color.Black.copy(alpha = 0.42f))
                .clickable(remember { MutableInteractionSource() }, indication = null) { hide() })
            Column(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = 24.dp).widthIn(max = 640.dp).fillMaxWidth()
                .onSizeChanged { s ->
                    val first = height == 0
                    height = s.height
                    if (first && off.isNaN()) { off = s.height.toFloat(); glide(0f, 0f) }
                }
                .graphicsLayer { translationY = if (off.isNaN()) size.height else off }
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(color)
                .nestedScroll(nested)
                .draggable(rememberDraggableState { d -> drag(d) }, Orientation.Vertical,
                           onDragStopped = { v -> settle(v) })
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
                // The handle.
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp, bottom = 14.dp)
                    .size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Mild.t(0.4f)))
                content()
            }
        }
    }
}

/** A window over the whole screen, with no dim or animation of its own: what is in it draws both. */
@Composable
fun OwnWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { w ->
                w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                w.setDimAmount(0f)
                w.setWindowAnimations(0)
                @Suppress("DEPRECATION") run {
                    w.statusBarColor = android.graphics.Color.TRANSPARENT
                    w.navigationBarColor = android.graphics.Color.TRANSPARENT
                }
                if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
            }
        }
        TvWindow(content)
    }
}
