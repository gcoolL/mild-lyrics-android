package lyrics.app

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import lyrics.viewer.Settings
import lyrics.viewer.Knob
import lyrics.viewer.knobsOf
import lyrics.viewer.applies
import java.io.File
import java.util.Locale

/** The sources this build can ask, by the names the design gives them. */
val SOURCE_NAMES = linkedMapOf(
    "spicy" to "Spicy Lyrics", "apple" to "Apple Music", "amll" to "AMLL TTML DB", "unison" to "Unison",
    "netease" to "NetEase Cloud Music", "kugou" to "Kugou", "qq" to "QQ Music", "kuwo" to "Kuwo",
    "lrcred" to "lrc.red model syncs", "lrclib" to "LRCLIB",
    "genius" to "Genius")

/** The reader's order, every known source in it exactly once. */
fun sourceOrder(set: Settings): List<String> {
    // `lrcmodel` is the desktop's name for lrc.red's model syncs: an order
    // restored from it keeps them where it put them, not after Kuwo.
    var named = set.srcOrder.split(",").map { it.trim().let { n -> if (n == "lrcmodel") "lrcred" else n } }
        .filter { it in SOURCE_NAMES }.distinct()
    // An order saved before Kuwo and lrc.red's model syncs were sources: they
    // go after QQ, where the desktop ranks them, rather than at the very end.
    for ((id, after) in listOf("kuwo" to "qq", "lrcred" to "kuwo"))
        if (id !in named && after in named) named = named.toMutableList().apply { add(indexOf(after) + 1, id) }
    return (if ("spicy" !in named) listOf("spicy") + named else named) + SOURCE_NAMES.keys.filter { it !in named && it != "spicy" }
}

/** The Syncs order, the reader's or else the sources' own (the desktop's `sync_entries`): every entry once. */
fun syncList(set: Settings): List<String> {
    val all = lyrics.sources.syncEntries(sourceOrder(set))
    val custom = set.syncOrder.split(",").map { it.trim().replace("lrcmodel@", "lrcred@") }.filter { it in all }.distinct()
    return if (custom.isEmpty()) all else custom + all.filter { it !in custom }
}

/** The Syncs switched off (the desktop's `sync_off`), every entry a real one. */
fun syncOffSet(set: Settings): Set<String> {
    val all = lyrics.sources.syncEntries(sourceOrder(set)).toSet()
    return set.syncOff.split(",").map { it.trim().replace("lrcmodel@", "lrcred@") }.filter { it in all }.toSet()
}

/** Simple or extended: as picked, else extended for whoever already shaped the Syncs. */
fun sourceListOf(set: Settings): String = set.sourceList.takeIf { it == "simple" || it == "extended" }
    ?: if (syncOffSet(set).isNotEmpty() || set.syncOrder.isNotBlank() && syncList(set) != lyrics.sources.syncEntries(sourceOrder(set)))
        "extended" else "simple"

/**
 * Tell the chain which syncs are refused and their order (`apply_syncs`); the
 * simple list keeps the Syncs as they are but does not apply them. Entries that
 * start switched off are, once: the first time this phone meets them.
 */
fun applySyncs(set: Settings) {
    val all = lyrics.sources.syncEntries(sourceOrder(set))
    val known = set.syncKnown.split(",").map { it.trim() }.toSet()
    val fresh = lyrics.sources.SYNC_START_OFF.filter { it in all && it !in known }
    if (set.sourceList.isEmpty()) set.sourceList = sourceListOf(set)
    if (fresh.isNotEmpty()) set.syncOff = (syncOffSet(set) + fresh).sorted().joinToString(",")
    if (all.any { it !in known }) set.syncKnown = (known.filter { it.isNotEmpty() } + all).distinct().joinToString(",")
    val simple = sourceListOf(set) == "simple"
    lyrics.sources.setSyncs(if (simple) emptySet() else syncOffSet(set),
                            if (simple || set.syncOrder.isBlank()) emptyList() else syncList(set))
}

/**
 * Settings: every setting the app has, in sections, on one page. The design's
 * short list comes first; everything below it is the rest of the knobs, laid
 * out the same way rather than kept behind a button.
 */
@UnstableApi
@Composable
fun SettingsTab(set: Settings, nav: Nav, queue: Queue, offsets: Offsets, kinds: Kinds,
                onStyle: () -> Unit, onSourcesChanged: () -> Unit, onSetup: () -> Unit, bottom: Dp) {
    val ctx = LocalContext.current
    // Settings' own setters do not announce themselves, so every row here
    // bumps this and every row re-reads its value from it.
    var gen by remember { mutableIntStateOf(0) }
    val changed: () -> Unit = { gen++ }
    @Suppress("UNUSED_EXPRESSION") gen
    @Suppress("UNUSED_EXPRESSION") set.sourcesGen
    @Suppress("UNUSED_EXPRESSION") set.changed
    // Come back from the login page to a fresh "logged in".
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) gen++ }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
    val export = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(backup(set).toByteArray()) } }
            .onSuccess { Toast.makeText(ctx, "Settings saved", Toast.LENGTH_SHORT).show() }
    }
    var restartAsk by remember { mutableStateOf<Int?>(null) }
    val exportAll = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { WholeBackup.write(ctx, set, it) } }
            .onSuccess { Toast.makeText(ctx, "Everything saved", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(ctx, "Could not save: ${it.message}", Toast.LENGTH_LONG).show() }
    }
    val restoreAll = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val n = runCatching { ctx.contentResolver.openInputStream(uri)!!.use { WholeBackup.read(ctx, set, it) } }
        n.onSuccess { restartAsk = it }
            .onFailure { Toast.makeText(ctx, "Could not read that: ${it.message}", Toast.LENGTH_LONG).show() }
        gen++; onSourcesChanged()
    }
    // The listening, likes and playlists are held in memory while the app
    // runs: a restart is what puts the restored ones on screen.
    restartAsk?.let { parts ->
        MildDialog("Restored $parts part${if (parts == 1) "" else "s"}", "Restart now", onConfirm = {
            restartAsk = null
            val again = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
                ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (again != null) ctx.startActivity(again)
            Runtime.getRuntime().exit(0)
        }, onDismiss = { restartAsk = null },
            note = "Mild Lyrics starts again so the restored listening, likes and playlists are the ones it uses. What was here before is kept as a copy.")
    }
    val restoreFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val n = runCatching { restore(set, ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }) }
        Toast.makeText(ctx, n.fold({ "Restored $it setting(s)" }, { "Could not read that: ${it.message}" }), Toast.LENGTH_LONG).show()
        gen++; onSourcesChanged()
    }

    // Which sections are open, kept across a trip to another tab. A section
    // asked for from elsewhere (onboarding's "Choose…") opens itself.
    var opened by rememberSaveable { mutableStateOf("Lyrics") }
    var sourcesOpen by rememberSaveable { mutableStateOf(false) }
    nav.settingsPage?.let { want ->
        LaunchedEffect(want) {
            if (want == "sources") { opened = "Lyrics"; sourcesOpen = true } else opened = want
            nav.settingsPage = null
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim().lowercase()
    val tvBox = remember { tvDevice(ctx) }

    @Composable
    fun Section(title: String, summary: String, words: List<String>, body: @Composable ColumnScope.() -> Unit) {
        val titleHit = q.isNotEmpty() && title.lowercase().contains(q)
        if (q.isNotEmpty() && !titleHit && words.none { it.lowercase().contains(q) }) return
        val open = q.isNotEmpty() || opened.split('\n').contains(title)
        val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, label = "chev")
        Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mild.t(0.04f))
            .border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(enabled = q.isEmpty()) {
                    val all = opened.split('\n').filter { it.isNotEmpty() }
                    opened = (if (title in all) all - title else all + title).joinToString("\n")
                }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = Mild.t, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                    if (summary.isNotEmpty() && !open) Text(summary, color = Mild.t(0.55f), fontSize = 13.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                if (q.isEmpty()) Glyph(Icons.chevronDown, 18.dp, Mild.t(0.55f), Modifier.graphicsLayer { rotationZ = turn })
            }
            androidx.compose.animation.AnimatedVisibility(open,
                enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(180)) +
                        androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)),
                exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(160)) +
                       androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))) {
                Column {
                    PanelRule()
                    CompositionLocalProvider(LocalFind provides if (titleHit) "" else q) { body() }
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = bottom), horizontalAlignment = Alignment.CenterHorizontally) {
        PageTitle("Settings", Modifier.align(Alignment.Start))
        // On a TV no wider than is read at once.
        Column((if (isTv()) Modifier.widthIn(max = 780.dp) else Modifier).padding(horizontal = 16.dp)) {
            Field(query, { query = it }, placeholder = "Search settings",
                  end = if (query.isNotEmpty()) { { RoundIcon(Icons.close, "Clear search", size = 30.dp, glyph = 15.dp) { query = "" } } } else null)

            val order = sourceOrder(set)
            val on = order.filter { set.sourceOn(it) }
            Section("Lyrics", "Sources, lyric style, romanising, text size",
                    listOf("Sources", "Lyric style", "Romanise non-Latin lyrics", "Text size", "Song credits") + SOURCE_NAMES.values + STYLES.map { it.second }) {
                Nav("Sources", "${on.size} of ${order.size} on · ${on.firstOrNull()?.let { SOURCE_NAMES[it] } ?: "none"} asked first",
                    open = sourcesOpen || (LocalFind.current.isNotEmpty() && SOURCE_NAMES.values.any { it.lowercase().contains(LocalFind.current) }),
                    words = SOURCE_NAMES.values.toList()) { sourcesOpen = !sourcesOpen }
                if (sourcesOpen || (LocalFind.current.isNotEmpty() && SOURCE_NAMES.values.any { it.lowercase().contains(LocalFind.current) }))
                    SourcesList(set, onSourcesChanged)
                PanelRule()
                if (shown("Lyric style", "", STYLES.map { it.second })) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Heads("Lyric style", "How the words move", null)
                        Chips(STYLES.map { it.first to it.second }, set.renderer) { set.renderer = it; changed() }
                    }
                    PanelRule()
                }
                Line("Romanise non-Latin lyrics", rule = true) {
                    Seg(listOf("off" to "Off", "under" to "Under", "instead" to "Instead"), set.roman, padX = 8.dp, fontSize = 13.5.sp) {
                        set.roman = it; changed()
                    }
                }
                Line("Text size", rule = true) {
                    Seg(listOf("S" to "S", "M" to "M", "L" to "L"), sizeStep(set.fontScale), minWidth = 32.dp, padX = 8.dp, fontSize = 14.5.sp) {
                        set.fontScale = SIZE_SCALE.getValue(it); changed()
                    }
                }
                Line("Song credits on the song page") {
                    MildSwitch(set.homeCredits, "Song credits") { set.homeCredits = it; changed() }
                }
            }

            Section("Look", "Theme, cover colours", listOf("Theme", "Cover colours", "Wallpaper colours", "Dark", "Light") + if (tvBox) emptyList() else listOf("TV mode", "Android TV", "remote")) {
                Line("Theme", rule = true, words = listOf("Dark", "Light")) {
                    Seg(listOf("dark" to "Dark", "light" to "Light", "system" to "System"), set.theme, fontSize = 14.5.sp) { set.theme = it; changed() }
                }
                Line("Cover colours", rule = true) {
                    MildSwitch(set.bg != "solid", "Cover colours") { set.coverColours(it); changed() }
                }
                Line("Wallpaper colours for menus", rule = !tvBox) {
                    MildSwitch(set.dynamicColor, "Wallpaper colours") { set.dynamicColor = it; changed() }
                }
                // A TV is in it without being asked.
                if (!tvBox) Line("TV mode", words = listOf("Android TV", "remote")) {
                    MildSwitch(set.tvMode, "TV mode") { set.tvMode = it; changed() }
                }
            }

            Section("Playback", "Players, autoplay, music folder, offset",
                    listOf("Play songs in", "Any media player", "Autoplay", "Music folder", "Tidy local music", "Keep screen on", "Output offset", "delay")) {
                Line("Follow any media player", rule = true) {
                    MildSwitch(set.anyPlayer, "Any media player") { set.anyPlayer = it; changed() }
                }
                if (shown("Play songs in", "Spotify Mild Lyrics Auto")) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Heads("Play songs in", "", null)
                        Seg(listOf("Auto" to "Auto", "Spotify" to "Spotify", "Mild Lyrics" to "Mild Lyrics"), set.playIn,
                            Modifier.padding(top = 10.dp).fillMaxWidth(), fill = true, fontSize = 14.sp) { set.playIn = it; changed() }
                    }
                    PanelRule()
                }
                Line("Autoplay similar songs", rule = true) {
                    MildSwitch(set.autoplay, "Autoplay") { set.autoplay = it; queue.autoplay = it; changed() }
                }
                var folder by remember { mutableStateOf(queue.folder) }
                val choose = rememberFolderPicker { folder = it; queue.folder = it; kinds.forget() }
                Line("Music folder", folderName(folder), rule = true) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (folder.isNotBlank()) SmallButton("All") { folder = ""; queue.folder = ""; kinds.forget() }
                        SmallButton("Choose", onClick = choose)
                    }
                }
                Nav("Tidy local music") { nav.open(LibPage.Tidy) }
                PanelRule()
                Line("Keep screen on with lyrics", rule = true) {
                    MildSwitch(set.keepAwake, "Keep screen on") { set.keepAwake = it; changed() }
                }
                @Suppress("UNUSED_EXPRESSION") offsets.version
                val dev = offsets.device()
                Line("Output offset", "${offsets.route.name} · kept per output") {
                    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Mild.t(0.08f)).padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RoundIcon(Icons.minus, "Earlier", size = 28.dp, glyph = 14.dp) { offsets.setDevice(step(dev, -0.01f)) }
                        Text((if (dev >= 0) "+" else "−") + "${Math.round(Math.abs(dev) * 1000)} ms", color = Mild.t,
                             fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                             modifier = Modifier.widthIn(min = 62.dp).padding(horizontal = 2.dp),
                             textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        RoundIcon(Icons.plus, "Later", size = 28.dp, glyph = 14.dp) { offsets.setDevice(step(dev, 0.01f)) }
                    }
                }
            }

            val fx = rememberFx()
            Section("Sound", fxSaid(fx), SOUND_WORDS) { SoundPanel() }

            ConnectHost.current?.let { cn ->
                @Suppress("UNUSED_EXPRESSION") cn.version
                Section("Mild Connect", if (cn.paired) cn.session.said().replaceFirstChar { it.uppercase() } else "Play on your computer, steer it from here",
                        listOf("Mild Connect", "Devices", "Pair", "Scan", "QR code", "Computer", "Play on", "Disconnect", "Forget the key")) {
                    ConnectRows(cn)
                }
            }

            run {
                val la = remember { ListenAlong.get(ctx) }
                @Suppress("UNUSED_EXPRESSION") la.version
                Section("Listen along", la.said(), listOf("Listen along", "Share what I play", "Invite", "Paste invite", "Stop", "Listeners can add songs")) {
                    Line("Share what I play", if (la.role == "host") la.said() else "", rule = true) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallButton(if (la.role == "host") "Copy invite" else "Start", primary = la.role != "host") {
                                Sends.withServer {
                                    val inv = la.share()
                                    if (inv.isNotEmpty()) {
                                        copy(ctx, "Listen along invite", inv)
                                        Toast.makeText(ctx, "Invite copied. Anyone with it can listen", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                            if (la.role == "host") SmallButton("Share") {
                                val text = la.invite() + "\n" + la.pageUrl()
                                ctx.startActivity(android.content.Intent.createChooser(
                                    android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(android.content.Intent.EXTRA_TEXT, text), "Listen along")
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        }
                    }
                    Line("Listen along", if (la.role == "hear") la.said() else "", rule = true) {
                        SmallButton("Paste invite") {
                            val clip = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                ?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            la.join(clip)
                        }
                    }
                    if (la.role.isNotEmpty()) Line("Stop", rule = true) { SmallButton("Stop") { la.stop() } }
                    val f = LocalFind.current
                    lyrics.viewer.guestsKnob(set).takeIf { f.isEmpty() || it.label.lowercase().contains(f) }?.let { KnobRow(set, it) { changed(); la.resend() } }
                }
            }

            Section("Accounts", "Spotify, Last.fm", listOf("Spotify", "Last.fm", "Scrobble", "Spotify plays too", "Other apps in the background", "Most played spelling", "Log in")) {
                Accounts(set, changed, onSourcesChanged)
            }

            Section("Presets", set.preset.ifEmpty { "Whole looks in one tap" }, listOf("Presets", "Save this look") + lyrics.viewer.Presets.all(set).keys) {
                Column(Modifier.padding(12.dp)) { Presets(set, changed) }
            }

            // The rest of the knobs, each heading its own section.
            for ((title, rows) in knobSections(set)) {
                val updates = title == "Updates"
                Section(title, rows.take(3).joinToString(", ") { it.label }.let { if (rows.size > 3) "$it…" else it },
                        rows.flatMap { listOf(it.label, it.note) } + (if (updates) listOf("Update now", "Mild Lyrics' server", "Privacy") else emptyList())) {
                    val f = LocalFind.current
                    val seen = rows.filter { f.isEmpty() || it.label.lowercase().contains(f) || it.note.lowercase().contains(f) }
                    seen.forEachIndexed { i, k ->
                        KnobRow(set, k) { changed(); if (k.page == lyrics.viewer.Page.SOURCES) onSourcesChanged() }
                        if (i < seen.size - 1 || updates) PanelRule()
                    }
                    if (updates) Line("Update now", value = Updater.said(), rule = true) {
                        val busy = Updater.state.let { it is Updater.State.Checking || it is Updater.State.Downloading || it is Updater.State.Installing }
                        SmallButton("Update", primary = true, enabled = !busy) { Updater.updateNow(ctx, set) }
                    }
                    if (updates) Line("Mild Lyrics' server", rule = true) {
                        MildSwitch(Sends.server, "Mild Lyrics' server") { on ->
                            if (on) Sends.withServer {} else Sends.allowServer(ctx, false)
                        }
                    }
                    if (updates) Line("Privacy") { SmallButton("Open") { openPrivacy(ctx) } }
                }
            }

            Section("Storage", "Lyrics cache, setup", listOf("Lyrics cache", "Clear", "Run setup again")) {
                val dirs = remember {
                    listOf(File(ctx.filesDir, "lyrics"), File(ctx.cacheDir, "sources"), File(ctx.cacheDir, "art"),
                           File(ctx.cacheDir, "motion"), File(ctx.filesDir, "genius-roman"), File(ctx.cacheDir, "shared"))
                }
                val bytes by produceState(-1L, gen) {
                    value = withContext(Dispatchers.IO) { dirs.sumOf { d -> d.walkTopDown().filter { it.isFile }.sumOf { it.length() } } }
                }
                Line("Lyrics cache", when {
                    bytes < 0 -> ""; bytes == 0L -> "Empty"
                    else -> String.format(Locale.ROOT, "%.0f MB of lyrics and covers", bytes / 1048576.0)
                }, rule = true) {
                    SmallButton("Clear") {
                        dirs.forEach { it.deleteRecursively() }; Thumbs.trim(80); kinds.forget(); onSourcesChanged(); gen++
                        Toast.makeText(ctx, "Cleared", Toast.LENGTH_SHORT).show()
                    }
                }
                Nav("Run setup again", onClick = onSetup)
            }

            Section("Backup", "Save, restore, copy as text", listOf("Settings file", "Save", "Restore", "As text", "Copy", "Paste", "Backup", "Everything", "zip")) {
                Line("Settings file", "Works with Mild Lyrics on PC", rule = true) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmallButton("Save", primary = true) { export.pick(ctx, "mild-lyrics-settings.json") }
                        SmallButton("Restore") { restoreFile.pick(ctx, arrayOf("application/json", "*/*")) }
                    }
                }
                Line("Everything", "Settings, likes, history, playlists", rule = true) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmallButton("Save", primary = true) { exportAll.pick(ctx, "mild-lyrics-backup.zip") }
                        SmallButton("Restore") { restoreAll.pick(ctx, arrayOf("application/zip", "*/*")) }
                    }
                }
                Line("Look as text") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmallButton("Copy") { copy(ctx, "Mild Lyrics settings", ShareText.copy(set)) }
                        SmallButton("Paste") {
                            val clip = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                ?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            // Whatever was taken over, a way back to the look before it.
                            val before = set.all()
                            val n = runCatching { if (ShareText.looksLike(clip)) ShareText.paste(set, clip) else restore(set, clip) }
                            val got = n.getOrDefault(0)
                            Toast.makeText(ctx, if (got > 0) "Pasted $got setting${if (got == 1) "" else "s"}"
                                                else "No settings on the clipboard", Toast.LENGTH_SHORT).show()
                            if (got > 0) Undo.offer("Pasted $got setting${if (got == 1) "" else "s"}") {
                                for ((k, v) in before) set.put(k, v)
                                for (k in set.all().keys - before.keys) set.reset(k)
                                gen++; onSourcesChanged()
                            }
                            gen++; onSourcesChanged()
                        }
                    }
                }
            }

            val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
            Section("About", "Mild Lyrics $version", listOf("Mild Lyrics", "Licence", "Third-party notices", "Licences", "Per-output offsets", "version", "Debug report", "Copy", "Privacy")) {
                Line("Debug report", "", rule = true) {
                    SmallButton("Copy") {
                        val text = Debug.report?.invoke() ?: "Mild Lyrics $version: nothing loaded yet\n\n" + Debug.ownLog()
                        copy(ctx, "Mild Lyrics report", text)
                    }
                }
                Line("Mild Lyrics $version", "Lyrics from the sources you allow. The privacy page says what else is sent, " +
                     "and to whom.", rule = true) { SmallButton("Privacy…") { openPrivacy(ctx) } }
                val devices = offsets.devices().filterValues { it != 0f }
                if (devices.isNotEmpty())
                    Line("Per-output offsets", devices.entries.joinToString("\n") { "${it.key.substringAfter(':')}: ${signed(it.value)}" }, rule = true) {}
                // The AGPL's "Appropriate Legal Notices": copyright, no warranty, and the licence itself.
                var reading by remember { mutableStateOf("") }
                Nav("Licence", "Copyright (C) 2026 gc. Free software under the GNU AGPL, version 3, with NO WARRANTY",
                    words = listOf("AGPL", "warranty", "copyright")) { reading = "LICENSE" }
                PanelRule()
                Nav("Third-party notices", "Code, fonts, data and libraries by others",
                    words = listOf("Licences", "Outfit", "NewPipe", "Kuromoji", "AMLL", "Spicy Lyrics")) { reading = "THIRD_PARTY_NOTICES.md" }
                if (reading.isNotEmpty()) {
                    val text = remember(reading) {
                        rendered(reflowed(runCatching { ctx.assets.open("licences/$reading").bufferedReader().use { it.readText() } }
                            .getOrDefault("Missing from this build: see github.com/gcoolL/mild-lyrics-android")
                            // The title is the dialog's own.
                            .let { if (reading == "LICENSE") it else it.removePrefix("# Third-party notices").replace(Regex("<(https?://[^>\\s]+)>"), "$1") }))
                    }
                    MildDialog(if (reading == "LICENSE") "Licence" else "Third-party notices", "Close", cancel = "",
                               onConfirm = { reading = "" }, onDismiss = { reading = "" }) {
                        androidx.compose.foundation.text.selection.SelectionContainer { Reading(text) }
                    }
                }
            }
            if (q.isNotEmpty()) Text("Showing the settings that mention “${query.trim()}”.", color = Mild.t(0.5f), fontSize = 13.sp,
                                     modifier = Modifier.padding(top = 14.dp, start = 4.dp))
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The search typed into Settings, lowercased; rows that do not mention it stay out. */
private val LocalFind = compositionLocalOf { "" }

@Composable
private fun shown(title: String, sub: String = "", more: List<String> = emptyList()): Boolean {
    val f = LocalFind.current
    return f.isEmpty() || title.lowercase().contains(f) || sub.lowercase().contains(f) || more.any { it.lowercase().contains(f) }
}

/** A row of choices, wrapping, the current one filled. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Chips(of: List<Pair<String, String>>, now: String, pick: (String) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((id, label) in of) {
            val on = id == now
            Box(Modifier.heightIn(min = 30.dp).clip(RoundedCornerShape(8.dp)).background(if (on) Mild.t else Mild.t(0.10f))
                .clickable { pick(id) }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(label, color = if (on) Mild.on else Mild.t(0.75f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** The knobs whose note is shown under the name: instructions, not descriptions. */
private val NOTE_SHOWN = setOf("genius_token")

/** Knobs the short list above already covers, or that drew on screens the new shell does not have. */
private val COVERED = setOf("renderer", "font_scale", "theme", "any_player", "roman", "dynamic_color",
    "panel", "art_side", "view_mode", "volume_bar", "browse_art", "browse_now")

private val SECTION_NAMES = mapOf("Behind them" to "Behind the words", "The clock" to "Timing",
    "Who to ask" to "Fetching", "The built-in player" to "Built-in player")

/** The knob table, cut into sections at its headings, minus what is shown above. */
private fun knobSections(set: Settings): List<Pair<String, List<Knob>>> {
    val out = mutableListOf<Pair<String, MutableList<Knob>>>()
    for (k in knobsOf(set)) {
        if (k is Knob.Heading) { out.add((SECTION_NAMES[k.label] ?: k.label) to mutableListOf()); continue }
        if (k.key in COVERED || k.key.startsWith("src_") || !k.applies(set)) continue
        out.lastOrNull()?.second?.add(k)
    }
    return out.filter { it.second.isNotEmpty() }
}

/** Recognise by sound: asked about, and given the microphone, before it is on. */
@Composable
private fun ListenRow(k: Knob.Toggle, note: String, reset: (@Composable () -> Unit)?, changed: () -> Unit) {
    val ctx = LocalContext.current
    val mic = android.Manifest.permission.RECORD_AUDIO
    fun may() = androidx.core.content.ContextCompat.checkSelfPermission(ctx, mic) == android.content.pm.PackageManager.PERMISSION_GRANTED
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { k.set(true); changed() } else Pills.say("Recognising needs the microphone")
    }
    // On is what listens: a setting restored from elsewhere, or without the microphone, does not.
    Line(k.label, note, trailing = reset) {
        MildSwitch(k.get() && Sends.sound && may(), k.label) { on ->
            if (!on) { k.set(false); changed() }
            else Sends.withSound { if (may()) { k.set(true); changed() } else ask.launch(mic) }
        }
    }
}

/** One knob, drawn the way the design draws a settings row. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun KnobRow(set: Settings, k: Knob, changed: () -> Unit) {
    val reset: (@Composable () -> Unit)? = if (k.key.isNotEmpty() && k !is Knob.Words && set.isSet(k.key)) {
        { Text("Reset", color = Mild.t(0.62f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
               modifier = Modifier.padding(start = 8.dp).clip(RoundedCornerShape(6.dp))
                   .clickable(onClickLabel = "Reset ${k.label}") { set.reset(k.key); changed() }.padding(4.dp)) }
    } else null
    // Names say what a setting does; its note is still searched, but shown
    // only where it holds something a name cannot (how to get a token).
    val note = if (k.key in NOTE_SHOWN) k.note.replaceFirstChar { it.uppercase() } else ""
    when (k) {
        is Knob.Heading -> {}
        is Knob.Toggle -> if (k.key == "recognise") ListenRow(k, note, reset, changed) else Line(k.label, note, trailing = reset) { MildSwitch(k.get(), k.label) { k.set(it); changed() } }
        is Knob.Choice -> if (k.key == "font") FontRow(k, note, reset, changed)
        else Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Heads(k.label, note, reset)
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val now = k.get()
                for (o in k.of) {
                    val on = o == now
                    Box(Modifier.heightIn(min = 30.dp).clip(RoundedCornerShape(8.dp)).background(if (on) Mild.t else Mild.t(0.10f))
                        .clickable { k.set(o); changed() }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        Text(k.shown(o).ifEmpty { "default" }.let { if (k.key == "review_renderer") it else it.replaceFirstChar { c -> c.uppercase() } },
                             color = if (on) Mild.on else Mild.t(0.75f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        is Knob.Number -> Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
            var v by remember(k.label, k.get()) { mutableFloatStateOf(k.get()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Heads(k.label, note, reset, Modifier.weight(1f))
                Text(k.shown(v), color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            }
            MildSlider(v.coerceIn(k.from, k.to), k.from..k.to, k.label, onChange = { v = it; k.set(it) }, onDone = changed)
        }
        is Knob.Words -> if (k.key == "people_pick" || k.key == "people_skip") People(k, note, changed)
        else Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Heads(k.label, note, null)
            var typed by remember(k.label) { mutableStateOf(k.get()) }
            var visible by remember(k.label) { mutableStateOf(!k.secret) }
            Field(typed, { typed = it; k.set(it); changed() }, secret = k.secret && !visible,
                  end = if (k.secret) { { SmallButton(if (visible) "Hide" else "Show") { visible = !visible } } } else null)
        }
    }
}

/**
 * Typeface: the phone's presets, or any family by name as the desktop's Font
 * setting takes it ("Poppins", "Outfit:900"): one added to the app, one of the
 * phone's own, or fetched once from Google Fonts, Fontsource or Fontshare.
 * Android apps cannot see fonts installed on the phone, so "Add font file…"
 * adds a .ttf or .otf to the app once, and it is then chosen by its name.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FontRow(k: Knob.Choice, note: String, reset: (@Composable () -> Unit)?, changed: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    @Suppress("UNUSED_EXPRESSION") lyrics.viewer.Fonts.arrived.intValue
    val now = k.get()
    val named = now !in k.of
    fun use(name: String) { k.set(name); changed() }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val family = withContext(Dispatchers.IO) {
                lyrics.viewer.Fonts.prime(ctx)
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > 64 * 1024 * 1024) return@use null
                        }
                        lyrics.viewer.Fonts.add(out.toByteArray())
                    }
                }.getOrNull()
            }
            if (family != null) { use(family); Toast.makeText(ctx, "font: $family", Toast.LENGTH_SHORT).show() }
            else Toast.makeText(ctx, lyrics.viewer.Fonts.missing ?: "could not read that font", Toast.LENGTH_LONG).show()
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
        Heads(k.label, note, reset)
        androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (o in k.of + (if (named) listOf(now) else emptyList())) {
                val on = o == now
                Box(Modifier.heightIn(min = 30.dp).clip(RoundedCornerShape(8.dp)).background(if (on) Mild.t else Mild.t(0.10f))
                    .clickable { use(o) }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(k.shown(o).ifEmpty { "default" }, color = if (on) Mild.on else Mild.t(0.75f),
                         fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        var typed by remember { mutableStateOf("") }
        fun go() {
            val n = typed.trim()
            if (n.isEmpty()) return
            lyrics.viewer.Fonts.prime(ctx)
            use(n)
            typed = ""
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            MildField(typed, { typed = it }, "Font name, as Poppins or Outfit:900", Modifier.weight(1f), onDone = ::go)
            Spacer(Modifier.width(8.dp))
            SmallButton("Use", enabled = typed.isNotBlank(), onClick = ::go)
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SmallButton("Add font file…") {
                pick.pick(ctx, arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/font-sfnt",
                                    "application/vnd.ms-opentype", "application/octet-stream"))
            }
            val why = if (named) lyrics.viewer.Fonts.missing else null
            if (why != null) Text(why, color = Mild.t(0.55f), fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

/**
 * Whose syncs to prefer or refuse, as names: the setting is kept in the
 * desktop's own shape -- `[{"name": …, "id": …}]` -- which as typed text read
 * as code. Each person is a chip to take off (with a way back), and a box
 * adds one.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun People(k: Knob.Words, note: String, changed: () -> Unit) {
    var raw by remember(k.key) { mutableStateOf(k.get()) }
    val people = remember(raw) { lyrics.sources.personList(raw) }
    fun put(v: String) { raw = v; k.set(v); changed() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
        Heads(k.label, note.substringAfter("; ").replaceFirstChar { it.uppercase() }, null)
        if (people.isNotEmpty()) androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (p in people) Row(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).background(Mild.t(0.10f))
                .clickable(onClickLabel = "Remove ${p.name}") {
                    val was = raw
                    put(lyrics.sources.dropPerson(raw, p))
                    Undo.offer("Removed ${p.name.ifEmpty { p.id }}") { put(was) }
                }.padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.name.ifEmpty { p.id }, color = Mild.t, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Glyph(Icons.close, 14.dp, Mild.t(0.6f), Modifier.padding(start = 6.dp))
            }
        }
        var typed by remember(k.key) { mutableStateOf("") }
        fun add() {
            val n = typed.trim()
            if (n.isEmpty()) return
            if (people.none { lyrics.sources.samePerson(it, lyrics.sources.Person(n)) }) put(lyrics.sources.addPerson(raw, n))
            typed = ""
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            MildField(typed, { typed = it }, "Add a name", Modifier.weight(1f), onDone = ::add)
            Spacer(Modifier.width(8.dp))
            SmallButton("Add", enabled = typed.isNotBlank(), onClick = ::add)
        }
    }
}

@Composable
private fun Heads(title: String, sub: String, reset: (@Composable () -> Unit)?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            reset?.invoke()
        }
        if (sub.isNotEmpty()) Text(sub, color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp)
    }
}

/** A one-line text field in the design's look: a faint fill and a hairline. */
@Composable
internal fun Field(value: String, onChange: (String) -> Unit, secret: Boolean = false, placeholder: String = "",
                   end: (@Composable () -> Unit)? = null) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 44.dp).tvRing(source).clip(RoundedCornerShape(10.dp))
        .background(Mild.t(0.06f)).border(1.dp, Mild.t(0.12f), RoundedCornerShape(10.dp)).padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = Mild.t(0.4f), fontSize = 15.sp)
            androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = true, interactionSource = source,
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Mild.PINK),
                textStyle = androidx.compose.ui.text.TextStyle(color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                                               fontFamily = lyrics.viewer.displayFamily()),
                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                                       else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.fillMaxWidth().tvField())
        }
        end?.invoke()
    }
}

/** Spotify's login, and Last.fm. */
@Composable
private fun Accounts(set: Settings, changed: () -> Unit, onSourcesChanged: () -> Unit) {
    val ctx = LocalContext.current
    val loggedIn = set.spotifyDc.isNotBlank()
    Line("Spotify", if (loggedIn) "Logged in · your library, charts and suggestions" else "Your library, charts and suggestions", rule = true) {
        SmallButton(if (loggedIn) "Log out" else "Log in with Spotify", primary = !loggedIn) {
            if (loggedIn) {
                set.spotifyDc = ""
                SpotifySession.forget(ctx)
                SpotifyLib.forget()
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                onSourcesChanged(); changed()
            } else ctx.startActivity(Intent(ctx, SpotifyWebLogin::class.java))
        }
    }
    val fm = remember { LastFm.get(ctx) }
    @Suppress("UNUSED_EXPRESSION") fm.version
    Line("Last.fm", fm.said(), rule = true) { SmallButton(fm.button(), primary = !fm.signedIn) { fm.account(ctx) } }
    if (fm.signedIn) {
        Line("Scrobble", rule = true, words = listOf("Last.fm")) { MildSwitch(fm.scrobble, "Scrobble") { fm.scrobble = it } }
        Line("Spotify plays too", "Off where Spotify is linked to Last.fm itself, so plays are not counted twice", rule = true, words = listOf("Scrobble")) {
            MildSwitch(fm.spotifyToo, "Spotify plays too") { fm.spotifyToo = it }
        }
        Line("Other apps in the background", rule = true, words = listOf("Last.fm", "Scrobble", "YouTube", "Closed")) {
            MildSwitch(fm.others, "Other apps in the background") { fm.others = it }
        }
        Line("Most played spelling", rule = true, words = listOf("Last.fm", "Scrobble", "Artist", "Title", "Name")) { MildSwitch(fm.names, "Most played spelling") { fm.names = it } }
    }
}

/** One tap for a whole look, a way back, and the reader's own saved looks. */
@Composable
private fun Presets(set: Settings, changed: () -> Unit) {
    // Read here, so a preset saved, removed or put back shows at once.
    @Suppress("UNUSED_EXPRESSION") set.changed
    var saving by remember { mutableStateOf(false) }
    val all = lyrics.viewer.Presets.all(set)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((name, p) in all) {
            val on = name == set.preset
            Column(Modifier.width(132.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Mild.t else Mild.t(0.06f))
                .border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp))
                .clickable {
                    val was = set.preset
                    lyrics.viewer.Presets.apply(set, name)?.let { look ->
                        Undo.offer("Now using \u201c$name\u201d") { lyrics.viewer.Presets.restore(set, look, was); changed() }
                    }
                    changed()
                }
                .padding(12.dp)) {
                Text(name, color = if (on) Mild.on else Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(styleName("${p["renderer"] ?: "flow"}") + " · ${p["bg"] ?: "mesh"}",
                     color = (if (on) Mild.on else Mild.t).copy(alpha = 0.62f), fontSize = 12.5.sp, maxLines = 1)
                if (name !in lyrics.viewer.Presets.BUILT_IN) Text("Remove", color = (if (on) Mild.on else Mild.t).copy(alpha = 0.8f),
                    fontSize = 12.5.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp).clickable {
                        val was = lyrics.viewer.Presets.saved(set)
                        lyrics.viewer.Presets.remove(set, name); changed()
                        Undo.offer("Removed the preset \u201c$name\u201d") { lyrics.viewer.Presets.putBack(set, was); changed() }
                    })
            }
        }
        Box(Modifier.width(110.dp).heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).background(Mild.t(0.06f))
            .border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp)).clickable { saving = true }.padding(12.dp),
            contentAlignment = Alignment.CenterStart) {
            Text("Save this look", color = Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
    if (saving) {
        var name by remember { mutableStateOf("") }
        MildDialog("Save this look", "Save", onConfirm = { if (lyrics.viewer.Presets.save(set, name)) { saving = false; changed() } },
                   onDismiss = { saving = false }, enabled = name.isNotBlank() && name.trim() !in lyrics.viewer.Presets.BUILT_IN) {
            MildField(name, { name = it }, "Name")
        }
    }
}

private fun step(v: Float, by: Float) = Math.round((v + by) * 100) / 100f

/** A row that opens something: a title, an optional line under it, a badge, a chevron. */
@Composable
private fun Nav(title: String, sub: String = "", badge: String = "", open: Boolean? = null, words: List<String> = emptyList(),
                onClick: () -> Unit) {
    if (!shown(title, sub, words)) return
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open == true) 90f else 0f, label = "nav")
    Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (sub.isNotEmpty()) Text(sub, color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        }
        if (badge.isNotEmpty()) Badge(badge, modifier = Modifier.padding(end = 12.dp))
        Glyph(Icons.chevronRight, 18.dp, Mild.t(0.55f), Modifier.graphicsLayer { rotationZ = turn })
    }
}

/** A row with a control at its end. */
@Composable
private fun Line(title: String, sub: String = "", rule: Boolean = false, value: String = "",
                 trailing: (@Composable () -> Unit)? = null, words: List<String> = emptyList(), end: @Composable () -> Unit) {
    if (!shown(title, sub, words)) return
    Row(Modifier.fillMaxWidth().heightIn(min = if (rule) 56.dp else 62.dp).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Heads(title, sub, trailing, Modifier.weight(1f).padding(end = 12.dp))
        if (value.isNotEmpty()) Text(value, color = Mild.t(0.55f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                                     modifier = Modifier.padding(end = 12.dp).widthIn(max = 150.dp))
        end()
    }
    if (rule) PanelRule()
}

@Composable
fun BackTo(label: String, onBack: () -> Unit) {
    Row(Modifier.padding(start = 12.dp, top = 8.dp)) {
        Row(Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(9.dp)).clickable(onClick = onBack).padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.chevronLeft, 18.dp, Mild.t)
            Text(label, color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/**
 * Every source, dragged into the order they are asked in, each with its switch
 * -- opened under the Sources row. Source list Extended puts the desktop's
 * Syncs rows in their place: each source's word, line and unsynced answers.
 */
@Composable
private fun SourcesList(set: Settings, onChanged: () -> Unit) {
    var list by remember { mutableStateOf(sourceListOf(set)) }
    Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp).clip(RoundedCornerShape(10.dp)).background(Mild.t(0.04f))) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Source list", color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Seg(listOf("simple" to "Simple", "extended" to "Extended"), list, padX = 8.dp, fontSize = 13.5.sp) {
                list = it; set.sourceList = it; applySyncs(set); set.sourcesChanged(); onChanged()
            }
        }
        if (list == "extended") SyncsRows(set, onChanged) else SimpleSources(set, onChanged)
    }
}

/** Syncs: "Spicy Lyrics · word-by-word" and the rest, each switched and dragged on its own (the desktop's `sync_slot` rows). */
@Composable
private fun SyncsRows(set: Settings, onChanged: () -> Unit) {
    var entries by remember { mutableStateOf(syncList(set)) }
    var off by remember { mutableStateOf(syncOffSet(set)) }
    fun changed() { applySyncs(set); set.sourcesChanged(); onChanged() }
    Reorderable(entries.indices.toList(), rowHeight = 56.dp,
        dragBg = if (Mild.light) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color(40, 40, 46),
        onMove = { from, to ->
            entries = entries.toMutableList().apply { add(to, removeAt(from)) }
            set.syncOrder = entries.joinToString(",")
            changed()
        }) { i, handle ->
        val e = entries[i]
        val src = e.substringBefore('@')
        val label = "${SOURCE_NAMES[src] ?: src} · ${lyrics.sources.SYNC_SAYS[e.substringAfter('@')]}"
        val on = e !in off && set.sourceOn(src)
        Row(Modifier.fillMaxWidth().height(56.dp).padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(handle.size(40.dp, 56.dp).semantics { contentDescription = "Drag $label" },
                contentAlignment = Alignment.Center) { Glyph(Icons.grip, 18.dp, Mild.t(0.45f)) }
            Text(label, color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                 modifier = Modifier.weight(1f).graphicsLayer { alpha = if (on) 1f else 0.45f })
            MildSwitch(on, label) { want ->
                off = if (want) off - e else off + e
                set.syncOff = off.sorted().joinToString(",")
                // The Syncs are the only switches: a source is asked while any of its syncs is wanted.
                set.setSourceOn(src, entries.any { it.substringBefore('@') == src && it !in off })
                changed()
            }
        }
    }
    Text("Any word sync beats any line sync, and any line sync an unsynced one; the order decides between syncs " +
         "timed alike. Your own edits and imported files are always used first.",
         color = Mild.t(0.55f), fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 17.sp,
         modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp))
}

/** Source list Simple: the sources, in order, each with its switch. */
@Composable
private fun SimpleSources(set: Settings, onChanged: () -> Unit) {
    var order by remember { mutableStateOf(sourceOrder(set)) }
    var gen by remember { mutableIntStateOf(0) }
    run {
        Reorderable(order.indices.toList(), rowHeight = 56.dp,
            dragBg = if (Mild.light) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color(40, 40, 46),
            onMove = { from, to ->
                order = order.toMutableList().apply { add(to, removeAt(from)) }
                set.srcOrder = order.joinToString(",")
                onChanged()
            }) { i, handle ->
            @Suppress("UNUSED_EXPRESSION") gen
            val id = order[i]
            val on = set.sourceOn(id)
            Row(Modifier.fillMaxWidth().height(56.dp).padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(handle.size(40.dp, 56.dp).semantics { contentDescription = "Drag ${SOURCE_NAMES[id]}" },
                    contentAlignment = Alignment.Center) { Glyph(Icons.grip, 18.dp, Mild.t(0.45f)) }
                Text("${order.indexOf(id) + 1}", color = Mild.t(0.55f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                     modifier = Modifier.width(24.dp))
                Text(SOURCE_NAMES[id].orEmpty(), color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                     modifier = Modifier.weight(1f).graphicsLayer { alpha = if (on) 1f else 0.45f })
                MildSwitch(on, SOURCE_NAMES[id].orEmpty()) { set.setSourceOn(id, it); gen++; onChanged() }
            }
        }
        Text("First one with the song wins. Spicy Lyrics finds any song through its own search, no Spotify needed. " +
             "Your own edits and imported files are always used first.",
             color = Mild.t(0.55f), fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 17.sp,
             modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp))
    }
}


/** Settings ▸ Mild Connect: pair by a code, connect or not, over the internet or not, forget. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun ConnectRows(cn: ConnectHost) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_EXPRESSION") cn.version
    var showCode by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<String?>(null) }
    var forgetting by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf(false) }
    fun took(text: String?) {
        if (text == null) return
        if (cn.useCode(text)) Toast.makeText(ctx, "Paired. Looking for your devices…", Toast.LENGTH_SHORT).show()
        else Toast.makeText(ctx, "That is not a Mild Connect code", Toast.LENGTH_LONG).show()
    }
    fun paste() {
        val clip = (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
        took(clip ?: "")
    }
    if (!cn.paired) {
        Line("Scan a code", "On your computer: Settings ▸ Other devices ▸ Mild Connect ▸ Pair", rule = true) {
            SmallButton("Scan", primary = true) { scanCode(ctx) { took(it) } }
        }
        Line("Paste a code", "An ml-connect: code you copied", rule = true) { SmallButton("Paste") { paste() } }
        Line("Pair another phone", "Shows a code for it to scan") { SmallButton("Show") { cn.newKey(); showCode = true } }
    } else {
        Line("Connected", cn.session.said().replaceFirstChar { it.uppercase() }, rule = true) {
            MildSwitch(cn.on, "Connected") { if (it) cn.start() else cn.stop() }
        }
        Line("Devices", "Which one plays; tap one to move the playing there", rule = true) {
            SmallButton("Open") { devices = true }
        }
        Line("Also over the internet", "When your devices are not on the same Wi-Fi, through Mild Lyrics' server (encrypted)", rule = true) {
            MildSwitch(cn.cloud && Sends.server, "Also over the internet") { on ->
                if (on) Sends.withServer { if (!cn.cloud) cn.setCloud(true) } else cn.setCloud(false)
            }
        }
        Line("This phone's name", cn.name, rule = true) { SmallButton("Rename") { naming = cn.name } }
        Line("Add a device", "Show the code, or scan one to join other devices", rule = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallButton("Scan") { scanCode(ctx) { took(it) } }
                SmallButton("Show") { showCode = true }
            }
        }
        Line("Forget the key", "This phone leaves your paired devices") { SmallButton("Forget") { forgetting = true } }
    }
    if (devices) DevicePicker(cn, onSettings = {}, onClose = { devices = false })
    if (showCode) {
        val code = cn.code().orEmpty()
        MildDialog("Pair with Mild Connect", "Copy code", onConfirm = {
            (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("Mild Connect", code))
            showCode = false
        }, onDismiss = { showCode = false },
            note = "Scan this from Mild Lyrics on another phone (Settings ▸ Mild Connect ▸ Scan). " +
                "Whoever has it can see and steer what you play, until you forget the key.") {
            // Whole on the screen of a phone on its side too: half a code scans as nothing.
            QrCode(code, if (sideways()) Modifier.align(Alignment.CenterHorizontally).width(132.dp)
                         else Modifier.fillMaxWidth().padding(horizontal = 24.dp))
        }
    }
    naming?.let { v ->
        MildDialog("This phone's name", "Save", onConfirm = { cn.rename(v); naming = null }, onDismiss = { naming = null }) {
            Field(v, { naming = it.take(40) }, placeholder = "Name")
        }
    }
    if (forgetting) MildDialog("Forget the Mild Connect key?", "Forget", onConfirm = { cn.forget(); forgetting = false },
        onDismiss = { forgetting = false },
        note = "To come back, pair again with a code from one of your devices.")
}
