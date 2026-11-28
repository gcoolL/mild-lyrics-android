package lyrics.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import lyrics.document.Doc
import lyrics.edit.Ops
import lyrics.edit.replaceAll
import lyrics.edit.replaceIn

/**
 * The lyric editor, for a phone -- the desktop editor's new look.
 *
 *     Done   title / artist          ↶ ↷  Save ▾  ⋯
 *     [ Edit | Timing | Drag sync | Preview ]
 *     the mode's two or three commands, and ▾ for the rest
 *     ┌ transport: play, clock, seeks, speed, tapping, follow ┐
 *     ┌ waveform: the words in lanes under a playhead          ┐
 *     ┌ the lyric, line per line, chips per syllable           ┐
 *     the mode's pad: Start / Commit / End, or the drag bar
 *     what just happened                          next: “word”
 *
 * The modes only decide what is SHOWN, as on the desktop: a word can be
 * fixed while timing and timed while editing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    state: EditorState,
    transport: Transport,
    envelope: FloatArray?,
    envelopeHz: Int,
    envelopeNote: String? = null,
    palette: List<Color>,
    preview: @Composable (Doc, Double, Modifier) -> Unit,
    onSave: () -> Unit,
    onExport: (String) -> Unit,
    onClose: () -> Unit,
) {
    @Suppress("UNUSED_EXPRESSION") state.version
    var position by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(Unit) {
        while (true) {
            position = transport.position()
            delay(33)
        }
    }
    // Autosave every 30 s while there is something unsaved, as the desktop's backups do.
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            if (state.dirty) onSave()
        }
    }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var wordSheet by remember { mutableStateOf(false) }
    var lineSheet by remember { mutableStateOf<Int?>(null) }
    val cmds = remember(state, transport) { Commands(state, transport) { ask = it } }
    BackHandler {
        when {
            state.sweep.live -> state.sweepCancel()
            state.finding -> state.finding = false
            state.picks.isNotEmpty() -> state.picks = emptySet()
            state.selected.isNotEmpty() -> state.selected = emptySet()
            else -> { onSave(); onClose() }
        }
    }
    val addWord: (Int, Int) -> Unit = { line, voice ->
        ask = Ask.Words("Add a word", "Goes on the end of the ${if (voice > 0) "ad-lib" else "line"}, untimed.", "") { txt ->
            val n = state.doc.group(line, voice)?.syls?.size ?: 0
            if (txt.isNotBlank()) state.perform { d -> Ops.insertSyllable(d, line, voice, n, txt) }
        }
    }
    val wide = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

    Box(Modifier.fillMaxSize().backdrop(palette)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
            .padding(horizontal = 10.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TopBar(state, cmds, onSave, onExport, onClose)
            Seg(Mode.entries, state.mode, { it.label }, Modifier.fillMaxWidth(), big = true) {
                if (state.sweep.live) state.sweepCancel()
                state.mode = it
                if (it == Mode.DRAG && state.armed == null) state.armed = lyrics.edit.nextToTime(state.doc)
            }
            Tools(state, cmds, transport)
            if (state.finding) FindBar(state)
            if (wide) {
                // Landscape: the controls on the left, the lyric on the right.
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(0.46f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TransportPane(state, transport, position)
                        if (state.mode != Mode.PREVIEW) WavePane(state, envelope, envelopeHz, envelopeNote, position, transport)
                        Pad(state, transport)
                    }
                    Middle(state, position, preview, Modifier.weight(0.54f), { wordSheet = true }, { lineSheet = it }, cmds, addWord)
                }
            } else {
                TransportPane(state, transport, position)
                if (state.mode != Mode.PREVIEW) WavePane(state, envelope, envelopeHz, envelopeNote, position, transport)
                Middle(state, position, preview, Modifier.weight(1f), { wordSheet = true }, { lineSheet = it }, cmds, addWord)
                Pad(state, transport)
            }
            if (state.picks.isNotEmpty()) PickBar(state) { wordSheet = true }
            else if (state.selected.isNotEmpty() && state.mode != Mode.PREVIEW) SelectionBar(state)
            StatusLine(state)
        }
    }

    if (wordSheet) CmdSheet(if (state.picks.isNotEmpty()) "${state.picks.size} words picked" else wordTitle(state),
        if (state.picks.isNotEmpty()) cmds.picked() else cmds.word()) { wordSheet = false }
    lineSheet?.let { i -> CmdSheet("Line ${i + 1}", cmds.line(i)) { lineSheet = null } }
    when (val a = ask) {
        null -> {}
        is Ask.Words -> WordsDialog(a) { ask = null }
        Ask.Info -> InfoDialog(state, state.title, state.artist) { ask = null }
        Ask.Offset -> OffsetDialog(state) { ask = null }
        Ask.AsText -> AsTextDialog(state, cmds) { ask = null }
        Ask.AutoSplit -> AutoSplitDialog(state) { ask = null }
        is Ask.Split -> SplitDialog(state, a) { ask = null }
        Ask.Settings -> TimingSettingsDialog(state) { ask = null }
    }
}

private fun wordTitle(state: EditorState): String {
    val c = state.cursor ?: return "Word"
    val g = state.doc.group(c.first, c.second) ?: return "Word"
    val run = g.words().firstOrNull { c.third in it } ?: return "Word"
    return "“${g.wordText(run)}” · ${if (c.second > 0) "ad-lib of " else ""}line ${c.first + 1}"
}

@Composable
private fun Middle(state: EditorState, position: Double, preview: @Composable (Doc, Double, Modifier) -> Unit,
                   modifier: Modifier, onWord: () -> Unit, onLine: (Int) -> Unit, cmds: Commands,
                   onAdd: (Int, Int) -> Unit) {
    Box(modifier.fillMaxWidth().glass()) {
        if (state.mode == Mode.PREVIEW) preview(state.doc, position, Modifier.fillMaxSize())
        else if (state.doc.lines.isEmpty()) Column(Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No words yet", color = Ed.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Paste or type the lyric, one line per row, and time it after.", color = Ed.mute, fontSize = 13.sp)
            Spacer(Modifier.height(12.dp))
            GBtn("Write the words…", strong = true) { cmds.file()[1].second() }
        }
        else LineList(state, position, onWord, onLine, onAdd, Modifier.fillMaxSize())
    }
}

// ------------------------------------------------------------------ top bar

@Composable
private fun TopBar(state: EditorState, cmds: Commands, onSave: () -> Unit, onExport: (String) -> Unit, onClose: () -> Unit) {
    var saveMenu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GBtn("Done", pad = 10.dp) { onSave(); onClose() }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(state.title.ifBlank { "untitled" }, color = Ed.text, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(state.artist + if (state.dirty) " · unsaved" else "", color = Ed.mute, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        GBtn("↶", pad = 10.dp, size = 16, enabled = state.history.canUndo, modifier = Modifier.semantics { contentDescription = "Undo" }) { state.undo() }
        GBtn("↷", pad = 10.dp, size = 16, enabled = state.history.canRedo, modifier = Modifier.semantics { contentDescription = "Redo" }) { state.redo() }
        Box {
            Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Ed.text)) {
                Text("Save", color = Ed.onAccent, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.clickable { onSave(); state.said = "saved" }.padding(horizontal = 12.dp, vertical = 8.dp))
                Box(Modifier.width(1.dp).height(34.dp).background(Ed.onAccent.copy(alpha = 0.2f)))
                Text("▾", color = Ed.onAccent, fontSize = 13.sp,
                    modifier = Modifier.clickable { saveMenu = true }.padding(horizontal = 9.dp, vertical = 8.dp)
                        .semantics { contentDescription = "Export" })
            }
            DropdownMenu(saveMenu, { saveMenu = false }, containerColor = Color(0xFF1A1A20)) {
                for ((fmt, what) in listOf("ttml" to "TTML", "elrc" to "Enhanced LRC", "lrc" to "LRC", "json" to "JSON", "text" to "Plain text"))
                    DropdownMenuItem(text = { Text("Export as $what", color = Ed.text) }, onClick = { saveMenu = false; onExport(fmt) })
            }
        }
        GMenu("⋯", cmds::file)
    }
}

/** The two or three commands each mode uses most, and ▾ for the rest. */
@Composable
private fun Tools(state: EditorState, cmds: Commands, t: Transport) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        when (state.mode) {
            Mode.EDIT -> {
                GBtn("Auto split…") { cmds.words().first().second() }
                GMenu("Lines", cmds::lines)
                GMenu("Words", cmds::words)
                GMenu("Voices", cmds::voices)
            }
            Mode.TIMING -> {
                GBtn("−0.05s", pad = 9.dp) { cmds.shift(-0.05) }
                GBtn("−0.01s", pad = 9.dp) { cmds.shift(-0.01) }
                GBtn("Offset…", pad = 9.dp) { cmds.timing().first { it.first == "Offset…" }.second() }
                GBtn("+0.01s", pad = 9.dp) { cmds.shift(0.01) }
                GBtn("+0.05s", pad = 9.dp) { cmds.shift(0.05) }
                GMenu("Timing", cmds::timing)
                GMenu("Lines", cmds::lines)
            }
            Mode.DRAG -> {
                GBtn("Clear the row") {
                    val r = state.armed
                    if (r != null) state.perform { Ops.clearTimes(it, listOf(lyrics.edit.Row(r.first, r.second))) }
                }
                GBtn("Where I left off") {
                    val n = lyrics.edit.nextToTime(state.doc)
                    if (n == null) state.said = "every row has times now" else state.arm(n.first, n.second)
                }
                GMenu("Drag sync", cmds::drag)
                GMenu("Timing", cmds::timing)
                GMenu("Lines", cmds::lines)
            }
            Mode.PREVIEW -> {
                GBtn("From the top") { t.seek(0.0); if (!t.playing) t.toggle() }
                GBtn("From this line") {
                    val a = state.cursor?.let { state.doc.lines.getOrNull(it.first)?.span()?.first }
                    if (a != null) { t.seek(maxOf(0.0, a - 0.3)); if (!t.playing) t.toggle() } else state.said = "tap a word in Edit first"
                }
            }
        }
    }
}

// ---------------------------------------------------------------- find bar

@Composable
private fun FindBar(state: EditorState) {
    val hits = remember(state.version, state.query) { state.hits }
    var replacing by remember { mutableStateOf(false) }
    val colors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
        focusedTextColor = Ed.text, unfocusedTextColor = Ed.text, cursorColor = Ed.accent,
        focusedIndicatorColor = Ed.text.copy(alpha = 0.5f), unfocusedIndicatorColor = Ed.rule)
    Column(Modifier.fillMaxWidth().glass().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextField(state.query, { state.query = it; state.hit = 0 }, singleLine = true, colors = colors,
                placeholder = { Text("Find", color = Ed.faint) }, modifier = Modifier.weight(1f),
                textStyle = TextStyle(fontSize = 14.sp))
            Text(if (state.query.isBlank()) "" else if (hits.isEmpty()) "none" else "${state.hit + 1}/${hits.size}",
                color = Ed.mute, fontSize = 12.sp)
            GBtn("‹", pad = 9.dp, enabled = hits.isNotEmpty()) { state.hit = (state.hit - 1 + hits.size) % hits.size }
            GBtn("›", pad = 9.dp, enabled = hits.isNotEmpty()) { state.hit = (state.hit + 1) % hits.size }
            GBtn(if (replacing) "▴" else "Replace", pad = 9.dp) { replacing = !replacing }
            GBtn("✕", pad = 9.dp) { state.finding = false }
        }
        if (replacing) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextField(state.replacement, { state.replacement = it }, singleLine = true, colors = colors,
                placeholder = { Text("Replace with", color = Ed.faint) }, modifier = Modifier.weight(1f),
                textStyle = TextStyle(fontSize = 14.sp))
            GBtn("Replace", pad = 9.dp, enabled = hits.isNotEmpty()) {
                val (i, v) = hits[state.hit.coerceIn(0, hits.size - 1)]
                val q = state.query; val r = state.replacement
                state.perform { d -> val n = Ops.replaceIn(d, i, v, q, r); if (n > 0) "replaced $n on line ${i + 1}" else null }
            }
            GBtn("All", pad = 9.dp, enabled = hits.isNotEmpty()) {
                val q = state.query; val r = state.replacement; val rows = hits
                state.perform { d -> Ops.replaceAll(d, rows, q, r) }
                state.hit = 0
            }
        }
    }
}

// ---------------------------------------------------------------- transport

@Composable
private fun TransportPane(state: EditorState, t: Transport, position: Double) {
    val haptic = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth().glass().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.clip(RoundedCornerShape(22.dp)).background(Ed.text)
                .clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); t.toggle() }
                .padding(horizontal = 16.dp, vertical = 9.dp)) {
                Text(if (t.playing) "❚❚ Pause" else "▶ Play", color = Ed.onAccent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
            Text(clockMs(position), color = Ed.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"), modifier = Modifier.padding(horizontal = 4.dp))
            Spacer(Modifier.weight(1f))
            for ((lab, d) in listOf("−5" to -5.0, "−1" to -1.0, "+1" to 1.0, "+5" to 5.0))
                GBtn(lab, pad = 8.dp, size = 12) { t.seek(maxOf(0.0, position + d)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Speed", color = Ed.mute, fontSize = 12.sp)
            var rate by remember { mutableFloatStateOf(1f) }
            Slider(rate, { r ->
                val v = (Math.round(r * 20f) / 20f).coerceIn(0.5f, 1.5f)
                if (v != rate) { if (t.rate(v)) rate = v else state.said = "this player cannot change speed" }
            }, valueRange = 0.5f..1.5f, modifier = Modifier.weight(1f).height(28.dp),
                colors = SliderDefaults.colors(thumbColor = Ed.text, activeTrackColor = Ed.text, inactiveTrackColor = Ed.chip))
            Text("%.2f×".format(java.util.Locale.ROOT, rate), color = Ed.text, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier.clickable { if (t.rate(1f)) rate = 1f })
            GSwitch("follow", state.follow) { state.follow = it }
        }
        if (state.mode == Mode.TIMING || state.mode == Mode.DRAG) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tapping", color = Ed.mute, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp))
            Seg(Tapping.entries, state.tapping, { it.label }, Modifier.weight(1f)) { state.tapping = it }
        }
    }
}

@Composable
private fun WavePane(state: EditorState, env: FloatArray?, hz: Int, note: String?, position: Double, t: Transport) {
    Column(Modifier.fillMaxWidth().glass()) {
        PaneHead("Waveform", if (state.waveShown) "Hide ▴" else "Show ▾") { state.waveShown = !state.waveShown }
        if (state.waveShown) Waveform(state, env, hz, position, t, Modifier.padding(bottom = 4.dp), note)
    }
}

// ---------------------------------------------------------------- the pads

@Composable
private fun Pad(state: EditorState, t: Transport) {
    when (state.mode) {
        Mode.TIMING -> TimingPad(state, t)
        Mode.DRAG -> Column(Modifier.fillMaxWidth().glass()) {
            PaneHead("Drag sync")
            DragControls(state, t)
            if (state.armed == null) Text("tap a line above to put it on the bar", color = Ed.faint, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(16.dp))
            else SyncBar(state, t)
        }
        else -> {}
    }
}

/** Previous / next on top, Start / Commit / End under them -- the desktop's pad, at thumb size. */
@Composable
private fun TimingPad(state: EditorState, t: Transport) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PadKey("◀  Previous word", Modifier.weight(1f).height(44.dp), state.can("prev_word", t)) { state.fire("prev_word", t) }
            PadKey("Next word  ▶", Modifier.weight(1f).height(44.dp), state.can("next_word", t)) { state.fire("next_word", t) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PadKey("Start", Modifier.weight(1f).height(64.dp), state.can("sync_start", t)) { state.fire("sync_start", t) }
            PadKey("Commit", Modifier.weight(1.3f).height(64.dp), state.can("sync_next", t), strong = true) { state.fire("sync_next", t) }
            PadKey("End", Modifier.weight(1f).height(64.dp), state.can("sync_end", t)) { state.fire("sync_end", t) }
        }
    }
}

@Composable
private fun PadKey(label: String, modifier: Modifier, why: String?, strong: Boolean = false, go: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.clip(shape).background(if (strong) Ed.text else Ed.glassDeep).then(Modifier.glass(shape, Color.Transparent))
        .clickable(enabled = why == null) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); go() }
        .semantics { if (why != null) stateDescription = why },
        contentAlignment = Alignment.Center) {
        Text(label, color = when { why != null -> Ed.faint; strong -> Ed.onAccent; else -> Ed.text },
            fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}

@Composable
private fun DragControls(state: EditorState, t: Transport) {
    val row = state.armed
    val g = row?.let { state.doc.group(it.first, it.second) }
    val left = g?.syls?.count { !it.timed } ?: 0
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (row == null) "Nothing armed"
            else (if (row.second > 0) "ad-lib of " else "") + "line ${row.first + 1}" +
                if (left > 0) " · $left of ${g!!.syls.size} untimed" else " · all timed",
            color = Ed.mute, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        GBtn("Replay", pad = 9.dp, size = 12, enabled = state.can("drag_replay", t) == null) { state.replay(t) }
        GBtn("Skip", pad = 9.dp, size = 12) { state.skipRow() }
    }
}

// ------------------------------------------------------ selection and picks

@Composable
private fun SelectionBar(state: EditorState) {
    val rows = state.selectedRows
    val lines = state.selectedLines
    Row(Modifier.fillMaxWidth().glass().horizontalScroll(rememberScrollState()).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        GBtn("✕ ${rows.size}", pad = 10.dp) { state.selected = emptySet() }
        GBtn("↑", pad = 12.dp) { state.perform { Ops.moveRows(it, rows, -1) }; state.selected = emptySet() }
        GBtn("↓", pad = 12.dp) { state.perform { Ops.moveRows(it, rows, 1) }; state.selected = emptySet() }
        if (lines.size > 1) GBtn("Merge") { state.perform { Ops.mergeRuns(it, lines) }; state.selected = emptySet() }
        GBtn("Duplicate") { state.perform { Ops.duplicateRows(it, rows) }; state.selected = emptySet() }
        GBtn("Main / duet") { state.perform { d -> Ops.swapAgents(d, lines) } }
        GBtn("Spread") { state.perform { Ops.spreadRows(it, rows) } }
        GBtn("Clear times") { state.perform { Ops.clearTimes(it, rows) } }
        if (rows.all { it.voice == 0 }) {
            GBtn("Ad-lib of line above") { state.perform { Ops.linesToBacking(it, rows, -1) }; state.selected = emptySet() }
            GBtn("Take ad-lib into lead") { state.perform { Ops.toLeads(it, rows) } }
        } else {
            GBtn("Make ordinary line") { state.perform { Ops.adlibsToLines(it, rows) }; state.selected = emptySet() }
            GBtn("Own row") { state.perform { Ops.splitOffBackings(it, rows) }; state.selected = emptySet() }
        }
        GBtn("Delete", danger = true) { state.perform { Ops.deleteRows(it, rows) }; state.selected = emptySet() }
    }
}

@Composable
private fun PickBar(state: EditorState, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().glass().padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("${state.picks.size} word${if (state.picks.size == 1) "" else "s"} picked", color = Ed.text, fontSize = 13.sp,
            modifier = Modifier.weight(1f).padding(start = 6.dp))
        GBtn("Unpick") { state.picks = emptySet() }
        GBtn("Act on them…", strong = true, onClick = open)
    }
}

@Composable
private fun StatusLine(state: EditorState) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(state.said.ifEmpty { state.summary }, color = Ed.mute, fontSize = 11.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (state.mode == Mode.TIMING || state.mode == Mode.EDIT) Text(state.nextLabel, color = Ed.mute, fontSize = 11.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).widthIn(max = 220.dp))
    }
}

/** A sheet of commands, each a row to tap. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CmdSheet(title: String, items: List<Cmd>, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = Color(0xFF16161B), contentColor = Ed.text,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Ed.faint) }) {
        Text(title, color = Ed.text, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            for (c in items) Text(c.label, color = if (c.danger) Ed.warn else Ed.text, fontSize = 15.sp,
                modifier = Modifier.fillMaxWidth().clickable { close(); c.go() }.padding(horizontal = 20.dp, vertical = 13.dp))
        }
    }
}
