package lyrics.app

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import lyrics.viewer.Settings

/** What each source is, as the desktop's `SOURCE_SAYS`. */
private val SOURCE_SAYS = mapOf(
    "spicy" to ("Spicy Lyrics" to "Community syncs, word by word"),
    "apple" to ("Apple Music" to "Through lrc.red and Binimum"),
    "amll" to ("AMLL TTML DB" to "Community syncs, on GitHub"),
    "unison" to ("Unison" to "Community syncs, by Better Lyrics"),
    "netease" to ("NetEase" to "NetEase Cloud Music, in China"),
    "qq" to ("QQ Music" to "Tencent Music, in China"),
    "kugou" to ("Kugou" to "Tencent Music, in China"),
    "kuwo" to ("Kuwo" to "Tencent Music, in China"),
    "lrcred" to ("lrc.red (model)" to "Word timing made by a model"),
    "lrclib" to ("LRCLIB" to "Open library, mostly line by line"),
    "genius" to ("Genius" to "Plain lyrics, with your own token"))
private val IN_CHINA = setOf("netease", "qq", "kugou", "kuwo")
private val COUNTED = listOf("", ", one of them in China", ", two of them in China", ", three of them in China", ", four of them in China")
private val AMBER = Color(255, 186, 73)
private const val PRIVACY = "https://github.com/gcoolL/mild-lyrics/blob/main/PRIVACY.md"

/** The privacy page, the same one as the desktop's. */
fun openPrivacy(ctx: android.content.Context) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY))) }
}
/** A press this soon after the question comes up was meant for the step before it. */
private const val READ_FIRST_MS = 1000L

/** The question's title and what it warns of, for the sources that are [on]. */
fun sentTo(on: List<String>, held: Boolean): Pair<String, String> {
    val wait = if (held) " Nothing is sent until you agree." else ""
    if (on.isEmpty()) return "No lyric service is on" to
        "Lyrics come from your own files and from what is already on this phone.$wait"
    return "What you play is sent to ${on.size} service${if (on.size > 1) "s" else ""}" to
        "To find lyrics, every service left on gets the title, artist, album and length of each song you play, and of " +
        "the next few in your queue. They see your IP address with it, so each can tell what you listen to and when. " +
        "They are run by others${COUNTED[on.count { it in IN_CHINA }]}, and Mild Lyrics cannot see or delete what they keep.$wait"
}

/** The sources a song would be sent to now: Genius only with a token. */
fun asksNow(set: Settings): List<String> =
    sourceOrder(set).filter { set.sourceOn(it) && (it != "genius" || set.geniusToken.isNotBlank()) }

/** A whole source on or off, its Syncs with it where those are the switches (the desktop's `switch_source`). */
fun switchSource(set: Settings, id: String, on: Boolean) {
    if (sourceListOf(set) == "extended") {
        val all = lyrics.sources.syncEntries(sourceOrder(set)).filter { it.substringBefore('@') == id }.toSet()
        val own = all - lyrics.sources.SYNC_START_OFF
        val off = syncOffSet(set)
        if (!on) set.syncOff = (off + all).sorted().joinToString(",")
        else if (off.containsAll(own)) set.syncOff = (off - own).sorted().joinToString(",")
    }
    set.setSourceOn(id, on)
    applySyncs(set)
}

/** The question's title, warning and switches: a step of the setup, and the whole of [SourcesAsk]. */
@OptIn(UnstableApi::class)
@Composable
fun SourcesQuestion(set: Settings, server: Boolean, onServer: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_EXPRESSION") set.sourcesGen
    val order = remember { sourceOrder(set) }
    val (title, warns) = sentTo(asksNow(set), Sends.held)
    Text(title, color = Mild.t, fontSize = 30.sp, fontWeight = FontWeight.Black, lineHeight = 34.5.sp,
         modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
    Text(warns, color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.75.sp,
         modifier = Modifier.padding(bottom = 16.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
             .background(AMBER.copy(alpha = 0.16f)).border(1.dp, AMBER.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
             .padding(horizontal = 14.dp, vertical = 12.dp))
    val any = order.any { set.sourceOn(it) }
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.End) {
        SmallButton(if (any) "All off" else "All on") { for (id in order) switchSource(set, id, !any) }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mild.t(0.06f))
        .border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp)).padding(vertical = 6.dp)) {
        for (id in order) {
            val (name, what) = SOURCE_SAYS.getValue(id)
            val on = set.sourceOn(id)
            Row(Modifier.fillMaxWidth().clickable { switchSource(set, id, !on) }.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(name, color = Mild.t(if (on) 1f else 0.6f), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(what, color = Mild.t(if (on) 0.62f else 0.45f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                MildSwitch(on, name) { switchSource(set, id, it) }
            }
        }
    }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ObRow("Mild Lyrics' own server", "On Cloudflare. For Listen along, and Mild Connect away from home") {
            MildSwitch(server, "Mild Lyrics' own server", onChange = onServer)
        }
        ObRow("Covers, charts and song matching", "Deezer, Apple, YouTube and others get song names too") {
            SmallButton("Privacy…") { openPrivacy(ctx) }
        }
        var updates by remember { mutableStateOf(set.updateCheck) }
        ObRow("Check for updates", "Mild Lyrics from GitHub") {
            MildSwitch(updates, "Check for updates") { updates = it; set.updateCheck = it; if (!it) set.autoUpdate = false }
        }
    }
}

/** The question's own buttons, wide enough to read on a narrow phone. */
@OptIn(UnstableApi::class)
@Composable
fun SourcesAnswer(server: Boolean, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val since = remember { SystemClock.elapsedRealtime() }
    fun read() = SystemClock.elapsedRealtime() - since >= READ_FIRST_MS
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            BigButton("Stay offline") { if (read()) { Sends.stay(); onDone() } }
        }
        BigButton("Agree and continue", primary = true) { if (read()) { Sends.agree(ctx, server); onDone() } }
    }
}

/** The question on its own, over whatever is shown, for whoever is past the setup. */
@OptIn(UnstableApi::class)
@Composable
fun SourcesAsk(set: Settings) {
    var server by remember { mutableStateOf(!Sends.serverRefused) }
    // Back is no answer: with none given yet it leaves the app, and after a no it closes this again.
    androidx.activity.compose.BackHandler(Sends.told == Sends.STAY) { Sends.asking = false }
    Column(Modifier.fillMaxSize().ground(emptyList(), true).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column((if (isTv()) Modifier.align(Alignment.CenterHorizontally).widthIn(max = 720.dp) else Modifier)
            .weight(1f).verticalScroll(rememberScrollState()).padding(24.dp)) {
            SourcesQuestion(set, server) { server = it }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Mild.t(0.08f)))
        Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp)) { SourcesAnswer(server) {} }
    }
}

/** Asked when something that needs our own server is used without a yes to it. */
@OptIn(UnstableApi::class)
@Composable
fun ServerAsk() {
    val then = Sends.wanting ?: return
    val ctx = LocalContext.current
    MildDialog("Use Mild Lyrics' own server?", "Use it", cancel = "Not now",
        onConfirm = { Sends.wanting = null; Sends.allowServer(ctx, true); then() }, onDismiss = { Sends.wanting = null },
        note = "It runs on Cloudflare. It sees your IP address and which of these you use, and Cloudflare records that for " +
               "about a month. Messages between devices are encrypted.\n\n" +
               "It is for Listen along, and Mild Connect away from home.")
}

/** Asked once, before the microphone listens for the first time: Android's own question says nothing of Shazam. */
@OptIn(UnstableApi::class)
@Composable
fun SoundAsk() {
    val then = Sends.wantingSound ?: return
    MildDialog("Recognise songs by their sound?", "Listen", cancel = "Not now",
        onConfirm = { Sends.wantingSound = null; Sends.allowSound(); then() },
        onDismiss = { Sends.wantingSound = null; Recognise.continuous = false },
        note = "Mild Lyrics listens with the microphone. It sends a fingerprint of the sound to Shazam, which belongs to " +
               "Apple. The recording itself stays on this phone.")
}
