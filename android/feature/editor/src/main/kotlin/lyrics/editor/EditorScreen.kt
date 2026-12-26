package lyrics.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
 * The lyric editor, for a phone. The lyric gets the screen; everything else
 * sits in a dock at the bottom, where the thumb is.
 *
 *     ‹  title / artist                    ↶ ↷ ⋯
 *     ┌ the lyric, line per line, chips per syllable ┐
 *     │                                   (toasts)   │
 *     ┌ waveform strip: drag it to scrub (not Preview) ┐
 *     the mode's pad -- or the selection / picks bar
 *     ▶  0:21.84  ──────●─────────   (clock: tap → Playback sheet, drag → scrub)
 *     [ Edit | Timing | Drag sync | Preview ]
 *
 * ⋯ holds every command without a key of its own, grouped; tapping a word
 * twice, a line's number, or "Act on them…" opens that thing's own sheet.
 * The modes only decide what is SHOWN, as on the desktop: a word can be
 * fixed while timing and timed while editing.
 */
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
    /** What Export can write: (key, name, what it keeps). */
    formats: List<Triple<String, String, String>>,
    onClose: () -> Unit,
    /** Takes the reader's saved edit away and closes; null when there is none. */
    onDropEdit: (() -> Unit)? = null,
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
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    // Preview can hide the top bar and the modes, leaving the lyric and the playback bar.
    var chrome by remember { mutableStateOf(true) }
    val cmds = remember(state, transport) {
        Commands(state, transport) { a -> if (a == Ask.Settings) sheet = Sheet.Playback else ask = a }
    }
    BackHandler {
        when {
            state.sweep.live -> state.sweepCancel()
            state.finding -> state.finding = false
            !chrome -> chrome = true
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
    val pickMode: (Mode) -> Unit = {
        if (state.sweep.live) state.sweepCancel()
        state.mode = it
        chrome = true
        if (it == Mode.DRAG && state.armed == null) state.armed = lyrics.edit.nextToTime(state.doc)
    }
    // How long the song is, for the seek bar: the audio's own length where we read it, else past the last timed word.
    val length = remember(envelope, envelopeHz, state.version) {
        if (envelope != null && envelopeHz > 0) envelope.size.toDouble() / envelopeHz
        else state.doc.lines.mapNotNull { it.span().let { s -> s.second ?: s.first } }.maxOrNull()?.let { it + 10.0 }
    }
    val wide = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    // A phone on its side, not a tablet: the pads come down a size, or the keys tapped in time fall off the foot.
    val low = wide && LocalConfiguration.current.screenHeightDp < 600
    val showChrome = state.mode != Mode.PREVIEW || chrome
    val playback: @Composable () -> Unit = {
        MiniTransport(state, transport, position, length, onClock = { sheet = Sheet.Playback },
            extra = if (state.mode == Mode.PREVIEW) ({
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { chrome = !chrome }
                    .semantics { contentDescription = if (chrome) "Hide the controls" else "Show the controls" },
                    contentAlignment = Alignment.Center) {
                    Icon(EdIcons.Expand, null, tint = Ed.text, modifier = Modifier.size(20.dp))
                }
            }) else null)
    }
    val wave: @Composable () -> Unit = {
        if (state.mode != Mode.PREVIEW && state.waveShown)
            WaveStrip(state, envelope, envelopeHz, envelopeNote, position, transport,
                tall = wide && (!low || state.mode == Mode.EDIT), slim = low && state.mode != Mode.EDIT)
    }
    val pad: @Composable () -> Unit = {
        when {
            state.picks.isNotEmpty() -> PickBar(state) {
                // One word picked is just a word: its own sheet, with the cursor on it.
                val one = state.picks.singleOrNull()
                val run = one?.let { p -> state.doc.group(p.line, p.voice)?.words()?.getOrNull(p.word) }
                if (one != null && run != null) {
                    state.cursor = Triple(one.line, one.voice, run.first())
                    state.picks = emptySet()
                    sheet = Sheet.Word
                } else sheet = Sheet.Picked
            }
            state.selected.isNotEmpty() && state.mode != Mode.PREVIEW -> SelectionBar(state) { sheet = Sheet.Selection }
            state.mode == Mode.TIMING -> TimingPad(state, transport, low)
            state.mode == Mode.DRAG -> DragPad(state, transport, low)
            else -> {}
        }
    }

    // Rounded screen corners cut into the bottom row: what of a corner the system bars don't
    // already keep clear is kept clear here (a circle of radius r reaches in r(1 - 1/sqrt2) on its diagonal).
    val corner = bottomCorner()
    val navBottom = with(LocalDensity.current) { WindowInsets.safeDrawing.getBottom(this).toDp() }
    val cornerLift = (corner * 0.3f - navBottom).coerceAtLeast(0.dp)
    val cornerSide = (corner * 0.3f - 8.dp).coerceAtLeast(0.dp)
    Box(Modifier.fillMaxSize().backdrop(palette)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
            .padding(horizontal = 8.dp, vertical = 4.dp).padding(bottom = cornerLift), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.finding) FindBar(state)
            else if (showChrome) TopBar(state, onClose = { onSave(); onClose() },
                modes = if (low) ({ ModeBar(state, pickMode) }) else null) { sheet = Sheet.More }
            if (low && state.mode == Mode.PREVIEW) {
                // Nothing to put beside the preview: it has the whole width, over the playback bar.
                Middle(state, position, preview, Modifier.weight(1f), cmds, addWord,
                    onWord = { sheet = Sheet.Word }, onLine = { sheet = Sheet.Line(it) })
                playback()
            } else if (wide) {
                // Landscape: the dock on the left, the lyric on the right.
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The pad and playback are always in reach: what doesn't fit is
                    // the waveform, scrolled up out of their way.
                    Column(Modifier.weight(0.46f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val fold = rememberScrollState()
                        LaunchedEffect(fold.maxValue, state.mode) { fold.scrollTo(fold.maxValue) }
                        Column(Modifier.weight(1f, fill = false).verticalScroll(fold), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            wave(); pad()
                        }
                        playback()
                        if (showChrome && (!low || state.finding)) ModeBar(state, pickMode)
                    }
                    Middle(state, position, preview, Modifier.weight(0.54f), cmds, addWord,
                        onWord = { sheet = Sheet.Word }, onLine = { sheet = Sheet.Line(it) })
                }
            } else {
                Middle(state, position, preview, Modifier.weight(1f), cmds, addWord,
                    onWord = { sheet = Sheet.Word }, onLine = { sheet = Sheet.Line(it) })
                wave(); pad(); playback()
                if (showChrome) Box(Modifier.padding(horizontal = cornerSide)) { ModeBar(state, pickMode) }
            }
        }
    }

    val close = { sheet = null }
    when (val sh = sheet) {
        null -> {}
        Sheet.Word -> CmdSheet(wordTitle(state), wordSub(state), cmds.word(), close)
        Sheet.Picked -> CmdSheet("${state.picks.size} words picked", null, cmds.picked(), close)
        Sheet.Selection -> CmdSheet("${state.selected.size} selected", null, cmds.selection(), close)
        is Sheet.Line -> LineSheet(state, sh.index, cmds, openWord = { sheet = Sheet.Word }, close = close)
        Sheet.Playback -> PlaybackSheet(state, transport, position, close)
        Sheet.Export -> ExportSheet(formats, onExport, close)
        Sheet.More -> MoreSheet(moreGroups(state, cmds, onSave, { sheet = Sheet.Export }, { sheet = Sheet.Playback },
            onDropEdit?.let { drop -> { ask = Ask.Confirm("Remove your edit?",
                "The lyric goes back to the imported file or the online one. A copy of your edit is kept on the phone.",
                "Remove", drop) } }), state.mode, close)
    }
    when (val a = ask) {
        null -> {}
        is Ask.Words -> WordsDialog(a) { ask = null }
        Ask.Info -> InfoDialog(state, state.title, state.artist) { ask = null }
        Ask.Offset -> OffsetDialog(state) { ask = null }
        Ask.AsText -> AsTextDialog(state, cmds) { ask = null }
        Ask.AutoSplit -> AutoSplitDialog(state) { ask = null }
        is Ask.Split -> SplitDialog(state, a) { ask = null }
        Ask.Settings -> { ask = null; sheet = Sheet.Playback }
        is Ask.Confirm -> ConfirmDialog(a) { ask = null }
    }
}

/** Which sheet is up. */
private sealed interface Sheet {
    data object Word : Sheet
    data object Picked : Sheet
    data object Selection : Sheet
    data class Line(val index: Int) : Sheet
    data object Playback : Sheet
    data object Export : Sheet
    data object More : Sheet
}

/** ⋯'s groups, the current mode's first. */
private fun moreGroups(state: EditorState, cmds: Commands, onSave: () -> Unit, export: () -> Unit,
                       playback: () -> Unit, dropEdit: (() -> Unit)?): List<CmdGroup> {
    val file = CmdGroup("File", listOf(Cmd("Save") { onSave(); state.said = "saved" }, Cmd("Export…", go = export)) + cmds.file() +
        listOfNotNull(dropEdit?.let { Cmd("Remove your edit…", danger = true, go = it) }))
    val lines = CmdGroup("Lines", cmds.lines())
    val words = CmdGroup("Words", cmds.words())
    val voices = CmdGroup("Voices", cmds.voices())
    val timing = CmdGroup("Timing", cmds.nudges() + cmds.timing())
    val drag = CmdGroup("Drag sync", cmds.drag())
    val settings = CmdGroup("Settings", listOf(
        Cmd("Timing settings…", go = playback),
        Cmd(if (state.waveShown) "Hide the waveform" else "Show the waveform") { state.waveShown = !state.waveShown }))
    return when (state.mode) {
        Mode.EDIT -> listOf(lines, words, voices, timing, file, settings)
        Mode.TIMING -> listOf(timing, lines, words, voices, file, settings)
        Mode.DRAG -> listOf(drag, timing, lines, file, settings)
        Mode.PREVIEW -> listOf(file, settings)
    }.filter { it.items.isNotEmpty() }
}

private fun wordTitle(state: EditorState): String {
    val c = state.cursor ?: return "Word"
    val g = state.doc.group(c.first, c.second) ?: return "Word"
    val run = g.words().firstOrNull { c.third in it } ?: return "Word"
    val syl = g.syls.getOrNull(c.third)?.text ?: ""
    val word = g.wordText(run)
    return if (run.size > 1) "“$syl” in “$word”" else "“$word”"
}

private fun wordSub(state: EditorState): String {
    val c = state.cursor ?: return ""
    return (if (c.second > 0) "ad-lib of " else "") + "line ${c.first + 1}"
}

@Composable
private fun Middle(state: EditorState, position: Double, preview: @Composable (Doc, Double, Modifier) -> Unit,
                   modifier: Modifier, cmds: Commands, onAdd: (Int, Int) -> Unit, onWord: () -> Unit, onLine: (Int) -> Unit) {
    // The document is not snapshot state: reading the version is what redraws this when it changes.
    @Suppress("UNUSED_EXPRESSION") state.version
    Box(modifier.fillMaxWidth()) {
        if (state.mode == Mode.PREVIEW) preview(state.doc, position, Modifier.fillMaxSize())
        else if (state.doc.lines.isEmpty()) Column(Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No words yet", color = Ed.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Paste or type the lyric, one line per row, and time it after.", color = Ed.mute, fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            GBtn("Write the words…", strong = true) { cmds.file()[1].go() }
        }
        else LineList(state, position, onWord, onLine, onAdd, Modifier.fillMaxSize())
        Toast(state)
    }
}

/** The slim waveform over the dock; its handle makes it taller. [slim]: beside the pads of a phone on its side, with no room to. */
@Composable
private fun WaveStrip(state: EditorState, env: FloatArray?, hz: Int, note: String?, position: Double, t: Transport, tall: Boolean,
                      slim: Boolean = false) {
    var big by remember(tall) { mutableStateOf(tall) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ed.glass).border(1.dp, Ed.rule, RoundedCornerShape(12.dp))) {
        Waveform(state, env, hz, position, t, note = note, compact = !big, one = slim)
        if (!slim) Box(Modifier.fillMaxWidth().height(18.dp).clickable(role = Role.Button) { big = !big }
            .semantics { contentDescription = if (big) "Make the waveform slim" else "Make the waveform taller" },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(width = 32.dp, height = 3.dp).clip(RoundedCornerShape(2.dp)).background(Ed.faint))
        }
    }
}

// ------------------------------------------------------------------ top bar

@Composable
private fun TopBar(state: EditorState, onClose: () -> Unit, modes: (@Composable () -> Unit)? = null, onMore: () -> Unit) {
    // The document is not snapshot state: reading the version is what redraws this when it changes.
    @Suppress("UNUSED_EXPRESSION") state.version
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TopIcon(EdIcons.Back, "Done, saves", onClick = onClose)
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(state.title.ifBlank { "untitled" }, color = Ed.text, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(state.artist + if (state.dirty) " · unsaved" else " · saved", color = Ed.mute, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        // On a phone on its side the mode switch stands here, where there is width to spare.
        if (modes != null) Box(Modifier.weight(1.5f).padding(horizontal = 4.dp)) { modes() }
        TopIcon(EdIcons.Undo, "Undo", state.history.canUndo) { state.undo() }
        TopIcon(EdIcons.Redo, "Redo", state.history.canRedo) { state.redo() }
        TopIcon(EdIcons.More, "More: save, export, find, lines, words, voices, timing", onClick = onMore)
    }
}

@Composable
private fun TopIcon(icon: ImageVector, what: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = what }, contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (enabled) Ed.text else Ed.faint, modifier = Modifier.size(21.dp))
    }
}

// ---------------------------------------------------------------- find bar

/** Find and replace, over the top bar while it is open. Matches are marked in the list. */
@Composable
private fun FindBar(state: EditorState) {
    val hits = remember(state.version, state.query) { state.hits }
    val colors = TextFieldDefaults.colors(
        focusedContainerColor = Ed.glass, unfocusedContainerColor = Ed.glass,
        focusedTextColor = Ed.text, unfocusedTextColor = Ed.text, cursorColor = Ed.accent,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent)
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(state.query, { state.query = it; state.hit = 0 }, singleLine = true, colors = colors, shape = shape,
                placeholder = { Text("Find", color = Ed.faint) }, modifier = Modifier.weight(1f),
                textStyle = TextStyle(fontSize = 16.sp),
                suffix = { Text(if (state.query.isBlank()) "" else if (hits.isEmpty()) "none" else "${state.hit + 1}/${hits.size}",
                    color = Ed.mute, fontSize = 13.sp) })
            TopIcon(EdIcons.Back, "Previous match", hits.isNotEmpty()) { state.hit = (state.hit - 1 + hits.size) % hits.size }
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
                .clickable(enabled = hits.isNotEmpty(), role = Role.Button) { state.hit = (state.hit + 1) % hits.size }
                .semantics { contentDescription = "Next match" }, contentAlignment = Alignment.Center) {
                Icon(EdIcons.Back, null, tint = if (hits.isNotEmpty()) Ed.text else Ed.faint,
                    modifier = Modifier.size(21.dp).graphicsLayer { scaleX = -1f })
            }
            TopIcon(EdIcons.Close, "Close find") { state.finding = false }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextField(state.replacement, { state.replacement = it }, singleLine = true, colors = colors, shape = shape,
                placeholder = { Text("Replace with", color = Ed.faint) }, modifier = Modifier.weight(1f),
                textStyle = TextStyle(fontSize = 16.sp))
            GBtn("Replace", Modifier.height(48.dp), enabled = hits.isNotEmpty(), size = 14) {
                val (i, v) = hits[state.hit.coerceIn(0, hits.size - 1)]
                val q = state.query; val r = state.replacement
                state.perform { d -> val n = Ops.replaceIn(d, i, v, q, r); if (n > 0) "replaced $n on line ${i + 1}" else null }
            }
            GBtn("All", Modifier.height(48.dp), enabled = hits.isNotEmpty(), size = 14) {
                val q = state.query; val r = state.replacement; val rows = hits
                state.perform { d -> Ops.replaceAll(d, rows, q, r) }
                state.hit = 0
            }
        }
    }
}

/** The radius of the screen's bottom corners, or 0 where the system doesn't say (before Android 12). */
@Composable
private fun bottomCorner(): androidx.compose.ui.unit.Dp {
    if (android.os.Build.VERSION.SDK_INT < 31) return 0.dp
    val view = androidx.compose.ui.platform.LocalView.current
    val px = view.rootWindowInsets?.let { w ->
        maxOf(w.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0,
              w.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0)
    } ?: 0
    return with(LocalDensity.current) { px.toDp() }
}
