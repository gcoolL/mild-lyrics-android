package lyrics.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.edit.Bar

/**
 * The drag bar: one equal slice per syllable of the armed row, and a finger
 * drawn across them in time with the song.
 *
 * On a phone the finger IS the pointer, and there is no hover and no visible
 * cursor -- so every time the finger crosses into a new slice the phone ticks.
 * That tick is the feedback a mouse user gets free from watching the pointer.
 * A second finger cancels the pass, as Escape does on the desktop.
 * [low], on a phone on its side: smaller slices, so a long row is seen whole.
 */
@Composable
fun SyncBar(state: EditorState, transport: Transport, modifier: Modifier = Modifier, low: Boolean = false) {
    val row = state.armed
    val g = row?.let { state.doc.group(it.first, it.second) }
    val syls = g?.syls.orEmpty()
    val haptic = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val pass = state.sweep.pass
    @Suppress("UNUSED_EXPRESSION") state.version

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(density) { maxWidth.toPx() }
        val bar = remember(syls.size, widthPx, low) {
            with(density) {
                Bar(width = widthPx.toDouble(), pad = 12.dp.toPx().toDouble(), gap = 4.dp.toPx().toDouble(),
                    cellH = (if (low) 40.dp else 52.dp).toPx().toDouble(), cell = (if (low) 56.dp else 64.dp).toPx().toDouble(),
                    minCell = 48.dp.toPx().toDouble(), top = 8.dp.toPx().toDouble()).layout(syls.size)
            }
        }
        val heightDp = with(density) { bar.height().toFloat().toDp() }
        val live = Ed.accent
        val timed = Ed.chipHigh
        val plain = Ed.chip
        val onAccent = Ed.onAccent
        val inkText = Ed.text
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(heightDp.coerceAtLeast(if (low) 56.dp else 76.dp))
                .semantics { contentDescription = "Drag sync bar: draw a finger across the syllables as they are sung" }
                .pointerInput(syls.size, row) {
                    if (row == null || syls.isEmpty()) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val k0 = bar.cellAt(down.position.x.toDouble(), down.position.y.toDouble()) ?: return@awaitEachGesture
                        if (!transport.live) {
                            state.said = "start the song first, then drag"
                            return@awaitEachGesture
                        }
                        state.sweepBegin(k0, transport)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        while (true) {
                            val ev = awaitPointerEvent()
                            if (ev.changes.size > 1) {
                                state.sweepCancel()
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                break
                            }
                            val c = ev.changes.first()
                            if (!c.pressed) {
                                state.sweepDone(transport)
                                break
                            }
                            if (c.positionChange() != Offset.Zero) {
                                val k = bar.cellAt(c.position.x.toDouble(), c.position.y.toDouble()) ?: continue
                                if (state.sweepTo(k, k0, transport))
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                c.consume()
                            }
                        }
                    }
                }
        ) {
            for ((k, cell) in bar.cells.withIndex()) {
                val s = syls.getOrNull(k) ?: continue
                val on = pass != null && k == pass.at
                val swept = pass != null && k in pass.stamped
                val fill = when {
                    on -> live
                    swept -> live.copy(alpha = 0.45f)
                    s.timed -> timed
                    else -> plain
                }
                drawRoundRect(fill, Offset(cell.left.toFloat(), cell.top.toFloat()),
                    Size(cell.width.toFloat(), cell.height.toFloat()), CornerRadius(10.dp.toPx()))
                val text = measurer.measure(s.text, TextStyle(
                    color = if (on) onAccent else inkText,
                    fontSize = if (low) 13.5.sp else 15.sp, fontWeight = FontWeight.SemiBold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = (cell.width - 8.dp.toPx()).toInt().coerceAtLeast(1)))
                drawText(text, topLeft = Offset(
                    (cell.left + (cell.width - text.size.width) / 2).toFloat(),
                    (cell.top + (cell.height - text.size.height) / 2).toFloat()))
            }
        }
    }
}
