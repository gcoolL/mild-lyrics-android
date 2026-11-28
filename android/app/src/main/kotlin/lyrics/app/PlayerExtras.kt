package lyrics.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The sleep timer's choices, as the desktop's: minutes, or the end of this song. */
@Composable
fun SleepDialog(queue: Queue, onClose: () -> Unit) {
    MildDialog("Sleep timer", "Close", onConfirm = onClose, onDismiss = onClose,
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
    MildDialog("Speed", "Done", onConfirm = onClose, onDismiss = onClose, note = "The lyrics follow; the pitch stays.") {
        Column {
            Text("%.2f×".format(r), color = Mild.t, fontSize = 22.sp, fontWeight = FontWeight.Black,
                 modifier = Modifier.padding(bottom = 6.dp))
            MildSlider(r, 0.5f..2f, "Speed", onChange = { v ->
                r = Math.round(v / 0.05f) * 0.05f
                queue.rate = r
            }, onDone = {})
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (q in listOf(0.75f, 1f, 1.25f, 1.5f)) SmallButton("%.2g×".format(q)) { r = q; queue.rate = q }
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
    MildDialog("Play on", "Close", onConfirm = onClose, onDismiss = onClose,
               note = if (cast == null) "Casting needs Google Play services." else
                   "Cast speakers and TVs on this Wi-Fi. Songs on the phone are served to them over the network.") {
        Column {
            if (casting) MenuItem(Icons.close, "Stop casting", cast?.sessionManager?.currentCastSession?.castDevice?.friendlyName, null) {
                cast?.sessionManager?.endCurrentSession(true); onClose()
            }
            if (routes.isEmpty() && cast != null) Text("Looking for speakers and TVs…", color = Mild.t(0.55f), fontSize = 14.sp,
                                                       modifier = Modifier.padding(vertical = 10.dp))
            for (r in routes) MenuItem(Icons.speaker, r.name, r.description, null) { router.selectRoute(r); onClose() }
        }
    }
}
