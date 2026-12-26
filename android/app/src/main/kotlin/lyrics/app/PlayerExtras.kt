package lyrics.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The sleep timer's choices, as the desktop's: minutes, or the end of this song. */
@Composable
fun SleepDialog(queue: Queue, onClose: () -> Unit) {
    MildDialog("Sleep timer", "Close", cancel = "", onConfirm = onClose, onDismiss = onClose,
               note = "The music fades out over its last six seconds; another app playing is paused.") {
        Column {
            val on = queue.sleepAt > 0 || queue.sleepEnd
            for (m in listOf(15, 30, 45, 60)) MenuItem(Icons.clock, "$m minutes", null, null) {
                queue.sleepIn(m); Pills.say("Sleeping in $m min"); onClose()
            }
            MenuItem(Icons.clock, "At the end of this song", null, null) {
                queue.sleepAtEnd(); Pills.say("Stopping after this song"); onClose()
            }
            if (on) MenuItem(Icons.close, "Turn it off", null, null) { queue.sleepIn(0); Pills.say("Sleep timer off"); onClose() }
        }
    }
}

/** What the sleep timer is doing, for a menu row; null while it is off. */
fun sleepSaid(queue: Queue): String? = when {
    queue.sleepEnd -> "At the end of this song"
    queue.sleepAt > 0 -> "In ${((queue.sleepAt - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)} min"
    else -> null
}

/** Playback speed, 0.5x to 2x in 0.05 steps, pitch kept; not saved (the desktop's play_speed). */
@Composable
fun SpeedDialog(queue: Queue, onClose: () -> Unit) {
    var r by remember { mutableFloatStateOf(queue.rate) }
    MildDialog("Speed", "Done", cancel = "", onConfirm = onClose, onDismiss = onClose, note = "The lyrics follow; the pitch stays.") {
        Column {
            Text("%.2f×".format(r), color = Mild.t, fontSize = 22.sp, fontWeight = FontWeight.Black,
                 modifier = Modifier.padding(bottom = 6.dp))
            MildSlider(r, 0.5f..2f, "Speed", onChange = { v ->
                r = Math.round(v / 0.05f) * 0.05f
                queue.rate = r
            }, onDone = {})
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (q in listOf(0.75f, 1f, 1.25f, 1.5f)) SmallButton("%.2f".format(q).trimEnd('0').trimEnd('.', ',') + "×") { r = q; queue.rate = q }
            }
        }
    }
}

/** Songs' waveforms for the seek bar, kept for the session: 240 values each. */
private val waves = object : android.util.LruCache<String, FloatArray>(24) {}

/**
 * The seek bar's waveform for a file on the phone (the desktop's seek_wave):
 * loudness in 240 slices against the 98th percentile, 0..1; null while it is
 * read, or for a stream.
 */
@Composable
fun rememberSeekWave(uri: String): FloatArray? {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val got by produceState(if (uri.isEmpty()) null else waves.get(uri), uri) {
        if (uri.isEmpty() || !uri.startsWith("content://") && !uri.startsWith("file://")) { value = null; return@produceState }
        waves.get(uri)?.let { value = it; return@produceState }
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val env = lyrics.player.envelope(ctx, android.net.Uri.parse(uri))
                if (env.isEmpty()) null else {
                    val n = 240
                    val slices = FloatArray(n) { k ->
                        val a = k * env.size / n; val b = ((k + 1) * env.size / n).coerceAtLeast(a + 1).coerceAtMost(env.size)
                        var s = 0f; for (i in a until b) s += env[i] * env[i]; Math.sqrt((s / (b - a)).toDouble()).toFloat()
                    }
                    val top = slices.sorted()[(n * 0.98).toInt().coerceAtMost(n - 1)].takeIf { it > 0f } ?: 1f
                    FloatArray(n) { (slices[it] / top).coerceIn(0f, 1f) }
                }
            }.getOrNull()
        }?.also { waves.put(uri, it) }
    }
    return got
}

/**
 * Pick a speaker or TV to cast to (Cast devices on this network), or stop
 * casting. The Cast framework takes it from the selected route: the player
 * service swaps its player when the session comes up.
 */
@Composable
fun CastPicker(onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val cast = remember { runCatching { com.google.android.gms.cast.framework.CastContext.getSharedInstance(ctx) }.getOrNull() }
    val router = remember { androidx.mediarouter.media.MediaRouter.getInstance(ctx) }
    val selector = remember {
        androidx.mediarouter.media.MediaRouteSelector.Builder().addControlCategory(
            com.google.android.gms.cast.CastMediaControlIntent.categoryForCast(
                com.google.android.gms.cast.CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).build()
    }
    var routes by remember { mutableStateOf(router.routes.filter { !it.isDefault && it.matchesSelector(selector) }) }
    DisposableEffect(Unit) {
        val cb = object : androidx.mediarouter.media.MediaRouter.Callback() {
            fun again() { routes = router.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) } }
            override fun onRouteAdded(r: androidx.mediarouter.media.MediaRouter, route: androidx.mediarouter.media.MediaRouter.RouteInfo) = again()
            override fun onRouteRemoved(r: androidx.mediarouter.media.MediaRouter, route: androidx.mediarouter.media.MediaRouter.RouteInfo) = again()
            override fun onRouteChanged(r: androidx.mediarouter.media.MediaRouter, route: androidx.mediarouter.media.MediaRouter.RouteInfo) = again()
        }
        router.addCallback(selector, cb, androidx.mediarouter.media.MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        onDispose { router.removeCallback(cb) }
    }
    val casting = cast?.sessionManager?.currentCastSession?.isConnected == true
    val speakers = remember { mutableStateListOf<lyrics.player.Dlna>() }
    var looking by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { lyrics.player.LanSpeakers.search { speakers.add(it) } } }
        looking = false
    }
    val on = lyrics.player.LanSpeakers.now
    MildDialog("Play on", "Close", onConfirm = onClose, onDismiss = onClose, buttons = false,
               note = "Speakers and TVs on this Wi-Fi: DLNA, Sonos" + (if (cast != null) " and Google Cast" else "") +
                   ". Songs are served to them from the phone.") {
        Column {
            if (casting) MenuItem(Icons.close, "Stop casting", cast?.sessionManager?.currentCastSession?.castDevice?.friendlyName, null) {
                cast?.sessionManager?.endCurrentSession(true); onClose()
            }
            if (on != null) MenuItem(Icons.close, "This phone", "Playing on ${on.name}", null) { lyrics.player.LanSpeakers.stop(); onClose() }
            if (routes.isEmpty() && speakers.isEmpty()) Text(if (!looking) "None answered" else "Looking for speakers and TVs…", color = Mild.t(0.55f), fontSize = 14.sp,
                                                       modifier = Modifier.padding(vertical = 10.dp))
            // One of these says where it is in whole seconds, too coarse for word timing.
            for (d in speakers) if (d.host != on?.host) MenuItem(Icons.speaker, d.name, "DLNA · lyrics by the line", null) { lyrics.player.LanSpeakers.play(d); onClose() }
            for (r in routes) MenuItem(Icons.speaker, r.name, r.description, null) { router.selectRoute(r); onClose() }
        }
    }
}

/** What [song], playing in the app's own player, really is as sound; null until known, and where nothing says. */
@Composable
fun rememberSound(queue: Queue, song: lyrics.player.Track?, on: Boolean): lyrics.tags.Sound? {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val got by produceState<lyrics.tags.Sound?>(null, song?.id, song?.uri, on) {
        value = null
        if (!on || song == null) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (song.uri.startsWith("content://") || song.uri.startsWith("file://")) FileWords.open(ctx, song.uri, song.length)?.sound
            // A stream's link is found as it starts: asked again until it is.
            else (0 until 40).firstNotNullOfOrNull {
                queue.stationRef.linkOf(song.id) ?: run { kotlinx.coroutines.delay(500); null }
            }?.let { lyrics.tags.soundOfLink(it) }
        }
    }
    return got
}

/** The song that plays next. */
class NextSong(val title: String, val artist: String, val album: String, val uri: String, val art: String)

/**
 * The next song as a status popup, while the lyrics are up: timed as the desktop's card (`upnext_pop`), and
 * down early when the song is paused, sought back or changed.
 */
@Composable
fun UpNextPill(set: lyrics.viewer.Settings, tid: String, length: Double, playing: Boolean, position: () -> Double, next: () -> NextSong?) {
    val turn = remember { lyrics.viewer.UpNext() }
    val id by rememberUpdatedState(tid)
    val long by rememberUpdatedState(length)
    val moving by rememberUpdatedState(playing)
    val where by rememberUpdatedState(position)
    val known by rememberUpdatedState(next)
    LaunchedEffect(set.upnext) {
        if (!set.upnext) { turn.hide(); return@LaunchedEffect }
        var said: Pills.Said? = null
        try {
            while (true) {
                var got: NextSong? = null
                if (turn.step(System.nanoTime() / 1e9, id, long, where(), moving, set.upnextAt.toDouble(), set.upnextFor.toDouble()) {
                        got = known(); got?.title?.isNotEmpty() == true })
                    said = Pills.next("Up next: " + listOf(got!!.title, got!!.artist).filter { it.isNotBlank() }.joinToString(" \u00b7 "),
                                      set.upnextFor.toDouble())
                else if (turn.since == null) { said?.let(Pills::drop); said = null }
                kotlinx.coroutines.delay(200)
            }
        } finally { said?.let(Pills::drop) }
    }
}
