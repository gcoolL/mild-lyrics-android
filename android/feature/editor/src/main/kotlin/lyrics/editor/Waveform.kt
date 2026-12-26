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
import kotlin.math.min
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
 * A drag scrubs, and the song goes there when the finger lifts; a tap seeks.
 * Only a long-press reaches the words: on a word it puts the cursor there,
 * near a word's edge it catches the edge (the phone buzzes) and a drag then
 * moves it, landing on the playhead or a beat it comes close to; on the word
 * that has the cursor, it plays that word alone. Two fingers zoom.
 */
@Composable
fun Waveform(state: EditorState, env: FloatArray?, hz: Int, position: Double, transport: Transport,
             modifier: Modifier = Modifier, note: String? = null, compact: Boolean = false, one: Boolean = false) {
    @Suppress("UNUSED_EXPRESSION") state.version
    val doc = state.doc
    var span by remember { mutableDoubleStateOf(8.0) }
    var scrub by remember { mutableStateOf<Double?>(null) }
    // The song's beats, and the half beats between where drags land on those too; the one a drag has landed on.
    val points = remember(state.beats, state.beatSnap) {
        val b = state.beats
        if (state.beatSnap < 2 || b.size < 2) b else DoubleArray(b.size * 2 - 1) { if (it % 2 == 0) b[it / 2] else (b[it / 2] + b[it / 2 + 1]) / 2 }
    }
    val pointsNow by rememberUpdatedState(points)
    var landed by remember { mutableStateOf<Double?>(null) }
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
    // Slim, the strip keeps two lanes; rows past them share the second.
    // [one]: a single lane, where a phone on its side has height for no more.
    val lanes = if (compact) (if (one) 1 else 2) else ((blocks.maxOfOrNull { it.lane } ?: 0) + 1).coerceIn(2, 4)
    val laneOf = { b: Block -> minOf(b.lane, lanes - 1) }
    val head = position
    // The song stands still under a word played alone, so nothing else asks for the next frame.
    var aloneAt by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(state.aloneNo) {
        val from = withFrameNanos { it }
        var begun = false
        while (state.alone != null) {
            val at = transport.heard()
            aloneAt = at
            if (at != null) begun = true
            // Over, or never heard: a player that has to go there itself shows it by the playhead.
            if (at == null && (begun || withFrameNanos { it } - from > 2_000_000_000L)) state.alone = null
            withFrameNanos { }
        }
        aloneAt = null
    }
    // The gesture runs for as long as the strip is up; it reads these fresh.
    val headNow by rememberUpdatedState(position)
    val blocksNow by rememberUpdatedState(blocks)
    val accent = Ed.accent
    val cursor = state.cursor
    val rulerH = if (compact) 14.dp else 18.dp
    val envH = if (env != null) (if (compact) 26.dp else 44.dp) else (if (compact) 12.dp else 22.dp)
    val laneH = if (compact) 19.dp else 22.dp

    Canvas(
        modifier.fillMaxWidth().height(rulerH + envH + laneH * lanes + 6.dp)
            .semantics { contentDescription = "Waveform: drag to scrub, tap to seek, long-press a word to pick it, long-press its edge and drag to move it" }
            .pointerInput(lanes, compact) {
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
                    val lane = ((down.position.y - laneTop) / lanePx).toInt()
                    // Until the finger moves, lifts, or rests for a long-press, nothing is decided:
                    // a drag always scrubs, a tap always seeks, and only a long-press reaches the words.
                    val early = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val ev = awaitPointerEvent()
                            if (ev.changes.count { it.pressed } >= 2) return@withTimeoutOrNull "zoom"
                            val c = ev.changes.first()
                            if (!c.pressed) return@withTimeoutOrNull "up"
                            if (abs(c.position.x - down.position.x) > viewConfiguration.touchSlop) return@withTimeoutOrNull "move"
                        }
                    }
                    if (early == "up") {
                        transport.seek(timeAt(down.position.x).coerceAtLeast(0.0))
                        return@awaitEachGesture
                    }
                    // A long-press: an edge under the finger is caught to move (block, syllable, 0 = start / 1 = end);
                    // a word under it gets the cursor.
                    var grab: Triple<Block, Int, Int>? = null
                    val had = state.cursor
                    if (early == null && down.position.y >= laneTop) {
                        var best = reach
                        for (bl in blocks) {
                            if (laneOf(bl) != lane) continue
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
                        val gr = grab
                        if (gr != null) {
                            state.history.mark()
                            state.cursor = Triple(gr.first.line, gr.first.voice, gr.second)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        } else {
                            val t = timeAt(down.position.x)
                            val bl = blocks.firstOrNull { laneOf(it) == lane && t >= it.a - 0.05 && t <= it.b + 0.05 }
                            if (bl != null) {
                                val g = doc.group(bl.line, bl.voice)
                                val k = bl.syls.firstOrNull { val s = g!!.syls[it]; s.timed && t <= (s.end ?: s.start!!) } ?: bl.syls.last()
                                val to = Triple(bl.line, bl.voice, k)
                                if (state.cursor == to) state.hearAlone(to, transport)
                                state.cursor = to
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }
                    }
                    var moved = early == "move"
                    var zooming = false
                    var spread0 = 0f
                    var span0 = span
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
                        if (!moved && abs(c.position.x - down.position.x) > viewConfiguration.touchSlop) moved = true
                        if (!moved) continue
                        c.consume()
                        val gr = grab
                        if (gr != null) {
                            // Close to the playhead or a beat, an edge lands on it: close by the finger, and by ear.
                            val at = timeAt(c.position.x)
                            val near = min(5.dp.toPx() / w * span, 0.04)
                            val b = pointsNow.takeIf { state.beatSnap > 0 && it.size > 1 }?.let { p ->
                                val i = p.binarySearch(at).let { if (it < 0) -it - 1 else it }
                                listOf(i - 1, i).filter { it in p.indices }.map { p[it] }.minByOrNull { abs(it - at) }
                            }?.takeIf { abs(it - at) <= near }
                            val t = if (abs(headNow - at) <= near && !transport.playing) headNow else b ?: at
                            if (b != null && t == b && landed != b) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            landed = b?.takeIf { t == b }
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
                            // A short word is all edges: held and let go, it is the word that was meant.
                            state.cursor?.takeIf { it == had }?.let { state.hearAlone(it, transport) }
                        }
                        moved -> scrub?.let { transport.seek(it) }
                    }
                    scrub = null
                    landed = null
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
        // A line a beat, fainter ones on the half beats; none once they would crowd.
        if (state.showBeats && state.beats.size > 1) {
            val teal = if (abs(accent.green - 0.72f) + abs(accent.red - 0.18f) + abs(accent.blue - 0.69f) > 0.3f) Color(0xFF2FB8B0) else Color(0xFF9A7BFF)
            val every = if (state.beatSnap == 2) 2 else 1
            var i = points.binarySearch(from).let { if (it < 0) -it - 1 else it }
            val gap = if (points.size > every) (points[min(i, points.size - 1 - every).coerceAtLeast(0) + every] - points[min(i, points.size - 1 - every).coerceAtLeast(0)]) / span * w else 0.0
            if (gap >= 4.dp.toPx()) while (i < points.size && points[i] <= from + span) {
                val half = every == 2 && i % 2 == 1
                val px = x(points[i])
                if (points[i] == landed) drawLine(teal, Offset(px, 0f), Offset(px, size.height), 2.dp.toPx())
                else if (!half || gap >= 9.dp.toPx()) drawLine(teal.copy(alpha = if (half) 0.16f else 0.4f), Offset(px, rH), Offset(px, size.height), 1.dp.toPx())
                i++
            }
        }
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
            val lab = measurer.measure(note ?: "no audio from this player, but the times still work",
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
                val y = top + laneOf(bl) * lH
                val bg = bl.voice > 0
                for (k in bl.syls) {
                    val s = g.syls[k]
                    if (!s.timed) continue
                    val xa = x(s.start!!)
                    val xb = maxOf(x(s.end ?: s.start!!), xa + 3f)
                    val cur = cursor == Triple(bl.line, bl.voice, k)
                    val live = at >= s.start!! && at <= (s.end ?: s.start!!)
                    // Playing by itself, a word fills from its start as it is heard.
                    val solo = if (state.alone == Triple(bl.line, bl.voice, k)) aloneAt else null
                    val fill = when {
                        solo != null -> accent.copy(alpha = 0.3f)
                        cur -> accent
                        live -> accent.copy(alpha = 0.35f)
                        bg -> Ed.back.copy(alpha = 0.16f)
                        else -> Ed.chip
                    }
                    drawRoundRect(fill, Offset(xa, y + 1f), Size(xb - xa - 1f, lH - 3f), CornerRadius(5.dp.toPx()))
                    if (solo != null) clipRect(xa, y, xa + ((xb - xa - 1f) * (solo / (s.end!! - s.start!!)).coerceIn(0.0, 1.0)).toFloat(), y + lH) {
                        drawRoundRect(accent, Offset(xa, y + 1f), Size(xb - xa - 1f, lH - 3f), CornerRadius(5.dp.toPx()))
                    }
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

