package lyrics.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.edit.Pick

/**
 * The lyric, line per line, with every syllable as something to hit --
 * `editor/lineview.py` on a phone.
 *
 *     12  [The][lights] [go] [out]  [+]         0:32.99 → 0:36.19
 *     ↳bg [(ooh)]                               0:35.10 → 0:36.02
 *
 * A word's chips sit butted together, so a word cut into syllables looks like
 * a word coming apart. Tap a word for the cursor (in Drag sync, the row is
 * armed too); tap the cursor again for everything that can be done to it;
 * long-press words to pick several. The number opens the line's commands;
 * long-press it to select lines.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun LineList(state: EditorState, position: Double, onWord: () -> Unit, onLine: (Int) -> Unit,
             onAdd: (Int, Int) -> Unit, modifier: Modifier) {
    @Suppress("UNUSED_EXPRESSION") state.version
    val doc = state.doc
    val rows = remember(state.version) { lyrics.edit.rowOrder(doc) }
    val list = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val pass = state.sweep.pass
    // The line being sung, to follow.
    val playing = remember(state.version, (position * 4).toInt()) {
        rows.indexOfFirst { (l, v) ->
            v == 0 && doc.lines[l].span().let { (a, b) -> a != null && position >= a && position <= (b ?: a) }
        }
    }
    LaunchedEffect(playing, state.follow) {
        if (!state.follow || playing < 0 || state.sweep.live) return@LaunchedEffect
        val seen = list.layoutInfo.visibleItemsInfo
        val inView = seen.size > 2 && playing > seen.first().index && playing < seen.last().index - 1
        if (!inView) list.animateScrollToItem((playing - 1).coerceAtLeast(0))
    }
    LaunchedEffect(state.armed, state.mode) {
        val at = rows.indexOf(state.armed)
        if (state.mode == Mode.DRAG && at >= 0) list.animateScrollToItem((at - 1).coerceAtLeast(0))
    }
    LaunchedEffect(state.hit, state.query, state.finding) {
        if (!state.finding) return@LaunchedEffect
        val h = state.hits.getOrNull(state.hit) ?: return@LaunchedEffect
        val at = rows.indexOf(h)
        if (at >= 0) list.animateScrollToItem((at - 1).coerceAtLeast(0))
    }
    val found = remember(state.version, state.query, state.finding) {
        if (state.finding) state.hits.toSet() else emptySet()
    }
    val accent = Ed.accent

    LazyColumn(modifier.fillMaxWidth(), state = list, contentPadding = PaddingValues(vertical = 4.dp)) {
        itemsIndexed(rows, key = { _, r -> "${r.first}:${r.second}" }) { n, r ->
            val (line, voice) = r
            val ln = doc.lines.getOrNull(line) ?: return@itemsIndexed
            val g = ln.groups().getOrNull(voice) ?: return@itemsIndexed
            val selected = r in state.selected
            val armed = state.mode == Mode.DRAG && state.armed == r
            val span = g.span()
            val sungNow = span.first != null && position >= span.first!! && position <= (span.second ?: span.first!!)
            if (n > 0 && voice == 0) HorizontalDivider(color = Ed.rule.copy(alpha = 0.10f), thickness = 1.dp)
            Row(
                Modifier.fillMaxWidth()
                    .background(when {
                        armed -> accent.copy(alpha = 0.12f)
                        selected -> Ed.chipHigh
                        r in found -> Color(0x33FFD54F)
                        sungNow && state.mode != Mode.EDIT -> Ed.glass
                        else -> Color.Transparent
                    })
                    .semantics { stateDescription = if (selected) "selected" else "" }
                    .padding(end = 8.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.Top,
            ) {
                // The number (or ↳ for an ad-lib): the line's own handle.
                Box(Modifier.width(if (voice > 0) 52.dp else 40.dp).padding(start = if (voice > 0) 12.dp else 0.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .combinedClickable(
                        onClick = { if (state.selected.isNotEmpty()) state.toggleSelect(line, voice) else onLine(line) },
                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); state.toggleSelect(line, voice) })
                    .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (voice == 0) "${line + 1}" else "↳bg", color = if (voice == 0) Ed.faint else Ed.back,
                            fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        if (voice == 0 && ln.agent != "v1") Text("duet", color = Ed.duet, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Column(Modifier.weight(1f)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        for ((wi, word) in g.words().withIndex()) {
                            val picked = Pick(line, voice, wi) in state.picks
                            Row(Modifier.clip(RoundedCornerShape(7.dp))
                                .then(if (picked) Modifier.border(1.5.dp, Ed.text, RoundedCornerShape(7.dp)) else Modifier)) {
                                for ((j, k) in word.withIndex()) {
                                    val s = g.syls[k]
                                    val cur = state.cursor == Triple(line, voice, k)
                                    val live = s.timed && position >= s.start!! && position <= (s.end ?: s.start!!)
                                    val lit = pass != null && pass.line == line && pass.voice == voice && k in pass.stamped
                                    val litNow = lit && pass!!.at == k
                                    if (j > 0) Spacer(Modifier.width(1.dp).height(34.dp).background(Ed.ink.copy(alpha = 0.5f)))
                                    val fill = when {
                                        cur || litNow -> accent
                                        lit -> accent.copy(alpha = 0.38f)
                                        live -> accent.copy(alpha = 0.22f)
                                        picked -> Ed.chipHigh
                                        else -> Ed.chip
                                    }
                                    Box(Modifier
                                        .background(fill)
                                        .then(if (live && !cur) Modifier.drawBehind {
                                            drawRect(accent, style = Stroke(1.5.dp.toPx()))
                                        } else Modifier)
                                        .combinedClickable(
                                            onClick = {
                                                when {
                                                    state.picks.isNotEmpty() -> state.picks = if (picked) state.picks - Pick(line, voice, wi) else state.picks + Pick(line, voice, wi)
                                                    cur -> onWord()
                                                    else -> {
                                                        if (state.mode == Mode.DRAG) state.arm(line, voice)
                                                        state.cursor = Triple(line, voice, k)
                                                    }
                                                }
                                            },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                val p = Pick(line, voice, wi)
                                                state.picks = if (p in state.picks) state.picks - p else state.picks + p
                                            })
                                        .heightIn(min = 34.dp)
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                        .semantics { contentDescription = s.text + if (s.timed) ", timed" else ", no time yet" },
                                        contentAlignment = Alignment.Center) {
                                        Text(s.text, fontSize = 16.sp, color = when {
                                            cur || litNow -> Ed.onAccent
                                            voice > 0 -> if (s.timed || state.mode == Mode.EDIT) Ed.back else Ed.faint
                                            s.timed || state.mode == Mode.EDIT -> Ed.text
                                            else -> Ed.faint
                                        })
                                    }
                                }
                            }
                        }
                        // The dashed + after the last word: a word added at the end.
                        Box(Modifier.size(34.dp).clip(RoundedCornerShape(7.dp))
                            .drawBehind {
                                drawRoundRect(Ed.faint, Offset(1f, 1f), Size(size.width - 2f, size.height - 2f), CornerRadius(7.dp.toPx()),
                                    style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))))
                            }
                            .combinedClickable(onClick = { onAdd(line, voice) })
                            .semantics { contentDescription = "Add a word to the end of this line" },
                            contentAlignment = Alignment.Center) { Text("+", color = Ed.faint, fontSize = 15.sp) }
                    }
                    if (span.first != null) Text("${clockMs(span.first!!)} → ${clockMs(span.second ?: span.first!!)}",
                        color = Ed.faint, fontSize = 11.sp,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier.align(Alignment.End).padding(top = 3.dp))
                }
            }
        }
    }
}

