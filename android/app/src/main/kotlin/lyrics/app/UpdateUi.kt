package lyrics.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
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
        MildDialog("Mild Lyrics ${rel.shown} is out", "Update", cancel = "Later",
            onConfirm = { Updater.install(ctx, rel, quiet = false) }, onDismiss = { Updater.prompt = null }) {
            Notes(listOf(rel), heads = false)
        }
    }
    Updater.news?.let { list ->
        var never by remember { mutableStateOf(false) }
        val close = { if (never) set.showChangelog = false; Updater.news = null }
        MildDialog("What's new in Mild Lyrics ${Updater.version(ctx)}", "Close", cancel = "", onConfirm = close, onDismiss = close,
            foot = {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 40.dp).clickable { never = !never }, verticalAlignment = Alignment.CenterVertically) {
                    MildSwitch(never, "Don't show changes after updates") { never = it }
                    Text("Don't show changes after updates", color = Mild.t(0.8f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                         modifier = Modifier.padding(start = 10.dp))
                }
            }) { Notes(list, heads = true) }
    }
}

@Composable
private fun Notes(list: List<Releases.Release>, heads: Boolean) {
    val text = remember(list) {
        buildAnnotatedString {
            list.forEachIndexed { i, r ->
                if (i > 0) append("\n\n")
                // (one release's name says no more than the dialog's own title)
                if (heads && list.size > 1) { withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)) { append(r.name) }; append("\n") }
                append(rendered(Releases.markdown(r.notes).trim().ifEmpty { "No notes." }))
            }
        }
    }
    Reading(text)
}

/** Text to read through in a dialog: release notes, a licence. */
@Composable
internal fun Reading(text: AnnotatedString) =
    Text(text, color = Mild.t(0.85f), fontSize = 14.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)

/**
 * A licence file for a phone's width: its lines are wrapped for a terminal, twice what fits here, so
 * every second one broke off after a word or two. Lines of one paragraph are joined; a heading, a list's
 * entry, a link and a copyright line keep their own. Not a word is changed.
 */
internal fun reflowed(text: String): String {
    val own = Regex("^(#{1,6} |[-*•] |\\d+\\. |[a-z]\\) |\\([a-z0-9]+\\) |<|https?://|Copyright |Licensed |By |Everyone )")
    val number = Regex("^\\d+\\. [A-Z].*\\.$")
    return text.replace("\r", "").split(Regex("\n(?:[ \t]*\n)+")).mapNotNull { para ->
        val lines = para.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return@mapNotNull null
        // Set in the middle of the page, or a section's number and name alone: a heading.
        if (lines.all { it.length - it.trimStart().length >= 12 }) return@mapNotNull lines.joinToString("\n") { "## " + it.trim() }
        if (lines.size == 1 && number.matches(lines[0].trim()) && lines[0].startsWith("  ")) return@mapNotNull "## " + lines[0].trim()
        buildString {
            var last = ""
            for (raw in lines) {
                val line = raw.trim()
                if (isNotEmpty()) append(if (own.containsMatchIn(line) || last.startsWith("#") || last.startsWith("<") && last.endsWith(">")) "\n" else " ")
                append(line)
                last = line
            }
        }
    }.joinToString("\n\n")
}

/** Just enough markdown for release notes: headings, bullets, **bold**, *italics*, `code`, [links](...) as their text. */
internal fun rendered(md: String): AnnotatedString = buildAnnotatedString {
    val lines = md.replace("\r", "").replace(Regex("\n{3,}"), "\n\n").lines()
    val bullet = Regex("^(\\s*)[-*+]\\s+")
    fun listed(n: Int) = lines.getOrNull(n)?.let { it.trim() != "---" && bullet.containsMatchIn(it) } == true
    lines.forEachIndexed { n, raw ->
        // A list's entry is a paragraph of its own, so what wraps stands under its words; a
        // paragraph starts a line by itself.
        if (n > 0 && !listed(n) && !listed(n - 1)) append("\n")
        var line = raw.trimEnd()
        // Between two lists an empty line needs something in it to be a paragraph at all.
        if (line.isEmpty() && (n == 0 || listed(n - 1)) && listed(n + 1)) { append(" "); return@forEachIndexed }
        val head = Regex("^#{1,6}\\s+").find(line)
        if (head != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) { inline(line.substring(head.range.last + 1)) }
            return@forEachIndexed
        }
        if (line.trim() == "---") { append("—"); return@forEachIndexed }
        if (listed(n)) {
            val m = bullet.find(line)!!
            val deep = m.groupValues[1].length * 6
            line = line.substring(m.range.last + 1)
            withStyle(ParagraphStyle(textIndent = TextIndent(deep.sp, (deep + 13).sp))) { append("•  "); inline(line) }
            return@forEachIndexed
        }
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
