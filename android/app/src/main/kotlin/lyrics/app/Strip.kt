package lyrics.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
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
import kotlinx.coroutines.delay
import lyrics.clock.Reading
import lyrics.clock.songKey
import lyrics.syllables.Row
import lyrics.syllables.timeline
import lyrics.viewer.Settings
import java.util.Locale

/**
 * Desktop lyrics on a phone: the desktop's `desktop_strip` -- the sung line and
 * the next one over other apps, as captions sit over a video: on a dark box,
 * as YouTube's captions (the desktop's bare words with a glow were hard to
 * look at on a phone); the sung line's
 * ad-libs under it, smaller (the desktop's leaves them out; on a phone they were
 * missed); credits and the instrumental dots left out.
 *
 * Two windows. The words are drawn in one of a fixed size that takes no touch,
 * so a line change moves only the words: a window made to fit them was resized
 * at every line and Android put the resize on screen a frame late, the whole
 * strip jumping. Android lets a touch through another app's window only where
 * that is at most 0.8 opaque, so it is drawn at 0.8. Over the words lies a
 * second, empty window that takes their touches: they can be dragged (where
 * they land is kept as `home_strip_xy`, their centre's share of the screen) and
 * held for the menu; with "click through" (`home_strip_lock`) there is none.
 * Away while the app's own screen is in front, as the desktop's is while the
 * lyrics window is fullscreen.
 */
@SuppressLint("StaticFieldLeak")
object Strip {
    private const val TAG = "Strip"
    /** The two lines at "medium", sp (the desktop's 30 px and 19 px, read at a phone's distance). */
    private const val LEAD_SP = 21f
    private const val NEXT_SP = 14f
    private val SIZES = mapOf("small" to 0.8f, "medium" to 1.0f, "large" to 1.3f)
    /** Of the screen's height, kept clear of its edge (above a video's own controls). */
    private const val EDGE = 0.06f
    /** Of the screen's width: the most a line may take. */
    private const val WIDE = 0.9f
    private const val MOVE_MS = 320
    /** How opaque the words' window is: the most Android lets a touch through. */
    private const val SEEN = 0.8f
    /** The sung line's words still to come, and the next line: on the dark box the sung line's at 0.5 read
     *  greyer than the next line's 0.6 under it. Now the sung line is the brighter, as YouTube's caption grey. */
    private const val UNSUNG_A = 0.72f
    private const val NEXT_A = 0.55f
    /** An ad-lib's size, of the sung line's. */
    private const val ADLIB = 0.66f

    private val main = Handler(Looper.getMainLooper())
    private var win: Win? = null
    /** (size, place, spot, click through) the windows were made for; a change makes them again. */
    private var shape = ""
    private var turns: android.content.ComponentCallbacks? = null

    /** Show or hide it as the settings and the app's own screen say. Main thread. */
    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        val set = Settings(app)
        // Never both at once: the mini player, while it is open, has the words.
        val show = set.strip && Floating.allowed(app) && !Follow.get(app).visible && !Floating.wanted()
        val want = "${set.stripSize}|${set.stripAt}|${set.stripXy}|${set.stripLock}"
        if (win != null && (!show || want != shape)) detach(app)
        if (show && win == null) attach(app, set, want)
    }

    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        val reg = LifecycleRegistry(this)
        val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = reg
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        init { saved.performAttach(); saved.performRestore(null); reg.currentState = Lifecycle.State.RESUMED }
    }

    private const val BASE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    private const val NO_TOUCH = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

    /** The two windows and what they share. Screen pixels throughout, from the top left. */
    private class Win(val ctx: Context, val wm: WindowManager, val set: Settings, val lock: Boolean) {
        fun params() = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            BASE_FLAGS or NO_TOUCH, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        /** The words' window: fixed in size, no touch but the menu's, 0.8 opaque so touches go through it. */
        val p = params().apply { alpha = SEEN }
        /** The touch window over the words. */
        val tp = params()
        val owner = Owner()
        val touchOwner = Owner()
        var v: ComposeView? = null
        var tv: ComposeView? = null
        /** Where the words sit in their window, px. */
        var words = androidx.compose.ui.geometry.Rect.Zero
        var showing = false
        val align = mutableStateOf(Alignment.BottomCenter)
        val menu = mutableStateOf(false)

        fun update(view: android.view.View?, lp: WindowManager.LayoutParams) { if (view != null) runCatching { wm.updateViewLayout(view, lp) } }

        /** The touch window onto the words, or out of the way (no touch) where nothing is to be held. */
        fun syncTouch() {
            val t = tv ?: return
            val on = !lock && !menu.value && showing && !words.isEmpty
            val f = if (on) BASE_FLAGS else BASE_FLAGS or NO_TOUCH
            val x = if (on) p.x + words.left.toInt() else tp.x
            val y = if (on) p.y + words.top.toInt() else tp.y
            val w = if (on) words.width.toInt().coerceAtLeast(1) else 1
            val h = if (on) words.height.toInt().coerceAtLeast(1) else 1
            if (f != tp.flags || x != tp.x || y != tp.y || w != tp.width || h != tp.height) {
                tp.flags = f; tp.x = x; tp.y = y; tp.width = w; tp.height = h
                update(t, tp)
            }
        }

        /** The words' window takes touches only while the menu is open; nothing has to go through it then, so it is solid. */
        fun syncMenu() {
            val f = if (menu.value) BASE_FLAGS else BASE_FLAGS or NO_TOUCH
            if (f != p.flags) { p.flags = f; p.alpha = if (menu.value) 1f else SEEN; update(v, p) }
            syncTouch()
        }
    }

    /** The words' window's height, px: three rows of the sung line, two of ad-libs, two of the next line, the menu. */
    private fun tallOf(ctx: Context, set: Settings): Int {
        val k = SIZES[set.stripSize] ?: 1f
        val dm = ctx.resources.displayMetrics
        fun sp(x: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, x, dm)
        fun dp(x: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_DIP, x, dm)
        val rows = LEAD_SP * k * 1.4f * 3 + LEAD_SP * k * ADLIB * 1.4f * 2 + NEXT_SP * k * 1.4f * 2 + LEAD_SP * k * 0.6f
        return (sp(rows) + dp(100f)).toInt()
    }

    private fun attach(ctx: Context, set: Settings, want: String) {
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return
        val w = Win(ctx, wm, set, set.stripLock)
        place(ctx, set, w)
        val v = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(w.owner)
            setViewTreeSavedStateRegistryOwner(w.owner)
            setContent {
                Words(ctx, set, w,
                    onSize = { s -> set.stripSize = s; main.post { refresh(ctx) } },
                    onLock = { set.stripLock = true; main.post { refresh(ctx) } },
                    onHide = { set.strip = false; main.post { refresh(ctx) } })
            }
        }
        runCatching { wm.addView(v, w.p) }.onFailure { Log.w(TAG, "could not show: $it"); return }
        w.v = v
        if (!w.lock) {
            val t = ComposeView(ctx).apply {
                setViewTreeLifecycleOwner(w.touchOwner)
                setViewTreeSavedStateRegistryOwner(w.touchOwner)
                setContent {
                    Box(Modifier.fillMaxSize()
                        .pointerInput(Unit) {
                            detectDragGestures(onDragEnd = { dropped(ctx, set, w) }) { ch, d -> ch.consume(); drag(ctx, w, d.x, d.y) }
                        }
                        .pointerInput(Unit) { detectTapGestures(onLongPress = { w.menu.value = true; w.syncMenu() }) })
                }
            }
            if (runCatching { wm.addView(t, w.tp) }.isSuccess) w.tv = t
        }
        win = w; shape = want
        Follow.get(ctx).need("strip", true)
        if (turns == null) turns = object : android.content.ComponentCallbacks {
            override fun onConfigurationChanged(c: android.content.res.Configuration) {
                main.postDelayed({
                    val ww = win ?: return@postDelayed
                    place(ctx, Settings(ctx), ww)
                    ww.update(ww.v, ww.p); ww.syncTouch()
                }, 150)
            }
            @Deprecated("") override fun onLowMemory() {}
        }.also { ctx.registerComponentCallbacks(it) }
    }

    private fun detach(ctx: Context) {
        val w = win ?: return
        Follow.get(ctx).need("strip", false)
        w.owner.reg.currentState = Lifecycle.State.DESTROYED
        w.touchOwner.reg.currentState = Lifecycle.State.DESTROYED
        val wm = ctx.getSystemService(WindowManager::class.java)
        w.tv?.let { runCatching { wm?.removeView(it) } }
        w.v?.let { runCatching { wm?.removeView(it) } }
        win = null
    }

    /** The spot dragged to (the words' centre's share of the screen), else the bottom or the top, centred. */
    private fun place(ctx: Context, set: Settings, w: Win) {
        val s = Floating.screenOf(ctx)
        val p = w.p
        p.width = (s.width() * WIDE).toInt()
        p.height = tallOf(ctx, set)
        p.x = s.centerX() - p.width / 2
        val xy = set.stripXy.split(",").mapNotNull { it.trim().toFloatOrNull() }.takeIf { it.size == 2 && it.all { f -> f in 0f..1f } }
        if (xy != null) {
            p.x = (s.left + xy[0] * s.width() - p.width / 2f).toInt()
            p.y = (s.top + xy[1] * s.height() - p.height / 2f).toInt()
            w.align.value = Alignment.Center
        } else if (set.stripAt == "top") {
            p.y = s.top + (EDGE * s.height()).toInt()
            w.align.value = Alignment.TopCenter
        } else {
            p.y = s.bottom - (EDGE * s.height()).toInt() - p.height
            w.align.value = Alignment.BottomCenter
        }
    }

    /** Both windows moved by a drag, the words kept wholly on the screen. */
    private fun drag(ctx: Context, w: Win, dx: Float, dy: Float) {
        val s = Floating.screenOf(ctx)
        val r = w.words
        w.p.x = (w.p.x + dx.toInt()).coerceIn((s.left - r.left).toInt(), maxOf((s.left - r.left).toInt(), (s.right - r.right).toInt()))
        w.p.y = (w.p.y + dy.toInt()).coerceIn((s.top - r.top).toInt(), maxOf((s.top - r.top).toInt(), (s.bottom - r.bottom).toInt()))
        w.update(w.v, w.p)
        w.syncTouch()
    }

    /** A drag's end: the words' centre kept, and from now on the words sit at the middle of their window. */
    private fun dropped(ctx: Context, set: Settings, w: Win) {
        val s = Floating.screenOf(ctx)
        val cx = w.p.x + w.words.center.x
        val cy = w.p.y + w.words.center.y
        set.stripXy = String.format(Locale.ROOT, "%.4f,%.4f",
            ((cx - s.left) / s.width()).coerceIn(0f, 1f), ((cy - s.top) / s.height()).coerceIn(0f, 1f))
        shape = "${set.stripSize}|${set.stripAt}|${set.stripXy}|${set.stripLock}"
        w.p.x = (cx - w.p.width / 2f).toInt()
        w.p.y = (cy - w.p.height / 2f).toInt()
        w.align.value = Alignment.Center
        w.update(w.v, w.p)
    }

    // ---------------------------------------------------------------- what it shows

    /** The lead lines: ad-libs, credits and instrumental dots left out, as the desktop's `leads_of`. */
    internal fun leads(rows: List<Row>): List<Row> =
        rows.filter { !it.background && it.start != null && it.text.isNotBlank() && !dots(it.text) }

    /** Each lead line's ad-libs: the background rows after it, up to the next lead line. */
    internal fun adlibs(rows: List<Row>, leads: List<Row>): Map<Row, List<Row>> {
        val out = HashMap<Row, List<Row>>()
        val isLead = leads.toHashSet()
        var lead: Row? = null; val bg = ArrayList<Row>()
        fun close() { lead?.let { if (bg.isNotEmpty()) out[it] = bg.toList() }; bg.clear() }
        for (r in rows) {
            if (r in isLead) { close(); lead = r }
            else if (lead != null && r.background && r.start != null && r.text.isNotBlank()) bg += r
        }
        close()
        return out
    }

    private fun dots(t: String) = t.trim().all { it == '•' || it == '.' || it == '…' || it == '♪' || it.isWhitespace() }

    /** A line as its text and, per syllable, (start, end, chars before, chars through). */
    internal fun lineOf(row: Row): Pair<String, List<DoubleArray>> {
        if (row.syls.isEmpty()) return row.text.trim() to emptyList()
        val text = StringBuilder(); val marks = ArrayList<DoubleArray>()
        row.syls.forEachIndexed { i, s ->
            val a = text.length
            text.append(s.text)
            marks += doubleArrayOf(s.start, s.end, a.toDouble(), text.length.toDouble())
            if (!s.part && i < row.syls.size - 1 && !text.endsWith(" ")) text.append(' ')
        }
        return text.toString() to marks
    }

    @Composable
    private fun Words(ctx: Context, set: Settings, w: Win,
                      onSize: (String) -> Unit, onLock: () -> Unit, onHide: () -> Unit) {
        val f = remember { Follow.get(ctx) }
        var reading by remember { mutableStateOf<Reading?>(null) }
        var held by remember { mutableStateOf<Lyrics.Held?>(null) }
        var pos by remember { mutableDoubleStateOf(0.0) }
        var video by remember { mutableStateOf<Video?>(null) }
        var cues by remember { mutableStateOf<List<lyrics.sources.YtCaptions.Cue>?>(null) }
        var vpos by remember { mutableDoubleStateOf(0.0) }
        LaunchedEffect(Unit) {
            var looked = 0L
            while (true) {
                androidx.compose.runtime.withFrameNanos { }
                val r = f.reading
                if (!sameButClock(r, reading)) reading = r
                if (f.held !== held) held = f.held
                pos = f.clock.position()
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - looked > 250) {
                    looked = now
                    val v = videoNow(f)
                    if (v?.vid != video?.vid || v?.pkg != video?.pkg) cues = null
                    video = v
                    if (v?.vid != null && cues == null) cues = YtTime.cuesOf(ctx, v.vid)
                }
                video?.let { vpos = it.at() }
                if (r?.status != "Playing" && video == null) delay(200) else delay(16)
            }
        }
        val rows = remember(held?.body) { held?.body?.let { runCatching { timeline(it) }.getOrNull() }.orEmpty() }
        val leads = remember(rows) { leads(rows) }
        val bgs = remember(rows, leads) { adlibs(rows, leads) }
        val offsets = remember { Offsets(ctx) }
        val key = remember(reading?.meta?.title, reading?.meta?.artist) { songKey(reading?.meta?.title ?: "", reading?.meta?.artist ?: "") }
        val outDelay = if (reading?.outHere == true) lyrics.media.OutDelay.delay() else 0.0
        val at = pos - (set.offset + offsets.extra(key, held)) - outDelay
        val k = SIZES[set.stripSize] ?: 1f
        var menu by w.menu
        // Each press in the menu keeps it open for another six seconds.
        var pressed by remember { mutableIntStateOf(0) }
        LaunchedEffect(menu, pressed) { w.syncMenu(); if (menu) { delay(6000); menu = false } }
        // The sung words' colour, as the lyrics page has it; the cover is only read where one is wanted.
        val tinted = set.sungColor != "white" || set.duetColor != "off"
        val palette = if (tinted) rememberCover(reading, 200, f.nowPlaying).palette else lyrics.viewer.FALLBACK_PALETTE

        var cur = -1
        for (i in leads.indices) { if ((leads[i].start ?: 0.0) <= at) cur = i else break }
        if (cur < 0 && leads.isNotEmpty()) cur = 0
        val maxW = with(LocalDensity.current) { (Floating.screenOf(ctx).width() * WIDE).toDp() }
        val family = lyrics.viewer.displayFamily(set.font, true)
        // A video playing that the words are not on: its own captions, as YouTube shows them.
        val v = video
        // Words only for a song that is playing: a paused, stopped or failed player's lines are not
        // put over whatever else is on the screen. Two seconds' grace, so a skip or a buffer does not blink.
        val playing = reading?.status == "Playing"
        // A song playing with its words wins over a video: a YouTube app left "playing" behind the song
        // (a ReVanced session did) put that video's captions, none, in place of the lyrics.
        val captions = v != null && !(leads.isNotEmpty() && (playing || reading?.who == v.pkg))
        // -1 until a song has been seen playing: the grace is for a song that WAS going, and given
        // at the strip's opening it put a paused song's line up for two seconds on every tab out.
        var stillAt by remember { mutableLongStateOf(-1L) }
        // The grace is the song that was playing's own: when the followed player changed with it
        // (a video buffering handed it to a paused Spotify), the other song's line came up for two seconds.
        val songNow = "${reading?.who}|${reading?.meta?.title}|${reading?.meta?.artist}"
        val lastSung = remember { arrayOf("") }
        LaunchedEffect(playing) {
            if (playing) stillAt = 0L
            else if (stillAt == 0L) { stillAt = android.os.SystemClock.elapsedRealtime(); delay(2100); stillAt = -1L }
        }
        if (playing) lastSung[0] = songNow
        val sounding = playing || (stillAt > 0L && songNow == lastSung[0])
        val cue = if (captions) cues.orEmpty().lastOrNull { it.start <= vpos }?.takeIf { vpos < it.end + 0.3 } else null
        // Nothing to show takes no room at all: an empty strip was still a box over the video's controls.
        val showing = cue != null || (!captions && leads.isNotEmpty() && sounding) || menu
        LaunchedEffect(showing) {
            w.showing = showing; w.syncTouch()
            // Nothing to show is no window at all: an empty one still counted as drawing over other apps,
            // and some phones put up "Mild Lyrics is displaying over other apps" the whole time for it.
            val vis = if (showing) android.view.View.VISIBLE else android.view.View.INVISIBLE
            w.v?.visibility = vis; w.tv?.visibility = vis
        }
        val said = "${v?.pkg}|${v?.vid}|captions=$captions|cues=${cues?.size}|follows=${reading?.who}|leads=${leads.size}|pin=${f.nowPlaying.pinned}"
        LaunchedEffect(said) { Log.i(TAG, said) }
        Box(Modifier.fillMaxSize().then(if (menu) Modifier.pointerInput(Unit) {
                detectTapGestures(onTap = { menu = false }, onLongPress = { menu = false })
            } else Modifier), contentAlignment = w.align.value) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
               modifier = Modifier.widthIn(max = maxW)
                   .onGloballyPositioned { c ->
                       val r = c.boundsInWindow()
                       if (r != w.words) { w.words = r; w.syncTouch() }
                   }
                   .then(if (menu) Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xF0101015)) else Modifier)
                   .padding(horizontal = (LEAD_SP * k * 0.5f).dp, vertical = (LEAD_SP * k * 0.3f).dp)) {
            if (captions) {
                val cs = cues.orEmpty()
                val c = cue
                if (c != null) Caption(c, vpos, LEAD_SP * k * 0.85f, family)
            } else if (leads.isNotEmpty() && sounding) AnimatedContent(targetState = cur, label = "line",
                // Anchored as the strip is: at the default top left the lines went off to a corner as the
                // box took the next line's size, sliding up and sideways at once.
                contentAlignment = w.align.value,
                // A dark box behind the words, as the captions' (and YouTube's): the glow round bare words
                // was hard to look at. The box takes each line's size as the lines change.
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xE0000000)),
                transitionSpec = {
                    ((slideInVertically(tween(MOVE_MS)) { it / 2 } + fadeIn(tween(MOVE_MS))) togetherWith
                        (slideOutVertically(tween(MOVE_MS)) { -it / 2 } + fadeOut(tween(MOVE_MS))))
                        .using(androidx.compose.animation.SizeTransform(clip = true) { _, _ -> tween(MOVE_MS) })
                }) { i ->
                // The line going out is still drawn with its own index while it slides away: when the song
                // changed under it, the old song's line 58 was looked up in the new song's 33 and the app stopped.
                val line = leads.getOrNull(i) ?: return@AnimatedContent
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                       modifier = Modifier.padding(horizontal = (LEAD_SP * k * 0.5f).dp, vertical = (LEAD_SP * k * 0.18f).dp)) {
                    // The room inside the strip's and the box's side padding, not the strip's whole width:
                    // a long line made to the whole width ran past both edges.
                    val room = maxW - (LEAD_SP * k * 2).dp
                    val ink = lyrics.viewer.sungOf(palette, set.sungColor, set.duetColor, line.opposite)
                    Sung(line, at, LEAD_SP * k, family, room, ink = ink)
                    for (b in bgs[line].orEmpty().take(2))
                        Sung(b, at, LEAD_SP * k * ADLIB, family, room, FontWeight.Bold, 0.9f, UNSUNG_A * 0.85f, ink)
                    val next = leads.getOrNull(i + 1)
                    Text(next?.text ?: "", textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                         style = TextStyle(fontSize = (NEXT_SP * k).sp, fontWeight = FontWeight.Bold, fontFamily = family,
                                           color = Color.White.copy(alpha = NEXT_A)))
                }
            }
            if (menu) {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val on = if (captions) v?.pkg else null
                    val goes = captions || playing
                    Key(Icons.prev, "Previous") { pressed++; press(f, on, "previous") }
                    Key(if (goes) Icons.pause else Icons.play, if (goes) "Pause" else "Play") { pressed++; press(f, on, "toggle") }
                    Key(Icons.next, "Next") { pressed++; press(f, on, "next") }
                }
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("Click through") { menu = false; onLock() }
                    val sizes = SIZES.keys.toList()
                    Pill(set.stripSize.replaceFirstChar(Char::uppercase)) { onSize(sizes[(sizes.indexOf(set.stripSize) + 1) % sizes.size]) }
                    Pill("Hide") { menu = false; onHide() }
                }
            }
        }
        }
    }

    /** A YouTube app's session that is playing: its video (null while looked up) and its clock. */
    private class Video(val pkg: String, val vid: String?, private val pos: Double, private val stamp: Long, private val speed: Float) {
        fun at(): Double = pos + (android.os.SystemClock.elapsedRealtime() - stamp) / 1000.0 * speed
    }

    private fun videoNow(f: Follow): Video? {
        val c = runCatching { f.nowPlaying.sessions() }.getOrNull()
            // Buffering is still the video: dropped then, the strip went back to whatever song was
            // paused behind it and put that song's line over the video until it played again.
            ?.firstOrNull { it.packageName in lyrics.media.YT_APPS && it.playbackState?.state.let {
                s -> s == android.media.session.PlaybackState.STATE_PLAYING || s == android.media.session.PlaybackState.STATE_BUFFERING } }
            ?: return null
        val md = c.metadata ?: return null
        val ps = c.playbackState ?: return null
        fun t(k: String) = md.getString(k)?.trim().orEmpty()
        val title = t(android.media.MediaMetadata.METADATA_KEY_TITLE)
        val channel = t(android.media.MediaMetadata.METADATA_KEY_ARTIST).ifEmpty { t(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST) }
        val len = md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) / 1000.0
        val vid = YtTime.videoOf(c.packageName, title, channel, len, t(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID))
        val stamp = ps.lastPositionUpdateTime.takeIf { it > 0 } ?: android.os.SystemClock.elapsedRealtime()
        return Video(c.packageName, vid, ps.position / 1000.0, stamp, ps.playbackSpeed.takeIf { it > 0f } ?: 1f)
    }

    /** One caption: its words lit as they are said where it has their times, whole where it does not. Up to three rows. */
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    @Composable
    private fun Caption(c: lyrics.sources.YtCaptions.Cue, at: Double, size: Float, family: androidx.compose.ui.text.font.FontFamily) {
        // As YouTube draws its own: a dark box behind the words rather than a glow round them,
        // which a bright picture washed out. Words still to come are a solid grey, not see-through.
        val style = TextStyle(fontSize = size.sp, fontWeight = FontWeight.Bold, fontFamily = family,
                              lineHeight = (size * 1.25f).sp)
        val lit = Color.White; val dim = Color(0xFFB4B4B4)
        Box(Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xC0000000))
            .padding(horizontal = (size * 0.5f).dp, vertical = (size * 0.18f).dp)) {
            if (c.words.isEmpty()) {
                Text(c.text, style = style, color = lit, maxLines = 3, overflow = TextOverflow.Ellipsis,
                     textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                return@Box
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy((size * 0.28f).dp, Alignment.CenterHorizontally), maxLines = 3) {
                for ((s, e, w) in c.words) {
                    val frac = when { at >= e -> 1f; at <= s -> 0f; else -> ((at - s) / (e - s).coerceAtLeast(0.01)).toFloat() }
                    if (frac <= 0f || frac >= 1f) Text(w, style = style, color = if (frac >= 1f) lit else dim)
                    else Text(w, style = style.copy(brush = Brush.horizontalGradient(
                        (frac - 0.09f).coerceAtLeast(0f) to lit, (frac + 0.09f).coerceAtMost(1f) to dim)))
                }
            }
        }
    }


    /**
     * The sung line: one row where it fits, else broken onto more rows (never
     * cut short); lit syllable by syllable with a feathered front, each row on
     * its own, a row lit whole once its last syllable is sung; a line-synced
     * line lit whole over a quarter second.
     */
    @Composable
    private fun Sung(row: Row, at: Double, size: Float, family: androidx.compose.ui.text.font.FontFamily, maxW: androidx.compose.ui.unit.Dp,
                     weight: FontWeight = FontWeight.Black, litA: Float = 1f, dimA: Float = UNSUNG_A,
                     ink: Color = Color.White) {
        val measurer = rememberTextMeasurer(8)
        val density = LocalDensity.current
        val (text, marks) = remember(row) { lineOf(row) }
        val roomPx = with(density) { maxW.toPx() }
        val layout: TextLayoutResult = remember(text, size, family, roomPx, weight) {
            val style = TextStyle(fontSize = size.sp, fontWeight = weight, fontFamily = family,
                                  textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            val whole = measurer.measure(text, style, softWrap = false)
            if (whole.size.width <= roomPx) whole
            else measurer.measure(text, style, softWrap = true, constraints = Constraints(maxWidth = roomPx.toInt()))
        }
        val feather = with(density) { (size * 0.9f).sp.toPx() } / 2f
        val start = row.start ?: 0.0
        fun xOf(chars: Int): Float = runCatching { layout.getHorizontalPosition(chars.coerceIn(0, text.length), true) }.getOrDefault(0f)
        /** How far along row [n] is lit, in px from the layout's left; MAX_VALUE for the whole row. */
        fun filledOn(n: Int): Float {
            val left = layout.getLineLeft(n)
            if (marks.isEmpty()) {
                if (at < start) return 0f
                val f = ((at - start) / 0.25).toFloat().coerceIn(0f, 1f)
                return if (f >= 1f) Float.MAX_VALUE else left + f * (layout.getLineRight(n) - left + 2 * feather)
            }
            val ls = layout.getLineStart(n); val le = layout.getLineEnd(n, visibleEnd = true)
            val mine = marks.filter { it[3].toInt() > ls && it[2].toInt() < le }
            if (mine.isEmpty()) return 0f
            // As the desktop's: once the row's last syllable is sung it is lit whole. Filled only to its
            // last letter, the feathered front still left the last word half dim.
            if (at >= mine.last()[1]) return Float.MAX_VALUE
            var x = left
            for (m in mine) {
                val a = maxOf(ls, m[2].toInt()); val b = minOf(le, m[3].toInt())
                if (at >= m[1]) x = xOf(b)
                else if (at > m[0]) { val x0 = xOf(a); x = x0 + (xOf(b) - x0) * ((at - m[0]) / maxOf(0.01, m[1] - m[0])).toFloat(); break }
                else break
            }
            return if (x <= left) 0f else x
        }
        val fills = (0 until layout.lineCount).map { filledOn(it) }
        val sizeDp = with(density) { androidx.compose.ui.unit.DpSize(layout.size.width.toDp(), layout.size.height.toDp()) }
        Canvas(Modifier.size(sizeDp)) {
            val lit = ink.copy(alpha = litA); val dim = Color.White.copy(alpha = dimA)
            val cw = layout.size.width.toFloat(); val ch = layout.size.height.toFloat()
            val last = layout.lineCount - 1
            for (n in 0..last) {
                val filled = fills[n]
                val l = layout.getLineLeft(n); val r = layout.getLineRight(n)
                val brush = when {
                    filled <= 0f -> androidx.compose.ui.graphics.SolidColor(dim)
                    filled >= r + feather -> androidx.compose.ui.graphics.SolidColor(lit)
                    else -> Brush.horizontalGradient(0f to lit, (filled - feather) / cw to lit,
                                                     (filled + feather) / cw to dim, 1f to dim, startX = 0f, endX = cw)
                }
                // Each row drawn with its own fill. The alpha is given outright: the rows share the
                // layout's paint, and a gradient brush without one keeps the alpha the last solid
                // row left on it -- the dim row below greyed the whole sweep of the row above.
                val top = if (n == 0) -ch else layout.getLineTop(n)
                val bottom = if (n == last) ch * 2 else layout.getLineBottom(n)
                drawContext.canvas.save()
                drawContext.canvas.clipRect(-cw, top, cw * 2, bottom)
                drawText(layout, brush = brush, alpha = 1f)
                drawContext.canvas.restore()
            }
        }
    }

    /** Play/pause, next or previous: the video's own player while its captions show, else the followed one. */
    private fun press(f: Follow, video: String?, what: String) {
        val c = video?.let { p -> runCatching { f.nowPlaying.sessions() }.getOrNull()?.firstOrNull { it.packageName == p } }
        if (c == null) { when (what) { "next" -> f.nowPlaying.next(); "previous" -> f.nowPlaying.previous(); else -> f.nowPlaying.toggle() }; return }
        runCatching {
            val t = c.transportControls
            when (what) {
                "next" -> t.skipToNext()
                "previous" -> t.skipToPrevious()
                else -> if (c.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) t.pause() else t.play()
            }
        }
    }

    @Composable
    private fun Key(icon: androidx.compose.ui.graphics.vector.ImageVector, said: String, onClick: () -> Unit) {
        Box(Modifier.size(40.dp, 32.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x33FFFFFF)).clickable(onClick = onClick),
            contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(icon, said, tint = Color.White, modifier = Modifier.size(15.dp))
        }
    }

    @Composable
    private fun Pill(text: String, onClick: () -> Unit) {
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x33FFFFFF)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
