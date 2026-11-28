package lyrics.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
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
import lyrics.edit.Ops
import kotlin.math.abs
import kotlin.math.hypot

/** One word on the strip: where it is in the document and where in the song. */
private class Block(val line: Int, val voice: Int, val syls: List<Int>, val a: Double, val b: Double, var lane: Int = 0)

/**
 * The strip, as the desktop's new look draws it: a ruler of seconds, the
 * song's loudness where the audio is ours to read, and under it every timed
 * word as a block in lanes -- lines that overlap take a lane each, so an
 * ad-lib over its line is seen sitting over it.
 *
 * The playhead stands a third of the way in and the song runs under it.
 * A tap on a word puts the cursor there; a tap anywhere else seeks; a drag
 * that starts on a word's edge moves that edge; any other drag scrubs, and
 * the song goes there when the finger lifts. Two fingers zoom.
 */
@Composable
fun Waveform(state: EditorState, env: FloatArray?, hz: Int, position: Double, transport: Transport,
             modifier: Modifier = Modifier, note: String? = null) {
    @Suppress("UNUSED_EXPRESSION") state.version
    val doc = state.doc
    var span by remember { mutableDoubleStateOf(8.0) }
    var scrub by remember { mutableStateOf<Double?>(null) }
    val haptic = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val blocks = remember(state.version) {
        val out = mutableListOf<Block>()
        for ((i, ln) in doc.lines.withIndex()) for ((v, g) in ln.groups().withIndex()) for (run in g.words()) {
            val t = run.filter { g.syls[it].timed }
            if (t.isEmpty()) continue
            val a = t.minOf { g.syls[it].start!! }
            val b = t.maxOf { g.syls[it].end ?: g.syls[it].start!! }
            out.add(Block(i, v, run, a, maxOf(b, a + 0.05)))
        }
        // Rows into lanes: each row (line, voice) takes the lowest lane free when it starts.
        val rows = out.groupBy { it.line to it.voice }.values.sortedBy { r -> r.minOf { it.a } }
        val laneEnd = mutableListOf<Double>()
        for (r in rows) {
            val a = r.minOf { it.a }
            val b = r.maxOf { it.b }
            var lane = laneEnd.indexOfFirst { it <= a + 1e-6 }
            if (lane < 0) { lane = laneEnd.size; laneEnd.add(b) } else laneEnd[lane] = b
            r.forEach { it.lane = minOf(lane, 3) }
        }
        out
    }
    val lanes = ((blocks.maxOfOrNull { it.lane } ?: 0) + 1).coerceIn(2, 4)
    val head = position
    // The gesture runs for as long as the strip is up; it reads these fresh.
    val headNow by rememberUpdatedState(position)
    val blocksNow by rememberUpdatedState(blocks)
    val accent = Ed.accent
    val cursor = state.cursor
    val rulerH = 18.dp
    val envH = if (env != null) 44.dp else 22.dp
    val laneH = 22.dp

    Canvas(
        modifier.fillMaxWidth().height(rulerH + envH + laneH * lanes + 6.dp)
            .semantics { contentDescription = "Waveform: tap a word to pick it, drag its edge to move it, drag elsewhere to scrub" }
            .pointerInput(lanes) {
                val reach = 14.dp.toPx()
                val laneTop = (rulerH + envH).toPx()
                val lanePx = laneH.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val w = size.width.toFloat()
                    val head = headNow
                    val blocks = blocksNow
                    val doc = state.doc
                    val from0 = head - span * 0.35
                    fun timeAt(x: Float, from: Double = from0) = from + span * (x / w)
                    fun xOf(t: Double) = ((t - from0) / span * w).toFloat()
                    // An edge under the finger? (block, syllable, 0 = start / 1 = end)
                    var grab: Triple<Block, Int, Int>? = null
                    val lane = ((down.position.y - laneTop) / lanePx).toInt()
                    if (down.position.y >= laneTop) {
                        var best = reach
                        for (bl in blocks) {
                            if (bl.lane != lane) continue
                            val g = doc.group(bl.line, bl.voice) ?: continue
                            for (k in bl.syls) {
                                val s = g.syls[k]
                                if (!s.timed) continue
                                for ((which, t) in listOf(0 to s.start!!, 1 to (s.end ?: s.start!!))) {
                                    val d = abs(xOf(t) - down.position.x)
                                    if (d < best) { best = d; grab = Triple(bl, k, which) }
                                }
                            }
                        }
                    }
                    var moved = false
                    var zooming = false
                    var spread0 = 0f
                    var span0 = span
                    if (grab != null) state.history.mark()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val live = ev.changes.filter { it.pressed }
                        if (live.size >= 2) {
                            val d = hypot(live[0].position.x - live[1].position.x, live[0].position.y - live[1].position.y)
                            if (!zooming) { zooming = true; spread0 = d; span0 = span; scrub = null }
                            else if (spread0 > 0) span = (span0 * spread0 / d).coerceIn(2.0, 60.0)
                            ev.changes.forEach { it.consume() }
                            continue
                        }
                        val c = ev.changes.first()
                        if (!c.pressed) break
                        if (zooming) continue
                        if (!moved && abs(c.position.x - down.position.x) > viewConfiguration.touchSlop) {
                            moved = true
                            if (grab != null) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        if (!moved) continue
                        c.consume()
                        val gr = grab
                        if (gr != null) {
                            val t = timeAt(c.position.x)
                            val (bl, k, which) = gr
                            state.history.amend {
                                if (which == 0) Ops.setTime(it, bl.line, bl.voice, k, t, null)
                                else Ops.setTime(it, bl.line, bl.voice, k, null, t)
                            }
                            state.touched()
                        } else {
                            // Scrubbing: the strip slides under a still playhead.
                            val dx = c.position.x - down.position.x
                            scrub = (head - span * dx / w).coerceAtLeast(0.0)
                        }
                    }
                    when {
                        zooming -> { if (grab != null) state.history.unmark() }
                        grab != null && moved -> state.said = "moved an edge"
                        grab != null -> {
                            state.history.unmark()
                            state.cursor = Triple(grab!!.first.line, grab!!.first.voice, grab!!.second)
                        }
                        moved -> scrub?.let { transport.seek(it) }
                        else -> {
                            // A tap: a word picks it, anything else seeks.
                            val t = timeAt(down.position.x)
                            val bl = if (down.position.y >= laneTop)
                                blocks.firstOrNull { it.lane == lane && t >= it.a - 0.05 && t <= it.b + 0.05 } else null
                            if (bl != null) {
                                val g = doc.group(bl.line, bl.voice)
                                val k = bl.syls.firstOrNull { val s = g!!.syls[it]; s.timed && t <= (s.end ?: s.start!!) } ?: bl.syls.last()
                                state.cursor = Triple(bl.line, bl.voice, k)
                            } else transport.seek(t.coerceAtLeast(0.0))
                        }
                    }
                    scrub = null
                }
            }
    ) {
        val w = size.width
        val at = scrub ?: head
        val from = at - span * 0.35
        fun x(t: Double) = ((t - from) / span * w).toFloat()
        val rH = rulerH.toPx()
        val eH = envH.toPx()
        val lH = laneH.toPx()
        // Ruler: a mark a second (or wider when zoomed out), and its time.
        val step = when { span <= 10 -> 1.0; span <= 24 -> 2.0; else -> 5.0 }
        var t = kotlin.math.floor(from / step) * step
        while (t <= from + span) {
            val px = x(t)
            drawLine(Ed.rule, Offset(px, 0f), Offset(px, size.height), 1f)
            if (t >= 0) {
                val m = (t / 60).toInt()
                val lab = measurer.measure("%d:%02d".format(m, (t - m * 60).toInt()), TextStyle(color = Ed.faint, fontSize = 9.sp))
                drawText(lab, topLeft = Offset(px + 3f, 2f))
            }
            t += step
        }
        drawLine(Ed.rule, Offset(0f, rH + eH), Offset(w, rH + eH), 1f)
        // Loudness, or what to say when there is none.
        if (env != null && env.isNotEmpty()) {
            val mid = rH + eH / 2
            val cols = w.toInt() / 3
            for (cx in 0 until cols) {
                val t0 = from + span * (cx * 3f / w)
                val t1 = from + span * ((cx + 1) * 3f / w)
                if (t1 < 0) continue
                var v = 0f
                var i = (maxOf(t0, 0.0) * hz).toInt()
                val e = (t1 * hz).toInt()
                while (i <= e && i < env.size) { if (env[i] > v) v = env[i]; i++ }
                val hgt = v * eH * 0.46f
                drawLine(if (t0 < at) Ed.text.copy(alpha = 0.55f) else Ed.text.copy(alpha = 0.28f),
                    Offset(cx * 3f + 1f, mid - hgt), Offset(cx * 3f + 1f, mid + hgt), 2f)
            }
        } else {
            val lab = measurer.measure(note ?: "no audio to read for this player — the times still work",
                TextStyle(color = Ed.faint, fontSize = 10.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                constraints = Constraints(maxWidth = w.toInt().coerceAtLeast(1)))
            drawText(lab, topLeft = Offset((w - lab.size.width) / 2, rH + (eH - lab.size.height) / 2))
        }
        // The words, in lanes.
        val top = rH + eH + 3f
        clipRect(0f, top, w, size.height) {
            for (bl in blocks) {
                if (bl.b < from || bl.a > from + span) continue
                val g = doc.group(bl.line, bl.voice) ?: continue
                val y = top + bl.lane * lH
                val bg = bl.voice > 0
                for (k in bl.syls) {
                    val s = g.syls[k]
                    if (!s.timed) continue
                    val xa = x(s.start!!)
                    val xb = maxOf(x(s.end ?: s.start!!), xa + 3f)
                    val cur = cursor == Triple(bl.line, bl.voice, k)
                    val live = at >= s.start!! && at <= (s.end ?: s.start!!)
                    val fill = when {
                        cur -> accent
                        live -> accent.copy(alpha = 0.35f)
                        bg -> Ed.back.copy(alpha = 0.16f)
                        else -> Ed.chip
                    }
                    drawRoundRect(fill, Offset(xa, y + 1f), Size(xb - xa - 1f, lH - 3f), CornerRadius(5.dp.toPx()))
                    if (xb - xa > 14f) {
                        val lab = measurer.measure(s.text, TextStyle(color = if (cur) Ed.onAccent else if (bg) Ed.back else Ed.text,
                            fontSize = 10.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Clip,
                            constraints = Constraints(maxWidth = (xb - xa - 6f).toInt().coerceAtLeast(1)))
                        drawText(lab, topLeft = Offset(xa + 3f, y + (lH - 3f - lab.size.height) / 2 + 1f))
                    }
                }
            }
        }
        // The playhead.
        val px = x(at)
        drawLine(accent, Offset(px, 0f), Offset(px, size.height), 2.5f)
        if (scrub != null) {
            val lab = measurer.measure(clockMs(at), TextStyle(color = Ed.onAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold))
            drawRoundRect(accent, Offset(px + 4f, 1f), Size(lab.size.width + 8f, lab.size.height + 2f), CornerRadius(4f))
            drawText(lab, topLeft = Offset(px + 8f, 2f))
        }
    }
}

