package lyrics.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import lyrics.viewer.LocalInkLight

/*
 * Android TV, from 0xEEF's change: the rail, the split Now Playing, the ring
 * around what the remote is on, and the remote's keys.
 */

/** Whether the app is worked by a remote. Decided once, at the root ([tvNow]). */
val LocalTv = staticCompositionLocalOf { false }

@Composable
@ReadOnlyComposable
fun isTv(): Boolean = LocalTv.current

/** A TV says so itself. A computer without a touchscreen is not one; a box that says nothing has the TV mode switch. */
fun tvDevice(ctx: Context): Boolean =
    ctx.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

/** A TV always; anything else with TV mode on ([wanted]), while its screen is wide. */
@Composable
fun tvNow(wanted: Boolean): Boolean {
    val ctx = LocalContext.current
    val c = LocalConfiguration.current
    return remember(c.uiMode) { tvDevice(ctx) } || wanted && c.screenWidthDp > c.screenHeightDp
}

/** The width of a cover in a TV's shelves and grids: read from the sofa, and still more than one row to a screen. */
@Composable
@ReadOnlyComposable
fun tvCard(): Dp = (LocalConfiguration.current.screenHeightDp * 0.22f).coerceIn(160f, 240f).dp

// ---------------------------------------------------------------- the ring

/**
 * What the remote is on in one window. The ring around it is drawn over the
 * window ([RingLayer]), not by the control: it stands off the control's edge,
 * where the control's own rounded clip would cut it away.
 */
class Rings {
    internal var held by mutableStateOf<RingNode?>(null)
    internal var over: LayoutCoordinates? = null
}

val LocalRings = staticCompositionLocalOf<Rings?> { null }

/** The app's indication on a TV, so every control wears the ring without being told to. */
object TvRing : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource) = RingNode(interactionSource, false)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 1
}

/** The same as a circle, for the round buttons. */
object TvRingRound : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource) = RingNode(interactionSource, true)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 2
}

class RingNode(private val source: InteractionSource, internal val round: Boolean) : Modifier.Node(),
    DrawModifierNode, GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var at: LayoutCoordinates? = null
    private var on = false
    private var rings: Rings? = null

    override fun onAttach() {
        rings = currentValueOf(LocalRings)
        coroutineScope.launch {
            source.interactions.collect {
                when (it) {
                    is FocusInteraction.Focus -> { on = true; rings?.held = this@RingNode; invalidateDraw() }
                    is FocusInteraction.Unfocus -> { on = false; leave(); invalidateDraw() }
                }
            }
        }
    }
    override fun onDetach() { on = false; leave(); at = null }
    /** The page it is on is light. Now Playing is dark in either theme. */
    internal val light: Boolean get() = isAttached && currentValueOf(LocalInkLight)
    private fun leave() { rings?.let { if (it.held === this) it.held = null } }
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) { at = coordinates; invalidateDraw() }

    /** Where it stands in the ring layer; null when it is not in that window, or out of sight. */
    internal fun place(over: LayoutCoordinates?): Rect? {
        val me = at?.takeIf { it.isAttached } ?: return null
        if (over == null || !over.isAttached || over.findRootCoordinates() !== me.findRootCoordinates()) return null
        return over.localBoundingBoxOf(me).takeIf { it.width > 0f && it.height > 0f }
    }

    /** In a window without a ring layer (a drop-down) the ring stands inside the control. */
    override fun ContentDrawScope.draw() {
        drawContent()
        if (on && at?.isAttached == true && place(rings?.over) == null) ring(Rect(0f, 0f, size.width, size.height).deflate(2.dp.toPx()), round, light)
    }
}

private fun DrawScope.ring(r: Rect, round: Boolean, light: Boolean) {
    val corner = if (round) r.minDimension / 2 else minOf(r.minDimension / 2, 18.dp.toPx())
    drawRoundRect(if (light) Mild.DARK else Color.White, r.topLeft, Size(r.width, r.height), CornerRadius(corner), Stroke(2.5.dp.toPx()))
}

/** The ring, over everything in its window. It looks each frame where the control is, so it goes with a scroll. */
@Composable
fun RingLayer(rings: Rings, modifier: Modifier) {
    var at by remember { mutableStateOf<Rect?>(null) }
    val held = rings.held
    val here = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(held) {
        at = null
        if (held != null) while (true) withFrameNanos { at = held.place(rings.over) }
    }
    Canvas(modifier.onGloballyPositioned { rings.over = it }) {
        // Asked again here: the frame's layout has moved it since.
        // Off the control's edge, but never off the screen's; and only in the window the remote is in.
        if (here && at != null && held != null) held.place(rings.over)?.let {
            val o = it.inflate(4.dp.toPx()); val e = 2.dp.toPx()
            ring(Rect(maxOf(o.left, e), maxOf(o.top, e), minOf(o.right, size.width - e), minOf(o.bottom, size.height - e)), held.round, held.light)
        }
    }
}

/** What a window of its own (a dialog, a panel) needs on a TV: a ring layer, and the remote on its first control. */
@Composable
fun TvWindow(content: @Composable () -> Unit) {
    if (!isTv()) { content(); return }
    val rings = remember { Rings() }
    val focus = LocalFocusManager.current
    var any by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(2) { withFrameNanos { } }
        if (!any) focus.moveFocus(FocusDirection.Next)
    }
    // The OK that opened the window by being held is still down: its repeats and its release are not for what is in here.
    val fresh = remember { booleanArrayOf(false) }
    Box(Modifier.onFocusChanged { any = it.hasFocus }.onPreviewKeyEvent { ev ->
        if (ev.isOk && ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) fresh[0] = true
        ev.isOk && !fresh[0]
    }, propagateMinConstraints = true) {
        CompositionLocalProvider(LocalRings provides rings) { content() }
        RingLayer(rings, Modifier.matchParentSize())
    }
}

// ---------------------------------------------------------------- the remote's keys

/** For what is clickable only to take a tap (a shade, a panel's ground): the remote passes it by. */
fun Modifier.noFocus(): Modifier = focusProperties { canFocus = false }

val KeyEvent.isOk: Boolean get() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/** A finger's long press, for the remote: a held OK, or its menu key. What the row does for an OK is then not done. */
@Composable
fun Modifier.tvHeld(open: () -> Unit): Modifier {
    if (!isTv()) return this
    val held = remember { booleanArrayOf(false) }
    return this.onPreviewKeyEvent { ev ->
        val down = ev.type == KeyEventType.KeyDown
        val again = ev.nativeKeyEvent.repeatCount > 0
        when {
            ev.key == Key.Menu -> { if (down && !again) open(); true }
            !ev.isOk -> false
            down && again -> { if (!held[0]) { held[0] = true; open() }; true }
            down -> { held[0] = false; false }
            else -> held[0].also { held[0] = false }
        }
    }
}

/** A row and the ⋯ inside it. The remote's search never looks inside what it stands on, so the way in and out is said here. */
class TvRow { internal val row = FocusRequester(); internal val more = FocusRequester() }

@Composable
fun tvRow(): TvRow? = if (isTv()) remember { TvRow() } else null

/** The row's side of [TvRow]: right goes to the ⋯, and what is behind it opens as with [tvHeld]. */
@Composable
fun Modifier.tvRow(at: TvRow?, open: () -> Unit): Modifier =
    if (at == null) this else this.tvHeld(open).focusRequester(at.row).focusProperties { right = at.more }

/** The ⋯'s side: left goes back to its row. */
fun Modifier.tvMore(at: TvRow?): Modifier =
    if (at == null) this else this.focusRequester(at.more).focusProperties { left = at.row }

/** Something only a finger worked (a slider, the scrub bar): on a TV the remote can stand on it, and [onKey] gets its keys. */
@Composable
fun Modifier.tvKeys(onKey: (KeyEvent) -> Boolean): Modifier {
    if (!isTv()) return this
    val source = remember { MutableInteractionSource() }
    return this.onKeyEvent { it.type == KeyEventType.KeyDown && onKey(it) }.indication(source, TvRing).focusable(true, source)
}

/** A row's drag handle: OK picks the row up, up and down move it, OK puts it down. */
@Composable
fun Modifier.tvHandle(held: Boolean, hold: (Boolean) -> Unit, move: (Int) -> Unit): Modifier =
    if (!isTv()) this else this.onFocusChanged { if (held && !it.isFocused) hold(false) }.tvKeys { ev ->
        when {
            ev.isOk -> { hold(!held); true }
            held && ev.key == Key.DirectionUp -> { move(-1); true }
            held && ev.key == Key.DirectionDown -> { move(1); true }
            else -> false
        }
    }

/** Text has nothing for the remote to stand on: with no control further up or down, those keys scroll [state] instead. */
@Composable
fun Modifier.tvScroll(state: ScrollState): Modifier {
    if (!isTv()) return this
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    return this.onKeyEvent { ev ->
        val down = ev.key == Key.DirectionDown
        if (ev.type != KeyEventType.KeyDown || !down && ev.key != Key.DirectionUp) return@onKeyEvent false
        if (if (down) !state.canScrollForward else !state.canScrollBackward) return@onKeyEvent false
        if (!focus.moveFocus(if (down) FocusDirection.Down else FocusDirection.Up))
            scope.launch { state.animateScrollBy(state.viewportSize * if (down) 0.5f else -0.5f) }
        true
    }
}

/** The ring around a text field's whole box, while the field in it ([source]) has the remote. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Modifier.tvRing(source: InteractionSource): Modifier {
    if (!isTv()) return this
    val view = remember { BringIntoViewRequester() }
    val on by source.collectIsFocusedAsState()
    // The field asks only for its own line; the box around it should not stay cut off.
    LaunchedEffect(on) { if (on) { withFrameNanos { }; view.bringIntoView() } }
    return this.bringIntoViewRequester(view).indication(source, TvRing)
}

/**
 * A text field takes every key. On a TV up and down step out of it, and Back
 * lets go of it before it leaves the page; left and right still move the cursor.
 */
@Composable
fun Modifier.tvField(): Modifier {
    if (!isTv()) return this
    val focus = LocalFocusManager.current
    val ime = LocalSoftwareKeyboardController.current
    var held by remember { mutableStateOf(false) }
    // With nothing under the field to go to, the next Back is the page's.
    var stays by remember { mutableStateOf(false) }
    fun leave(to: FocusDirection): Boolean { ime?.hide(); return focus.moveFocus(to) }
    if (held && !stays) BackHandler { stays = !leave(FocusDirection.Down) }
    return this.onFocusChanged { held = it.isFocused; if (!held) stays = false }.onPreviewKeyEvent { ev ->
        val to = when (ev.key) { Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down; else -> return@onPreviewKeyEvent false }
        if (ev.type == KeyEventType.KeyDown) leave(to)
        true
    }
}

// ---------------------------------------------------------------- what a TV leaves out of Android

/** Open one of Android's own screens; many TVs lack some of them. */
fun Context.show(intent: Intent) {
    try { startActivity(intent) }
    catch (_: ActivityNotFoundException) { Toast.makeText(this, "This device has no screen for that", Toast.LENGTH_LONG).show() }
}

/** Open the file picker, which many TVs do not have. */
fun <I> ActivityResultLauncher<I>.pick(ctx: Context, what: I) {
    try { launch(what) }
    catch (_: ActivityNotFoundException) { Toast.makeText(ctx, "This device has no file picker", Toast.LENGTH_LONG).show() }
}
