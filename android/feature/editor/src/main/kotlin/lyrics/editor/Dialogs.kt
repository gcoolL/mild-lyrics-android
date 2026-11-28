package lyrics.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import lyrics.document.asText
import lyrics.edit.Ops
import lyrics.edit.Row
import lyrics.edit.working

private val DIALOG = Color(0xFF17171C)

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Ed.text, unfocusedTextColor = Ed.text, cursorColor = Ed.accent,
    focusedBorderColor = Ed.text.copy(alpha = 0.6f), unfocusedBorderColor = Ed.rule,
    focusedLabelColor = Ed.mute, unfocusedLabelColor = Ed.faint)

@Composable
private fun EdDialog(title: String, close: () -> Unit, ok: String = "OK", enabled: Boolean = true,
                     onOk: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = close, containerColor = DIALOG,
        title = { Text(title, color = Ed.text, fontWeight = FontWeight.Bold) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = body) },
        confirmButton = { GBtn(ok, strong = true, enabled = enabled) { onOk(); close() } },
        dismissButton = { GBtn("Cancel", onClick = close) },
    )
}

@Composable
private fun Hint(text: String) = Text(text, color = Ed.mute, fontSize = 12.sp)

/** A word, a line, an ad-lib: one box of text. */
@Composable
fun WordsDialog(a: Ask.Words, close: () -> Unit) {
    var text by remember { mutableStateOf(a.initial) }
    EdDialog(a.title, close, onOk = { a.apply(text.trim()) }) {
        OutlinedTextField(text, { text = it }, singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth())
        Hint(a.hint)
    }
}

private fun metaText(v: Any?): String = when (v) {
    null -> ""
    is JsonArray -> v.joinToString(", ") { runCatching { it.jsonPrimitive.content }.getOrDefault("") }
    is JsonPrimitive -> v.content
    is List<*> -> v.joinToString(", ")
    else -> v.toString()
}

/** Title, artist, songwriters and language -- the desktop's Song info. */
@Composable
fun InfoDialog(state: EditorState, playerTitle: String, playerArtist: String, close: () -> Unit) {
    val m = state.doc.meta
    var title by remember { mutableStateOf(metaText(m["Title"])) }
    var artist by remember { mutableStateOf(metaText(m["Artist"])) }
    var writers by remember { mutableStateOf(metaText(m["SongWriters"])) }
    var lang by remember { mutableStateOf(metaText(m["LanguageISO2"] ?: m["Language"])) }
    EdDialog("Song info", close, onOk = {
        state.setMeta(mapOf(
            "Title" to title.trim(), "Artist" to artist.trim(), "LanguageISO2" to lang.trim(),
            "SongWriters" to writers.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                .takeIf { it.isNotEmpty() }?.let { w -> JsonArray(w.map { JsonPrimitive(it) }) },
        ))
    }) {
        OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(artist, { artist = it }, label = { Text("Artist") }, singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(writers, { writers = it }, label = { Text("Songwriters, comma separated") }, colors = fieldColors(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(lang, { lang = it }, label = { Text("Language (e.g. en, ja)") }, singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth())
        GBtn("Title and artist from the player") { title = playerTitle; artist = playerArtist }
    }
}

/** Move the selected lines, or the whole song, by a set amount. */
@Composable
fun OffsetDialog(state: EditorState, close: () -> Unit) {
    var text by remember { mutableStateOf("0.000") }
    val rows = state.selectedRows
    val sec = text.replace(',', '.').toDoubleOrNull()
    EdDialog("Offset", close, enabled = sec != null && sec != 0.0, onOk = {
        val rs = rows.ifEmpty { state.doc.lines.indices.map { Row(it) } }
        state.perform { Ops.shift(it, rs, sec!!) }
    }) {
        Hint(if (rows.isNotEmpty()) "Moves the ${rows.size} selected row(s)." else "Moves every line in the song.")
        OutlinedTextField(text, { text = it }, singleLine = true, suffix = { Text("s", color = Ed.mute) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), colors = fieldColors(), modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in listOf(-0.1, -0.01, 0.01, 0.1)) GBtn("%+.2f".format(java.util.Locale.ROOT, d), pad = 8.dp, size = 12) {
                text = "%.3f".format(java.util.Locale.ROOT, (sec ?: 0.0) + d)
            }
        }
        Hint("Later is positive: +0.200 makes every word come a fifth of a second later.")
    }
}

/** The whole lyric as text. Rows not changed keep everything; changed ones keep each word's time. */
@Composable
fun AsTextDialog(state: EditorState, cmds: Commands, close: () -> Unit) {
    val was = remember { asText(state.doc) }
    var text by remember { mutableStateOf(was) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(DIALOG).windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Edit as text", color = Ed.text, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                GBtn("Cancel", onClick = close)
                Spacer(Modifier.width(8.dp))
                GBtn("Apply", strong = true, enabled = text != was) { cmds.applyText(text); close() }
            }
            Spacer(Modifier.height(6.dp))
            Hint("> = duet voice  ·  (brackets) = backing vocals  ·  unchanged lines keep their timing, changed ones keep each word's.")
            OutlinedTextField(text, { text = it }, colors = fieldColors(),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Ed.text),
                modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp))
        }
    }
}

/** Split the song into syllables, with a look first at what would change. */
@Composable
fun AutoSplitDialog(state: EditorState, close: () -> Unit) {
    var redo by remember { mutableStateOf(false) }
    val changes = remember(state.version, redo) {
        val d = state.doc.working()
        val out = mutableListOf<String>()
        for (i in d.lines.indices) for (v in d.lines[i].groups().indices) {
            val g = d.group(i, v)!!
            val before = g.words().map { r -> r.map { g.syls[it].text } }
            Ops.syllabify(d, i, v, resplit = redo)
            val after = g.words().map { r -> r.map { g.syls[it].text } }
            if (before.size == after.size) for ((b, a) in before.zip(after)) if (b != a) out.add(a.joinToString("·"))
        }
        out
    }
    EdDialog("Auto split", close, ok = "Split ${changes.size} word(s)", enabled = changes.isNotEmpty(), onOk = {
        state.perform { d ->
            var n = 0
            for (i in d.lines.indices) for (v in d.lines[i].groups().indices) if (Ops.syllabify(d, i, v, resplit = redo) != null) n++
            if (n > 0) "split words on $n row(s)" else null
        }
    }) {
        Hint("Every word cut into the syllables it is sung in. A word's time is shared out over its pieces.")
        GSwitch("Cut words already cut again", redo) { redo = it }
        if (changes.isEmpty()) Hint("Nothing left to split.")
        else LazyColumn(Modifier.heightIn(max = 260.dp).fillMaxWidth()) {
            items(changes.distinct()) { Text(it, color = Ed.text, fontSize = 14.sp, modifier = Modifier.padding(vertical = 2.dp)) }
        }
    }
}

/** Choose where to cut one word: tap between letters. */
@Composable
fun SplitDialog(state: EditorState, a: Ask.Split, close: () -> Unit) {
    val g = state.doc.group(a.line, a.voice) ?: run { close(); return }
    val run = g.words().getOrNull(a.word) ?: run { close(); return }
    val text = g.wordText(run)
    val start = remember {
        var at = 0
        run.dropLast(1).map { at += g.syls[it].text.length; at }.toSet()
    }
    var cuts by remember { mutableStateOf(start) }
    EdDialog("Split “$text”", close, enabled = cuts != start, onOk = {
        state.perform { d ->
            if (run.size > 1) Ops.mergeSyllables(d, a.line, a.voice, run.first(), run.last())
            if (cuts.isEmpty()) "joined the word into one syllable"
            else Ops.splitAt(d, a.line, a.voice, run.first(), cuts.sorted())
        }
    }) {
        Hint("Tap between two letters to cut there, or on a cut to take it away.")
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            for ((i, ch) in text.withIndex()) {
                if (i > 0) {
                    val on = i in cuts
                    Box(Modifier.width(18.dp).height(44.dp).clip(RoundedCornerShape(6.dp))
                        .clickable { cuts = if (on) cuts - i else cuts + i },
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.width(if (on) 3.dp else 1.dp).height(if (on) 34.dp else 18.dp)
                            .background(if (on) Ed.accent else Ed.faint))
                    }
                }
                Text(ch.toString(), color = Ed.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        val pieces = buildList {
            var p = 0
            for (c in cuts.sorted()) { add(text.substring(p, c)); p = c }
            add(text.substring(p))
        }
        Text(pieces.joinToString(" · "), color = Ed.mute, fontSize = 14.sp)
    }
}

/** What is set once for timing: the run-up before a replay, repeats timed from one tap. */
@Composable
fun TimingSettingsDialog(state: EditorState, close: () -> Unit) {
    var pre by remember { mutableDoubleStateOf(state.preroll) }
    AlertDialog(onDismissRequest = close, containerColor = DIALOG,
        title = { Text("Timing settings", color = Ed.text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Replay run-up", color = Ed.text, fontSize = 14.sp)
                Seg(listOf(0.5, 1.0, 1.5, 2.0, 3.0), pre, { "${it}s" }) { pre = it; state.preroll = it }
                Hint("How far before a line “Play the row” starts.")
                Text("Tap lag", color = Ed.text, fontSize = 14.sp)
                var lag by remember { mutableIntStateOf((state.tapLag * 1000).toInt()) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (d in listOf(-50, -10)) GBtn("$d", pad = 8.dp, size = 12) { lag = (lag + d).coerceIn(-500, 500); state.tapLag = lag / 1000.0 }
                    Text("$lag ms", color = Ed.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.widthIn(min = 64.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    for (d in listOf(10, 50)) GBtn("+$d", pad = 8.dp, size = 12) { lag = (lag + d).coerceIn(-500, 500); state.tapLag = lag / 1000.0 }
                }
                Hint("Your reaction time. Tapped and dragged times are moved earlier by this much. If words land late, raise it.")
                GSwitch("Time repeats from their first tap", state.repeatFill) { state.repeatFill = it }
                Hint("Tapping the first word of a line already sung and timed earlier times the rest of it like the earlier one.")
                GSwitch("Follow the song in the list", state.follow) { state.follow = it }
            }
        },
        confirmButton = { GBtn("Done", strong = true, onClick = close) })
}
