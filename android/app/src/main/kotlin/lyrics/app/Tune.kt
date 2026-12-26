package lyrics.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.viewer.Settings

/**
 * How the words look and when they land, in one short panel docked under
 * them: no dimming over the lyrics, so every change is seen on the song as it
 * is made. [start] picks which: Look (style, size, romanisation, colours),
 * behind Aa, or Timing (the offset for this song, these headphones or
 * everything), behind the dots.
 */
@Composable
fun LyricsPanel(set: Settings, offsets: Offsets, songKey: String, start: String,
                onGestures: () -> Unit, held: Lyrics.Held? = null, onClose: () -> Unit) {
    // On a TV in a window of its own, as the sheets are: the remote stays in it.
    if (isTv()) { OwnWindow(onClose) { PanelOver(set, offsets, songKey, start, onGestures, held, onClose) }; return }
    BackHandler(onBack = onClose)
    PanelOver(set, offsets, songKey, start, onGestures, held, onClose)
}

@Composable
private fun PanelOver(set: Settings, offsets: Offsets, songKey: String, start: String,
                      onGestures: () -> Unit, held: Lyrics.Held?, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        // Taps above the panel close it, and go nowhere else: a tap meant to
        // close it must not also seek the song to the line under it.
        Box(Modifier.fillMaxSize().noFocus().clickable(interactionSource = remember { MutableInteractionSource() },
                                             indication = null, onClick = onClose))
        // On its side it stands over the controls, not the words: docked under
        // them it hid nearly all of what it changes.
        val side = sideways()
        Column((if (side) Modifier.align(Alignment.CenterStart).fillMaxHeight()
                    .clip(RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp))
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))).background(Mild.sheet)
            .noFocus().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .then(if (side) Modifier.windowInsetsPadding(edges.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                    .width(344.dp).verticalScroll(rememberScrollState())
                  else Modifier.windowInsetsPadding(WindowInsets.navigationBars))
            .padding(top = if (side) 0.dp else 10.dp, bottom = 18.dp)) {
            if (!side) Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Mild.t(0.25f)))
            // One panel each, not two halves of one: they are not the same
            // height, and a switch between them jumped the top edge about.
            Row(Modifier.padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (start == "look") "Look" else "Timing", color = Mild.t, fontSize = 20.sp, fontWeight = FontWeight.Black,
                     modifier = Modifier.weight(1f))
                RoundIcon(Icons.closeBold, "Close", size = 32.dp, glyph = 14.dp, bg = Mild.t(0.10f), onClick = onClose)
            }
            if (start == "look") Look(set) else Timing(set, offsets, songKey, onGestures, held)
        }
    }
}

@Composable
private fun Look(set: Settings) {
    // Styles in one sliding row, the chosen one brought into view.
    var picked by remember { mutableStateOf(set.renderer) }
    val row = rememberLazyListState()
    LaunchedEffect(Unit) { row.scrollToItem(maxOf(0, STYLES.indexOfFirst { it.first == picked } - 1)) }
    LazyRow(state = row, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(STYLES) { (id, name) ->
            val on = picked == id
            Box(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Mild.t else Mild.t(0.08f))
                .clickable { picked = id; set.renderer = id }.padding(horizontal = 16.dp)
                .semantics { contentDescription = name + if (on) ", chosen" else "" }, contentAlignment = Alignment.Center) {
                Text(name, color = if (on) Mild.on else Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    Column(Modifier.padding(horizontal = 18.dp)) {
        // Size in small steps, either way, with the number between.
        var size by remember { mutableFloatStateOf(set.fontScale) }
        fun put(v: Float) { size = (Math.round(v.coerceIn(0.6f, 2.2f) * 20) / 20f); set.fontScale = size }
        Line("Text size") {
            RoundIcon(Icons.minus, "Smaller", size = 34.dp, glyph = 16.dp, bg = Mild.t(0.10f)) { put(size - 0.05f) }
            Text("${Math.round(size * 100)}%", color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                 textAlign = TextAlign.Center, modifier = Modifier.width(58.dp))
            RoundIcon(Icons.plus, "Larger", size = 34.dp, glyph = 16.dp, bg = Mild.t(0.10f)) { put(size + 0.05f) }
        }
        var roman by remember { mutableStateOf(set.roman) }
        Line("Romanise") {
            Seg(listOf("off" to "Off", "under" to "Under", "instead" to "Only"), roman, padX = 10.dp) { roman = it; set.roman = it }
        }
        var wash by remember { mutableStateOf(set.bg != "solid") }
        Line("Cover colours") { MildSwitch(wash, "Cover colours") { wash = it; set.coverColours(it) } }
    }
}

@Composable
private fun Timing(set: Settings, offsets: Offsets, songKey: String, onGestures: () -> Unit, held: Lyrics.Held?) {
    val haptic = LocalHapticFeedback.current
    @Suppress("UNUSED_EXPRESSION") offsets.version
    var scope by remember { mutableStateOf("song") }
    var undo by remember { mutableStateOf<(() -> Unit)?>(null) }
    var tick by remember { mutableIntStateOf(0) }          // the global offset is not observed; this redraws it
    @Suppress("UNUSED_EXPRESSION") tick
    @Suppress("UNUSED_EXPRESSION") pcVersion.intValue
    val now = when (scope) { "song" -> offsets.songNow(songKey, held); "device" -> offsets.device(); else -> set.offset }
    fun put(v: Float) { when (scope) { "song" -> offsets.setSong(songKey, v, held); "device" -> offsets.setDevice(v); else -> set.offset = v }; tick++ }
    fun nudge(d: Float) {
        val was = now
        put(Math.round((now + d) * 100) / 100f)
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        undo = { put(was) }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Seg(listOf("song" to "This song", "device" to offsets.route.name, "all" to "Every song"), scope,
            Modifier.fillMaxWidth(), fill = true, padX = 8.dp) { scope = it; undo = null }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Step("−¼ s") { nudge(-0.25f) }
            Spacer(Modifier.width(6.dp))
            Step("−50 ms") { nudge(-0.05f) }
            Text(signed(now), color = Mild.t, fontSize = 22.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center,
                 modifier = Modifier.weight(1f).semantics { contentDescription = "Offset ${signed(now)}" })
            Step("+50 ms") { nudge(0.05f) }
            Spacer(Modifier.width(6.dp))
            Step("+¼ s") { nudge(0.25f) }
        }
        Text("Words late? Move them earlier with −. " + when (scope) {
                "device" -> "Kept for ${offsets.route.name}, whenever it plays."
                "song" -> if (offsets.songFromPc(songKey, held)) "From the PC, for this song." else "Kept for this song only."
                else -> "Applies to every song." },
             color = Mild.t(0.55f), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val u = undo
            if (u != null) SmallButton("Undo") { u(); undo = null }
            if (now != 0f) SmallButton("Reset") { val was = now; put(0f); undo = { put(was) } }
            SmallButton("Gestures", icon = Icons.hand, onClick = onGestures)
        }
        var awake by remember { mutableStateOf(set.keepAwake) }
        Line("Keep the screen on") { MildSwitch(awake, "Keep the screen on") { awake = it; set.keepAwake = it } }
    }
}

@Composable
private fun Step(label: String, onClick: () -> Unit) =
    Box(Modifier.heightIn(min = 38.dp).clip(RoundedCornerShape(9.dp)).background(Mild.t(0.10f)).clickable(onClick = onClick)
        .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, color = Mild.t, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }

@Composable
private fun Line(label: String, end: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        end()
    }
