package lyrics.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.viewer.Settings

/**
 * The updater's two dialogs: an update found by the launch check (Update /
 * Later), and, once after an update, what changed since the version before
 * -- the desktop's changelog dialog, with its "Don't show changes after
 * updates" box.
 */
@Composable
fun UpdateHost(set: Settings) {
    val ctx = LocalContext.current
    Updater.prompt?.let { rel ->
        AlertDialog(onDismissRequest = { Updater.prompt = null },
            title = { Text("Mild Lyrics ${rel.shown} is out") },
            text = { Notes(listOf(rel), heads = false) },
            confirmButton = { TextButton({ Updater.install(ctx, rel, quiet = false) }) { Text("Update") } },
            dismissButton = { TextButton({ Updater.prompt = null }) { Text("Later") } })
    }
    Updater.news?.let { list ->
        var never by remember { mutableStateOf(false) }
        val close = { if (never) set.showChangelog = false; Updater.news = null }
        AlertDialog(onDismissRequest = close,
            title = { Text("What's new in Mild Lyrics ${Updater.version(ctx)}") },
            text = {
                Column {
                    Box(Modifier.weight(1f, fill = false)) { Notes(list, heads = true) }
                    Row(Modifier.padding(top = 12.dp).clickable { never = !never }, verticalAlignment = Alignment.CenterVertically) {
                        MildSwitch(never, "Don't show changes after updates") { never = it }
                        Text("Don't show changes after updates", fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(close) { Text("Close") } })
    }
}

@Composable
private fun Notes(list: List<Releases.Release>, heads: Boolean) {
    val text = remember(list) {
        buildAnnotatedString {
            list.forEachIndexed { i, r ->
                if (i > 0) append("\n\n")
                if (heads) { withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)) { append(r.name) }; append("\n") }
                append(rendered(Releases.markdown(r.notes).trim().ifEmpty { "No notes." }))
            }
        }
    }
    Text(text, fontSize = 14.5.sp, modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()))
}

/** Just enough markdown for release notes: headings, bullets, **bold**, *italics*, `code`, [links](...) as their text. */
internal fun rendered(md: String): AnnotatedString = buildAnnotatedString {
    val lines = md.replace("\r", "").replace(Regex("\n{3,}"), "\n\n").lines()
    lines.forEachIndexed { n, raw ->
        if (n > 0) append("\n")
        var line = raw.trimEnd()
        val head = Regex("^#{1,6}\\s+").find(line)
        if (head != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) { inline(line.substring(head.range.last + 1)) }
            return@forEachIndexed
        }
        Regex("^(\\s*)[-*+]\\s+").find(line)?.let { m ->
            append(" ".repeat(m.groupValues[1].length) + "•  ")
            line = line.substring(m.range.last + 1)
        }
        if (line.trim() == "---") { append("—"); return@forEachIndexed }
        inline(line)
    }
}

private fun AnnotatedString.Builder.inline(s: String) {
    val token = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)]\\([^)]*\\)|(?<![*\\w])\\*([^*]+)\\*(?![*\\w])|~~(.+?)~~")
    var at = 0
    for (m in token.findAll(s)) {
        append(s.substring(at, m.range.first))
        val (b, c, l, i, st) = m.destructured
        when {
            b.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(b) }
            c.isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(c) }
            l.isNotEmpty() -> append(l)
            i.isNotEmpty() -> withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) { append(i) }
            else -> withStyle(SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough)) { append(st) }
        }
        at = m.range.last + 1
    }
    append(s.substring(at))
}
