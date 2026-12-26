package lyrics.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.edit.Ops
import lyrics.edit.rewriteLine

/**
 * One line, everything about it: its words to retype, its syllables to pick
 * one of, and the line's commands. Words still there keep their times when
 * the line is retyped, as "Rewrite the line…" always did.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LineSheet(state: EditorState, i: Int, cmds: Commands, openWord: () -> Unit, close: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") state.version
    val ln = state.doc.lines.getOrNull(i) ?: run { close(); return }
    val span = ln.span()
    val was = remember(state.version, i) { lyrics.document.asText(lyrics.document.Doc(listOf(ln))).trim() }
    var text by remember(was) { mutableStateOf(was) }
    var chip by remember(state.version, i) { mutableStateOf<Int?>(null) }
    EdSheet(close, "Line ${i + 1}" + if (ln.agent != "v1") " · duet" else "",
        if (span.first != null) "${clockMs(span.first!!)} → ${clockMs(span.second ?: span.first!!)}" else "untimed") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(text, { text = it }, label = { Text("Words (> duet voice, (brackets) ad-libs)") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Ed.text, unfocusedTextColor = Ed.text, cursorColor = Ed.accent,
                    focusedBorderColor = Ed.text.copy(alpha = 0.6f), unfocusedBorderColor = Ed.rule,
                    focusedLabelColor = Ed.mute, unfocusedLabelColor = Ed.faint),
                textStyle = TextStyle(fontSize = 16.sp), modifier = Modifier.fillMaxWidth())
            if (text.trim() != was) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GBtn("Undo typing", Modifier.weight(1f).height(44.dp), size = 14) { text = was }
                GBtn("Apply", Modifier.weight(1f).height(44.dp), strong = true, size = 14) {
                    val t = text.trim()
                    state.perform { Ops.rewriteLine(it, i, t) }
                }
            }
        }
        // The syllables: tap one for the commands about it.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetLabel("Syllables: tap one to fix, split or time it")
            val g = ln.lead
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                for (word in g.words()) Row(Modifier.clip(RoundedCornerShape(8.dp))) {
                    for ((j, k) in word.withIndex()) {
                        val s = g.syls[k]
                        if (j > 0) Spacer(Modifier.width(1.dp).height(36.dp).background(Ed.ink.copy(alpha = 0.5f)))
                        val on = chip == k
                        Box(Modifier.background(if (on) Ed.accent else if (s.timed) Ed.chipHigh else Ed.chip)
                            .clickable(role = Role.Button) { chip = k; state.cursor = Triple(i, 0, k) }
                            .heightIn(min = 36.dp).padding(horizontal = 9.dp, vertical = 7.dp)
                            .semantics { contentDescription = s.text + if (s.timed) ", timed" else ", no time yet" },
                            contentAlignment = Alignment.Center) {
                            Text(s.text, fontSize = 16.sp, color = when { on -> Ed.onAccent; s.timed -> Ed.text; else -> Ed.mute })
                        }
                    }
                }
            }
        }
        val k = chip
        if (k != null) {
            val word = cmds.word()
            val keys = listOf("Split this word…" to "Split…", "Join with the next word" to "Join next",
                "Time as one with the next word" to "Time as one")
                .mapNotNull { (l, q) -> word.firstOrNull { it.label == l }?.copy(quick = q) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ed.accent.copy(alpha = 0.08f))
                .padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("“${ln.lead.syls.getOrNull(k)?.text ?: ""}”", color = Ed.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in keys) Box(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(12.dp)).background(Ed.chipHigh)
                        .clickable(role = Role.Button) { close(); c.go() }, contentAlignment = Alignment.Center) {
                        Text(c.quick!!, color = Ed.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    }
                }
                Text("More for this word ›", color = Ed.text, fontSize = 14.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { close(); openWord() }.wrapContentHeight())
            }
        }
        val line = cmds.line(i)
        QuickKeys(line, close)
        GroupedRows(line, close, skip = setOf(TEXT))
    }
}

/**
 * ⋯: every command that has no key of its own, in two steps -- the groups,
 * then one group's commands. The current mode's groups come first.
 */
@Composable
fun MoreSheet(groups: List<CmdGroup>, mode: Mode, close: () -> Unit) {
    var open by remember { mutableStateOf<String?>(null) }
    val g = groups.firstOrNull { it.title == open }
    // One sheet whose content changes, so going into a group doesn't drop the sheet and raise another.
    EdSheet(close, g?.title ?: "More", if (g == null) "Ordered for ${mode.label}" else null,
        onBack = if (g != null) ({ open = null }) else null) {
        if (g == null) RowCard(groups.map { gr -> Cmd(gr.title) { open = gr.title } }, close = {},
            trailing = { c -> "${groups.first { it.title == c.label }.items.size}  ›" })
        else RowCard(g.items, close)
    }
}
