package lyrics.app

import lyrics.viewer.Ink

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.render.RENDERERS
import lyrics.viewer.Settings

private val ACCENT @androidx.compose.runtime.Composable get() = Ink.accent
private val SHEET @androidx.compose.runtime.Composable get() = Ink.surface
private val DIM @androidx.compose.runtime.Composable get() = Ink.text.copy(alpha = 0.55f)

/** What a held line can do -- the desktop's right-click on a line, and a picture to share. Song-wide things are behind the dots. */
data class LineActions(
    val onShare: () -> Unit,
    val onCopyTimed: () -> Unit,
    val onRoman: (String) -> Unit,
    /** The person who timed this sync, or empty -- for prefer / refuse. */
    val maker: String,
    val preferred: Boolean,
    val refused: Boolean,
    val onPrefer: () -> Unit,
    val onRefuse: () -> Unit,
    /** The line's current romanisation, for editing. */
    val roman: String,
    val onSeek: () -> Unit,
    /** Play this line over and over (line_loop.py); null for an untimed line. */
    val onLoop: (() -> Unit)? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LineSheet(line: String, act: LineActions, onClose: () -> Unit) {
    val context = LocalContext.current
    var editing by remember { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun go(f: () -> Unit) = { onClose(); f() }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = state,
        modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars), containerColor = Mild.sheet) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("\u201c$line\u201d", color = Mild.t, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 10.dp))
            MenuItem(Icons.play, "Play from this line", null, null, go(act.onSeek))
            act.onLoop?.let { MenuItem(Icons.refresh, "Loop this line", "Until a seek, a new song or Loop off", null, go(it)) }
            MenuItem(Icons.share, "Share as picture", null, null, go(act.onShare))
            MenuItem(Icons.copy, "Copy line", null, null, go { copy(context, "lyric", line) })
            MenuItem(Icons.clock, "Copy with timestamp", null, null, go(act.onCopyTimed))
            MenuItem(Icons.languages, "Edit romanisation", act.roman.ifEmpty { null }, null) { editing = true }
            if (act.maker.isNotEmpty()) {
                MenuItem(if (act.preferred) Icons.check else Icons.thumbUp,
                    if (act.preferred) "Stop preferring ${act.maker}" else "Prefer ${act.maker}'s syncs", null, null, go(act.onPrefer))
                MenuItem(Icons.ban, if (act.refused) "Stop refusing ${act.maker}" else "Refuse ${act.maker}'s syncs", null, null, go(act.onRefuse))
            }
        }
    }
    if (editing) {
        var text by remember { mutableStateOf(act.roman) }
        MildDialog("Romanisation", "Save", onConfirm = { act.onRoman(text.trim()); editing = false; onClose() },
                   onDismiss = { editing = false }, note = "Kept for this song. Empty puts the automatic one back.") {
            MildField(text, { text = it }, "How this line reads", onDone = { act.onRoman(text.trim()); editing = false; onClose() })
        }
    }
}

/** What the viewer knows about where these words came from -- the desktop's song info (I). */
@Composable
fun SongInfo(title: String, artist: String, album: String, held: Lyrics.Held?, onClose: () -> Unit,
             card: (suspend () -> Pair<lyrics.sources.Card?, List<String>>)? = null) {
    val body = held?.body
    var got by remember { mutableStateOf<Pair<lyrics.sources.Card?, List<String>>?>(null) }
    LaunchedEffect(Unit) { if (card != null) got = runCatching { card() }.getOrNull() }
    val doc = lyrics.document.payload(body)
    val writers = (doc["SongWriters"] as? kotlinx.serialization.json.JsonArray).orEmpty()
        .mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
    val makers = lyrics.sources.creditsOf(body).map { it.name }.filter { it.isNotEmpty() }
    AlertDialog(onDismissRequest = onClose, title = { Text(title.ifEmpty { "Song info" }) },
        text = {
            Column {
                Text(artist, color = Ink.text)
                if (album.isNotEmpty()) Text(album, color = DIM)
                Spacer(Modifier.height(10.dp))
                Text("Lyrics: ${held?.from?.ifEmpty { "—" } ?: "—"} (${held?.quality ?: "none"})", color = Ink.text)
                if (makers.isNotEmpty()) Text("Timed by ${makers.joinToString(", ")}", color = DIM)
                val allWriters = writers.ifEmpty { got?.second.orEmpty() }
                if (allWriters.isNotEmpty()) Text("Written by ${allWriters.joinToString(", ")}", color = DIM)
                got?.first?.let { c ->
                    if (c.album.isNotEmpty() && album.isEmpty()) Text("On ${c.album}", color = DIM)
                    c.explicit?.let { Text(if (it) "Explicit" else "Clean", color = DIM) }
                    Text("Card from ${c.from}", color = DIM, fontSize = 11.sp)
                }
                if (card != null && got == null) Text("Asking the catalogues…", color = DIM, fontSize = 11.sp)
                val lines = lyrics.document.items(doc).size
                Text("$lines lines", color = DIM)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}

/**
 * Searching by hand: when the player's tags are wrong -- "Track 03", a
 * remaster suffix, a featured artist in the title -- the reader types what the
 * song is, and that correction is kept for this track from then on.
 */
@Composable
fun ManualSearch(title: String, artist: String, onSearch: (String, String) -> Unit, onClose: () -> Unit) {
    var t by remember { mutableStateOf(title) }
    var a by remember { mutableStateOf(artist) }
    val go = { onSearch(t.trim(), a.trim()); onClose() }
    MildDialog("Search by hand", "Search", onConfirm = go, onDismiss = onClose, enabled = t.isNotBlank(),
               note = "Kept for this track, so it is found this way next time too.") {
        FieldLabel("TITLE")
        MildField(t, { t = it }, "Title")
        Spacer(Modifier.height(12.dp))
        FieldLabel("ARTIST")
        MildField(a, { a = it }, "Artist", onDone = { if (t.isNotBlank()) go() })
    }
}

fun copy(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

/**
 * Everything the viewer knows about why the words are what they are, as one
 * block of text: turns "the lyrics are off" into a report worth acting on.
 * The Genius token is never in it.
 */
fun diagnostics(
    held: Lyrics.Held?, reading: lyrics.clock.Reading?, nowPlaying: lyrics.media.NowPlaying,
    set: Settings, offsets: Offsets, context: Context,
): String = buildString {
    val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
    appendLine("Mild Lyrics ${pkg.versionName} on Android ${android.os.Build.VERSION.RELEASE} (${android.os.Build.MODEL})")
    appendLine()
    appendLine("Song: ${reading?.meta?.title} — ${reading?.meta?.artist} (${reading?.meta?.length}s)")
    appendLine("Track id: ${reading?.tid}  status: ${reading?.status}  player: ${reading?.who}")
    appendLine("Following: ${nowPlaying.pinned.ifEmpty { "whichever ranks highest" }}  access: ${nowPlaying.allowed()}")
    appendLine("Players: " + runCatching { nowPlaying.players().joinToString { "${it.pkg}${if (it.playing) "" else " (paused)"}" } }.getOrDefault("?"))
    appendLine()
    appendLine("Lyrics from: ${held?.from ?: "-"}  quality: ${held?.quality ?: "-"}")
    appendLine("Loaded in: ${if ((held?.took ?: -1.0) >= 0) String.format(java.util.Locale.ROOT, "%.2f s", held!!.took) else "-"}  came: ${held?.came ?: "-"}")
    for (a in held?.tried.orEmpty()) appendLine("  ${a.source.id}: ${a.quality}" +
        (if (a.secs >= 0) String.format(java.util.Locale.ROOT, " in %.2f s", a.secs) else "") +
        (if (a.why.isNotEmpty()) " (${a.why})" else ""))
    for ((k, v) in held?.faults.orEmpty()) appendLine("  fault ${k}: $v")
    appendLine()
    appendLine("Offsets: global ${signed(set.offset)}, ${offsets.route.name} ${signed(offsets.device())}" +
               "  output delay: ${lyrics.media.OutDelay.said()}${if (reading?.outHere == true) " (applied)" else ""}")
    appendLine()
    appendLine("Frames: " + (lyrics.viewer.Frames.stats()?.let { String.format(java.util.Locale.ROOT, "%.0f fps, paint %.1f ms, worst %.0f ms", it.fps, it.paintMs, it.worstMs) } ?: "none drawn lately") +
               "  cap ${lyrics.viewer.Power.fps(set).toInt()}${if (lyrics.viewer.Power.saving) " (saving power)" else ""}")
    appendLine("Visualiser: ${Debug.viz?.invoke() ?: "off"}")
    val rt = Runtime.getRuntime()
    appendLine("Memory: heap ${(rt.totalMemory() - rt.freeMemory()) shr 20}/${rt.maxMemory() shr 20} MB, ${Thread.activeCount()} threads")
    appendLine()
    appendLine("Settings:")
    for ((k, v) in set.all().toSortedMap()) {
        if (Regex("token|secret|refresh|session|cookie|pass|auth").containsMatchIn(k)) appendLine("  $k = ${if ((v as? String).isNullOrEmpty()) "(none)" else "(set)"}")
        else appendLine("  $k = $v")
    }
    val crash = App.trouble(context)
    if (crash.isFile) { appendLine(); appendLine("Last crash:"); append(crash.readText().take(4000)) }
    appendLine(); appendLine("Log:"); append(Debug.ownLog().takeLast(12000))
}

/**
 * What review mode found, line by line, worst first within a line -- the
 * desktop's review page, as a sheet. A tap takes the song to that moment.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewSheet(marks: List<lyrics.sources.Mark>, onJump: (Double) -> Unit, onClose: () -> Unit) {
    var level by remember { mutableStateOf("all") }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = state,
        modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars), containerColor = Mild.sheet) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            val counts = marks.groupingBy { it.level }.eachCount()
            Text("Timing check", color = Mild.t, fontSize = 22.sp, fontWeight = FontWeight.Black)
            Text(if (marks.isEmpty()) "Nothing to stop at in this file."
                 else "${counts["error"] ?: 0} wrong · ${counts["warn"] ?: 0} doubtful · ${counts["note"] ?: 0} worth a look",
                 color = Mild.t(0.6f), fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp))
            Seg(listOf("all" to "All", "error" to "Wrong", "warn" to "Doubtful", "note" to "Notes"), level,
                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), fill = true, padX = 6.dp) { level = it }
            val shown = marks.filter { level == "all" || it.level == level }
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(shown.size) { n ->
                    val m = shown[n]
                    val tint = when (m.level) {
                        "error" -> if (Mild.light) Color(0xFFC62828) else Color(0xFFFF8A80)
                        "warn" -> if (Mild.light) Color(0xFF9A6200) else Color(0xFFFFD180)
                        else -> Mild.t(0.7f)
                    }
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .then(if (m.at != null) Modifier.clickable { onJump(m.at!!) } else Modifier)
                        .padding(vertical = 9.dp, horizontal = 2.dp)) {
                        Text("${m.line + 1}", color = Mild.t(0.45f), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                             modifier = Modifier.width(34.dp))
                        Text(m.says, color = tint, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Everything a finger (or a key) can do, in one place -- reachable any time, not only the first time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GesturesSheet(onClose: () -> Unit) {
    val rows = listOf(
        "The lyrics" to listOf(
            "Tap a line" to "jump the song to it",
            "Double-tap" to "play or pause",
            "Drag up or down" to "look around the song; it comes back to the line being sung four seconds after you let go",
            "Flick" to "scroll fast, the same way",
            "Pinch" to "make the words bigger or smaller",
            "Hold a line" to "share it as a picture, copy it, copy it with its time, edit its romanisation, or play from it",
            "Aa" to "the lyric style, text size, romanisation and cover colours, seen live on the song",
            "⋯ in the header" to "the song's artist, album and credits; fix, search, reload or save the lyrics; timing; which player is followed",
            "Drag along the progress bar" to "seek",
        ),
        "The player" to listOf(
            "Swipe up on Now Playing" to "what is up next",
            "Swipe down on Now Playing" to "back to the words",
            "Hold a queued song and drag" to "move it in the queue",
            "⋯ or hold on a song" to "play it next, add it to the queue, like it, go to its artist or album, make a queue from it",
        ),
        "The mini player" to listOf(
            "Tap the title" to "the song's page and credits",
            "Tap the artist" to "the artist",
            "Tap the artwork" to "the album",
            "Tap anywhere else" to "the lyrics",
        ),
        "The editor" to listOf(
            "Drag across the bar (Drag mode)" to "time a whole row in one pass, in step with the song",
            "Second finger while dragging" to "cancel the pass; the row goes back as it was",
            "Hold a row" to "select it; then act on the selection from the bar below",
            "Tap a word" to "put the tap pad's cursor on it",
            "Drag an edge on the waveform" to "move when that syllable starts or ends",
            "Pinch the waveform" to "zoom",
        ),
        "With a keyboard" to listOf(
            "Space · N · P" to "play/pause · next · previous",
            "↑ ↓ · ← →" to "previous or next line · five seconds back or on",
            "[ ] · Shift+[ ] · 0" to "this song 50 ms earlier or later · 10 ms · clear",
            "C · R · S · I" to "copy the lyrics · reload · save .ttml · song info",
            "F · /" to "fullscreen · search by hand",
        ),
    )
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = state,
        modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars), containerColor = Mild.sheet) {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.padding(bottom = 24.dp)) {
            item { Text("Gestures", color = Mild.t, fontSize = 22.sp, fontWeight = FontWeight.Black,
                        modifier = Modifier.padding(start = 22.dp, bottom = 4.dp)) }
            for ((head, list) in rows) {
                item { Text(head.uppercase(), color = Mild.t(0.45f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp, modifier = Modifier.padding(start = 22.dp, top = 18.dp, bottom = 4.dp)) }
                items(list.size) { k ->
                    val (what, does) = list[k]
                    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 7.dp)) {
                        Text(what, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(does, color = Mild.t(0.55f), fontSize = 13.5.sp, lineHeight = 18.sp)
                    }
                }
            }
        }
    }
}
