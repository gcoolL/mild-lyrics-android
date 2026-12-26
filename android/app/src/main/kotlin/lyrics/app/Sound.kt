package lyrics.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import lyrics.player.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/*
 * The Sound settings: the Stereo Enhancer in full (the desktop's
 * `sound_page.py`), Headphone sound, the reader's own presets and the rules
 * that pick one.
 */

/** The enhancer's controls, read again whenever anything of theirs changes. */
@Composable
fun rememberFx(): Fx {
    val ctx = LocalContext.current
    val fx = remember { Fx.get(ctx) }
    var n by remember { mutableIntStateOf(0) }
    DisposableEffect(fx) { val stop = fx.watch { n++ }; onDispose { stop() } }
    @Suppress("UNUSED_EXPRESSION") n
    return fx
}

/** What is heard, in a line: "Off", "Rock", "Rock (picked for this song)". */
fun fxSaid(fx: Fx): String = when {
    !fx.on && fx.space != "off" -> "${fx.space.replaceFirstChar { it.uppercase() }} for headphones"
    !fx.on -> "Off"
    fx.picked.isNotEmpty() -> "${fx.name} (picked for this song)"
    else -> fx.name
}

/** What the settings' search finds the page by. */
val SOUND_WORDS = listOf("Sound", "Stereo Enhancer", "Equaliser", "EQ", "Preset", "Bass", "Harmonics", "Clarity", "Treble", "Exciter", "Loudness",
    "Stereo", "Width", "Highs", "Centre", "Balance", "Mono", "Swapped", "Mono bass when wider", "Widening", "Mono songs", "Speakers", "Room", "Plate",
    "Hall", "Headphone sound", "Crossfeed", "Spatial", "Stereo image", "Your presets", "Presets picked for you", "Genre rule", "Artist rule")

private class Slide(val label: String, val lo: Double, val hi: Double, val step: Double, val get: (FxState) -> Double,
                    val put: (FxState, Double) -> FxState, val rest: Double = 0.0, val said: (Double) -> String)

private fun db(v: Double) = String.format(Locale.ROOT, "%+.1f dB", v)
private fun share(v: Double) = "${Math.round(v * 100)}%"

private val BASS = listOf(
    Slide("Boost", 0.0, FX_MOST, 0.5, { it.bass }, { s, v -> s.copy(bass = v) }, said = ::db),
    Slide("Harmonics", 0.0, 1.0, 0.05, { it.bassHarm }, { s, v -> s.copy(bassHarm = v) }, said = ::share))
private val CLARITY = listOf(
    Slide("Treble", -6.0, FX_MOST, 0.5, { it.clarity }, { s, v -> s.copy(clarity = v) }, said = ::db),
    Slide("Exciter", 0.0, 1.0, 0.05, { it.excite }, { s, v -> s.copy(excite = v) }, said = ::share))
private val LOUDNESS = listOf(Slide("Amount", 0.0, 1.0, 0.05, { it.comp }, { s, v -> s.copy(comp = v) }, said = ::share))
private val STEREO = listOf(
    Slide("Width", 0.0, 2.0, 0.05, { it.width }, { s, v -> s.copy(width = v) }, 1.0, ::share),
    Slide("Highs", 0.0, 2.0, 0.05, { it.widthTop }, { s, v -> s.copy(widthTop = v) }, 1.0, ::share),
    Slide("Centre", CENTRE_LO, CENTRE_HI, 0.5, { it.centre }, { s, v -> s.copy(centre = v) }, said = ::db),
    Slide("Balance", -1.0, 1.0, 0.05, { it.balance }, { s, v -> s.copy(balance = v) },
          said = { v -> if (abs(v) < 0.005) "Even" else (if (v < 0) "L " else "R ") + share(abs(v)) }))
private val WIDENING = listOf(
    Slide("Mono songs", 0.0, 1.0, 0.05, { it.monoWiden }, { s, v -> s.copy(monoWiden = v) }, said = ::share),
    Slide("Speakers", 0.0, 1.0, 0.05, { it.speakers }, { s, v -> s.copy(speakers = v) }, said = ::share))
private val ROOM = listOf(Slide("Level", 0.0, 1.0, 0.05, { it.roomMix }, { s, v -> s.copy(roomMix = v) }, said = ::share))

/** One question the page is asking, over it. */
private sealed interface Ask {
    class Name(val title: String, val confirm: String, val start: String, val hint: String, val done: (String) -> String?) : Ask
    class Pick(val title: String, val names: List<Pair<String, String>>, val now: String, val done: (String) -> Unit) : Ask
}

/** The whole page, as the Sound section of the settings holds it. */
@Composable
fun SoundPanel() {
    val ctx = LocalContext.current
    // Watched here, not handed in: handed the same controls again, this would not be drawn again.
    val fx = rememberFx()
    val playing = fx.now.first.isNotEmpty()
    var ask by remember { mutableStateOf<Ask?>(null) }
    val s = fx.state
    val on = fx.on
    val say = { t: String -> android.widget.Toast.makeText(ctx, t, android.widget.Toast.LENGTH_SHORT).show() }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) say(runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(fx.exported().toByteArray()) } }
            .fold({ "Presets exported" }, { "Could not write that: ${it.message}" }))
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) say(runCatching { fx.import(ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }) }
            .getOrDefault(0).let { n -> if (n > 0) "$n preset${if (n == 1) "" else "s"} imported" else "No presets in that file" })
    }

    Column {
        Part("Stereo Enhancer", end = { MildSwitch(on, "Stereo Enhancer") { fx.on = it } }) {
            if (on && !playing) Quiet("Heard in Mild Lyrics' own player, not in other apps.")
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallButton(fx.name, modifier = Modifier.weight(1f, fill = false)) { ask = Ask.Pick("Preset", fx.names.map { it to it }, fx.name, fx::use) }
                SmallButton("Save as…") {
                    ask = Ask.Name("Save as a preset", "Save", fx.name.takeIf { it !in FX_PRESETS && it != Fx.CUSTOM }.orEmpty(), "Name") {
                        if (fx.saveAs(it)) null else "That name is taken by a built-in preset"
                    }
                }
                SmallButton("Reset") { fx.set(FxState(on = on), "Flat") }
            }
        }
        PanelRule()
        Part("Equaliser", end = { Seg(listOf(10 to "10", 15 to "15"), s.bands.size, padX = 11.dp, fontSize = 13.sp) { fx.bandCount(it) } }) {
            Bands(s, on) { fx.change(it) }
        }
        PanelRule()
        Part("Bass") { Slides(BASS, s, fx) }
        PanelRule()
        Part("Clarity") { Slides(CLARITY, s, fx) }
        PanelRule()
        Part("Loudness") { Slides(LOUDNESS, s, fx) }
        PanelRule()
        Part("Stereo", end = {
            Seg(listOf("stereo" to "Stereo", "mono" to "Mono", "swap" to "Swapped"), if (s.mono) "mono" else if (s.swap) "swap" else "stereo",
                padX = 9.dp, fontSize = 13.sp) { c -> fx.change { it.copy(mono = c == "mono", swap = c == "swap") } }
        }) {
            Slides(STEREO, s, fx)
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Mono bass when wider", color = Mild.t(0.8f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                MildSwitch(s.bassMono, "Mono bass when wider") { v -> fx.change { it.copy(bassMono = v) } }
            }
        }
        PanelRule()
        Part("Widening") {
            Slides(WIDENING, s, fx)
            if (s.speakers > 0 && fx.onHeadphones) Quiet("Headphones: Speakers is paused.")
        }
        PanelRule()
        Part("Room", end = {
            Seg(ROOMS.keys.map { it to it.replaceFirstChar { c -> c.uppercase() } }, s.room, padX = 9.dp, fontSize = 13.sp) { r -> fx.change { it.copy(room = r) } }
        }) { if (s.room != "off") Slides(ROOM, s, fx) }
        PanelRule()
        Part("Headphone sound") {
            Seg(SPACES.map { it to it.replaceFirstChar { c -> c.uppercase() } }, fx.space, Modifier.padding(top = 10.dp).fillMaxWidth(), fill = true) { fx.space = it }
            if (fx.space != "off" && !playing) Quiet("Heard in Mild Lyrics' own player, not in other apps.")
        }
        PanelRule()
        if (on && playing) { Part("Stereo image") { Image() }; PanelRule() }

        Part("Your presets", end = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallButton("Import") { load.pick(ctx, arrayOf("application/json", "*/*")) }
                if (fx.mine.isNotEmpty()) SmallButton("Export") { save.pick(ctx, "mild-lyrics-presets.json") }
            }
        }) {
            for (n in fx.mine.keys.sortedBy { it.lowercase() }) Row(Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(n, color = if (n == fx.name) Mild.PINK else Mild.t, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                     overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).clickable { fx.use(n) }.padding(vertical = 8.dp))
                RoundIcon(Icons.pencil, "Rename $n", size = 36.dp, glyph = 16.dp) {
                    ask = Ask.Name("Rename the preset", "Rename", n, "Name") { if (it == n || fx.rename(n, it)) null else "That name is taken" }
                }
                RoundIcon(Icons.close, "Delete $n", size = 36.dp, glyph = 16.dp) {
                    val was = fx.mine[n]!!
                    fx.delete(n)
                    Undo.offer("Deleted “$n”") { fx.putBack(n, was) }
                }
            }
        }
        PanelRule()
        Part("Presets picked for you", end = { MildSwitch(fx.auto, "Presets picked for you") { fx.auto = it } }) {
            for (r in fx.rules) Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${if (r.by == "genre") "Genre" else "Artist"} is ${r.value} → ${r.preset}", color = Mild.t(0.85f), fontSize = 14.5.sp,
                     fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                RoundIcon(Icons.close, "Remove the rule for ${r.value}", size = 36.dp, glyph = 16.dp) { fx.dropRule(r) }
            }
            val (_, artist, genre) = fx.now
            fun rule(by: String, guess: String) {
                ask = Ask.Name(if (by == "genre") "A preset for a genre" else "A preset for an artist", "Next", guess, if (by == "genre") "Genre" else "Artist") { v ->
                    // Asked once the name's dialog has gone, in its place.
                    ask = Ask.Pick("Preset for $v", fx.names.map { it to it }, "") { fx.addRule(by, v, it) }
                    ""
                }
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallButton("Genre rule…") { rule("genre", genre) }
                SmallButton("Artist rule…") { rule("artist", artist.substringBefore(',').trim()) }
                if (fx.now.first.isNotEmpty()) SmallButton("This song: ${fx.songsOwn.ifEmpty { "none" }}") {
                    ask = Ask.Pick("Preset for this song", listOf("" to "None") + fx.names.map { it to it }, fx.songsOwn) { fx.songPreset(it.ifEmpty { null }) }
                }
            }
        }
    }

    when (val a = ask) {
        null -> {}
        is Ask.Name -> {
            var text by remember(a) { mutableStateOf(a.start) }
            var wrong by remember(a) { mutableStateOf<String?>(null) }
            fun go() { if (text.isNotBlank()) { val w = a.done(text.trim()); if (w == null) ask = null else if (w.isNotEmpty()) wrong = w } }
            MildDialog(a.title, a.confirm, onConfirm = ::go, onDismiss = { ask = null }, enabled = text.isNotBlank(), note = wrong) {
                MildField(text, { text = it; wrong = null }, a.hint, onDone = ::go, autoFocus = true)
            }
        }
        is Ask.Pick -> MildDialog(a.title, "", onConfirm = {}, onDismiss = { ask = null }, buttons = false) {
            for ((id, label) in a.names) Text(label, color = if (id == a.now) Mild.PINK else Mild.t, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { ask = null; a.done(id) }.padding(horizontal = 4.dp, vertical = 11.dp))
        }
    }
}

@Composable
private fun Part(title: String, end: @Composable () -> Unit = {}, body: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(end = 8.dp))
            end()
        }
        body()
    }

@Composable
private fun Quiet(text: String) = Text(text, color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp,
                                       modifier = Modifier.padding(top = 6.dp))

@Composable
private fun Slides(of: List<Slide>, s: FxState, fx: Fx) {
    for (k in of) {
        val v = k.get(s)
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(k.label, color = Mild.t(0.8f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(88.dp))
            Box(Modifier.weight(1f)) {
                MildSlider(v.toFloat(), k.lo.toFloat()..k.hi.toFloat(), k.label, onChange = { x ->
                    val n = Math.rint(x / k.step) * k.step
                    if (abs(n - k.get(fx.state)) > 1e-6) fx.change { k.put(it, Math.rint(n * 100) / 100) }
                }, onDone = {}, rest = k.rest.toFloat())
            }
            // Its number; a tap puts it back to rest.
            Text(k.said(v), color = Mild.t(if (abs(v - k.rest) < 1e-6) 0.5f else 0.85f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                 textAlign = TextAlign.End, maxLines = 1,
                 modifier = Modifier.width(66.dp).clip(RoundedCornerShape(6.dp))
                     .clickable(enabled = abs(v - k.rest) > 1e-6, onClickLabel = "Reset ${k.label}") { fx.change { k.put(it, k.rest) } }.padding(vertical = 6.dp))
        }
    }
}

/**
 * The preamp and the bands as sliders side by side, under the curve they make
 * with bass and clarity. A drag has to start on a knob, so a finger that lands
 * between them still scrolls the page; the last one touched can be nudged below.
 */
@Composable
private fun Bands(s: FxState, on: Boolean, change: ((FxState) -> FxState) -> Unit) {
    var at by remember(s.bands.size) { mutableIntStateOf(-1) }
    var wide by remember { mutableIntStateOf(1) }
    val now by rememberUpdatedState(s)
    val n = s.bands.size + 1
    fun value(st: FxState, i: Int) = if (i == 0) st.preamp else st.bands[i - 1]
    fun put(i: Int, v: Double) {
        val x = Math.rint(v.coerceIn(-FX_MOST, FX_MOST) * 2) / 2
        if (x != value(now, i)) change { st -> if (i == 0) st.copy(preamp = x) else st.copy(bands = st.bands.mapIndexed { k, g -> if (k == i - 1) x else g }) }
    }
    val ink = Mild.t
    val label = rememberTextMeasurer()
    val small = TextStyle(color = Mild.t(0.55f), fontSize = if (n > 11) 8.5.sp else 10.sp, fontWeight = FontWeight.SemiBold)
    val curve = remember(s) { responseOf(s) }
    Canvas(Modifier.padding(top = 12.dp).fillMaxWidth().height(190.dp).onSizeChanged { wide = max(1, it.width) }
        .semantics { contentDescription = "Equaliser, ${s.bands.size} bands" }
        // A remote picks the band here, and the buttons under it set it.
        .tvKeys { ev ->
            val to = when (ev.key) { Key.DirectionLeft -> at - 1; Key.DirectionRight -> at + 1; else -> return@tvKeys false }
            if (to in 0 until n) { at = to; true } else false
        }
        .pointerInput(n) {
            val foot = 22.dp.toPx(); val r = 8.dp.toPx(); val reach = 26.dp.toPx()
            fun y(v: Double) = r + ((1 - v / FX_MOST) / 2 * (size.height - foot - 2 * r)).toFloat()
            awaitEachGesture {
                val d = awaitFirstDown()
                val i = (d.position.x / wide * n).toInt().coerceIn(0, n - 1)
                val off = d.position.y - y(value(now, i))
                if (abs(off) > reach) return@awaitEachGesture
                d.consume(); at = i
                drag(d.id) { ch ->
                    ch.consume()
                    put(i, (1 - 2 * (ch.position.y - off - r) / (size.height - foot - 2 * r)) * FX_MOST)
                }
            }
        }) {
        val foot = 22.dp.toPx(); val r = 8.dp.toPx()
        val h = size.height - foot
        fun y(v: Double) = r + ((1 - v / FX_MOST) / 2 * (h - 2 * r)).toFloat()
        val step = size.width / n
        for (d in listOf(-6.0, 0.0, 6.0)) drawLine(ink.copy(alpha = if (d == 0.0) 0.16f else 0.07f), Offset(step, y(d)), Offset(size.width, y(d)), 1.dp.toPx())
        for (i in 0 until n) {
            val x = step * (i + 0.5f); val v = value(s, i)
            drawLine(ink.copy(alpha = 0.10f), Offset(x, r), Offset(x, h - r), 4.dp.toPx(), StrokeCap.Round)
            drawLine(ink.copy(alpha = if (on) 0.55f else 0.25f), Offset(x, y(0.0)), Offset(x, y(v)), 4.dp.toPx())
            drawCircle(ink.copy(alpha = if (on) 1f else 0.6f), if (i == at) r * 1.15f else r * 0.9f, Offset(x, y(v)))
            val t = label.measure(if (i == 0) "Pre" else hzLabel(s.freqs[i - 1]), small, maxLines = 1, softWrap = false)
            drawText(t, topLeft = Offset(x - t.size.width / 2f, size.height - t.size.height))
        }
        // The curve, over the bands' own columns.
        val lo = ln(s.freqs.first()); val hi = ln(s.freqs.last())
        val path = Path()
        var begun = false
        for (i in curve.indices) {
            val f = ln(20.0) + i / (curve.size - 1.0) * ln(1000.0)
            val x = (step * 1.5f + (f - lo) / (hi - lo) * step * (n - 2)).toFloat()
            if (x < step || x > size.width) continue
            val yy = y(curve[i].toDouble().coerceIn(-FX_MOST, FX_MOST))
            if (begun) path.lineTo(x, yy) else { path.moveTo(x, yy); begun = true }
        }
        drawPath(path, Mild.PINK.copy(alpha = if (on) 0.9f else 0.4f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    }
    if (at >= 0) Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val v = value(s, at)
        Text(if (at == 0) "Preamp" else hzLabel(s.freqs[at - 1]).replace("k", " k") + if (s.freqs[at - 1] < 1000) " Hz" else "Hz",
             color = Mild.t(0.8f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        RoundIcon(Icons.minus, "Lower", size = 34.dp, glyph = 15.dp) { put(at, v - 0.5) }
        Text(db(v), color = Mild.t, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.width(72.dp))
        RoundIcon(Icons.plus, "Raise", size = 34.dp, glyph = 15.dp) { put(at, v + 0.5) }
    }
}

/** A goniometer (up is the middle, sideways the sides) and how alike the two sides are, as the enhancer plays. */
@Composable
private fun Image() {
    var m by remember { mutableStateOf<FxMeter?>(null) }
    var gain by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(Unit) {
        while (true) {
            val got = FxSound.meter?.invoke()?.takeIf { it.scope.isNotEmpty() }
            m = got
            if (got != null) {
                var peak = 0f
                for (i in got.scope.indices step 2) peak = max(peak, max(abs(got.scope[i] - got.scope[i + 1]), abs(got.scope[i] + got.scope[i + 1])) * 0.7071f)
                val want = 1 / max(peak, 0.02f)
                gain = if (want < gain) want else gain + (want - gain) * 0.08f         // filled, eased so it does not jump
            }
            delay(50)
        }
    }
    val got = m
    if (got == null) { Quiet("Play a song to see it."); return }
    val ink = Mild.t
    val orange = Color(230, 120, 90)
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(118.dp).clip(RoundedCornerShape(8.dp)).background(Mild.t(0.05f))) {
            val c = size.width / 2; val half = c - 4.dp.toPx(); val faint = ink.copy(alpha = 0.10f)
            drawLine(faint, Offset(c, 0f), Offset(c, size.height), 1.dp.toPx())
            drawLine(faint, Offset.Zero, Offset(size.width, size.height), 1.dp.toPx())
            drawLine(faint, Offset(size.width, 0f), Offset(0f, size.height), 1.dp.toPx())
            val dots = List(got.scope.size / 2) { i ->
                val l = got.scope[2 * i]; val r = got.scope[2 * i + 1]
                Offset(c + (l - r) * 0.7071f * gain * half, c - (l + r) * 0.7071f * gain * half)
            }
            drawPoints(dots, PointMode.Points, Mild.PINK.copy(alpha = 0.6f), 1.8.dp.toPx(), StrokeCap.Round)
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            val corr = got.corr.coerceIn(-1f, 1f)
            Text("How alike left and right are", color = Mild.t(0.8f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
            Canvas(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(14.dp)) {
                val y = size.height / 2; val r = 6.dp.toPx(); val mid = size.width / 2; val x = mid + corr * (mid - r)
                val w = 5.dp.toPx()
                drawRoundRect(ink.copy(alpha = 0.12f), Offset(0f, y - w / 2), Size(size.width, w), CornerRadius(w / 2))
                drawRect(if (corr < 0) orange else Mild.PINK, Offset(min(mid, x), y - w / 2), Size(abs(x - mid), w))
                drawCircle(ink, r, Offset(x, y))
            }
            val word = when {
                corr > 0.9f -> "Nearly mono"; corr > 0.3f -> "Stereo"; corr >= 0f -> "Very wide"
                else -> "Out of phase: may sound thin, and lose sound in mono"
            } + if (got.monoSong) " · a mono song" else ""
            Text(String.format(Locale.ROOT, "%+.2f  ", corr) + word, color = if (corr < 0) orange else Mild.t(0.75f), fontSize = 13.5.sp,
                 fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
            if (got.reduced >= 0.1f) Text("Limiter ${String.format(Locale.ROOT, "%.1f", got.reduced)} dB", color = Mild.t(0.55f), fontSize = 13.sp,
                                          fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** The song in another key, up to six semitones either way: for this song only (the desktop's play_key). */
@Composable
fun KeyDialog(queue: Queue, onClose: () -> Unit) {
    var k by remember { mutableIntStateOf(queue.songKey) }
    fun set(v: Int) { k = v.coerceIn(-KEY_MOST, KEY_MOST); queue.songKey = k }
    MildDialog("Song key", "Done", cancel = "", onConfirm = onClose, onDismiss = onClose, note = "For this song; the next one starts in its own key.") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoundIcon(Icons.minus, "Lower", bg = Mild.t(0.10f), enabled = k > -KEY_MOST) { set(k - 1) }
            Text(keySaid(k), color = Mild.t, fontSize = 20.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            RoundIcon(Icons.plus, "Raise", bg = Mild.t(0.10f), enabled = k < KEY_MOST) { set(k + 1) }
        }
        MildSlider(k.toFloat(), -KEY_MOST.toFloat()..KEY_MOST.toFloat(), "Song key", onChange = { set(Math.round(it)) }, onDone = {}, rest = 0f)
        if (k != 0) SmallButton("Original key", modifier = Modifier.padding(top = 8.dp)) { set(0) }
    }
}

fun keySaid(k: Int) = if (k == 0) "Original key" else (if (k > 0) "+" else "−") + "${abs(k)} semitone" + if (abs(k) == 1) "" else "s"
