package lyrics.app

import android.content.Intent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.viewer.Settings

private const val STEPS = 5
/** The step that says where what is played goes. */
private const val SOURCES = 2

/**
 * The first launch, in five steps: Spotify, which players to
 * follow, where what is played goes (Sends), how the words should look, and
 * the lyric index being built. Nothing is looked up before the third is answered.
 *
 * The design's second step has no row for notification access; a phone needs
 * one; following any player at all, Spotify included, goes through it. So
 * "Players on this phone" asks for it there, and says what it is for.
 */
@UnstableApi
@Composable
fun Onboarding(set: Settings, queue: Queue, kinds: Kinds, allowed: Boolean, canRead: Boolean,
               onGrant: () -> Unit, onLibrary: () -> Unit, onSources: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var step by remember { mutableIntStateOf(0) }
    var gen by remember { mutableIntStateOf(0) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) gen++ }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
    @Suppress("UNUSED_EXPRESSION") gen
    // The question about the sources is the one step that is not skipped.
    fun finish() { if (Sends.answered) { set.onboarded = true; onDone() } else step = SOURCES }
    var server by remember { mutableStateOf(!Sends.serverRefused) }
    androidx.activity.compose.BackHandler(step > 0) { step-- }

    // On a TV the remote starts each step on the way on. The question about the sources is left to be read first.
    val tv = isTv()
    val onward = remember { FocusRequester() }
    LaunchedEffect(tv, step) { if (tv) { withFrameNanos { }; runCatching { onward.requestFocus() } } }

    val scroll = remember(step) { androidx.compose.foundation.ScrollState(0) }
    Column(Modifier.fillMaxSize().ground(emptyList(), true).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column((if (tv) Modifier.align(Alignment.CenterHorizontally).widthIn(max = 720.dp) else Modifier).weight(1f).verticalScroll(scroll).padding(start = 24.dp, end = 24.dp, top = 24.dp)) {
            Text("STEP ${step + 1} OF $STEPS", color = Mild.t(0.62f), fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.52.sp)
            if (step == SOURCES) Column { SourcesQuestion(set, server) { server = it } }
            else {
                val (title, note) = when (step) {
                    0 -> "Welcome to Mild Lyrics" to "Word-by-word lyrics for whatever you play. Log in with Spotify and your " +
                        "library, charts and suggestions come in too. Everything else works without it."
                    1 -> "Where do you listen?" to "Mild Lyrics follows these. You can change it any time from the top of Now Playing."
                    3 -> "How lyrics should look" to "All of these are in Settings later too."
                    else -> "Building your lyric index" to "Matching the songs on this phone to the lyrics already saved here. " +
                        "You can start listening while this runs."
                }
                Text(title, color = Mild.t, fontSize = 30.sp, fontWeight = FontWeight.Black, lineHeight = 34.5.sp,
                     modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
                Text(note, color = Mild.t(0.75f), fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.75.sp,
                     modifier = Modifier.padding(bottom = 20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (step) {
                        0 -> {
                            val loggedIn = set.spotifyDc.isNotBlank()
                            ObRow("Spotify", if (loggedIn) "Connected" else "Library, charts and suggestions") {
                                SmallButton(if (loggedIn) "Connected" else "Log in", primary = !loggedIn, enabled = !loggedIn) {
                                    ctx.startActivity(Intent(ctx, SpotifyWebLogin::class.java))
                                }
                            }
                        }
                        1 -> {
                            ObRow("Players on this phone", "Spotify, YouTube Music and the rest. Android hands an app the song " +
                                  "only with notification access; nothing is read from the notifications themselves.") {
                                SmallButton(if (allowed) "Allowed" else "Allow", primary = !allowed, enabled = !allowed, onClick = onGrant)
                            }
                            var folder by remember { mutableStateOf(queue.folder) }
                            val choose = rememberFolderPicker { folder = it; queue.folder = it }
                            ObRow("Mild Lyrics player", (if (folder.isNotBlank()) "${folderName(folder)} · " else "") +
                                  "Plays music files on this phone, no other player needed") {
                                if (!canRead) SmallButton("Allow", onClick = onLibrary)
                                else SmallButton(if (folder.isBlank()) "Choose folder" else "Change", onClick = choose)
                            }
                            var any by remember { mutableStateOf(set.anyPlayer) }
                            ObRow("Other players", "Not just the music apps: anything with a media notification") {
                                MildSwitch(any, "Other players") { any = it; set.anyPlayer = it }
                            }
                        }
                        3 -> {
                            ObRow("Order of the sources", sourceOrder(set).filter { set.sourceOn(it) }.let { on ->
                                  if (on.isEmpty()) "All of them are off"
                                  else "Which sources to use, in order: " + on.take(3).joinToString(", ") { SOURCE_NAMES[it].orEmpty() } +
                                      (if (on.size > 3) "…" else "") }) {
                                SmallButton("Choose…") { set.onboarded = true; onSources() }
                            }
                            var roman by remember { mutableStateOf(set.roman != "off") }
                            ObRow("Romanise non-Latin lyrics", "Japanese, Korean, Chinese and Cyrillic get a Latin line under them") {
                                MildSwitch(roman, "Romanise non-Latin lyrics") { roman = it; set.roman = if (it) "under" else "off" }
                            }
                        }
                        else -> Indexing(queue, kinds, canRead)
                    }
                }
            }
        }
        // The foot: dots, back, skip, and the way on.
        val asks = step == SOURCES && Sends.held
        Box(Modifier.fillMaxWidth().height(1.dp).background(Mild.t(0.08f)))
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(STEPS) { i ->
                    val w by animateDpAsState(if (i == step) 20.dp else 8.dp, label = "dot")
                    Box(Modifier.size(w, 8.dp).clip(RoundedCornerShape(4.dp)).background(if (i == step) Mild.t else Mild.t(0.25f)))
                }
            }
            if (step > 0) BigButton("Back") { step-- }
            if (!asks) {
                if (step < STEPS - 1) BigButton("Skip setup") { finish() }
                BigButton(if (step == STEPS - 1) "Start listening" else "Continue", primary = true, modifier = Modifier.focusRequester(onward)) {
                    if (step == 1 && canRead) queue.rescan()
                    // Agreed before, and the setup run again: the server's switch is all there is to keep.
                    if (step == SOURCES && server != Sends.server) Sends.allowServer(ctx, server)
                    if (step >= STEPS - 1) finish() else step++
                }
            }
        }
        if (asks) Box(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)) { SourcesAnswer(server) { step++ } }
    }
}

@Composable
fun ObRow(label: String, sub: String, end: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mild.t(0.06f))
        .border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, lineHeight = 18.2.sp)
        }
        end()
    }
}

/** The index, for real: every library song's saved words read once, so the lists can say what each has. */
@UnstableApi
@Composable
private fun Indexing(queue: Queue, kinds: Kinds, canRead: Boolean) {
    var done by remember { mutableIntStateOf(0) }
    var found by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(-1) }
    @Suppress("UNUSED_EXPRESSION") queue.scanned
    val tracks = queue.tracks
    LaunchedEffect(tracks.size, queue.libraryReady) {
        if (!queue.libraryReady) return@LaunchedEffect
        total = tracks.size; done = 0; found = 0
        for (t in tracks) {
            val q = withContext(Dispatchers.IO) { kinds.of(t) }
            done++
            if (q == "syllable" || q == "line") found++
        }
    }
    val pct = when { total == 0 -> 1f; total < 0 -> 0f; else -> done.toFloat() / total }
    val shown by animateFloatAsState(pct, label = "index")
    Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Mild.t(0.12f))) {
        Box(Modifier.fillMaxWidth(shown).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(Mild.PINK))
    }
    Text(when {
        !canRead -> "No music on this phone to index yet. Songs you play in other apps get their words as they play."
        total < 0 -> "Reading the library…"
        total == 0 -> "Done · nothing on this phone to index yet"
        done >= total -> "Done · $found of $total songs have synced lyrics saved"
        else -> "${(pct * 100).toInt()}% · reading the lyrics already on this phone"
    }, color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
}
