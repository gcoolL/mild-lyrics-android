package lyrics.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The editor's new look, as `editor/theme.py`'s NEW palette has it: the album
 * colours blurred behind everything, panes of dark glass over them, white
 * ink at a few strengths, and one accent for "here" -- the cursor, the word
 * being sung, the playhead.
 */
object Ed {
    val ink = Color(0xFF07070A)
    val text = Color(0xFFEAEAEA)
    val mute = Color(0xA6EAEAEA)
    val faint = Color(0x80EAEAEA)
    val glass = Color(0x1AEAEAEA)
    val glassDeep = Color(0x99101014)
    val rule = Color(0x24EAEAEA)
    val chip = Color(0x1FEAEAEA)
    val chipHigh = Color(0x2EEAEAEA)
    val sung = Color(0x29EAEAEA)
    val back = Color(0xB3EAEAEA)
    val duet = Color(0xFF9FE3B8)
    val onAccent = Color(0xFF141419)
    val warn = Color(0xFFE2585F)
    /** [warn] as words on a dark sheet, light enough to read. */
    val warnInk = Color(0xFFF08A90)
    /** The desktop's "rose", the accent the new look ships with. */
    var accent by mutableStateOf(Color(0xFFFF6F91))
    val accentDim get() = accent.copy(alpha = 0.22f)

    val panes = RoundedCornerShape(14.dp)
}

/** The window's floor: dark ground, the cover's colours as soft washes, a dim over them. */
fun Modifier.backdrop(palette: List<Color>): Modifier = drawBehind {
    drawRect(Ed.ink)
    val cols = palette.ifEmpty { listOf(Color(0xFF3A2A55), Color(0xFF5A3A2A), Color(0xFF203A55), Color(0xFF402040)) }
    val spots = listOf(Offset(0.15f, 0.1f), Offset(0.9f, 0.2f), Offset(0.2f, 0.85f), Offset(0.85f, 0.9f))
    for ((i, p) in spots.withIndex()) {
        val c = cols[i % cols.size]
        val r = size.maxDimension * 0.65f
        drawCircle(Brush.radialGradient(listOf(c.copy(alpha = 0.55f), Color.Transparent),
            center = Offset(size.width * p.x, size.height * p.y), radius = r),
            radius = r, center = Offset(size.width * p.x, size.height * p.y))
    }
    drawRect(Color(0xB3070709))
}

/** A pane of glass: a faint white fill and a hairline round it. */
fun Modifier.glass(shape: Shape = Ed.panes, fill: Color = Ed.glass): Modifier =
    clip(shape).background(fill).border(1.dp, Ed.rule, shape)

/** Side-by-side buttons for a short list (the desktop's `Segmented`). */
@Composable
fun <T> Seg(items: List<T>, picked: T, label: (T) -> String, modifier: Modifier = Modifier,
            big: Boolean = false, onPick: (T) -> Unit) {
    Row(modifier.glass(RoundedCornerShape(12.dp)).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (it in items) {
            val on = it == picked
            Box(Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                .background(if (on) Ed.chipHigh else Color.Transparent)
                .clickable { onPick(it) }
                .padding(vertical = if (big) 9.dp else 6.dp, horizontal = 6.dp),
                contentAlignment = Alignment.Center) {
                Text(label(it), color = if (on) Ed.text else Ed.mute, fontSize = if (big) 14.sp else 12.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A labelled glass button, for something that happens once. */
@Composable
fun GBtn(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, strong: Boolean = false,
         danger: Boolean = false, pad: Dp = 12.dp, size: Int = 13, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.clip(shape)
        .background(when { strong -> Ed.text; danger -> Ed.warn.copy(alpha = 0.22f); else -> Ed.chip })
        .border(1.dp, if (strong) Color.Transparent else Ed.rule, shape)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = pad, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = when {
            !enabled -> Ed.faint; strong -> Ed.onAccent; danger -> Ed.warn; else -> Ed.text
        }, fontSize = size.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** A ▾ button that opens a list of commands. */
@Composable
fun GMenu(label: String, items: () -> List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        GBtn("$label ▾") { open = true }
        DropdownMenu(open, { open = false }, containerColor = Color(0xFF1A1A20)) {
            for ((l, go) in items()) DropdownMenuItem(text = { Text(l, color = Ed.text, fontSize = 14.sp) },
                onClick = { open = false; go() })
        }
    }
}

/** A small on/off switch with its words. */
@Composable
fun GSwitch(label: String, on: Boolean, onFlip: (Boolean) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { onFlip(!on) }.padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Switch(on, onFlip, Modifier.height(24.dp), colors = SwitchDefaults.colors(
            checkedThumbColor = Ed.onAccent, checkedTrackColor = Ed.text,
            uncheckedThumbColor = Ed.mute, uncheckedTrackColor = Ed.chip, uncheckedBorderColor = Ed.rule))
        Spacer(Modifier.width(6.dp))
        Text(label, color = Ed.text, fontSize = 13.sp)
    }
}

/** A pane's small capital heading, with an optional action at the right. */
@Composable
fun PaneHead(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), color = Ed.mute, fontSize = 10.sp, fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp, modifier = Modifier.weight(1f))
        if (action != null) Text(action, color = Ed.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onAction).padding(6.dp))
    }
}

fun clockMs(sec: Double): String {
    val t = sec.coerceAtLeast(0.0)
    val m = (t / 60).toInt()
    return String.format(java.util.Locale.ROOT, "%d:%06.3f", m, t - m * 60)
}
