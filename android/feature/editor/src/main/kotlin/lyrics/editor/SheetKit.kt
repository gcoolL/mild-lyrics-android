package lyrics.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The pieces every sheet of the editor is made of. On a phone the desktop's
 * dialogs and menus become sheets from the bottom: a title, at most four big
 * keys for what is done most, then the rest as full-width rows in cards.
 * Rows, not buttons side by side, because a thumb can't aim at a wrapped line
 * of small buttons.
 */
internal val SHEET = Color(0xFF16161B)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EdSheet(close: () -> Unit, title: String? = null, sub: String? = null, onBack: (() -> Unit)? = null,
            content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SHEET, contentColor = Ed.text, dragHandle = { BottomSheetDefaults.DragHandle(color = Ed.faint) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (title != null) Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) Box(Modifier.offset(x = (-10).dp).size(44.dp).clip(RoundedCornerShape(22.dp))
                    .clickable(onClick = onBack).semantics { contentDescription = "Back" }, contentAlignment = Alignment.Center) {
                    Icon(EdIcons.Back, null, tint = Ed.text, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(title, color = Ed.text, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!sub.isNullOrBlank()) Text(sub, color = Ed.mute, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            content()
        }
    }
}

/** A small grey heading over a card. */
@Composable
fun SheetLabel(text: String) {
    if (text.isNotBlank()) Text(text, color = Ed.mute, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
}

/** Up to four big keys in a row: the sheet's most-used commands. */
@Composable
fun QuickKeys(cmds: List<Cmd>, close: () -> Unit) {
    val keys = cmds.filter { it.quick != null }.take(4)
    if (keys.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (c in keys) Box(Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(14.dp))
            .background(if (c.danger) Ed.warn.copy(alpha = 0.16f) else Ed.chipHigh)
            .clickable(role = Role.Button) { close(); c.go() }.padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center) {
            Text(c.quick!!, color = if (c.danger) Ed.warnInk else Ed.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, lineHeight = 16.sp, maxLines = 2)
        }
    }
}

/** One card of full-width rows. [trailing] puts a count or a › at a row's end. */
@Composable
fun RowCard(items: List<Cmd>, close: () -> Unit, trailing: (Cmd) -> String = { if (it.label.endsWith("…")) "›" else "" }) {
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ed.glass)) {
        for ((i, c) in items.withIndex()) {
            if (i > 0) HorizontalDivider(color = Ed.rule.copy(alpha = 0.5f), thickness = 1.dp)
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { close(); c.go() }
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.label, color = if (c.danger) Ed.warnInk else Ed.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                val end = trailing(c)
                if (end.isNotEmpty()) Text(end, color = Ed.faint, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** Every group of [cmds] as a labelled card, quick keys left out. */
@Composable
fun GroupedRows(cmds: List<Cmd>, close: () -> Unit, skip: Set<String> = emptySet()) {
    for (g in grouped(cmds)) {
        if (g.title in skip) continue
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetLabel(g.title)
            RowCard(g.items, close)
        }
    }
}

/** A sheet of commands: big keys, then cards. */
@Composable
fun CmdSheet(title: String, sub: String? = null, cmds: List<Cmd>, close: () -> Unit) {
    EdSheet(close, title, sub) {
        QuickKeys(cmds, close)
        GroupedRows(cmds, close)
    }
}

/** Cancel and the sheet's one action, side by side at the bottom. */
@Composable
fun SheetActions(ok: String, enabled: Boolean = true, close: () -> Unit, onOk: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(14.dp)).background(Ed.chip)
            .clickable(role = Role.Button, onClick = close), contentAlignment = Alignment.Center) {
            Text("Cancel", color = Ed.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        Box(Modifier.weight(2f).height(48.dp).clip(RoundedCornerShape(14.dp)).background(if (enabled) Ed.text else Ed.chip)
            .clickable(enabled = enabled, role = Role.Button) { onOk(); close() }, contentAlignment = Alignment.Center) {
            Text(ok, color = if (enabled) Ed.onAccent else Ed.faint, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A labelled stepper row: name, −, value, +. */
@Composable
fun StepRow(label: String, value: String, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Ed.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
        StepKey("−", "Less $label", minus)
        Text(value, color = Ed.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"), modifier = Modifier.widthIn(min = 64.dp))
        StepKey("+", "More $label", plus)
    }
}

@Composable
private fun StepKey(sign: String, what: String, go: () -> Unit) {
    Box(Modifier.size(width = 44.dp, height = 40.dp).clip(RoundedCornerShape(10.dp)).background(Ed.chip)
        .clickable(role = Role.Button, onClick = go).semantics { contentDescription = what }, contentAlignment = Alignment.Center) {
        Text(sign, color = Ed.text, fontSize = 18.sp)
    }
}

/** A row with a switch at its end; the whole row flips it. */
@Composable
fun SwitchRow(label: String, on: Boolean, flip: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Switch) { flip(!on) },
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Ed.text, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(on, flip, colors = SwitchDefaults.colors(
            checkedThumbColor = Ed.onAccent, checkedTrackColor = Ed.accent,
            uncheckedThumbColor = Ed.mute, uncheckedTrackColor = Ed.chip, uncheckedBorderColor = Ed.rule))
    }
}

/** A side-by-side choice that fills the width, at thumb height. */
@Composable
fun <T> SheetSeg(items: List<T>, picked: T, label: (T) -> String, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ed.glass).border(1.dp, Ed.rule, RoundedCornerShape(12.dp))
        .padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (it in items) {
            val on = it == picked
            Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
                .background(if (on) Ed.chipHigh else Color.Transparent).clickable(role = Role.RadioButton) { onPick(it) }
                .padding(horizontal = 4.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                Text(label(it), color = if (on) Ed.text else Ed.mute, fontSize = 14.sp, textAlign = TextAlign.Center,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, lineHeight = 17.sp)
            }
        }
    }
}
