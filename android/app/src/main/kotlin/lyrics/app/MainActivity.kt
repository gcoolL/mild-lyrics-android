package lyrics.app

import lyrics.player.LanSpeakers
import androidx.lifecycle.repeatOnLifecycle
import lyrics.player.Fx
import lyrics.player.Autoplay
import lyrics.player.Net
import lyrics.viewer.Ink

import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import lyrics.media.OutDelay
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import lyrics.clock.Clock
import lyrics.clock.Reading
import lyrics.clock.Meta
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import lyrics.clock.songKey
import lyrics.sources.syncsOff
import lyrics.sources.spicyAsks
import lyrics.sources.spicyMade
import lyrics.sources.SongCredits
import lyrics.sources.creditsFromDoc
import lyrics.document.payload as docPayload
import lyrics.clock.songFromVideo
import lyrics.document.Doc
import lyrics.document.Line
import lyrics.media.NowPlaying
import lyrics.player.CachedStreamer
import lyrics.player.YouTubeMusic
import lyrics.player.PlayerNews
import lyrics.sources.PeopleRoster
import lyrics.sources.addPerson
import lyrics.sources.hasPerson
import lyrics.sources.dropPerson
import lyrics.sources.SpotifyWeb
import lyrics.sources.creditsOf
import lyrics.document.renderTtml
import lyrics.sources.Review
import lyrics.sources.Mark
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import lyrics.syllables.Piece
import lyrics.syllables.Row
import lyrics.syllables.activeIndices
import lyrics.syllables.asWritten
import lyrics.syllables.lastMoment
import lyrics.syllables.loneAdlibs
import lyrics.syllables.focusIndex
import lyrics.syllables.timeline
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import lyrics.render.RENDER_MODES
import lyrics.viewer.Settings
import lyrics.viewer.Power
import lyrics.viewer.LyricColumn
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import lyrics.viewer.Viewer
import lyrics.viewer.Background
import lyrics.viewer.VizLayer
import androidx.compose.ui.graphics.graphicsLayer
import lyrics.viewer.KawarpLook
import lyrics.viewer.MeshLook
import lyrics.tags.said
import lyrics.viewer.CoverViz
import lyrics.viewer.Vignette
import lyrics.viewer.calm
import lyrics.viewer.LocalInkLight

/**
 * A scaffold, still -- but now it follows whatever the phone is playing.
 *
 * There is no renderer and no lyric fetching yet. What this shows is the
 * reading path end to end: Android's media sessions, through the same title
 * cleaning and the same clock arithmetic the desktop uses, to a position that
 * carries forward smoothly between the four readings a second a player gives.
 */
class MainActivity : ComponentActivity() {

    override fun onStart() { super.onStart(); Floating.appVisible(this, true); Updater.shown(this, true); ConnectHost.current?.opened() }
    override fun onStop() { super.onStop(); Floating.appVisible(this, false); Updater.shown(this, false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val last = App.trouble(this)
        if (last.isFile) {
            val said = runCatching { last.readText() }.getOrDefault("(unreadable)")
            last.delete()
            showText(said)
            return
        }

        takeFile(intent)
        try {
            enableEdgeToEdge()
            setContent {
                // One typeface for the whole app, chrome included. Material's
                // default is Roboto, and a lyrics app set in the same face as
                // the system settings screen reads as one -- which is what the
                // port looked like beside the desktop it came from.
                val ctx = LocalContext.current
                val look = remember { Settings(ctx) }
                val rings = remember { Rings() }
                @Suppress("UNUSED_EXPRESSION") look.changed
                val family = lyrics.viewer.displayFamily(look.font, look.fontWhere == "everywhere")
                // The chrome's theme: dark, light, or whatever the phone is.
                // The lyrics screen itself stays dark whatever this says --
                // see `DarkOverCover` -- because the words are drawn over the
                // cover's own colours.
                val light = when (look.theme) {
                    "light" -> true
                    "system" -> !androidx.compose.foundation.isSystemInDarkTheme()
                    else -> false
                }
                val dynamic = look.dynamicColor && android.os.Build.VERSION.SDK_INT >= 31
                val scheme = when {
                    dynamic && light -> androidx.compose.material3.dynamicLightColorScheme(ctx)
                    dynamic -> androidx.compose.material3.dynamicDarkColorScheme(ctx)
                    light -> androidx.compose.material3.lightColorScheme(
                        primary = UiColor(0xFF0A6EA8), background = UiColor(0xFFF7F7FA),
                        surface = UiColor(0xFFFFFFFF))
                    else -> darkColorScheme()
                }
                // The status bar's icons follow the page under them.
                val window = (ctx as? android.app.Activity)?.window
                LaunchedEffect(light) {
                    window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView)
                        .isAppearanceLightStatusBars = light }
                }
                val tv = tvNow(look.tvMode)
                MaterialTheme(
                    colorScheme = scheme,
                    typography = MaterialTheme.typography.let { t ->
                        t.copy(
                            bodyLarge = t.bodyLarge.copy(fontFamily = family),
                            bodyMedium = t.bodyMedium.copy(fontFamily = family),
                            bodySmall = t.bodySmall.copy(fontFamily = family),
                            titleLarge = t.titleLarge.copy(fontFamily = family),
                            titleMedium = t.titleMedium.copy(fontFamily = family),
                            titleSmall = t.titleSmall.copy(fontFamily = family),
                            labelLarge = t.labelLarge.copy(fontFamily = family),
                            labelMedium = t.labelMedium.copy(fontFamily = family),
                            labelSmall = t.labelSmall.copy(fontFamily = family))
                    },
                ) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalTextStyle provides
                            androidx.compose.material3.LocalTextStyle.current
                                .copy(fontFamily = family)
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            androidx.compose.runtime.CompositionLocalProvider(
                                lyrics.viewer.LocalInkLight provides light, LocalTv provides tv, LocalRings provides rings,
                                LocalIndication provides if (tv) TvRing else LocalIndication.current) {
                                Box(Modifier.fillMaxSize()) {
                                    Screen(); RemoteVolume(Modifier.align(androidx.compose.ui.Alignment.TopCenter))
                                    if (tv) RingLayer(rings, Modifier.matchParentSize())
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e("MildLyrics", "could not open", t)
            showTrouble(t)
        }
    }

    /** Whether the last volume key went to another device, so its release does too. */
    private var volumeElsewhere = false

    /**
     * The volume keys, while another device plays (Mild Connect): that
     * device's volume. Here rather than in Compose, because a key event only
     * reaches a composable that has focus, and volume keys must work anywhere
     * in the app.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        if (code == android.view.KeyEvent.KEYCODE_VOLUME_UP || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                volumeElsewhere = runCatching {
                    ConnectHost.current?.nudgeVolume(code == android.view.KeyEvent.KEYCODE_VOLUME_UP)
                }.getOrNull() == true
                if (volumeElsewhere) return true
            } else if (volumeElsewhere) {
                if (event.action == android.view.KeyEvent.ACTION_UP) volumeElsewhere = false
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        takeFile(intent)
    }

    /**
     * A lyric file handed to the app -- by "share", or "open with". It is
     * filed under the song it names, and the held answers are dropped so a
     * song already playing picks it up at once.
     */
    private fun takeFile(intent: android.content.Intent?) {
        // Mild Connect's pairing link (a QR code scanned with the camera): asked about on screen.
        intent?.data?.takeIf { lyrics.connect.Code.read(it.toString()) != null }?.let { link ->
            setIntent(android.content.Intent())
            ConnectHost.offered = link.toString()
            return
        }
        // A listen-along invite (the Worker's /l page, or the app's own link): asked about on screen.
        intent?.data?.takeIf { ListenAlong.readInvite(it.toString()) != null }?.let { link ->
            setIntent(android.content.Intent())
            ListenAlong.offered = link.toString()
            return
        }
        // A song, album or playlist shared from another player: its link, opened in Search.
        if (intent?.action == android.content.Intent.ACTION_SEND) intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
            ?.let { lyrics.sources.findLink(it) }?.takeIf { it.kind != "id" && it.service != "number" }?.let { link ->
                setIntent(android.content.Intent())
                Pasted.shared = link.url
                return
            }
        val uri: android.net.Uri = when (intent?.action) {
            android.content.Intent.ACTION_SEND ->
                @Suppress("DEPRECATION") intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
            android.content.Intent.ACTION_VIEW -> intent.data
            else -> null
        } ?: return
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment
        val got = Local(this).import(this, uri, name)
        android.widget.Toast.makeText(this,
            got.fold({ "Filed the lyrics for $it" }, { "Could not take that file: ${it.message}" }),
            android.widget.Toast.LENGTH_LONG).show()
        if (got.isSuccess) imported++
        setIntent(android.content.Intent())
    }

    private fun showTrouble(t: Throwable) {
        showText(buildString {
            append("Mild Lyrics could not open.\n\n")
            append(t.toString()).append("\n\n")
            for (line in t.stackTrace.take(24)) append("  at ").append(line).append('\n')
            var cause = t.cause
            var depth = 0
            while (cause != null && depth < 3) {
                append("\ncaused by ").append(cause).append('\n')
                for (line in cause.stackTrace.take(12)) append("  at ").append(line).append('\n')
                cause = cause.cause
                depth++
            }
        })
    }

    private fun showText(said: String) {
        setContentView(ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.BLACK)
                textSize = 11f
                setPadding(24, 96, 24, 24)
                setTextIsSelectable(true)
                text = said
            })
        })
    }
}

/** Bumped when a lyric file is imported, so the held answers are asked again. */
private var imported by mutableIntStateOf(0)

@Composable
private fun Screen() {
    val context = LocalContext.current
    // Shared with the floating mini player, which follows while this screen is away.
    val follow = remember { Follow.get(context) }
    val nowPlaying = follow.nowPlaying
    val clock = follow.clock

    val lyrics = follow.lyrics
    val lastfm = remember { LastFm.get(context) }
    val heard = remember { Heard.get(context) }
    LaunchedEffect(imported) { if (imported > 0) lyrics.forget() }
    val scope = rememberCoroutineScope()

    var allowed by remember { mutableStateOf(nowPlaying.allowed()) }
    var reading by remember { mutableStateOf<Reading?>(null) }
    // Read ONLY by what moves every frame (the lyric column, the scrub bar):
    // read here, in the screen's own body, it re-ran the whole screen sixty
    // times a second -- 8.6 ms a frame on a phone in power saving.
    val clockNow = remember { mutableDoubleStateOf(0.0) }
    var held by remember { mutableStateOf<Lyrics.Held?>(null) }
    var looking by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val set = remember { Settings(context) }
    // Power saving follows the charger, the charge and the phone's own saver,
    // and the setting itself.
    @Suppress("UNUSED_EXPRESSION") set.changed
    Power.check(context, set)
    DisposableEffect(context) {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) = Power.check(context, set)
        }
        val f = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_BATTERY_CHANGED)
            addAction(android.content.Intent.ACTION_POWER_CONNECTED)
            addAction(android.content.Intent.ACTION_POWER_DISCONNECTED)
            addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        context.registerReceiver(r, f)
        onDispose { runCatching { context.unregisterReceiver(r) } }
    }
    var mode by remember { mutableStateOf(set.renderer) }

    // Two rates, as on the desktop: the player is asked a few times a second,
    // and the clock -- which carries the song forward between those answers --
    // is read every frame.
    val seen = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val queue = remember { Queue(context) }
    // An upload playing here goes on its video's clock too (YtTime), as on the desktop.
    remember(queue) { YtTime.ownUri = { queue.playing?.uri }; 0 }
    DisposableEffect(queue) { onDispose { queue.release() } }
    // Mild Connect: the paired phones and computers, one player between them.
    val connect = remember { ConnectHost(context, queue, nowPlaying) }
    DisposableEffect(connect) { onDispose { connect.close() } }
    /** The song this screen follows, from what the players said -- shared with the mini player over other apps. */
    fun choose(asked: lyrics.clock.Reading?): lyrics.clock.Reading? {
        val here = Recognise.orAround(asked?.let { r ->
            // This app's own player is asked directly, not through its session.
            if (r.who == context.packageName) queue.live(r) else r })
        // A paired device that plays (Mild Connect) is followed while nothing plays here.
        return connect.reading(here) ?: here
    }
    // The mini player follows on its own while this screen is away: it chooses as this screen does,
    // or it showed the phone's own stopped song instead of the one the PC was playing.
    DisposableEffect(follow, connect) {
        follow.choose = { asked -> choose(asked)?.also { connect.pushLyrics(it.tid, lyrics, set.foldAdlibs) } }
        onDispose { follow.choose = null }
    }
    LaunchedEffect(allowed) {
        var lastAsk = 0L
        var lastFrame = 0L
        while (true) {
            val nowMs = System.currentTimeMillis()
            // Four times a second, and at once when a player says it changed: a play or a pause
            // waited for the next turn of the poll before the button and the words followed it.
            if (nowMs - lastAsk > 250 || Floating.takeMoved()) {
                lastAsk = nowMs
                allowed = nowPlaying.allowed()
                if (allowed) {
                    // Off the drawing thread: asking every player over binder took 15-28 ms, four times a
                    // second, and at 120 Hz each ask dropped two or three frames ("worst" ~50 ms).
                    val asked = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { nowPlaying.read() }
                    val got = choose(asked)
                    // Handed on only when something besides the clock moved: the
                    // position lives in `clock`, and a new reading four times a
                    // second recomposed the whole screen -- every click handler
                    // new, which an accessibility service (screen mirroring,
                    // the accessibility menu) answers by walking the whole tree.
                    if (!sameButClock(got, reading)) reading = got
                    // A song only heard around the phone is not scrobbled as played, nor one another
                    // device plays: it scrobbles its own, and the song went to Last.fm twice.
                    if (got?.who != "heard") lastfm.observe(got?.takeIf { it.source != "connect" })
                    heard.observe(got)
                    connect.observe(got, held)
                    if (got != null) {
                        clock.apply(got, wantVol = true, pinPause = false)
                        // One fetch per track. `fetchFor` returns what it
                        // already holds where the track has not changed, so
                        // this costs nothing four times a second.
                        connect.pushLyrics(got.tid, lyrics, set.foldAdlibs)
                        held = lyrics.forTrack(got)
                        // Asked whenever an answer is DUE: not settled, not
                        // already being asked, and not inside the back-off
                        // after a failure. A skip needs nothing special -- the
                        // old walk sees it is no longer wanted and stops.
                        // A station between songs (its own name, no artist) is not asked about.
                        if (got.tid?.startsWith("radio:") != true && lyrics.pushedFor(got.tid) == null && lyrics.due(got.tid)) {
                            scope.launch {
                                runCatching { lyrics.fetchFor(got, set.geniusToken, set.foldAdlibs) }
                                // The reading as it stands now -- the song heard around the phone
                                // included, not the player's paused one under it.
                                held = lyrics.forTrack(Recognise.orAround(nowPlaying.read()) ?: got)
                            }
                        }
                        // A quiet retry after a failed walk keeps showing
                        // what that walk said; flipping back to "searching"
                        // on every retry read as the screen flickering.
                        looking = held == null && (lyrics.busy(got.tid) || !lyrics.settled(got.tid))
                    }
                    follow.publish(got, held)
                }
            }
            // On displayed frames, not on a timer of its own: a 16 ms delay
            // drifts against the screen and lands its updates between frames.
            // But not on EVERY frame: at the screen's 120 a second the clock
            // redrew the words past the frame cap, and woke the app that often
            // with nothing playing. Playing, it keeps to the cap (slept up to a
            // frame before it); stopped, ten times a second is plenty.
            val gap = if (reading?.status == "Playing")
                (1e9 / Power.fps(set).coerceIn(15f, 240f)).toLong() - 2_000_000L else 100_000_000L
            val left = (lastFrame + gap - System.nanoTime()) / 1_000_000L - 6L
            if (left > 0) delay(left)
            lastFrame = androidx.compose.runtime.withFrameNanos { it }
            clockNow.doubleValue = clock.position()
        }
    }

    // Auto resync: after a gapless hand-off some players report the new
    // track's position from the old one's clock for a moment. Seeking to
    // where it already is, once, makes it say its real position.
    val newTid = reading?.tid
    LaunchedEffect(newTid) {
        if (newTid == null || !set.resync) return@LaunchedEffect
        delay(1200)
        if (reading?.tid == newTid && reading?.status == "Playing") {
            val at = clock.position()
            if (nowPlaying.seek(at)) clock.seek(at)
        }
    }

    var onboarded by remember { mutableStateOf(set.onboarded) }
    val kinds = remember { Kinds(context) }
    val likes = remember { Likes.get(context) }
    val nav = remember { Nav() }
    val np = remember { NpState() }
    var editing by remember { mutableStateOf(false) }

    // The music on this phone: asked for when the reader asks for it, never
    // before -- a lyrics app that wanted your files before showing you a word
    // would be asking for something it does not yet need.
    val audioPermission = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO
                          else android.Manifest.permission.READ_EXTERNAL_STORAGE
    fun mayRead() = context.checkSelfPermission(audioPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    var canRead by remember { mutableStateOf(mayRead()) }
    val askAudio = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> canRead = granted || mayRead() }
    // Back from the system's settings page: notification access may have changed.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) { allowed = nowPlaying.allowed(); canRead = mayRead() }
        }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
    LaunchedEffect(canRead) { queue.connect(); if (canRead) queue.rescan() }
    remember { Offline.watch(context); true }
    // Offline (home_offline): the station plays, and autoplay picks, only what is on the phone.
    var offlineWas by remember { mutableStateOf(set.offline) }
    LaunchedEffect(set.offline) {
        Offline.mode = set.offline
        // Going online is what the question is about.
        if (set.offline != offlineWas && set.offline != "on" && Sends.held && onboarded) Sends.ask()
        offlineWas = set.offline
    }
    // The launch check and what changed since last time, once anything may be asked.
    LaunchedEffect(Sends.held) { if (!Sends.held) runCatching { Updater.started(context, set) } }
    LaunchedEffect(set.autoplay) { queue.autoplay = set.autoplay }
    LaunchedEffect(Offline.now, set.playIn) {
        Offline.spotifyPlays = Offline.now && set.playIn != "Mild Lyrics" && nowPlaying.sessions().any { it.packageName == "com.spotify.music" }
    }
    // Asked over again once there is somebody to ask.
    LaunchedEffect(Offline.now, Offline.connected, set.offlineWords, Sends.held) { if (lyrics.asks()) lyrics.wake() }
    // Songs kept once heard, no more than is asked for.
    LaunchedEffect(set.keepHeard) {
        kotlinx.coroutines.delay(5_000)
        withContext(Dispatchers.IO) { queue.stationRef.heard.trim() }
    }
    // Downloads a closed app left unfinished.
    LaunchedEffect(Unit) {
        Downloads.init(context)
        Downloads.landed = { queue.rescan() }
        Downloads.over = { saved, failed ->
            scope.launch {
                android.widget.Toast.makeText(context.applicationContext,
                    (if (saved > 0) "Downloaded ${songsSaid(saved)}" else "Nothing was downloaded") +
                        (if (failed > 0) "; $failed didn't work, see On this phone" else ""), android.widget.Toast.LENGTH_LONG).show()
            }
        }
        kotlinx.coroutines.delay(4_000)
        if (!Net.metered) Downloads.resume()
    }
    // The player's notification is its lock-screen control; from Android 13
    // it needs asking for, once, the first time the library is opened.
    val askNotify = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(nav.tab) {
        if (nav.tab == Tab.LIBRARY && canRead && android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED)
            askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    // Before the setup returns: a yes in it starts the lookups, and they go by the switches in it.
    // The source list, as the settings have it: the reader's order, minus
    // anything they switched off. Without this the toggles and the order in
    // the settings screen moved nothing at all -- the walk always asked the
    // shipped list.
    lyrics.order = remember(set.srcOrder, set.sourcesGen) { applySyncs(set); sourcesFrom(set) }
    lyrics.blendOn = { key -> set.blendOn(key) }
    lyrics.localOn = { true }
    // NetEase's word sync grafted onto line-timed lines goes with its Syncs entry
    // (the desktop's apply_syncs): always under the simple list, which applies none.
    lyrics.graftOn = { "netease@w" !in syncsOff }
    lyrics.spotify = remember {
        SpotifyWeb(spDc = { set.spotifyDc }, webToken = { SpotifySession.token(context) })
    }
    lyrics.uncensorOn = { set.uncensor }
    lyrics.fileFirst = { set.fileFirst }
    lyrics.asks = { !Net.held && queue.stationRef.offline.let { off -> !off || (Net.up && set.offlineWords) } }

    if (!onboarded) {
        Onboarding(set, queue, kinds, allowed, canRead,
            onGrant = { context.show(nowPlaying.grantIntent()) },
            onLibrary = { if (mayRead()) canRead = true else askAudio.launch(audioPermission) },
            onSources = { onboarded = true; nav.tab = Tab.SETTINGS; nav.settingsPage = "sources" },
            onDone = { onboarded = true; nav.tab = Tab.HOME })
        return
    }
    if (Sends.asking) { SourcesAsk(set); return }
    ServerAsk()
    SoundAsk()

    val offsets = remember { Offsets(context) }
    DisposableEffect(offsets) { offsets.start(); onDispose { offsets.stop() } }
    // The radio's lyric bonus, which needs both halves: a MediaStore row on
    // one side and a song key on the other.
    queue.hasLyrics = { t -> songFromVideo(t.title, t.artist).let { (a, b) -> lyrics.timed(songKey(a, b)) } }
    remember { Catalogue.start(context.applicationContext); Homes.start(context.applicationContext); true }
    ArtistArt.songs = { name -> queue.tracks.filter { t -> t.artist.substringBefore(",").trim().equals(name, ignoreCase = true) }.map { it.title }.take(3) }
    Downloads.words = { t, a, al, long -> lyrics.forFile(t, a, al, long, set.geniusToken, set.foldAdlibs) }
    lyrics.fileOf = { r ->
        if (r.who == context.packageName || r.tid in lyrics.ahead) queue.fileOf(r.meta.title, r.meta.artist) else null
    }
    lyrics.wanted = { tid -> reading?.tid == null || reading?.tid == tid || tid in lyrics.ahead }
    // Fetch-ahead: the next few songs, of this phone's queue or of the paired device followed, are asked
    // about while one plays, so the words are there the moment each starts. Not tied to this screen being drawn.
    LaunchedEffect(Unit) {
        fun row(tid: String, title: String, artist: String, album: String, length: Double) =
            Reading(tid = tid, status = "Paused", pos = 0.0, at = 0.0, meta = Meta(title = title, artist = artist, album = album, length = length))
        Ahead(next = {
            val n = (if (Power.saving) minOf(set.fetchAhead, set.batteryAhead) else set.fetchAhead).coerceIn(0, 10)
            val other = connect.playing()
            when {
                !lyrics.asks() -> emptyList()
                // That device sends its own lyrics with a song, but only once it has them: needed here only while they are looked at.
                other != null -> if (follow.watched) other.queue.take(n).map { row(connect.tidOf(it), it.title, it.artist, it.album, it.length) } else emptyList()
                follow.visible || queue.isPlaying -> queue.upNext.ifEmpty { listOfNotNull(queue.following) }.take(n).map {
                    // Cleaned the way NowPlaying cleans this app's own session, so the key is the one the song will have.
                    val (t, a) = songFromVideo(it.title, it.artist)
                    row(songKey(t, a), t, a, it.album, it.length)
                }
                else -> emptyList()
            }
        }, due = lyrics::due, told = { lyrics.ahead = it }) { r ->
            lyrics.fetchFor(r, set.geniusToken, set.foldAdlibs)
            android.util.Log.i("MildAhead", "looked up ${lyrics.ahead.count { !lyrics.due(it) }} of ${lyrics.ahead.size} to come" + if (follow.visible) "" else ", app not in front")
        }.run()
    }
    lyrics.people = remember(set.peopleSkip, set.peoplePick) {
        PeopleRoster(set.peopleSkip, set.peoplePick)
    }
    // The clock's own knobs, which had no way to reach it before: how long
    // after an unpause the sound really starts, and whether that is measured
    // or taken as stated.
    clock.unpauseDelay = set.unpauseDelay.toDouble()
    clock.unpauseFixed = set.unpauseMode == "fixed"
    nowPlaying.anyPlayer = set.anyPlayer
    nowPlaying.songMax = set.songMax.toDouble()
    // Only when it has been asked for: with the setting off the radio has
    // nowhere to reach and stops at the edge of the phone, as it did before.
    val streamer = remember { CachedStreamer(YouTubeMusic()) }
    queue.streamer = if (set.radioStream) streamer else null
    queue.finder = streamer
    // What autoplay weighs its picks by, as the desktop's: every player's
    // plays, the hearts given here, the most-played artists, and Spotify's
    // own radio where the account is logged in.
    LaunchedEffect(Unit) {
        val st = queue.stationRef
        st.heardRecent = { heard.recent(Autoplay.REST_PLAYS).map { it.title to it.artist } }
        st.heardPast = { Autoplay.history(heard.all().map { Triple(it.title, it.artist, it.at / 1000.0) }) }
        st.liked = { likes.named().map { (t, a, _) -> Autoplay.songKey(t, a) }.toSet() }
        st.favourites = {
            val tops = heard.topArtists(20, 30)
            val most = (tops.maxOfOrNull { it.second } ?: 1).toDouble()
            tops.associate { (a, n) -> Autoplay.norm(a) to n / most }
        }
        st.leftOut = { if (set.dropSkips) heard.skipped(key = Autoplay::songKey) else emptySet() }
        st.plain = { t, a -> set.preferWbw && kinds.ofNames(t, a).let { it == "line" || it == "static" } }
        st.spotifyRadio = { t, a -> SpotifyLib.radio(context.applicationContext, t, a) }
    }

    if (editing) {
        // The song and lyric the editor was opened for, held for as long as it is open: what is
        // playing can change under it (another device, a session that drops out for a moment),
        // and following that started the editor over or closed it without saving.
        val (r, h) = remember { reading to held }
        if (r == null) { editing = false; return }
        EditorRoute(
            reading = r, held = h, lyrics = lyrics, queue = queue, nowPlaying = nowPlaying,
            clock = clock, offset = (set.offset + offsets.extra(songKey(r.meta.title, r.meta.artist), h)).toDouble(),
            set = set,
            onClose = { editing = false; held = null },
            live = { reading },
        )
        return
    }

    val widthPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.roundToPx()
    }
    val art = rememberCover(reading, widthPx, nowPlaying)
    val body = held?.body
    // Ad-libs in the file's own order (Early ad-libs above their line off,
    // or while reviewing with that asked for), then the lone ones made lines.
    val written = !set.adlibsReorder || (set.reviewAdlibsWritten && set.reviewMarks)
    val lone = set.loneAdlibs
    val (baseRows, drawFault) = remember(body, written, lone) {
        if (body == null) emptyList<Row>() to null
        else runCatching {
            var rows = timeline(body)
            if (written) rows = asWritten(rows)
            if (lone) rows = loneAdlibs(rows)
            rows to null
        }.getOrElse { emptyList<Row>() to (it.message ?: it.javaClass.simpleName) }
    }
    // A romanisation from Genius, where asked for and where the song needs one.
    val romaji = remember { GeniusRomaji(context) }
    var geniusMap by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    val gTid = held?.tid
    LaunchedEffect(gTid, baseRows, set.geniusAuto, set.geniusToken) {
        geniusMap = emptyMap()
        if (gTid == null || !set.geniusAuto || set.geniusToken.isEmpty() || !GeniusRomaji.wanted(baseRows)) return@LaunchedEffect
        geniusMap = romaji.known(gTid) ?: romaji.fetch(gTid, reading?.meta?.title ?: "", reading?.meta?.artist ?: "",
            GeniusRomaji.ours(baseRows), set.geniusToken)
    }
    val romanFixes = remember { RomanFixes(context) }
    var romanGen by remember { mutableIntStateOf(0) }
    val songKeyNow = songKey(reading?.meta?.title ?: "", reading?.meta?.artist ?: "")
    // On a station nothing says where in the song it is: the words are drawn
    // untimed (the desktop's radio_rough) -- unless Recognise placed it.
    val onAirNow = queue.onAir != null && reading?.who == context.packageName
    val placedNow = Recognise.placed?.songTid == reading?.tid
    val rows = remember(baseRows, geniusMap, romanGen, songKeyNow, onAirNow, placedNow) {
        val r = romanFixes.apply(songKeyNow, GeniusRomaji.apply(baseRows, geniusMap))
        if (onAirNow && !placedNow)
            r.map { it.copy(start = null, end = null, syls = emptyList(), sylsRoman = emptyList(), sung = null) }
        else r
    }
    // What to say when there are no words: which is most of the time a phone
    // spends, and used to be somebody else's song standing in.
    val got = held
    val saying = when {
        reading == null -> "Nothing playing"
        Sends.held && rows.isEmpty() -> Sends.HELD_SAYS
        looking || got == null -> "Looking for lyrics…"
        got.doc == null || rows.isEmpty() -> "No lyrics for this song"
        else -> ""
    }
    val why = when {
        reading == null ->
            "Start something in any player and the words follow it."
        Sends.held && rows.isEmpty() -> ""
        looking || got == null -> "Asking ${lyrics.order.size} sources."
        // A document came, but nothing in it could be drawn: saying "asked 0
        // sources" here (a kept answer has no walk to count) sent the hunt
        // the wrong way.
        got.doc != null && rows.isEmpty() ->
            "${got.from.ifEmpty { "The source" }} sent lyrics, but they could not be read." +
                (drawFault?.let { " ($it)" } ?: "")
        got.doc == null || rows.isEmpty() -> got.faults.entries.sortedBy { it.key != "spicy" }.firstOrNull()
            ?.let { "${it.key}: ${it.value}" }
            ?: got.tried.size.let { n -> if (n == 1) "${got.tried[0].source.label} has nothing for this one." +
                    got.tried[0].why.let { if (it.isEmpty()) "" else " ($it)" }
                else "Asked $n sources. None of them has this song yet." }
        else -> ""
    }
    // For finding out why Spicy misses: what the Spotify search behind this
    // song asked and got back, ids and all. Kept apart from [why], in small
    // print, because it is for a report rather than for reading.
    val whyMore = run {
        val tid = reading?.tid
        if (why.isEmpty() || tid == null || looking || got == null || !(got.doc == null || rows.isEmpty())) ""
        else {
            val found = lyrics.spotifySearch(tid)
            when {
                found.isNotEmpty() -> "Spotify search:\n$found"
                spicyAsks(tid) -> "Spotify id (from the player): $tid"
                else -> "Spotify search: none made"
            }
        }
    }

    var moreOpen by remember { mutableStateOf(false) }
    var tune by remember { mutableStateOf<String?>(null) }
    var reviewOpen by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    var gesturesOpen by remember { mutableStateOf(false) }
    val saveTtml = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/ttml+xml")
    ) { uri ->
        val h = held?.unmoved ?: held
        val b = h?.body
        if (uri == null || b == null) return@rememberLauncherForActivityResult
        fun say(what: String) = android.widget.Toast.makeText(context, what, android.widget.Toast.LENGTH_SHORT).show()
        fun write(doc: kotlinx.serialization.json.JsonObject) = runCatching {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(renderTtml(doc, true).toByteArray()) }
        }.onSuccess { say("Saved") }.onFailure { say("Could not save: ${it.message}") }
        // Spicy Lyrics' terms let its syncs be shown, never downloaded: the
        // file gets Apple Music's sync in its place, as the desktop's Save.
        if (!spicyMade(b)) { write(b); return@rememberLauncherForActivityResult }
        val m = reading?.meta
        say("Getting Apple Music's sync instead…")
        scope.launch {
            val apple = withContext(Dispatchers.IO) {
                lyrics.appleInstead(h, m?.title.orEmpty(), m?.artist.orEmpty(), m?.album.orEmpty(), m?.length ?: 0.0)
            }
            if (apple != null) write(apple)
            else {
                say("Not saved: Apple Music has no sync")
                runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
            }
        }
    }
    val marks = remember(held?.body, set.reviewMarks) {
        if (!set.reviewMarks) emptyList() else runCatching { Review.of(held?.body) }.getOrDefault(emptyList<Mark>())
    }
    var lineOpen by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    val importFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val got = lyrics.local.import(context, uri, uri.lastPathSegment, reading?.meta?.let { it.title to it.artist }?.takeIf { it.first.isNotBlank() })
            android.widget.Toast.makeText(context,
                got.fold({ "Filed the lyrics for $it" }, { "Could not take that file: ${it.message}" }),
                android.widget.Toast.LENGTH_LONG).show()
            if (got.isSuccess) { lyrics.forget(); held = null }
        }
    }

    // The offset, exactly where the desktop puts it: the words are drawn at
    // `position() - track_offset()`, and a tap on a line seeks to that line's
    // own time plus the offset back again.
    @Suppress("UNUSED_EXPRESSION") offsets.version
    val key = remember(reading?.meta?.title, reading?.meta?.artist) { songKey(reading?.meta?.title ?: "", reading?.meta?.artist ?: "") }
    @Suppress("UNUSED_EXPRESSION") pcVersion.intValue
    val extra = offsets.extra(key, held)
    // The output delay (the desktop's out_delay), only where the sound is
    // another app's coming out of this phone: our own player counts it already.
    OutDelay.mode = set.outDelay
    val outDelay = if (reading?.outHere == true) OutDelay.delay().toFloat() else 0f
    val total = set.offset + extra + outDelay
    SideEffect { Debug.report = { diagnostics(held, reading, nowPlaying, set, offsets, context) } }

    // The visualiser's ears (the desktop's steer_live_audio): only while it is
    // on, the battery allows it and the lyrics are on screen.
    // Listen along: shared with the PC's, through the same room on the Worker.
    val listen = remember { ListenAlong.get(context) }
    listen.queue = queue
    listen.playIn = { set.playIn }
    listen.guests = { set.guests }
    @Suppress("UNUSED_EXPRESSION") listen.version
    val vizFeed = remember { VizFeed(context) }
    var vizSwell by remember { mutableFloatStateOf(0f) }
    SideEffect { Debug.viz = { if (set.viz <= 0f && !set.artHalo) "off" else vizFeed.why.ifEmpty { vizFeed.beat.said() } } }
    val vizWall = set.viz > 0f && Power.kept(set.batteryViz) && np.open && np.mode == NpMode.LYRICS
    val vizCover = set.artHalo && Power.kept(set.batteryViz) && np.open && reading != null
    val vizWant = vizWall || vizCover
    val vizReading by rememberUpdatedState(reading)
    val vizOwn by rememberUpdatedState(queue.playing?.uri)
    LaunchedEffect(seen, vizWant) {
        if (!vizWant) { vizFeed.stop(); vizSwell = 0f; return@LaunchedEffect }
        seen.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            try {
                while (true) {
                    val r = vizReading
                    val own = r?.source == "local"
                    vizFeed.steer(true, r?.tid.orEmpty(), if (own) vizOwn else null,
                                  remote = r != null && !own && !r.outHere,
                                  pos = { if (vizReading?.status == "Playing") clock.position() else null })
                    delay(250)
                }
            } finally { vizFeed.stop() }
        }
    }
    LaunchedEffect(set.strip) {
        if (set.strip && !Floating.allowed(context)) {
            Pills.say("Allow Mild Lyrics to appear on top", 5.0)
            runCatching { context.startActivity(Floating.grantIntent(context)) }
        }
    }
    // Another app's song is heard off the output mix, which Android files under the microphone.
    var vizAsked by remember { mutableStateOf(false) }
    val askVizMic = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Pills.say("The visualiser needs the microphone")
    }
    LaunchedEffect(vizWant, reading?.outHere) {
        if (vizWant && reading?.outHere == true && !vizAsked &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            vizAsked = true
            askVizMic.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    val shownAt: () -> Double = { clockNow.doubleValue - total }
    // Awake while the words are on screen, and fullscreen when asked: a
    // phone on a stand that dims after thirty seconds is a lyric sheet that
    // goes dark mid-verse.
    val activity = context as? android.app.Activity
    val awake = set.keepAwake && rows.isNotEmpty() && np.open && np.mode == NpMode.LYRICS
    DisposableEffect(awake) {
        val w = activity?.window
        if (awake) w?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    var full by remember { mutableStateOf(false) }
    val fullNow = full && np.open && np.mode == NpMode.LYRICS
    DisposableEffect(fullNow) {
        val w = activity?.window
        val bars = w?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        if (fullNow) {
            bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else bars?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    // Light status-bar icons over the always-dark Now Playing, the theme's own elsewhere.
    val themeLight = LocalInkLight.current
    LaunchedEffect(np.open, themeLight) {
        activity?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightStatusBars = themeLight && !np.open
        }
    }
    // On screen at once: the loop above looks at the clock ten times a second while the song is paused.
    val seekPlayer: (Double) -> Unit = { to -> if (nowPlaying.seek(to)) { clock.seek(to); clockNow.doubleValue = clock.position() } }
    // Where a tapped line took the song from, and whether it played: a second tap makes it a play or pause there.
    val tappedFrom = remember { arrayOfNulls<Pair<Double, Boolean>>(1) }
    Pills.on = set.statusPills
    DisposableEffect(Unit) {
        PlayerNews.listener = { Pills.say(it) }
        onDispose { PlayerNews.listener = null }
    }
    // A lyric game (lyric_game.py): the mode picker, and the game being played.
    // Recognise by sound (recognise.py): by hand from the menu, and by itself
    // on a station between titles when the setting is on.
    val scopeR = rememberCoroutineScope()
    fun hear(hand: Boolean) {
        val r = reading
        // Nothing playing here (or only a song heard before): it is the music
        // around the phone that is asked about, and followed once named.
        val outside = r == null || r.who == "heard" || r.status != "Playing"
        val forKey = if (outside) "around" else
            queue.onAir?.let { "radio:" + it.uuid }?.takeIf { r!!.who == context.packageName } ?: (r!!.tid ?: "")
        if (hand) Pills.say("Listening\u2026", Recognise.HAND_FOR + 2)
        scopeR.launch {
            val (got, why) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Recognise.recognise(hand, forKey) }
            if (got == null) { if (hand) Pills.say(why); return@launch }
            val same = Recognise.around?.songTid == got.songTid
            if (hand || !same) Pills.say("Recognised: ${got.title} \u00b7 ${got.artist}", 4.0)
            if (outside) {
                Recognise.around = got
                if (hand) np.show(NpMode.LYRICS)
                return@launch
            }
            Recognise.placed = got
            // Another player's song with no usable name: looked up as what it is.
            if (!forKey.startsWith("radio:")) r?.tid?.let { lyrics.searchAs(it, got.title, got.artist); held = null }
        }
    }
    val askMic = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) hear(true) else { Recognise.continuous = false; Pills.say("Recognising needs the microphone") }
    }
    fun micOk() = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    LaunchedEffect(Unit) { Recognise.prepare(context) }
    fun listenNow() {
        if (Sends.held) { Recognise.continuous = false; Pills.say(Sends.HELD_SAYS, 4.0); return }
        Sends.withSound { if (micOk()) hear(true) else askMic.launch(android.Manifest.permission.RECORD_AUDIO) }
    }
    LaunchedEffect(Recognise.wanted) {
        if (Recognise.wanted == 0) return@LaunchedEffect
        // Taken at once: left standing, the press was heard again whenever this screen came back.
        Recognise.wanted = 0
        listenNow()
    }
    // Keep listening: the song heard is followed to its end (its last line,
    // where it has words), then the next one is listened for -- a few seconds
    // apart until one is named, as a song may not have started yet.
    val heardEnd = rememberUpdatedState(
        if (reading?.who == "heard") rows.lastOrNull { it.end != null }?.end else null)
    LaunchedEffect(Recognise.continuous) {
        // Misses in a row: each one waits longer before listening again
        // (10 s, 20 s, 40 s, then two minutes), so a quiet room or a song
        // Shazam does not know does not use up its limit.
        var misses = 0
        while (Recognise.continuous) {
            if (!Sends.sound || !micOk()) { kotlinx.coroutines.delay(1000); continue }
            val a = Recognise.around
            val wait = if (a == null) 0.0 else heardEnd.value?.let { (it - a.at() + 2.0).coerceIn(0.0, 60.0) } ?: 45.0
            if (wait > 0) { kotlinx.coroutines.delay((wait * 1000).toLong()); continue }
            val r = reading
            if (r != null && r.who != "heard" && r.status == "Playing") { Recognise.continuous = false; break }
            // Shazam said "too many": nothing is asked until it is resting no more.
            Recognise.restingFor().takeIf { it > 0 }?.let { kotlinx.coroutines.delay((it * 1000).toLong() + 1000); continue }
            val was = Recognise.around?.songTid
            val (got, _) = withContext(Dispatchers.IO) { Recognise.recognise(false, "around", gap = 8.0) }
            if (!Recognise.continuous) break
            if (got != null) {
                misses = 0
                if (got.songTid != was) Pills.say("Now: ${got.title} \u00b7 ${got.artist}", 4.0)
                Recognise.around = got
                // The same song again (heard before its end): looked at again later.
                if (got.songTid == was) kotlinx.coroutines.delay(30_000)
            } else {
                misses++
                kotlinx.coroutines.delay(when (misses) { 1 -> 10_000L; 2 -> 20_000L; 3 -> 40_000L; else -> 120_000L })
            }
        }
    }
    LaunchedEffect(set.recognise, Sends.sound, queue.onAir?.uuid, reading?.tid) {
        // A station playing something it gives no song for: listened to, now and then.
        while (set.recognise && Sends.sound && !Sends.held && queue.onAir != null && reading?.tid?.startsWith("radio:") == true && micOk()) {
            hear(false)
            kotlinx.coroutines.delay((Recognise.ASK_GAP * 1000).toLong() + 11_000L)
        }
    }
    var castOpen by remember { mutableStateOf(false) }
    var devicesOpen by remember { mutableStateOf(false) }
    var sleepOpen by remember { mutableStateOf(false) }
    var speedOpen by remember { mutableStateOf(false) }
    var keyOpen by remember { mutableStateOf(false) }
    queue.onSleepOther = { if (reading?.status == "Playing" && reading?.who != context.packageName) nowPlaying.toggle() }
    var gamePick by remember { mutableStateOf(false) }
    var game by remember { mutableStateOf<LyricGame?>(null) }
    val best = remember { Games.Best(java.io.File(context.filesDir, "games.json")) }
    LaunchedEffect(reading?.tid) { game = null }
    // Line loop and A-B repeat (line_loop.py), on the lyric clock.
    val loop = remember { LineLoop() }
    LaunchedEffect(reading?.tid) { if (loop.span != null || loop.markA != null) loop.stop() }
    LaunchedEffect(loop.span) {
        while (loop.span != null) {
            kotlinx.coroutines.delay(40)
            loop.step(shownAt())?.let { seekPlayer(it + total) }
        }
    }
    // The desktop's single keys, for a keyboard or a TV remote.
    val keys = remember { androidx.compose.ui.focus.FocusRequester() }
    // On a TV the controls have the focus themselves: held here, the arrows would not leave it.
    val tv = isTv()
    LaunchedEffect(tv) { if (!tv) runCatching { keys.requestFocus() } }
    fun lineAround(step: Int): Double? {
        val starts = rows.filter { !it.background }.mapNotNull { it.start }.distinct().sorted()
        val here = shownAt()
        return if (step > 0) starts.firstOrNull { it > here + 0.05 }
               else starts.lastOrNull { it < here - 1.0 } ?: starts.firstOrNull()
    }
    val who = reading?.who.orEmpty()
    val own = who == context.packageName
    // Another app's shuffle and repeat, through its own session.
    val other = remember { OtherControls(context) }
    DisposableEffect(other) { onDispose { other.release() } }
    LaunchedEffect(who) { other.follow(if (who.isEmpty() || own) null else nowPlaying.followedToken()) }
    // The queue's own song, and never a radio station's: only the app's player says what it plays.
    val sound = rememberSound(queue, queue.playing, own && np.open)
    val now = NowInfo(
        has = reading != null,
        title = reading?.meta?.title ?: "Nothing playing",
        artist = reading?.meta?.artist ?: "",
        album = reading?.meta?.album ?: "",
        length = reading?.meta?.length ?: 0.0,
        // Every frame only where the words are; behind the tabs the mini
        // player's line moves four times a second, and the tabs sit still.
        clock = { clockNow.doubleValue.coerceAtLeast(0.0) },
        playing = reading?.status == "Playing",
        cover = art.bitmap,
        palette = art.palette,
        quality = if (set.showQuality) sound.said("  ") else "",
        waveOf = if (own && set.seekWave) queue.playing?.uri.orEmpty() else "",
        from = when {
            reading == null -> "Nothing playing"
            own -> "Playing here"
            who.startsWith("Mild Lyrics on ") -> "Playing on " + who.removePrefix("Mild Lyrics on ")
            else -> "Following " + remember(who) { nowPlaying.labelOf(who) } + if (nowPlaying.pinned.isNotEmpty()) " (pinned)" else ""
        },
        own = own,
        liked = reading != null && likes.has(reading!!.meta.title, reading!!.meta.artist),
        shuffle = if (own) queue.shuffling else other.shuffle,
        repeat = if (own) queue.repeat else other.repeat,
        canShuffle = own || other.canShuffle,
        canRepeat = own || other.canRepeat,
    )
    /** The mini player over other apps, this app sent to the back; the page that allows it first, where not yet allowed. */
    fun openMini() {
        if (!Floating.allowed(context)) {
            Pills.say("Allow it on top, then open it again", 5.0)
            runCatching { context.startActivity(Floating.grantIntent(context)) }
        } else {
            Floating.open(context)
            (context as? android.app.Activity)?.moveTaskToBack(true)
        }
    }
    val act = NowActions(
        toggle = { nowPlaying.toggle() },
        // Listening along, the sharer picks the songs (`ListenAlong.holds`).
        next = { if (!listen.holds("skip")) nowPlaying.next() },
        previous = { if (!listen.holds("skip")) nowPlaying.previous() },
        seek = seekPlayer,
        canSeek = { nowPlaying.canSeek() },
        like = { reading?.let { likes.toggle(it.meta.title, it.meta.artist, it.meta.album) } },
        more = { moreOpen = true },
        quick = { tune = "timing" },
        style = { tune = "look" },
        full = { full = it },
        shuffle = { if (own) queue.toggleShuffle() else other.toggleShuffle() },
        repeat = { if (own) queue.cycleRepeat() else other.cycleRepeat() },
        devices = { devicesOpen = true },
        mini = { openMini() },
    )
    val forgetAnswers = { lyrics.forget(); held = null }
    nav.playSpotify = { list, i ->
        scope.launch {
            // Read here, on the main thread: the controller answers nowhere else.
            val active = queue.active
            val said = kotlinx.coroutines.withContext(Dispatchers.IO) { SpotifyLib.play(context, nowPlaying, queue, set.playIn, list, i, active) }
            if (said != null) android.widget.Toast.makeText(context, said, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    // After the focused field, not before it: the search box must get its
    // letters, and only what nothing else wanted is a shortcut.
    Box(Modifier.fillMaxSize().then(if (tv) Modifier else Modifier.focusRequester(keys).focusable()).onKeyEvent { ev ->
        if (ev.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onKeyEvent false
        val k = ev.key
        val K = androidx.compose.ui.input.key.Key
        when {
            k == K.Spacebar || k == K.MediaPlayPause -> nowPlaying.toggle()
            k == K.N || k == K.MediaNext -> nowPlaying.next()
            k == K.P || k == K.MediaPrevious -> nowPlaying.previous()
            k == K.DirectionDown && np.open && !tv -> lineAround(1)?.let { seekPlayer(it + total) }
            k == K.DirectionUp && np.open && !tv -> lineAround(-1)?.let { seekPlayer(it + total) }
            k == K.DirectionRight && np.open && !tv -> seekPlayer(clockNow.doubleValue + 5)
            k == K.DirectionLeft && np.open && !tv -> seekPlayer((clockNow.doubleValue - 5).coerceAtLeast(0.0))
            k == K.LeftBracket -> offsets.setSong(key, ((offsets.songNow(key, held) - if (ev.isShiftPressed) 0.01f else 0.05f) * 100).let { Math.round(it) / 100f }, held)
            k == K.RightBracket -> offsets.setSong(key, ((offsets.songNow(key, held) + if (ev.isShiftPressed) 0.01f else 0.05f) * 100).let { Math.round(it) / 100f }, held)
            k == K.Zero -> offsets.setSong(key, 0f, held)
            // Only where there is something to act on: with nothing playing,
            // S offered to save a file called "null - null.ttml".
            k == K.C && rows.isNotEmpty() -> copy(context, "lyrics", rows.filter { !it.background }.joinToString("\n") { it.text })
            k == K.R && reading != null -> { reading?.tid?.let { lyrics.reload(it) }; held = null }
            k == K.S && held?.body != null -> saveTtml.pick(context, "${reading?.meta?.artist} - ${reading?.meta?.title}.ttml".replace('/', '_'))
            k == K.I && reading != null -> infoOpen = true
            k == K.L -> if (np.open && np.mode == NpMode.LYRICS) np.open = false else np.show(NpMode.LYRICS)
            k == K.F -> { np.show(NpMode.LYRICS); full = !full }
            k == K.Slash -> searching = true
            else -> return@onKeyEvent false
        }
        true
    }) {
        val drawAs = if (set.reviewMarks && set.reviewRenderer != "keep") set.reviewRenderer else null
        val calmNow = calm(set)
        val creditFaces = rememberCreditFaces(held?.body, set.creditFaces)
        val creditBlock = remember(held?.body, held?.from, set.creditFaces, Faces.gone) { creditRows(held?.body, held?.from ?: "", set.creditFaces, Faces.gone) }
        val motion = rememberMotionCover(set.motionArt && !Sends.held && !calmNow && Power.kept(set.batteryMotionArt), reading?.meta?.artist ?: "", reading?.meta?.album ?: "",
                                         reading?.meta?.title ?: "")
        var onWords by remember { mutableStateOf(false) }
        Shell(
            nav = nav, np = np, set = set, queue = queue, kinds = kinds, likes = likes, offsets = offsets,
            now = now, act = act, full = full, canRead = canRead, canFollow = allowed,
            onAllowLibrary = { if (mayRead()) canRead = true else askAudio.launch(audioPermission) },
            onAllowFollow = { context.show(nowPlaying.grantIntent()) },
            background = {
                // Its own frame clock: only the background re-runs with it.
                val moving = if (Power.kept(set.batteryMotion)) set.bgMotion else 0f
                val still = calmNow || moving <= 0f || set.bg == "solid" || set.bg == "kawarp" || (set.bg == "mesh" && set.meshStyle == "veil")
                val nowSec by produceState(System.nanoTime() / 1e9, still) {
                    // Fifteen a second, the desktop's `scene_period`: the wall
                    // drifts a few pixels a second, and redrawing the whole
                    // screen's gradients at 120 a second cost the battery more
                    // than the words did.
                    if (!still) while (true) {
                        androidx.compose.runtime.withFrameNanos { value = it / 1e9 }
                        delay(60)
                    }
                }
                Box(Modifier.fillMaxSize().graphicsLayer {
                    // The wall swells on the beat (`beat_energy`, Beat response).
                    val g = 1f + 0.035f * if (vizWall) vizSwell else 0f
                    scaleX = g; scaleY = g
                }) {
                Background(
                    mode = set.bg, cover = art.bitmap, wall = art.wall,
                    dim = set.bgDim, motion = if (calmNow) 0f else moving, now = nowSec,
                    mesh = MeshLook(set.meshStyle, set.meshTint, set.meshSpread,
                                                  art.palette.take(set.meshColors.coerceAtLeast(1))),
                    fade = if (calmNow) 0f else set.bgFade,
                    trueBlack = set.trueBlack,
                    kawarp = KawarpLook(set.kawarpBlur, set.kawarpWarp, set.kawarpSaturation, set.kawarpScale),
                )
                }
                if (vizWall) VizLayer(vizFeed.beat, { clock.position() }, reading?.status == "Playing", set, art.palette,
                                      motion = if (calmNow) 0f else moving, song = reading?.tid.orEmpty(), onSwell = { vizSwell = if (calmNow) 0f else it })
                if (set.vignette) Vignette(set.trueBlack)
            },
            lyrics = { m ->
                Box(m) {
                Column(Modifier.fillMaxSize()) {
                    if (saying.isNotEmpty()) EmptyLyrics(saying, why, whyMore,
                        offline = reading != null && (Sends.held || !looking && got != null),
                        onSources = { full = false; np.open = false; nav.tab = Tab.SETTINGS; nav.settingsPage = "sources" },
                        onSearch = { searching = true },
                        onRetry = { reading?.tid?.let { lyrics.reload(it) }; held = null },
                        onImport = { importFile.pick(context, arrayOf("*/*")) },
                        onWrite = { editing = true })
                    else Box(Modifier.fillMaxSize()) {
                    LyricColumn(game?.let { g -> remember(rows, g) { g.masked(rows) } } ?: rows, shownAt(), set, art.palette,
                        modifier = Modifier.fillMaxSize(),
                        credits = creditBlock.rows, creditLinks = creditBlock.links, trackId = held?.tid ?: "",
                        // The clock only moves where the player took the command: a
                        // session that ignores a seek would leave the words somewhere the
                        // song is not.
                        onSeek = { at ->
                            tappedFrom[0] = clock.position() to (reading?.status == "Playing")
                            seekPlayer(at + total)
                        },
                        onToggle = { nowPlaying.toggle() },
                        // Said outright: a player still loading after the jump does not count as playing, and a
                        // toggle would have it play.
                        onToggleBack = { tappedFrom[0]?.let { (from, on) -> seekPlayer(from); nowPlaying.setPlaying(!on) } },
                        onLongPress = { _, text -> if (text.isNotBlank()) lineOpen = text },
                        creditFaces = creditFaces, renderer = drawAs, plate = onWords)
                    game?.let { g ->
                        GameCard(g, shownAt, reading?.status == "Playing", reading?.tid.orEmpty(),
                                 canWait = true, pause = { nowPlaying.toggle() },
                                 onEnd = { said ->
                                     val t = reading?.meta?.title.orEmpty(); val a = reading?.meta?.artist.orEmpty()
                                     val record = best.put(t, a, g.mode, g.score)
                                     Pills.say(if (record) "New best: ${g.score} points" else said, 4.0)
                                     game = null
                                 }, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter).imePadding())
                    }
                    }
                }
                if (game == null) UpNextPill(set, reading?.tid.orEmpty(), reading?.meta?.length ?: 0.0, reading?.status == "Playing",
                                             { clock.position() }) { nextSong(queue, connect, own) }
                }
            },
            // The desktop's debug overlay, top left of the words -- over them, not under their fade.
            hud = { m -> if (set.debug != "off") DebugHud(set.debug, held, reading, set, total, outDelay, rows.size, m) },
            motion = motion,
            coverViz = if (!vizCover) null else { m ->
                CoverViz(vizFeed.beat, { clock.position() }, reading?.status == "Playing", set, art.palette,
                         motion = if (calmNow) 0f else if (Power.kept(set.batteryMotion)) set.bgMotion else 0f,
                         song = reading?.tid.orEmpty(), modifier = m)
            },
            reviewCount = if (set.reviewMarks) marks.size else -1,
            onReview = { reviewOpen = true },
            page = run {
                val title = reading?.meta?.title.orEmpty()
                val artist = reading?.meta?.artist.orEmpty()
                val album = reading?.meta?.album.orEmpty()
                // The Credits card: Apple Music's, else MusicBrainz's, asked
                // once per song and kept; the lyric file's writers meanwhile.
                var asked by remember { mutableStateOf<SongCredits?>(null) }
                val length = reading?.meta?.length ?: 0.0
                LaunchedEffect(title, artist, set.homeCredits) {
                    asked = null
                    if (!set.homeCredits || title.isBlank()) return@LaunchedEffect
                    kotlinx.coroutines.delay(400)          // a skip through songs asks nothing
                    asked = withContext(Dispatchers.IO) { runCatching { lyrics.creditsFor(title, artist, length) }.getOrNull() }
                }
                // Asked unconditionally: a `remember` skipped on some passes and
                // not others shifted every one after it, and the "More by" list
                // below was rebuilt four times a second.
                val fromDoc = remember(held?.body) { held?.body?.let { creditsFromDoc(docPayload(it)) } }
                val song = if (!set.homeCredits) null else asked ?: fromDoc
                @Suppress("UNUSED_EXPRESSION") heard.version
                // Each with where its cover is: a song on this phone has its
                // file's; one heard elsewhere has the web cover it was heard
                // with, or none -- looked up below.
                val moreWith = remember(title, artist, heard.version, queue.tracks.size) {
                    val local = queue.tracks.filter { artist.isNotBlank() && it.artist.equals(artist, ignoreCase = true) &&
                                                      !it.title.equals(title, ignoreCase = true) }
                        .take(5).map { SpTrack("", it.title, it.artist, it.album, "", it.length) to (it.uri to queue.artOf(it).orEmpty()) }
                    val elsewhere = heard.byArtist(artist).filter { r -> !r.title.equals(title, ignoreCase = true) &&
                        local.none { it.first.title.equals(r.title, ignoreCase = true) } }.map { it.asSp() to (it.art to it.art) }
                    (local + elsewhere).take(6)
                }
                val more = remember(moreWith) { moreWith.map { it.first } }
                val moreArt by produceState(moreWith.map { it.second }, moreWith) {
                    val start = moreWith.map { it.second }
                    value = start
                    if (start.none { it.second.isEmpty() }) return@produceState
                    value = withContext(Dispatchers.IO) {
                        moreWith.map { (t, art) -> if (art.second.isNotEmpty()) art
                                                   else (Catalogue.cover(t.title, t.artist).orEmpty()).let { it to it } }
                    }
                }
                SongPage(
                    lines = rows, shift = total.toDouble(),
                    source = held?.from.orEmpty(),
                    kind = when (held?.quality) { "syllable" -> "word-by-word"; "line" -> "line timing"; else -> "" },
                    credits = remember(held?.body) { creditRows(held?.body, "") },
                    song = song,
                    onPerson = { c -> full = false; np.open = false; nav.open(LibPage.Person(c.name, c.mbid)) },
                    onArtist = { full = false; np.open = false; openArtist(nav, queue, artist) },
                    onAlbum = { full = false; np.open = false; openAlbum(nav, queue, album.ifBlank { title }, artist) },
                    plays = remember(title, artist, heard.version) { heard.playsOf(title, artist) },
                    more = more, moreArt = moreArt,
                    playMore = { list, i -> nav.playSpotify(list, i) },
                    copy = { copy(context, "lyrics", rows.filter { !it.background }.joinToString("\n") { it.text }) },
                )
            },
            onSourcesChanged = forgetAnswers,
            onSetup = { set.onboarded = false; onboarded = false },
            onWords = { onWords = it },
        )
    }

    // The home-screen widget follows the sung line while the app is running.
    // Watched from a flow, four times a second, so the screen is not re-run to do it.
    val widgetRows by rememberUpdatedState(rows)
    val widgetAt by rememberUpdatedState(shownAt)
    val widgetSong by rememberUpdatedState(reading)
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow {
            val at = widgetAt()
            val r = widgetSong
            val line = widgetRows.getOrNull(focusIndex(widgetRows, at, 0.0))?.text.orEmpty()
            line to r?.meta
        }.distinctUntilChanged().collect { (line, meta) ->
            // Off the drawing thread: the widget's ids, intent and update are each a call into the
            // system, made at every line change (with no widget placed, too).
            val song = if (meta == null) "Mild Lyrics" else "${meta.artist} · ${meta.title}"
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { LineWidget.push(context, line.ifEmpty { meta?.title ?: "Nothing playing" }, song) }
            }
        }
    }

    tune?.let { half ->
        val panel = @Composable { LyricsPanel(set, offsets, key, half, onGestures = { tune = null; gesturesOpen = true }, held = held) { tune = null } }
        if (np.open) DarkOverCover(panel) else panel()
    }
    if (reviewOpen) ReviewSheet(marks, onJump = { at -> seekPlayer(at + total) }) { reviewOpen = false }
    val makerP = creditsOf(held?.body).firstOrNull()
    val maker = makerP?.name.orEmpty()
    val preferred = makerP != null && hasPerson(set.peoplePick, makerP)
    val refused = makerP != null && hasPerson(set.peopleSkip, makerP)
    // The desktop's judge_sync: a second press takes the name off again.
    val onPrefer = {
        if (makerP != null) set.peoplePick = if (preferred) dropPerson(set.peoplePick, makerP) else addPerson(set.peoplePick, maker)
        lyrics.forget(); held = null
    }
    val onRefuse = {
        if (makerP != null) set.peopleSkip = if (refused) dropPerson(set.peopleSkip, makerP) else addPerson(set.peopleSkip, maker)
        lyrics.forget(); held = null
    }
    if (sleepOpen) SleepDialog(queue) { sleepOpen = false }
    if (castOpen) CastPicker { castOpen = false }
    // A link shared from another player: Search opens it.
    LaunchedEffect(Pasted.shared) {
        if (Pasted.shared != null) { full = false; np.open = false; nav.tab = Tab.SEARCH }
    }
    ListenAlong.offered?.let { link ->
        // A link never joins by itself: the invite is asked about first.
        MildDialog("Listen along?", "Listen along", onConfirm = {
            ListenAlong.offered = null
            listen.join(link)
        }, onDismiss = { ListenAlong.offered = null },
            note = "The person who shared this picks the songs; they play here, in step with theirs.")
    }
    ConnectHost.offered?.let { link ->
        if (connect.holds(link)) { ConnectHost.offered = null; if (!connect.on) connect.start() }
        else MildDialog("Pair with Mild Connect?", "Pair", onConfirm = {
            ConnectHost.offered = null
            val ok = connect.useCode(link)
            android.widget.Toast.makeText(context, if (ok) "Paired. Looking for your devices…" else "That link has no Mild Connect code",
                android.widget.Toast.LENGTH_LONG).show()
        }, onDismiss = { ConnectHost.offered = null },
            note = if (connect.paired) "This phone and the devices it is paired with now join the one that showed this code."
                   else "The device that showed this code and this phone will share one player: either can play, and the other shows it and steers it.")
    }
    if (devicesOpen) DevicePicker(connect, onSettings = {
        full = false; np.open = false; nav.tab = Tab.SETTINGS; nav.settingsPage = "Mild Connect"
    }) { devicesOpen = false }
    if (speedOpen) SpeedDialog(queue) { speedOpen = false }
    if (keyOpen) KeyDialog(queue) { keyOpen = false }
    if (gamePick) {
        val t = reading?.meta?.title.orEmpty(); val a = reading?.meta?.artist.orEmpty()
        MildDialog("Lyric game", "Close", cancel = "", onConfirm = { gamePick = false }, onDismiss = { gamePick = false },
                   note = "Gaps: type the blanked words as they are sung; the song waits at a missed one. Type along: every word, in time.") {
            Column {
                for (mode in Games.MODES) {
                    val top = best.get(t, a, mode)
                    MenuItem(if (mode == "Type along") Icons.pencil else Icons.flag, mode, if (top > 0) "Best: $top" else null, null) {
                        gamePick = false
                        val g = LyricGame(rows, mode)
                        if (g.over) Pills.say("No line here to play") else game = g
                    }
                }
            }
        }
    }
    lineOpen?.let { line ->
        val row = rows.firstOrNull { it.text == line }
        LineSheet(line, LineActions(
            onShare = share@{
                // Its terms: shown, never handed out as a picture (the desktop's `spicy_kept`).
                if (spicyMade(held?.body)) { Pills.say("Spicy Lyrics syncs can't be shared"); return@share }
                val bmp = ShareLine.image(line, reading?.meta?.title ?: "", reading?.meta?.artist ?: "",
                                          art.bitmap, art.palette.map { it.toArgbInt() })
                ShareLine.send(context, bmp, line, reading?.meta?.title ?: "", reading?.meta?.artist ?: "")
            },
            onCopyTimed = { copy(context, "lyric", "[${stamp(row?.start ?: 0.0)}] $line") },
            onRoman = { r -> romanFixes.set(songKeyNow, line, r); romanGen++ },
            maker = maker, preferred = preferred, refused = refused,
            onPrefer = onPrefer, onRefuse = onRefuse,
            roman = row?.textRoman.orEmpty(),
            onSeek = { row?.start?.let { seekPlayer(it + total) } },
            onLoop = row?.start?.let { s ->
                {
                    val idx = rows.indexOf(row)
                    val next = rows.drop(idx + 1).firstOrNull { !it.background && it.start != null }?.start
                    loop.loopLine(s, lastMoment(row) ?: s + 2.0, next)
                    Pills.say("Looping this line")
                    if (shownAt() < s - 0.3 || shownAt() > (lastMoment(row) ?: s)) seekPlayer(loop.span!!.first + total)
                }
            },
        ), onClose = { lineOpen = null })
    }
    if (infoOpen) SongInfo(reading?.meta?.title ?: "", reading?.meta?.artist ?: "",
                           reading?.meta?.album ?: "", held, sound.said(" \u00b7 ", full = true), onClose = { infoOpen = false },
                           card = {
                               kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                   lyrics.cardFor(reading?.meta?.title ?: "", reading?.meta?.artist ?: "",
                                                  reading?.meta?.album ?: "", reading?.meta?.length ?: 0.0)
                               }
                           })
    if (searching && reading != null) ManualSearch(
        lyrics.aliasOf(reading!!.tid ?: "")?.first ?: reading!!.meta.title,
        lyrics.aliasOf(reading!!.tid ?: "")?.second ?: reading!!.meta.artist,
        lyrics.handOf(reading!!.tid ?: "")?.let { "https://open.spotify.com/track/$it" } ?: "",
        onSearch = { t, a, sp -> reading?.tid?.let { lyrics.searchAs(it, t, a, sp) }; held = null },
        onClose = { searching = false })

    // Everything that is not the song, one tap away and nowhere near the
    // words: who is followed, what each source said, and the way to edit,
    // search by hand or copy a report.
    if (moreOpen) {
        val meta = reading?.meta
        val tried = held?.tried.orEmpty().joinToString("  ") {
            "${it.source.id}:${it.quality}" + (if (it.why.isNotEmpty() && !it.why.startsWith("blend:")) "(${it.why.take(40)})" else "")
        }
        val who = reading?.who.orEmpty()
        NowMenuSheet(NowMenu(
            title = meta?.title.orEmpty(), artist = meta?.artist.orEmpty(), album = meta?.album.orEmpty(), cover = art.bitmap,
            liked = meta != null && likes.has(meta.title, meta.artist), onLike = act.like,
            onArtist = { full = false; np.open = false; openArtist(nav, queue, meta?.artist.orEmpty()) },
            onAlbum = { full = false; np.open = false; openAlbum(nav, queue, meta?.album.orEmpty(), meta?.artist.orEmpty()) },
            onSongPage = { full = false; np.showSong() },
            onQueue = { np.show(NpMode.QUEUE) },
            onPlaylist = {
                if (meta != null) PlaylistMenu.adding = listOf((if (own) queue.playing?.let { it.ref(queue.artOf(it)) } else null)
                    .let { it ?: SongRef(meta.title, meta.artist, meta.album, meta.art.ifEmpty { null }, meta.length) }.listSong(queue))
            },
            onShareSong = {
                val text = listOfNotNull(meta?.title, meta?.artist).filter { it.isNotBlank() }.joinToString(" \u2014 ")
                context.startActivity(android.content.Intent.createChooser(
                    android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, text), null))
            },
            status = when {
                looking -> "Looking for the lyrics\u2026"
                held == null -> "Not asked for yet"
                held?.doc == null -> "No source has this song"
                else -> "From ${held?.from} \u00b7 " + when (held?.quality) {
                    "syllable" -> "word by word"; "line" -> "line by line"; "plain" -> "not timed"; else -> held?.quality.orEmpty() }
            },
            detail = tried, timedBy = maker,
            hasWords = rows.isNotEmpty(), hasDoc = held?.doc != null,
            onEdit = { if (reading != null) editing = true },
            onSearch = { searching = true },
            onReload = { reading?.tid?.let { lyrics.reload(it) }; held = null },
            onCopyAll = { copy(context, "lyrics", rows.filter { !it.background }.joinToString("\n") { it.text }) },
            onSave = { saveTtml.pick(context, "${meta?.artist} - ${meta?.title}.ttml".replace('/', '_')) },
            onImport = { importFile.pick(context, arrayOf("*/*")) },
            reviewCount = if (set.reviewMarks) marks.size else 0, onReview = { reviewOpen = true },
            maker = maker, preferred = preferred, refused = refused, onPrefer = onPrefer, onRefuse = onRefuse,
            mode = set.renderer, onLook = { tune = "look" },
            onTiming = { tune = "timing" }, onGestures = { gesturesOpen = true },
            fileWords = reading?.tid?.takeIf { !set.fileFirst && lyrics.fileHasWords(it) }?.let { tid ->
                val chosen = lyrics.fileChosen(tid)
                MenuEntry(Icons.music, if (chosen) "Use the sources' lyrics" else "Use the file's own lyrics", null) {
                    lyrics.chooseFile(tid, !chosen); held = null
                }
            },
            extras = buildList {
                add(MenuEntry(Icons.devices, "Devices", if (connect.paired) connect.session.said() else "Mild Connect: play on your computer") { devicesOpen = true })
                add(MenuEntry(Icons.clock, "Sleep timer", sleepSaid(queue)) { sleepOpen = true })
                add(MenuEntry(Icons.devices, "Listen along", listen.badge() ?: "Share what you play, or follow someone's") {
                    full = false; np.open = false; nav.tab = Tab.SETTINGS; nav.settingsPage = "Listen along"
                })
                add(MenuEntry(Icons.mini, "Mini player", "The words over other apps") { openMini() })
                if (reading?.who == context.packageName || reading == null)
                    add(MenuEntry(Icons.speaker, "Play on a speaker or TV", LanSpeakers.now?.let { "On ${it.name}" } ?: "Cast, DLNA, Sonos") { castOpen = true })
                add(MenuEntry(Icons.search, "What's this song?", "Listen with the microphone and ask Shazam") {
                    listenNow()
                })
                if (reading?.who == context.packageName) {
                    add(MenuEntry(Icons.sliders, "Speed", "%.2f\u00d7".format(queue.rate)) { speedOpen = true })
                    add(MenuEntry(Icons.sliders, "Song key", keySaid(queue.songKey)) { keyOpen = true })
                }
                add(MenuEntry(Icons.sliders, "Sound", fxSaid(Fx.get(context))) {
                    full = false; np.open = false; nav.tab = Tab.SETTINGS; nav.settingsPage = "Sound"
                })
                if (rows.any { it.start != null }) add(MenuEntry(Icons.pencil, if (game != null) "End the game" else "Lyric game",
                    if (game != null) null else "Type the words as they are sung") {
                    if (game != null) game = null else gamePick = true
                })
                if (rows.any { it.start != null }) add(MenuEntry(Icons.refresh,
                    when { loop.span != null -> "Loop off"; loop.markA != null -> "Set B, loop A\u2013B"; else -> "Loop A\u2013B" },
                    if (loop.span == null && loop.markA == null) "Tap at A, then at B" else null) {
                    Pills.say(loop.markAB(shownAt()))
                })
            },
            following = if (who.isEmpty()) "Following nothing" else "Following " + nowPlaying.labelOf(who),
            players = { nowPlaying.players().map { Triple(it.pkg, nowPlaying.labelOf(it.pkg) + " \u2014 " + it.title, it.playing) } },
            current = who, pinned = nowPlaying.pinned.isNotEmpty(), onPin = { nowPlaying.pinned = it },
            onReport = { copy(context, "Mild Lyrics report", diagnostics(held, reading, nowPlaying, set, offsets, context)) },
            onSettings = { np.open = false; nav.tab = Tab.SETTINGS },
        ), onClose = { moreOpen = false })
    }
    if (gesturesOpen) GesturesSheet { gesturesOpen = false }
}

/**
 * The sources to ask, in the reader's order, minus the ones switched off.
 *
 * Names the settings carry that this build has no provider for -- `spicy`,
 * `lyricsplus`, `local` -- are skipped rather than complained about: the
 * string is the desktop's and is written by the same settings file.
 */
fun sourcesFrom(set: Settings): List<lyrics.sources.Source> {
    val byId = lyrics.sources.Source.entries.associateBy { it.id }
    // The order the settings show: Spicy first and Kuwo after QQ where a
    // saved order predates them.
    val asked = sourceOrder(set)
    val out = mutableListOf<lyrics.sources.Source>()
    for (id in asked) {
        val src = byId[id] ?: continue
        if (!set.sourceOn(id) || src in out) continue
        out.add(src)
    }
    // Anything the order forgot to mention still gets asked, last, unless it
    // was switched off: a list missing a name should not silently lose it.
    for (src in lyrics.sources.DEFAULT_ORDER)
        if (src !in out && set.sourceOn(src.id)) out.add(src)
    return out
}



/**
 * The credit block's rows, and the stretches of each that are links as
 * (text, page) -- the desktop's `credit_rows` and its `credit_links`.
 */
data class CreditBlock(val rows: List<String> = emptyList(),
                       val links: List<List<Pair<String, String>>> = emptyList())

/**
 * The block that sits under the last line: who wrote the song, where this copy
 * came from, and who timed it -- in that order, as `credit_rows` has it.
 */
private fun creditRows(body: kotlinx.serialization.json.JsonObject?,
                       from: String, faces: Boolean = false, gone: Set<String> = emptySet()): CreditBlock {
    if (body == null) return CreditBlock()
    val out = mutableListOf<String>()
    val links = mutableListOf<List<Pair<String, String>>>()
    fun row(text: String, hot: List<Pair<String, String>> = emptyList()) { out.add(text); links.add(hot) }
    val doc = lyrics.document.payload(body)
    fun mark(k: String) = (doc[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
    val gap = if (faces) lyrics.render.FACE_GAP else ""
    val writers = lyrics.sources.writersOf(body)
    if (writers.isNotEmpty()) row(writers.joinToString(", "))
    // Unison asks to be named in full rather than by label, its line pointing
    // at the song's page there; the desktop honours that in `credit_rows`
    // and so does this. The submitter goes on Unison's own row.
    val unison = UNISON_CREDIT to mark("_unison_song").ifEmpty { lyrics.sources.UNISON_SITE }
    var uni = mark("_source") == "unison" || from == "Unison"
    if (uni) {
        val by = credited(doc).first.firstOrNull()
        if (by != null && by.url.isNotEmpty())
            row(UNISON_CREDIT + UNISON_BY + by.name + (if (by.avatar.isNotEmpty() && by.avatar !in gone) gap else ""),
                listOf(unison, by.name to by.url))
        else { uni = false; row(UNISON_CREDIT, listOf(unison)) }
    } else if (from.isNotEmpty()) {
        row(from, if (from == "amll-ttml-db") listOf(from to AMLL_DB) else emptyList())
        if (mark("_via").startsWith("Unison")) row(UNISON_CREDIT, listOf(unison))
    }
    madeBy(if (uni) kotlinx.serialization.json.JsonObject(doc - "_maker") else doc, gap, gone)?.let { (text, hot) -> row(text, hot) }
    return CreditBlock(out, links)
}

/** Unison asks for this line, and it is theirs to ask for. */
private const val UNISON_CREDIT = "Lyrics from Unison"
private const val UNISON_BY = " \u2022 submitted by "
private const val AMLL_DB = "https://github.com/amll-dev/amll-ttml-db"

/**
 * Who timed this copy of the song, as one line, and the names on it that
 * have a page.
 *
 * Ported from `made_by_linked`. A sync can name a maker, an uploader, or both,
 * and where only the uploader is known they are credited AS the maker -- with
 * nobody else named they are who made it, and "uploaded by" credits them for
 * less than they did.
 */
/**
 * Which sync this is, as the desktop's `sync_origin` names it: where it came
 * from and who made it -- "Spicy Lyrics · community | Made by gc". The PC's
 * track offsets are kept under it.
 */
internal fun syncOrigin(held: Lyrics.Held): String {
    val by = madeBy(lyrics.document.payload(held.body))?.first.orEmpty()
    return listOf(held.from, by).filter { it.isNotEmpty() }.joinToString(" | ")
}

internal fun madeBy(doc: kotlinx.serialization.json.JsonObject, gap: String = "", gone: Set<String> = emptySet()): Pair<String, List<Pair<String, String>>>? {
    val (makers, uploaders) = credited(doc)
    // Room for a face after every name that has one, as `made_by_linked` keeps it.
    fun names(ps: List<Credited>) = ps.joinToString(", ") { it.name + (if (it.avatar.isNotEmpty() && it.avatar !in gone) gap else "") }
    val bits = mutableListOf<String>()
    if (makers.isNotEmpty()) bits.add("Made by " + names(makers))
    if (uploaders.isNotEmpty())
        bits.add((if (makers.isEmpty()) "Made by " else "Uploaded by ") + names(uploaders))
    var links = (makers + uploaders).filter { it.url.isNotEmpty() }.map { it.name to it.url }
    val words = (doc["_words_by"] as? kotlinx.serialization.json.JsonPrimitive)
        ?.content?.trim().orEmpty()
    if (words.isNotEmpty()) {
        bits.add(words)
        // The Genius names in it go to their pages.
        links = links + (doc["_words_links"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { one ->
            val two = (one as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            two?.takeIf { it.size == 2 && it[0].isNotEmpty() && it[1].startsWith("https://genius.com/") }?.let { it[0] to it[1] }
        }
    }
    return bits.takeIf { it.isNotEmpty() }?.let { it.joinToString(" \u00b7 ") to links }
}

private fun clock(sec: Double): String {
    val s = sec.coerceAtLeast(0.0)
    return "%d:%05.2f".format((s / 60).toInt(), s % 60)
}


private fun UiColor.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/**
 * The words' place when there are none, as the design has it: what is
 * happening, why, and what the reader can do about it.
 */
@Composable
private fun EmptyLyrics(saying: String, why: String, more: String, offline: Boolean, onSources: () -> Unit,
                        onSearch: () -> Unit, onRetry: () -> Unit, onImport: () -> Unit, onWrite: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())
        .padding(start = 16.dp, end = 16.dp, top = if (sideways()) 20.dp else 72.dp)) {
        Text(saying, color = Mild.INK, fontSize = 28.sp, fontWeight = FontWeight.Black, lineHeight = 32.sp)
        if (why.isNotEmpty()) Text(why, color = Mild.INK.copy(alpha = 0.75f), fontSize = 15.sp, fontWeight = FontWeight.Medium,
             lineHeight = 21.sp, modifier = Modifier.padding(top = 10.dp, bottom = 18.dp))
        if (!offline) return@Column
        if (Sends.held) Box(Modifier.padding(top = 18.dp)) { DarkButton("Choose…", { Sends.ask() }) }
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DarkButton("Choose sources", onSources)
            DarkButton("Search by hand", onSearch)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!Sends.held) DarkButton("Try again", onRetry, quiet = true)
            DarkButton("Import a file", onImport, quiet = true)
            DarkButton("Write them", onWrite, quiet = true)
        }
        // Selectable: it can carry Spotify ids worth copying out.
        if (more.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer {
            Text(more, color = Mild.INK.copy(alpha = 0.35f), fontSize = 12.sp, modifier = Modifier.padding(top = 24.dp))
        }
    }
}

@Composable
private fun DarkButton(label: String, go: () -> Unit, quiet: Boolean = false) {
    Box(Modifier.heightIn(min = 40.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(9.dp))
        .background(Mild.INK.copy(alpha = if (quiet) 0.05f else 0.10f)).clickable(onClick = go).padding(horizontal = 16.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center) {
        Text(label, color = Mild.INK, fontSize = if (quiet) 14.sp else 16.sp, fontWeight = FontWeight.Bold)
    }
}

private fun stamp(sec: Double): String {
    val s = sec.coerceAtLeast(0.0)
    return "%02d:%05.2f".format((s / 60).toInt(), s % 60)
}

/**
 * The lyrics screen, dark whatever the theme: the words and every control
 * drawn over them sit on the cover's own colours, dimmed, and a light chip
 * there would be the one thing on screen not belonging to the song.
 */
@Composable
private fun DarkOverCover(content: @Composable () -> Unit) {
    // Light status-bar icons over the dark screen, and the theme's own back
    // on the way out.
    val window = (LocalContext.current as? android.app.Activity)?.window
    val themeLight = lyrics.viewer.LocalInkLight.current
    DisposableEffect(window, themeLight) {
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        bars?.isAppearanceLightStatusBars = false
        onDispose { bars?.isAppearanceLightStatusBars = themeLight }
    }
    androidx.compose.runtime.CompositionLocalProvider(lyrics.viewer.LocalInkLight provides false) {
        MaterialTheme(colorScheme = darkColorScheme(), typography = MaterialTheme.typography) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides UiColor.White,
                // The theme brings its own indication; a remote keeps its ring.
                LocalIndication provides if (isTv()) TvRing else LocalIndication.current) { content() }
        }
    }
}


/** Whether two readings differ only in where the song has got to. */
internal fun sameButClock(a: Reading?, b: Reading?): Boolean =
    if (a == null || b == null) a === b
    else a.copy(pos = 0.0, at = 0.0, volume = null) == b.copy(pos = 0.0, at = 0.0, volume = null)

/** The song after this one, from whichever queue plays: the device paired with this phone, or this app's own. */
private fun nextSong(queue: Queue, connect: ConnectHost, own: Boolean): NextSong? {
    connect.playing()?.let { p -> return p.queue.firstOrNull()?.let { NextSong(it.title, it.artist, it.album, "", it.art) } }
    if (!own || queue.sleepEnd) return null
    return queue.following?.let { NextSong(it.title, it.artist, it.album, it.uri, queue.artOf(it).orEmpty()) }
}
