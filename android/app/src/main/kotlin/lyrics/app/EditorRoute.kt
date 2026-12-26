package lyrics.app

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import lyrics.syllables.asWritten
import lyrics.syllables.loneAdlibs
import lyrics.syllables.timeline
import lyrics.viewer.LyricColumn
import lyrics.viewer.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import lyrics.clock.Clock
import lyrics.clock.Reading
import lyrics.document.Doc
import lyrics.document.fromBody
import lyrics.sources.spicyMade
import lyrics.document.render
import lyrics.sources.Formats
import lyrics.player.SongSound
import lyrics.player.WordSound
import lyrics.player.hear
import lyrics.document.toBody
import lyrics.editor.EditorScreen
import lyrics.editor.EditorState
import lyrics.editor.Transport
import lyrics.media.NowPlaying
import lyrics.player.ENVELOPE_HZ
import lyrics.media.OutDelay

/**
 * The editor, fastened to whatever the viewer is following.
 *
 * The clock is the viewer's own, so the offset the reader has set applies
 * while timing too -- a word stamped here lands where the viewer will draw it.
 * The waveform only appears when the song is one of the built-in player's own
 * files, because that is the only audio this app can read.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun EditorRoute(
    reading: Reading,
    held: Lyrics.Held?,
    lyrics: Lyrics,
    queue: Queue,
    nowPlaying: NowPlaying,
    clock: Clock,
    offset: Double,
    set: Settings,
    onClose: () -> Unit,
    /** What plays NOW. The editor keeps to the song it opened on, but times against wherever it plays. */
    live: () -> Reading? = { null },
) {
    val context = LocalContext.current
    val title = reading.meta.title
    val artist = reading.meta.artist
    // The answer as it came, never one moved onto a video's clock: a save would write that cut into the song.
    val held = held?.unmoved ?: held
    // Spicy Lyrics' terms let its syncs be shown, never downloaded, and the
    // editor's Save and Export would hand one over as a file: as the desktop's
    // editor, it takes Apple Music's sync in its place, or starts blank.
    val spicy = remember(reading.tid) { spicyMade(held?.body) }
    var apple by remember(reading.tid) { mutableStateOf<Doc?>(null) }
    var asked by remember(reading.tid) { mutableStateOf(!spicy) }
    LaunchedEffect(reading.tid) {
        if (!spicy) return@LaunchedEffect
        apple = withContext(Dispatchers.IO) {
            lyrics.appleInstead(held, title, artist, reading.meta.album, reading.meta.length)
                ?.let { runCatching { fromBody(it) }.getOrNull() }
        }
        asked = true
        toast(context, if (apple != null) "Apple Music's sync, in place of Spicy Lyrics'"
                       else "Spicy Lyrics syncs can't be edited")
    }
    val start = if (spicy) apple else held?.doc
    val state = remember(reading.tid, asked) {
        EditorState(start?.copy(meta = start.meta + mapOf("Title" to title, "Artist" to artist))
            ?: Doc(meta = mapOf("Title" to title, "Artist" to artist)), title, artist)
    }
    val ours = reading.who == context.packageName
    // Whether it is playing, read a few times a second rather than asking the
    // player's session on every recomposition of every button.
    // Read off what plays NOW (the app's own reading, which follows a song on another device),
    // not this phone's media session: that one sat paused while the PC played, the editor took the
    // song for stopped, and a drag's "start it if it isn't playing" stopped it instead. Just after
    // a press, a reading that still says the old thing is not believed (TOGGLE_SETTLE).
    var playingNow by remember { mutableStateOf(reading.status == "Playing") }
    var toggledAt by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            if (System.nanoTime() - toggledAt > TOGGLE_SETTLE_NS)
                playingNow = (live() ?: nowPlaying.read())?.status == "Playing"
            kotlinx.coroutines.delay(300)
        }
    }
    // Timing is against the SONG, as the desktop's editor times against its
    // player: the reader's display offset is how early the viewer draws the
    // words, not when they are sung, so it is not taken off a tap. A song
    // playing here is read straight off the player; any other app's through
    // the session clock. Both less the output delay, as the viewer reads them:
    // the player says where it is, and the speaker plays that a little later
    // (0.1 s here, a quarter second or more over Bluetooth), so a tap on a word
    // as it was heard was stamped that much late.
    // One word alone comes out of an output of its own, cut from the song's samples while its audio could be read.
    val words = remember { WordSound() }
    var sound by remember { mutableStateOf<SongSound?>(null) }
    val soundNow by rememberUpdatedState(sound)
    val scope = rememberCoroutineScope()
    val transport = remember(reading.tid) {
        object : Transport {
            private var there: kotlinx.coroutines.Job? = null
            private var since = 0.0
            override fun hear(from: Double, to: Double) {
                val was = playingNow
                val song = soundNow
                if (song != null) {
                    if (was) toggle()
                    words.play(song, from, to, queue.rate)
                    return
                }
                // Nothing to cut it from: the player goes there and, the word over, back to where it was.
                val back = if (there?.isActive == true) since else position()
                since = back
                there?.cancel()
                there = scope.launch {
                    if (was) toggle()
                    seek(from - 0.04)
                    toggle()
                    val until = System.nanoTime() + ((to - from + 4.0) * 1e9).toLong()
                    while (System.nanoTime() < until && !(position() >= to + 0.06 && position() < to + 1.0)) kotlinx.coroutines.delay(10)
                    if (playingNow) toggle()
                    seek(back)
                }
            }
            override fun heard(): Double? = words.place()
            // The editor's last seek: (where, when). A player on another device can go on reporting
            // where it was for a while after a seek, and the strip jumped back and forth with it --
            // in an editor that is seeked all the time. Until a reading agrees with the seek, or
            // SEEK_HOLD has passed, the editor keeps to where it was sent.
            private var sought: Pair<Double, Long>? = null
            override fun position(): Double {
                // Where it plays now: a song handed to another device after the editor opened is read off
                // that device's clock, not this phone's paused player.
                val now = live() ?: reading
                val here = now.who == context.packageName
                val raw = (if (here) queue.position() else clock.position()) -
                    (if (now.outHere) OutDelay.delay() else 0.0)
                val (to, at) = sought ?: return raw
                val since = (System.nanoTime() - at) / 1e9
                val rate = if (here) queue.rate.toDouble() else 1.0
                val want = to + if (playingNow) since * rate else 0.0
                return when {
                    since > SEEK_HOLD -> { sought = null; raw }
                    kotlin.math.abs(raw - want) < SEEK_AGREES -> { sought = null; raw }
                    else -> want
                }
            }
            override fun seek(to: Double) {
                val at = maxOf(0.0, to)
                if (nowPlaying.seek(at)) {
                    clock.seek(at)
                    sought = at to System.nanoTime()
                }
            }
            override fun toggle() { words.stop(); nowPlaying.toggle(); playingNow = !playingNow; toggledAt = System.nanoTime() }
            override val playing get() = playingNow
            override val live get() = true
            override fun rate(r: Float): Boolean {
                if ((live() ?: reading).who != context.packageName) return false
                queue.rate = r
                return true
            }
        }
    }
    // Tap lag and the replay run-up, kept between songs.
    val prefs = remember { context.getSharedPreferences("mild-editor", Context.MODE_PRIVATE) }
    LaunchedEffect(state) {
        state.tapLag = prefs.getFloat("tap_lag", 0f).toDouble()
        state.preroll = prefs.getFloat("preroll", 1.5f).toDouble()
        state.showBeats = prefs.getBoolean("beat_on", true)
        state.beatSnap = prefs.getInt("beat_snap", 2)
        androidx.compose.runtime.snapshotFlow { Triple(state.tapLag, state.showBeats, state.beatSnap) }.collect {
            prefs.edit().putFloat("tap_lag", it.first.toFloat()).putFloat("preroll", state.preroll.toFloat())
                .putBoolean("beat_on", it.second).putInt("beat_snap", it.third).apply()
        }
    }
    // The song's loudness for the strip: a file here is read where it is; a
    // song streamed here is fetched once (as the desktop's "Fetch audio")
    // and kept, so the strip is there at once the next time.
    var env by remember { mutableStateOf<FloatArray?>(null) }
    var envNote by remember { mutableStateOf<String?>(null) }
    val track = queue.playing
    val samples = remember { java.io.File(context.cacheDir, "editor-song.pcm") }
    DisposableEffect(Unit) {
        words.failed = { android.os.Handler(android.os.Looper.getMainLooper()).post { state.said = it } }
        // As big as the song is long (some 40 MB): gone with the editor.
        onDispose { words.stop(); samples.delete() }
    }
    LaunchedEffect(track?.id, ours, state) {
        env = null
        envNote = null
        sound = null
        state.beats = DoubleArray(0)
        if (!ours || track == null) return@LaunchedEffect
        env = withContext(Dispatchers.IO) {
            runCatching {
                val local = track.uri.startsWith("content:") || track.uri.startsWith("file:")
                val uri = if (local) Uri.parse(track.uri) else {
                    val dir = java.io.File(context.cacheDir, "editor-audio").apply { mkdirs() }
                    // Only the last few songs are kept: they are whole songs.
                    dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(6)?.forEach { it.delete() }
                    val file = java.io.File(dir, "${track.id}.audio")
                    if (!file.isFile) {
                        envNote = "fetching the song's audio…"
                        val part = java.io.File(dir, "${track.id}.part")
                        val whole = runCatching { queue.stationRef.copySong(queue.stationRef.trackOf(track.id) ?: track, part) }
                            .onFailure { part.delete() }.isSuccess && part.renameTo(file)
                        if (!whole) {
                            envNote = "no audio, but the times still work"
                            return@runCatching null
                        }
                    }
                    file.setLastModified(System.currentTimeMillis())
                    Uri.fromFile(file)
                }
                envNote = "reading the audio…"
                val heard = hear(context, uri, samples)
                envNote = null
                sound = heard.sound
                state.beats = heard.beats.beats
                heard.envelope
            }.getOrElse { envNote = "no audio, but the times still work"; null }
        }
    }
    var exportFmt by remember { mutableStateOf("ttml") }
    // The last word on it, whatever the editor was opened with: a document that
    // still says it is Spicy's (its fields ride along in the editor's meta) is
    // never written, as the desktop's editor never writes one.
    fun spicyStill(): Boolean = spicyMade(toBody(state.doc)).also {
        if (it) toast(context, "Spicy Lyrics syncs aren't saved or exported")
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (spicyStill()) { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }; return@rememberLauncherForActivityResult }
        val (text, left) = written(state.doc, exportFmt)
        runCatching {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
        }.onSuccess { toast(context, if (left.isEmpty()) "Exported" else "Exported without $left") }
            .onFailure { toast(context, "Could not export: ${it.message}") }
    }
    fun save() {
        if (!state.dirty) return
        if (spicyStill()) return
        lyrics.local.saveEdit(title, artist, toBody(state.doc))
        reading.tid?.let { lyrics.forgetTrack(it) }
        state.dirty = false
    }
    // The cover's colours for the backdrop, as the desktop's new look washes them behind its panes.
    val widthPx = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.roundToPx()
    }
    val art = rememberCover(reading, widthPx, nowPlaying)
    EditorScreen(
        state = state,
        transport = transport,
        envelope = env,
        envelopeHz = ENVELOPE_HZ,
        envelopeNote = envNote,
        palette = art.palette,
        preview = { doc, at, m ->
            // Preview: the lyric as the player will draw it, with the reader's own settings.
            val rows = remember(doc, set.adlibsReorder, set.loneAdlibs) {
                runCatching {
                    var r = timeline(toBody(doc))
                    if (!set.adlibsReorder) r = asWritten(r)
                    if (set.loneAdlibs) r = loneAdlibs(r)
                    r
                }.getOrDefault(emptyList())
            }
            val tappedFrom = remember { arrayOfNulls<Pair<Double, Boolean>>(1) }
            LyricColumn(rows, at - offset, set, art.palette, modifier = m,
                onSeek = { tappedFrom[0] = transport.position() to transport.playing; transport.seek(it + offset) },
                onToggle = { transport.toggle() },
                // Said outright, as on the lyrics screen: still loading after the jump, the player does not say it plays.
                onToggleBack = { tappedFrom[0]?.let { (from, on) ->
                    words.stop(); transport.seek(from)
                    nowPlaying.setPlaying(!on); playingNow = !on; toggledAt = System.nanoTime()
                } })
        },
        onSave = { save() },
        onDropEdit = if (lyrics.local.hasEdit(title, artist)) ({
            lyrics.local.dropEdit(title, artist)
            reading.tid?.let { lyrics.forgetTrack(it) }
            state.dirty = false
            toast(context, "Your edit is removed")
            onClose()
        }) else null,
        formats = EXPORTS,
        onExport = { fmt ->
            exportFmt = fmt
            val ext = Formats.all.firstOrNull { it.key == fmt }?.suffix ?: ".$fmt"
            // An empty file is no copy of anything.
            if (fmt !in setOf("ttml", "json", "txt") && state.doc.timedLines() == 0) toast(context, "No times yet: export it as TTML or text")
            else export.pick(context, "$artist - $title$ext".replace('/', '_'))
        },
        onClose = onClose,
    )
}

/** What the editor writes, and what each keeps; JSON is the app's own. */
private val EXPORTS = listOf(Triple("ttml", "TTML", "word timing, voices")) + Formats.all.map {
    Triple(it.key, it.label, when (it.key) { "lrc", "srt" -> "line timing"; "txt" -> "no timing"; "ass", "lys" -> "word timing, voices"; else -> "word timing" })
} + Triple("json", "JSON", "everything")

/** [doc] in one of [EXPORTS], and what that format had no place for. */
internal fun written(doc: Doc, fmt: String): Pair<String, String> =
    if (fmt == "ttml" || fmt == "json") render(toBody(doc), fmt, background = true) to ""
    else Formats.write(toBody(doc), fmt).let { (text, left) -> text to left.said }

/** How long after play/pause the editor goes by the press, not a reading that may predate it. */
private const val TOGGLE_SETTLE_NS = 1_500_000_000L

/** How long the editor keeps to its own seek while the player still reports the old place. */
private const val SEEK_HOLD = 6.0
/**
 * A reading within this of where a seek went is believed: only one further off is the old place
 * still being reported (the clock's own SEEK_FAR). Taps are stamped with this position, so the
 * editor never puts its own guess in place of a reading that could be right.
 */
private const val SEEK_AGREES = 1.0

private fun toast(context: Context, said: String) =
    Toast.makeText(context, said, Toast.LENGTH_SHORT).show()
