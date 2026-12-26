package lyrics.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    // A sheet from the bottom, not a dialog in the middle: the keys sit under the thumb.
    EdSheet(close, title) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
        SheetActions(ok, enabled, close, onOk)
    }
}

@Composable
private fun Hint(text: String) = Text(text, color = Ed.mute, fontSize = 14.sp, lineHeight = 19.sp)

/** Are you sure: for the few things that can't be taken back with undo. */
@Composable
fun ConfirmDialog(a: Ask.Confirm, close: () -> Unit) {
    EdDialog(a.title, close, ok = a.ok, onOk = a.go) { Hint(a.hint) }
}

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
    val had = remember { lang }
    EdDialog("Song info", close, ok = "Save", onOk = {
        state.setMeta(mapOf(
            "Title" to title.trim(), "Artist" to artist.trim(), "LanguageISO2" to lang.trim(),
            "SongWriters" to writers.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                .takeIf { it.isNotEmpty() }?.let { w -> JsonArray(w.map { JsonPrimitive(it) }) },
            // A language typed here is written as typed, not checked against the words.
            "_lang_settled" to (if (lang.isNotBlank() && lang.trim() != had.trim()) JsonPrimitive(true) else m["_lang_settled"].takeIf { lang.isNotBlank() }),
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
    EdDialog("Offset", close, ok = if (sec != null && sec != 0.0) "Move by %+.3f s".format(java.util.Locale.ROOT, sec) else "Move",
        enabled = sec != null && sec != 0.0, onOk = {
        val rs = rows.ifEmpty { state.doc.lines.indices.map { Row(it) } }
        state.perform { Ops.shift(it, rs, sec!!) }
    }) {
        Hint(if (rows.isNotEmpty()) "Moves the ${rows.size} selected row(s)." else "Moves every line in the song.")
        OutlinedTextField(text, { text = it }, singleLine = true, suffix = { Text("s", color = Ed.mute) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), colors = fieldColors(), modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in listOf(-0.1, -0.01, 0.01, 0.1)) GBtn("%+.2f".format(java.util.Locale.ROOT, d).replace("-", "−"),
                Modifier.weight(1f).height(48.dp), size = 15) {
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

/** A word Auto split would cut: its text, its cuts now, the cuts proposed, and how often it comes. */
private class Proposal(val text: String, val before: Set<Int>, val proposed: Set<Int>, var count: Int)

/** Character offsets where [pieces] meet, as cuts into their joined text. */
private fun cutsOf(pieces: List<String>): Set<Int> {
    var at = 0
    return pieces.dropLast(1).map { at += it.length; at }.toSet()
}

/**
 * Split the song into syllables, with every word it would cut shown first --
 * and each one's cuts changeable before anything happens. A word that comes
 * more than once is shown once; its cuts go to every copy.
 */
@Composable
fun AutoSplitDialog(state: EditorState, close: () -> Unit) {
    var redo by remember { mutableStateOf(false) }
    val proposals = remember(state.version, redo) {
        val d = state.doc.working()
        val out = LinkedHashMap<String, Proposal>()
        for (i in d.lines.indices) for (v in d.lines[i].groups().indices) {
            val g = d.group(i, v)!!
            val before = g.words().map { r -> r.map { g.syls[it].text } }
            Ops.syllabify(d, i, v, resplit = redo)
            val after = g.words().map { r -> r.map { g.syls[it].text } }
            if (before.size != after.size) continue
            for ((b, a) in before.zip(after)) {
                val text = a.joinToString("")
                if (b == a || b.joinToString("") != text) continue
                out.getOrPut(text) { Proposal(text, cutsOf(b), cutsOf(a), 0) }.count++
            }
        }
        out.values.toList()
    }
    val cuts = remember(proposals) { mutableStateMapOf<String, Set<Int>>().apply { proposals.forEach { put(it.text, it.proposed) } } }
    val doing = proposals.filter { cuts[it.text] != it.before }
    val n = doing.sumOf { it.count }
    EdDialog("Auto split", close, ok = if (n > 0) "Split $n word${if (n == 1) "" else "s"}" else "Split", enabled = n > 0, onOk = {
        val want = doing.associate { it.text to cuts[it.text]!! }
        state.perform { d ->
            var done = 0
            for (i in d.lines.indices) for (v in d.lines[i].groups().indices) {
                val g = d.group(i, v) ?: continue
                // Back to front, so a cut never moves the words still to come.
                for (wi in g.words().size - 1 downTo 0) {
                    val run = g.words()[wi]
                    if (run.size > 1 && !redo) continue
                    val c = want[g.wordText(run)] ?: continue
                    if (cutsOf(run.map { g.syls[it].text }) == c) continue
                    if (run.size > 1) Ops.mergeSyllables(d, i, v, run.first(), run.last())
                    if (c.isNotEmpty()) Ops.splitAt(d, i, v, run.first(), c.sorted())
                    done++
                }
            }
            if (done > 0) "cut $done word${if (done == 1) "" else "s"} into syllables" else null
        }
    }) {
        Hint("Every word cut into the syllables it is sung in; a word's time is shared out over its pieces. " +
            "Tap between two letters to cut there, or on a cut to take it away.")
        SwitchRow("Cut words already cut again", redo) { redo = it }
        if (proposals.isEmpty()) Hint("Nothing left to split.")
        else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ed.glass)) {
            for ((k, p) in proposals.withIndex()) {
                if (k > 0) HorizontalDivider(color = Ed.rule.copy(alpha = 0.5f), thickness = 1.dp)
                val mine = cuts[p.text] ?: p.proposed
                val skipped = mine == p.before
                Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        CutWord(p.text, mine, size = 20, faded = skipped) { at -> cuts[p.text] = if (at in mine) mine - at else mine + at }
                    }
                    if (p.count > 1) Text("×${p.count}", color = Ed.mute, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp))
                    Text(if (skipped) "Split" else "Skip", color = Ed.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp))
                            .clickable { cuts[p.text] = if (skipped) p.proposed else p.before }
                            .heightIn(min = 44.dp).wrapContentHeight().padding(horizontal = 10.dp))
                }
            }
        }
    }
}

/** A word's letters with a gap between each: tap a gap to cut there or to take the cut away. */
@Composable
private fun CutWord(text: String, cuts: Set<Int>, size: Int = 24, faded: Boolean = false, toggle: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        for ((i, ch) in text.withIndex()) {
            if (i > 0) {
                val on = i in cuts
                Box(Modifier.width(18.dp).height(44.dp).clip(RoundedCornerShape(6.dp)).clickable { toggle(i) }
                    .semantics { contentDescription = (if (on) "Cut" else "No cut") + " after ${text.substring(0, i)}" },
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.width(if (on) 3.dp else 1.dp).height(if (on) (size + 10).dp else 18.dp)
                        .background(if (on) Ed.accent else Ed.faint))
                }
            }
            Text(ch.toString(), color = if (faded) Ed.faint else Ed.text, fontSize = size.sp, fontWeight = FontWeight.SemiBold)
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
    EdDialog("Split “$text”", close, ok = "Split", enabled = cuts != start, onOk = {
        state.perform { d ->
            if (run.size > 1) Ops.mergeSyllables(d, a.line, a.voice, run.first(), run.last())
            if (cuts.isEmpty()) "joined the word into one syllable"
            else Ops.splitAt(d, a.line, a.voice, run.first(), cuts.sorted())
        }
    }) {
        Hint("Tap between two letters to cut there, or on a cut to take it away.")
        CutWord(text, cuts) { i -> cuts = if (i in cuts) cuts - i else cuts + i }
        val pieces = buildList {
            var p = 0
            for (c in cuts.sorted()) { add(text.substring(p, c)); p = c }
            add(text.substring(p))
        }
        Text(pieces.joinToString(" · "), color = Ed.mute, fontSize = 14.sp)
    }
}

/** Export: pick a format, then the system's save dialog. */
@Composable
fun ExportSheet(formats: List<Triple<String, String, String>>, onExport: (String) -> Unit, close: () -> Unit) {
    var fmt by remember { mutableStateOf("ttml") }
    EdSheet(close, "Export") {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ed.glass)) {
            for ((i, f) in formats.withIndex()) {
                if (i > 0) HorizontalDivider(color = Ed.rule.copy(alpha = 0.5f), thickness = 1.dp)
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .selectable(fmt == f.first, role = androidx.compose.ui.semantics.Role.RadioButton) { fmt = f.first }
                    .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(fmt == f.first, null, colors = RadioButtonDefaults.colors(selectedColor = Ed.accent, unselectedColor = Ed.faint))
                    Text(f.second, color = Ed.text, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(start = 10.dp))
                    Text(f.third, color = Ed.mute, fontSize = 13.sp)
                }
            }
        }
        SheetActions("Save as file…", close = close) { onExport(fmt) }
    }
}
