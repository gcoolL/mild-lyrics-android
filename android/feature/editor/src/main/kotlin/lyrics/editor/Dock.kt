package lyrics.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.floor

/**
 * The bottom of the editor: everything a thumb reaches for while the song
 * plays. From the bottom up -- the mode switch, the playback bar, then the
 * mode's own pad (or, while rows are selected or words picked, the bar for
 * them in its place).
 */

private val TNUM = TextStyle(fontFeatureSettings = "tnum")

/** Seconds a drag across the whole screen moves the clock: about the waveform's own default span. */
private const val SCRUB_SPAN = 12.0

// ------------------------------------------------------------ playback bar

/**
 * Play, the clock and a seek bar. The play key is glass, not white: it is used
 * all the time but is not the one thing the screen is about. A tap on the
 * clock opens the Playback sheet.
 */
@Composable
fun MiniTransport(state: EditorState, t: Transport, position: Double, length: Double?, onClock: () -> Unit,
                  extra: (@Composable () -> Unit)? = null) {
    val haptic = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ed.glassDeep).border(1.dp, Ed.rule, RoundedCornerShape(16.dp))
        .padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).background(Ed.chipHigh).border(1.dp, Ed.rule, RoundedCornerShape(22.dp))
            .clickable(role = Role.Button) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); t.toggle() }
            .semantics { contentDescription = if (t.playing) "Pause" else "Play" }, contentAlignment = Alignment.Center) {
            Icon(if (t.playing) EdIcons.Pause else EdIcons.Play, null, tint = Ed.text, modifier = Modifier.size(18.dp))
        }
        val bar = length != null && length > 0
        var scrub by remember { mutableStateOf<Double?>(null) }
        val posNow by rememberUpdatedState(position)
        val screenPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
        // The clock scrubs as the waveform does: the song moves with the finger, a screen's width is
        // SCRUB_SPAN seconds, and it goes there when the finger lifts. A tap opens the Playback sheet.
        Column(Modifier.then(if (bar) Modifier else Modifier.weight(1f)).heightIn(min = 44.dp).widthIn(min = 96.dp)
            .clip(RoundedCornerShape(8.dp))
            .pointerInput(screenPx) {
                var base = 0.0
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { base = posNow; dx = 0f; scrub = base },
                    onDragEnd = { scrub?.let { t.seek(it) }; scrub = null },
                    onDragCancel = { scrub = null },
                    onHorizontalDrag = { ch, d ->
                        ch.consume()
                        dx += d
                        val was = scrub ?: base
                        val v = (base - SCRUB_SPAN * dx / screenPx).coerceAtLeast(0.0)
                        if (floor(v) != floor(was)) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scrub = v
                    })
            }
            .clickable(role = Role.Button, onClick = onClock)
            .semantics {
                contentDescription = "Playback: speed, seek, tapping, follow, timing settings. Drag sideways to scrub."
                customActions = listOf(
                    CustomAccessibilityAction("Back 5 seconds") { t.seek(maxOf(0.0, t.position() - 5)); true },
                    CustomAccessibilityAction("Forward 5 seconds") { t.seek(t.position() + 5); true })
            }
            .padding(horizontal = 2.dp), verticalArrangement = Arrangement.Center) {
            Text(clockMs(scrub ?: position), color = if (scrub != null) Ed.accent else Ed.text, fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold, style = TNUM)
            Text(if (scrub != null) "%+.1f s".format(java.util.Locale.ROOT, scrub!! - position).replace("-", "−")
                else "%.2f×".format(java.util.Locale.ROOT, state.speed) + if (state.follow) " · follow" else "",
                color = Ed.mute, fontSize = 12.sp, style = TNUM)
        }
        if (bar) SeekBar(position, length!!, t, Modifier.weight(1f))
        extra?.invoke()
    }
}

/** A thin seek bar: drag to scrub, the song goes there when the finger lifts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(position: Double, length: Double, t: Transport, modifier: Modifier) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val v = drag ?: (position / length).toFloat().coerceIn(0f, 1f)
    Slider(v, { drag = it }, modifier.height(44.dp).semantics { contentDescription = "Seek" },
        onValueChangeFinished = { drag?.let { t.seek(it * length) }; drag = null },
        colors = SliderDefaults.colors(thumbColor = Ed.text, activeTrackColor = Ed.text, inactiveTrackColor = Ed.chipHigh),
        thumb = { Box(Modifier.size(14.dp).clip(RoundedCornerShape(7.dp)).background(Ed.text)) },
        track = { st ->
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ed.chipHigh)) {
                Box(Modifier.fillMaxWidth(st.value).height(4.dp).background(Ed.text))
            }
        })
}

/** Speed, seek, Tapping, Follow -- and the timing settings, all set once a session. */
@Composable
fun PlaybackSheet(state: EditorState, t: Transport, position: Double, close: () -> Unit) {
    EdSheet(close, "Playback") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row { SheetLabel("Speed"); Spacer(Modifier.weight(1f))
                Text("%.2f×".format(java.util.Locale.ROOT, state.speed), color = Ed.text, fontSize = 13.sp, style = TNUM,
                    modifier = Modifier.clickable { if (t.rate(1f)) state.speed = 1f }) }
            Slider(state.speed, { r ->
                val v = (Math.round(r * 20f) / 20f).coerceIn(0.5f, 1.5f)
                if (v != state.speed) { if (t.rate(v)) state.speed = v else state.said = "this player cannot change speed" }
            }, valueRange = 0.5f..1.5f, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Speed" },
                colors = SliderDefaults.colors(thumbColor = Ed.text, activeTrackColor = Ed.text, inactiveTrackColor = Ed.chipHigh))
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetLabel("Seek")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((lab, d) in listOf("−5" to -5.0, "−1" to -1.0, "+1" to 1.0, "+5" to 5.0))
                    GBtn(lab, Modifier.weight(1f).height(44.dp), size = 15) { t.seek(maxOf(0.0, t.position() + d)) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetLabel("Tapping")
            SheetSeg(Tapping.entries, state.tapping, { it.label }) { state.tapping = it }
        }
        SwitchRow("Follow the song in the list", state.follow) { state.follow = it }
        HorizontalDivider(color = Ed.rule, thickness = 1.dp)
        Column {
            SheetLabel("Timing settings")
            var lag by remember { mutableIntStateOf((state.tapLag * 1000).toInt()) }
            StepRow("Tap lag", "$lag ms",
                { lag = (lag - 10).coerceIn(-500, 500); state.tapLag = lag / 1000.0 },
                { lag = (lag + 10).coerceIn(-500, 500); state.tapLag = lag / 1000.0 })
            var pre by remember { mutableDoubleStateOf(state.preroll) }
            StepRow("Replay run-up", "${pre}s",
                { pre = (pre - 0.5).coerceIn(0.5, 3.0); state.preroll = pre },
                { pre = (pre + 0.5).coerceIn(0.5, 3.0); state.preroll = pre })
            SwitchRow("Show beats", state.showBeats) { state.showBeats = it }
            Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SheetLabel("Snap to beats")
                SheetSeg(listOf(0, 1, 2), state.beatSnap, { listOf("Off", "Beats", "Half beats")[it] }) { state.beatSnap = it }
            }
            SwitchRow("Time repeats from their first tap", state.repeatFill) { state.repeatFill = it }
        }
    }
}

// ---------------------------------------------------------------- modes

@Composable
fun ModeBar(state: EditorState, onPick: (Mode) -> Unit) {
    SheetSeg(Mode.entries, state.mode, { it.label }, onPick)
}

// ---------------------------------------------------------------- pads

/**
 * The word to time next, its times, and nudges; then the desktop's pad at
 * thumb size. [low], on a phone on its side: previous and next as arrows at
 * the ends of the pad's own row, so all of it is on the screen at once.
 */
@Composable
fun TimingPad(state: EditorState, t: Transport, low: Boolean = false) {
    // The document is not snapshot state: reading the version is what redraws this when it changes.
    @Suppress("UNUSED_EXPRESSION") state.version
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val c = state.cursor
        val g = c?.let { state.doc.group(it.first, it.second) }
        val s = c?.let { g?.syls?.getOrNull(it.third) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ed.glass).border(1.dp, Ed.rule, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(if (c == null) "Tap a word to time" else "Next · " + (if (c.second > 0) "ad-lib of " else "") +
                    "line ${c.first + 1} · ${c.third + 1}/${g?.syls?.size ?: 0}", color = Ed.mute, fontSize = 12.sp, maxLines = 1)
                Text(if (s != null) "“${s.text}”" else "—", color = Ed.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("starts ${s?.start?.let(::clockMs) ?: "—"}\nends ${s?.end?.let(::clockMs) ?: "—"}", color = Ed.mute, fontSize = 12.sp,
                style = TNUM, lineHeight = 16.sp)
            RepeatKey("−", "Earlier by 0.01 s") { state.nudge(-0.01) }
            RepeatKey("+", "Later by 0.01 s") { state.nudge(0.01) }
        }
        if (!low) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PadKey("◀  Previous word", Modifier.weight(1f).height(44.dp), state.can("prev_word", t)) { state.fire("prev_word", t) }
            PadKey("Next word  ▶", Modifier.weight(1f).height(44.dp), state.can("next_word", t)) { state.fire("next_word", t) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (low) PadKey("◀", Modifier.width(44.dp).height(68.dp).semantics { contentDescription = "Previous word" },
                state.can("prev_word", t)) { state.fire("prev_word", t) }
            PadKey("Start", Modifier.weight(1f).height(68.dp), state.can("sync_start", t)) { state.fire("sync_start", t) }
            PadKey("Commit", Modifier.weight(1.4f).height(68.dp), state.can("sync_next", t), strong = true) { state.fire("sync_next", t) }
            PadKey("End", Modifier.weight(1f).height(68.dp), state.can("sync_end", t)) { state.fire("sync_end", t) }
            if (low) PadKey("▶", Modifier.width(44.dp).height(68.dp).semantics { contentDescription = "Next word" },
                state.can("next_word", t)) { state.fire("next_word", t) }
        }
    }
}

/** A key that acts once on press and then again and again while held. */
@Composable
private fun RepeatKey(label: String, what: String, go: () -> Unit) {
    val scope = rememberCoroutineScope()
    val now by rememberUpdatedState(go)
    val haptic = LocalHapticFeedback.current
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Ed.chipHigh)
        .pointerInput(Unit) {
            detectTapGestures(onPress = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                now()
                val job = scope.launch { delay(400); while (true) { now(); delay(80) } }
                tryAwaitRelease()
                job.cancel()
            })
        }.semantics { contentDescription = what; role = Role.Button }, contentAlignment = Alignment.Center) {
        Text(label, color = Ed.text, fontSize = 20.sp)
    }
}

@Composable
private fun PadKey(label: String, modifier: Modifier, why: String?, strong: Boolean = false, go: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.clip(shape).background(if (strong) Ed.text else Ed.glassDeep).border(1.dp, if (strong) Color.Transparent else Ed.rule, shape)
        .clickable(enabled = why == null, role = Role.Button) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); go() }
        .semantics { if (why != null) stateDescription = why },
        contentAlignment = Alignment.Center) {
        Text(label, color = when { why != null -> Ed.faint; strong -> Ed.onAccent; else -> Ed.text },
            fontWeight = FontWeight.Bold, fontSize = if (strong) 17.sp else 15.sp)
    }
}

/**
 * The armed row, large, over the drag bar; replay, skip and "where I left off"
 * beside it. [low], on a phone on its side: the bar alone, whose slices say
 * the row already.
 */
@Composable
fun DragPad(state: EditorState, t: Transport, low: Boolean = false) {
    // The document is not snapshot state: reading the version is what redraws this when it changes.
    @Suppress("UNUSED_EXPRESSION") state.version
    val row = state.armed
    val g = row?.let { state.doc.group(it.first, it.second) }
    val left = g?.syls?.count { !it.timed } ?: 0
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ed.glass).border(1.dp, Ed.rule, RoundedCornerShape(14.dp))
        .padding(top = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (row == null) "Tap a line to put it on the bar"
                else (if (row.second > 0) "Ad-lib of line " else "Line ") + "${row.first + 1}" +
                    if (left > 0) " · $left of ${g!!.syls.size} untimed" else " · all timed",
                color = Ed.mute, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconKey(EdIcons.Replay, "Play the row", enabled = state.can("drag_replay", t) == null) { state.replay(t) }
            IconKey(EdIcons.Skip, "Skip it") { state.skipRow() }
            IconKey(EdIcons.Resume, "Where I left off") {
                val n = lyrics.edit.nextToTime(state.doc)
                if (n == null) state.said = "every row has times now" else state.arm(n.first, n.second)
            }
        }
        if (g != null) {
            if (!low) Text(g.syls.joinToString("") { it.text + if (it.part) "" else " " }.trim(), color = Ed.text, fontSize = 21.sp,
                fontWeight = FontWeight.Bold, lineHeight = 25.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp))
            SyncBar(state, t, low = low)
        }
    }
}

@Composable
private fun IconKey(icon: ImageVector, what: String, enabled: Boolean = true, go: () -> Unit) {
    Box(Modifier.size(width = 44.dp, height = 40.dp).clip(RoundedCornerShape(10.dp)).background(Ed.chipHigh)
        .clickable(enabled = enabled, role = Role.Button, onClick = go).semantics { contentDescription = what },
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (enabled) Ed.text else Ed.faint, modifier = Modifier.size(18.dp))
    }
}

// ------------------------------------------------------ selection and picks

/** In the pad's place while rows are selected: the few commands used most, and More… for the rest. */
@Composable
fun SelectionBar(state: EditorState, more: () -> Unit) {
    // The document is not snapshot state: reading the version is what redraws this when it changes.
    @Suppress("UNUSED_EXPRESSION") state.version
    val rows = state.selectedRows
    val lines = state.selectedLines
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        BarKey("✕ ${rows.size}", "Clear the selection") { state.selected = emptySet() }
        BarIcon(EdIcons.Up, "Move up") { state.perform { lyrics.edit.Ops.moveRows(it, rows, -1) } }
        BarIcon(EdIcons.Down, "Move down") { state.perform { lyrics.edit.Ops.moveRows(it, rows, 1) } }
        if (lines.size > 1) BarKey("Merge") { state.perform { lyrics.edit.Ops.mergeRuns(it, lines) }; state.selected = emptySet() }
        BarKey("More…", modifier = Modifier.weight(1f), onClick = more)
    }
}

/** In the pad's place while words are picked. */
@Composable
fun PickBar(state: EditorState, open: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${state.picks.size} word${if (state.picks.size == 1) "" else "s"} picked", color = Ed.text, fontSize = 14.sp,
            modifier = Modifier.weight(1f).padding(start = 6.dp))
        BarKey("Unpick") { state.picks = emptySet() }
        BarKey(if (state.picks.size == 1) "Act on it…" else "Act on them…", strong = true, onClick = open)
    }
}

@Composable
private fun BarKey(label: String, what: String? = null, modifier: Modifier = Modifier, strong: Boolean = false, onClick: () -> Unit) {
    Box(modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).background(if (strong) Ed.text else Ed.chipHigh)
        .clickable(role = Role.Button, onClick = onClick).then(if (what != null) Modifier.semantics { contentDescription = what } else Modifier)
        .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (strong) Ed.onAccent else Ed.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun BarIcon(icon: ImageVector, what: String, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Ed.chip)
        .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = what }, contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Ed.text, modifier = Modifier.size(18.dp))
    }
}

// ---------------------------------------------------------------- toast

/** What the last edit said, for a few seconds, over the bottom of the list. */
@Composable
fun BoxScope.Toast(state: EditorState) {
    var shown by remember { mutableStateOf("") }
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(state.said) {
        if (state.said.isEmpty()) return@LaunchedEffect
        shown = state.said; on = true
        delay(2800); on = false
    }
    AnimatedVisibility(on, Modifier.align(Alignment.BottomCenter).padding(10.dp), enter = fadeIn(), exit = fadeOut()) {
        Text(shown, color = Ed.text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xF0222228)).padding(horizontal = 14.dp, vertical = 9.dp))
    }
}
