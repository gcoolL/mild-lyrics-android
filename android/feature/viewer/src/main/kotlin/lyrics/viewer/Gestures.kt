package lyrics.viewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * The touch the desktop never had.
 *
 * `renderers.py` says so outright at `Amll`: AMLL's own drag engine was not
 * ported because the desktop has no touch at all -- no QTouchEvent, no
 * gestures. So every one of these is net-new work, built on the one thing the
 * renderers DO leave behind: `lineRects` in content space, and `lineAt` to
 * turn a point into a line.
 *
 * **One gesture handler, not four.** The first version of this had the taps in
 * one `pointerInput`, the pan and pinch in a second and the fling in a third.
 * Modifiers see the pointer stream in order and the first one to consume a
 * change ends it for the rest, so the pan handler ate every move before the
 * fling handler could measure one -- the column scrolled while a finger was
 * down and then stopped dead on release, and a fast flick did nothing at all.
 * Everything a finger can do is decided here, in one pass, where the states
 * are mutually exclusive by construction.
 */

/** A horizontal drag that reports where it is and commits on release. */
fun Modifier.scrubbable(
    onWidth: (Float) -> Unit,
    onMove: (Float) -> Unit,
    onDone: () -> Unit,
): Modifier = this.pointerInput(Unit) {
    onWidth(size.width.toFloat())
    awaitEachGesture {
        val down = awaitFirstDown()
        onWidth(size.width.toFloat())
        onMove(down.position.x)
        drag(down.id) { onMove(it.position.x) }
        onDone()
    }
}

/**
 * The lyric column's own gestures.
 *
 * [onScroll] is handed a delta in pixels and is expected to move the column
 * and set the "the reader is doing this" hold, exactly as the desktop's
 * `wheelEvent` does with `userScrollUntil`. [onFling] is handed the velocity
 * at RELEASE in pixels a second. [onDown] runs as a finger lands and says
 * whether it caught something still moving; a touch that only stops a fling
 * is not also a tap or a long press, as on any Android list.
 *
 * [onTap] runs as the finger lifts, not once it is sure that no second tap
 * follows: held back that long (0.3 s) every tapped line felt slow to answer.
 * A second one beside it in that time is [onDoubleTap], whose caller takes
 * back what the first did.
 */
fun Modifier.lyricGestures(
    key: Any? = Unit,
    onDown: () -> Boolean = { false },
    onScroll: (Float) -> Unit,
    onFling: (Float) -> Unit,
    onTap: (Float, Float) -> Unit,
    onLongPress: (Float, Float) -> Unit,
    onDoubleTap: () -> Unit,
    onPinch: (Float) -> Unit,
    onPinchDone: () -> Unit = {},
): Modifier = this.pointerInput(key) {
    val slop = viewConfiguration.touchSlop
    val longPress = viewConfiguration.longPressTimeoutMillis
    val doubleTap = viewConfiguration.doubleTapTimeoutMillis
    // Beside it: two lines tapped one after the other are two taps.
    val beside = 48.dp.toPx()
    var tapAt = -1L
    var tapped = Offset.Zero

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val again = tapAt >= 0 && down.uptimeMillis - tapAt <= doubleTap && (down.position - tapped).getDistance() <= beside
        tapAt = -1L
        // The rest of this finger is nobody's.
        if (again) { onDoubleTap(); return@awaitEachGesture }
        val caught = onDown()
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)

        var travelled = 0f
        var dragging = false
        var pinching = false
        var pinchSize = 0f
        var fired = false          // a long press already went out
        var upAt = down.uptimeMillis

        // The long press is a RACE against the first movement, which is why
        // the whole loop sits inside a timeout that is dropped the moment the
        // finger travels far enough to be a drag.
        var waiting = true
        while (waiting) {
            val event = if (!dragging && !pinching && !fired && !caught)
                withTimeoutOrNull(longPress) { awaitPointerEvent() }
            else awaitPointerEvent()

            if (event == null) {
                // Held still for long enough: that is a press, and the rest of
                // this gesture belongs to whatever it opened.
                fired = true
                onLongPress(down.position.x, down.position.y)
                continue
            }

            val alive = event.changes.filter { it.pressed }
            if (alive.isEmpty() || event.changes.any { it.changedToUp() && alive.isEmpty() }) {
                waiting = false
                upAt = event.changes.maxOf { it.uptimeMillis }
                continue
            }
            if (alive.size >= 2) {
                // Two fingers: the type size, and nothing else. A pan taken
                // from the centroid at the same time sizes the type and
                // scrolls the column at once, which reads as neither.
                val zoom = event.calculateZoom()
                val size = event.calculateCentroidSize()
                if (!pinching && abs(size - pinchSize) > slop) {
                    pinching = true
                    pinchSize = size
                }
                if (pinching && zoom != 1f) {
                    onPinch(zoom)
                    event.changes.forEach { it.consume() }
                }
                continue
            }
            if (pinching) continue

            val ch: PointerInputChange = alive.first()
            tracker.addPosition(ch.uptimeMillis, ch.position)
            val dy = ch.positionChange().y
            travelled += dy
            if (!dragging && abs(travelled) > slop) dragging = true
            if (dragging && !fired) {
                onScroll(dy)
                ch.consume()
            }
            if (!ch.pressed) waiting = false
        }

        if (pinching) { onPinchDone(); return@awaitEachGesture }
        if (fired) return@awaitEachGesture
        if (dragging) {
            val v = tracker.calculateVelocity().y
            if (abs(v) > 120f) onFling(v)
            return@awaitEachGesture
        }
        if (caught) return@awaitEachGesture

        // Neither a drag nor a press: a tap.
        tapAt = upAt
        tapped = down.position
        onTap(down.position.x, down.position.y)
    }
}
