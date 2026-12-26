package lyrics.app

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SysSettings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.*
import lyrics.clock.Reading
import lyrics.clock.songKey
import lyrics.syllables.Row
import lyrics.syllables.timeline
import lyrics.viewer.Settings
import java.util.Locale

/**
 * The mini player over other apps -- the desktop's mini player
 * (`home_page.paint_mini`) and its desktop lyrics strip in one, as Musixmatch's
 * floating lyrics are on a phone: the cover and the song, the line being sung
 * filling word by word (up to three rows), its ad-lib, the lines after it, and
 * the transport.
 *
 * It is a window of the app's own process (TYPE_APPLICATION_OVERLAY), owned by
 * this object rather than an activity, so it stays while other apps are in
 * front. Opened only by hand, from its button in Now Playing (or the ⋯ menu);
 * the players are still watched ([watch], from the notification listener the
 * system keeps bound) for the desktop lyrics. Never over the app's own screen: it steps aside while
 * that is in front and comes back when it leaves.
 */
@SuppressLint("StaticFieldLeak")
object Floating {
    private const val TAG = "Floating"
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var view: ComposeView? = null
    private var owner: Owner? = null
    private var params: WindowManager.LayoutParams? = null
    /** Asked for by hand; stays asked while the app's own screen hides it. */
    private var wanted = false

    fun allowed(context: Context) = SysSettings.canDrawOverlays(context)

    /** Whether the reader has the mini player open; the strip stands down for it. */
    fun wanted() = wanted

    /** Whether the mini player is up and following by itself. */
    fun following() = view != null

    /** The system page where drawing over other apps is allowed. */
    fun grantIntent(context: Context) = Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
        android.net.Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Open it by hand. */
    fun open(context: Context) {
        app = context.applicationContext
        wanted = true
        main.post { refresh() }
    }

    /** The reader closed it. */
    fun close() {
        wanted = false
        main.post { refresh() }
    }

    /** The app's own screen came forward or went away. */
    fun appVisible(context: Context, shown: Boolean) {
        app = context.applicationContext
        Follow.get(context).visible = shown
        main.post { if (shown) watch(context); refresh(); if (!shown) check() }
    }

    private fun refresh() {
        val ctx = app ?: return
        val show = wanted && !Follow.get(ctx).visible && allowed(ctx)
        if (show && view == null) attach(ctx) else if (!show && view != null) detach()
        Strip.refresh(ctx)
    }

    // ---------------------------------------------------------------- the players watched

    private var sessionsWatched = false

    /** A player changed since [takeMoved] was last asked: the screen asks the players again at once. */
    @Volatile private var moved = false
    fun takeMoved(): Boolean = moved.also { moved = false }
    private val watched = HashMap<MediaController, MediaController.Callback>()

    /** Watch the players, once notification access is given: from the start, from the app's screen and from the listener. */
    fun watch(context: Context, listener: ComponentName = ComponentName(context, lyrics.media.MildNotificationListener::class.java)) {
        app = context.applicationContext
        if (sessionsWatched || !lyrics.media.NowPlaying(context).allowed()) return
        val msm = context.getSystemService(MediaSessionManager::class.java) ?: return
        val onChange = MediaSessionManager.OnActiveSessionsChangedListener { list -> rewatch(list.orEmpty()) }
        runCatching {
            msm.addOnActiveSessionsChangedListener(onChange, listener, main)
            sessionsWatched = true
            rewatch(msm.getActiveSessions(listener))
        }.onFailure { Log.w(TAG, "could not watch sessions: $it") }
    }

    private fun rewatch(list: List<MediaController>) {
        for ((c, cb) in watched) runCatching { c.unregisterCallback(cb) }
        watched.clear()
        for (c in list) {
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = check()
                override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = check()
            }
            runCatching { c.registerCallback(cb, main); watched[c] = cb }
        }
        check()
    }

    /**
     * A player changed: the strip looks again. The mini player no longer pops up by itself (it did at
     * every song, the user found that too much); it opens from its button in Now Playing.
     */
    private fun check() {
        moved = true
        val ctx = app ?: return
        Strip.refresh(ctx)
        // Connect's stand-in for another device has no sound here: Counting stops by itself.
        val playing = watched.keys.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }.map { it.packageName.orEmpty() }
        if (Counting.worth(playing, ctx.packageName, LastFm.get(ctx).takesOthers)) Counting.look(ctx)
    }

    // ---------------------------------------------------------------- the window

    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        val reg = LifecycleRegistry(this)
        val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = reg
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    }

    private fun attach(ctx: Context) {
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return
        val set = Settings(ctx)
        val dm = ctx.resources.displayMetrics
        val box = set.floatBox.split(",").mapNotNull { it.trim().toIntOrNull() }
        val screen = screenOf(ctx)
        val w = box.getOrNull(2)?.coerceIn(minOf((240 * dm.density).toInt(), screen.width()), screen.width()) ?: (screen.width() * 0.92f).toInt()
        val p = WindowManager.LayoutParams(
            w, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Not FLAG_LAYOUT_NO_LIMITS: that let it be dragged off the screen and lost there.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = box.getOrNull(0) ?: ((screen.width() - w) / 2)
            y = box.getOrNull(1) ?: (screen.height() * 0.12f).toInt()
        }
        keepOn(ctx, null, p)
        val o = Owner().apply {
            saved.performAttach(); saved.performRestore(null)
            reg.currentState = Lifecycle.State.RESUMED
        }
        val v = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setContent {
                Mini(ctx, set,
                    onDrag = { dx, dy ->
                        p.x += dx.toInt(); p.y += dy.toInt()
                        keepOn(ctx, this, p)
                        runCatching { wm.updateViewLayout(this, p) }
                    },
                    onResize = { dx ->
                        val screen = screenOf(ctx)
                        p.width = (p.width + dx.toInt()).coerceIn(minOf((240 * dm.density).toInt(), screen.width()), screen.width())
                        keepOn(ctx, this, p)
                        runCatching { wm.updateViewLayout(this, p) }
                    },
                    onDragEnd = { set.floatBox = "${p.x},${p.y},${p.width}" },
                    onOpen = {
                        ctx.startActivity(Intent(ctx, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    },
                    onClose = { close() })
            }
        }
        runCatching { wm.addView(v, p) }.onFailure { Log.w(TAG, "could not show: $it"); return }
        view = v; owner = o; params = p
        // Its height is only known once laid out: kept on the screen then too.
        v.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                val x = p.x; val y = p.y
                keepOn(ctx, v, p)
                if (x != p.x || y != p.y) runCatching { wm.updateViewLayout(v, p) }
            }
        }
        Follow.get(ctx).need("mini", true)
        watchTurns(ctx)
    }

    /** The screen a window may use: the whole display less the status and navigation bars and a cut-out. */
    internal fun screenOf(ctx: Context): android.graphics.Rect {
        val wm = ctx.getSystemService(WindowManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val m = wm.currentWindowMetrics
            val ins = m.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            val b = m.bounds
            return android.graphics.Rect(ins.left, ins.top, b.width() - ins.right, b.height() - ins.bottom)
        }
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
        val res = ctx.resources
        fun bar(name: String) = res.getIdentifier(name, "dimen", "android").takeIf { it > 0 }?.let { res.getDimensionPixelSize(it) } ?: 0
        return android.graphics.Rect(0, bar("status_bar_height"), dm.widthPixels, dm.heightPixels - bar("navigation_bar_height"))
    }

    /** Held wholly on the screen: dragged, resized, turned, or put back where a bigger screen had it. */
    private fun keepOn(ctx: Context, v: android.view.View?, p: WindowManager.LayoutParams) {
        val s = screenOf(ctx)
        p.width = p.width.coerceAtMost(s.width())
        val h = v?.height?.takeIf { it > 0 } ?: 0
        p.x = p.x.coerceIn(s.left, maxOf(s.left, s.right - p.width))
        p.y = p.y.coerceIn(s.top, maxOf(s.top, s.bottom - h))
    }

    private var turns: android.content.ComponentCallbacks? = null

    /** A turn of the phone (or a fold) changes the screen under it: kept on it. */
    private fun watchTurns(ctx: Context) {
        if (turns != null) return
        turns = object : android.content.ComponentCallbacks {
            override fun onConfigurationChanged(c: android.content.res.Configuration) {
                main.postDelayed({
                    val v = view ?: return@postDelayed; val p = params ?: return@postDelayed
                    keepOn(ctx, v, p)
                    runCatching { ctx.getSystemService(WindowManager::class.java).updateViewLayout(v, p) }
                }, 150)
            }
            @Deprecated("") override fun onLowMemory() {}
        }.also { ctx.registerComponentCallbacks(it) }
    }

    private fun detach() {
        val v = view ?: return
        app?.let { Follow.get(it).need("mini", false) }
        owner?.reg?.currentState = Lifecycle.State.DESTROYED
        runCatching { app?.getSystemService(WindowManager::class.java)?.removeView(v) }
        view = null; owner = null; params = null
    }

}

/** A word of a line: its pieces' span and text, for the fill. */
private class Word(val start: Double, val end: Double, val text: String)

private fun wordsOf(row: Row): List<Word> {
    val out = ArrayList<Word>()
    var text = StringBuilder(); var start = Double.NaN; var end = 0.0
    for (p in row.syls) {
        if (start.isNaN()) start = p.start
        text.append(p.text); end = p.end
        if (!p.part) { out += Word(start, end, text.toString().trim()); text = StringBuilder(); start = Double.NaN }
    }
    if (text.isNotBlank()) out += Word(start, end, text.toString().trim())
    if (out.isEmpty() && row.text.isNotBlank()) {
        // A line-timed line: its words spread over its span, as the column draws it.
        val ws = row.text.split(' ').filter { it.isNotBlank() }
        val s = row.start ?: 0.0; val e = row.end ?: (s + 3.0)
        ws.forEachIndexed { i, t -> out += Word(s + (e - s) * i / ws.size, s + (e - s) * (i + 1) / ws.size, t) }
    }
    return out.filter { it.text.isNotEmpty() }
}

/** (lead, its ad-libs, the leads after it), as the desktop's `mini_state`. */
private fun miniState(rows: List<Row>, pos: Double): Triple<Row, List<Row>, List<Row>>? {
    val leads = rows.indices.filter { !rows[it].background && rows[it].text.isNotBlank() }
    if (leads.isEmpty()) return null
    var cur = leads[0]
    for (i in leads) { if ((rows[i].start ?: 0.0) <= pos) cur = i else break }
    val k = leads.indexOf(cur)
    val stop = if (k + 1 < leads.size) leads[k + 1] else rows.size
    val bg = rows.subList(cur + 1, stop).filter { it.background && it.text.isNotBlank() }
    return Triple(rows[cur], bg, leads.drop(k + 1).map { rows[it] })
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Sweep(row: Row, pos: Double, size: Float, weight: FontWeight, lit: Color, dim: Color, maxRows: Int) {
    val words = remember(row) { wordsOf(row) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy((size * 0.28f).dp),
            maxLines = maxRows, modifier = Modifier.fillMaxWidth()) {
        for (w in words) {
            val frac = when { pos >= w.end -> 1f; pos <= w.start -> 0f
                              else -> ((pos - w.start) / (w.end - w.start).coerceAtLeast(0.01)).toFloat() }
            val style = TextStyle(fontSize = size.sp, fontWeight = weight, lineHeight = (size * 1.18f).sp)
            if (frac <= 0f || frac >= 1f) Text(w.text, style = style, color = if (frac >= 1f) lit else dim)
            else {
                // One pass with a soft edge, as the desktop's sweep: no grey fringe.
                val soft = 0.18f
                Text(w.text, style = style.copy(brush = Brush.horizontalGradient(
                    (frac - soft / 2).coerceAtLeast(0f) to lit, (frac + soft / 2).coerceAtMost(1f) to dim)))
            }
        }
    }
}

@Composable
private fun Mini(ctx: Context, set: Settings, onDrag: (Float, Float) -> Unit, onResize: (Float) -> Unit,
                 onDragEnd: () -> Unit, onOpen: () -> Unit, onClose: () -> Unit) {
    val f = remember { Follow.get(ctx) }
    var reading by remember { mutableStateOf<Reading?>(null) }
    var held by remember { mutableStateOf<Lyrics.Held?>(null) }
    var pos by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(Unit) {
        while (true) {
            // On the display's frames while a song moves, a few a second otherwise.
            androidx.compose.runtime.withFrameNanos { }
            val r = f.reading
            if (!sameButClock(r, reading)) reading = r
            if (f.held !== held) held = f.held
            pos = f.clock.position()
            if (r?.status != "Playing") delay(200) else delay(16)
        }
    }
    val rows = remember(held?.body) { held?.body?.let { runCatching { timeline(it) }.getOrNull() }.orEmpty() }
    val offsets = remember { Offsets(ctx) }
    val key = remember(reading?.meta?.title, reading?.meta?.artist) { songKey(reading?.meta?.title ?: "", reading?.meta?.artist ?: "") }
    val outDelay = if (reading?.outHere == true) lyrics.media.OutDelay.delay() else 0.0
    val at = pos - (set.offset + offsets.extra(key, held)) - outDelay
    val cover = rememberCover(reading, 200, f.nowPlaying)
    val ink = Color.White
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.padding(6.dp).clip(shape).background(Color(0xF0101015))
        .pointerInput(Unit) { detectDragGestures(onDragEnd = onDragEnd) { ch, d -> ch.consume(); onDrag(d.x, d.y) } }
        .padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val bmp = cover.bitmap
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x22FFFFFF)).clickable(onClick = onOpen)) {
                if (bmp != null) Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(reading?.meta?.title?.ifEmpty { null } ?: "Nothing playing", color = ink, fontSize = 15.sp,
                     fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(reading?.meta?.artist.orEmpty(), color = ink.copy(alpha = 0.6f), fontSize = 13.sp,
                     fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Glyph(Icons.expand, "Open Mild Lyrics", onOpen)
            Spacer(Modifier.width(6.dp))
            Glyph(Icons.close, "Close the mini player", onClose)
        }
        Spacer(Modifier.height(12.dp))
        val st = miniState(rows, at)
        if (st == null) {
            Text(when { reading == null -> "…"; held == null -> "Looking for the words…"; Sends.held -> Sends.HELD_SAYS; else -> "No lyrics for this song" },
                 color = ink.copy(alpha = 0.5f), fontSize = 16.sp, fontWeight = FontWeight.Bold)
        } else {
            val (lead, bg, after) = st
            val light = Color(0xFFFFFFFF)
            Sweep(lead, at, 19f, FontWeight.Black, light, ink.copy(alpha = 0.38f), 3)
            if (bg.isNotEmpty() && set.miniAdlibs) {
                Spacer(Modifier.height(2.dp))
                Sweep(bg[0], at, 13.5f, FontWeight.Bold, light.copy(alpha = 0.85f), ink.copy(alpha = 0.25f), 1)
            }
            for (ln in after.take(2)) {
                Spacer(Modifier.height(4.dp))
                Text(ln.text, color = ink.copy(alpha = 0.32f), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                     maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(),
                     textAlign = if (ln.opposite) androidx.compose.ui.text.style.TextAlign.End else null)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.prev, "Previous") { f.nowPlaying.previous() }
            Spacer(Modifier.width(6.dp))
            val playing = reading?.status == "Playing"
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).background(ink)
                .clickable { f.nowPlaying.toggle() }, contentAlignment = Alignment.Center) {
                Icon(if (playing) Icons.pause else Icons.play, if (playing) "Pause" else "Play",
                     tint = Color(0xFF101015), modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(6.dp))
            Glyph(Icons.next, "Next") { f.nowPlaying.next() }
            Spacer(Modifier.width(12.dp))
            val len = reading?.meta?.length ?: 0.0
            Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(ink.copy(alpha = 0.18f))) {
                if (len > 0) Box(Modifier.fillMaxHeight().fillMaxWidth((pos / len).toFloat().coerceIn(0f, 1f)).background(ink.copy(alpha = 0.8f)))
            }
            Text(if (len > 0) "-" + clockText(len - pos) else "", color = ink.copy(alpha = 0.55f), fontSize = 12.5.sp,
                 fontWeight = FontWeight.SemiBold, modifier = Modifier.width(52.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            // The grip: drag sideways to make it wider or narrower.
            Box(Modifier.size(22.dp).pointerInput(Unit) {
                detectDragGestures(onDragEnd = onDragEnd) { ch, d -> ch.consume(); onResize(d.x) }
            }, contentAlignment = Alignment.BottomEnd) {
                Text("⋰", color = ink.copy(alpha = 0.3f), fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun Glyph(icon: ImageVector, said: String, onClick: () -> Unit) {
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(16.dp)).background(Color(0x1AFFFFFF)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, said, tint = Color.White, modifier = Modifier.size(15.dp))
    }
}

private fun clockText(s: Double): String {
    val t = s.coerceAtLeast(0.0).toInt()
    return String.format(Locale.ROOT, "%d:%02d", t / 60, t % 60)
}
