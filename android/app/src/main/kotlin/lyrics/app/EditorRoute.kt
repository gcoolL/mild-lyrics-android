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
import kotlinx.coroutines.withContext
import lyrics.clock.Clock
import lyrics.clock.Reading
import lyrics.document.Doc
import lyrics.document.render
import lyrics.document.toBody
import lyrics.editor.EditorScreen
import lyrics.editor.EditorState
import lyrics.editor.Transport
import lyrics.media.NowPlaying
import lyrics.player.ENVELOPE_HZ
import lyrics.player.envelope
import lyrics.player.fetchAudio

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
) {
    val context = LocalContext.current
    val title = reading.meta.title
    val artist = reading.meta.artist
    // The answer as it came, never one moved onto a video's clock: a save would write that cut into the song.
    val held = held?.unmoved ?: held
    val state = remember(reading.tid) {
        EditorState(held?.doc?.copy(meta = held.doc.meta + mapOf("Title" to title, "Artist" to artist))
            ?: Doc(meta = mapOf("Title" to title, "Artist" to artist)), title, artist)
    }
    val ours = reading.who == context.packageName
    // Whether it is playing, read a few times a second rather than asking the
    // player's session on every recomposition of every button.
    var playingNow by remember { mutableStateOf(reading.status == "Playing") }
    LaunchedEffect(Unit) {
        while (true) {
            playingNow = nowPlaying.read()?.status == "Playing"
            kotlinx.coroutines.delay(300)
        }
    }
    // Timing is against the SONG, as the desktop's editor times against its
    // player: the reader's display offset is how early the viewer draws the
    // words, not when they are sung, so it is not taken off a tap. A song
    // playing here is read straight off the player; any other app's through
    // the session clock.
    val transport = remember(reading.tid) {
        object : Transport {
            override fun position() = if (ours) queue.position() else clock.position()
            override fun seek(to: Double) {
                val at = maxOf(0.0, to)
                if (nowPlaying.seek(at)) clock.seek(at)
            }
            override fun toggle() { nowPlaying.toggle(); playingNow = !playingNow }
            override val playing get() = playingNow
            override val live get() = true
            override fun rate(r: Float): Boolean {
                if (!ours) return false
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
        androidx.compose.runtime.snapshotFlow { state.tapLag }.collect {
            prefs.edit().putFloat("tap_lag", it.toFloat()).putFloat("preroll", state.preroll.toFloat()).apply()
        }
    }
    // The song's loudness for the strip: a file here is read where it is; a
    // song streamed here is fetched once (as the desktop's "Fetch audio")
    // and kept, so the strip is there at once the next time.
    var env by remember { mutableStateOf<FloatArray?>(null) }
    var envNote by remember { mutableStateOf<String?>(null) }
    val track = queue.playing
    LaunchedEffect(track?.id, ours) {
        env = null
        envNote = null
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
                        val url = if (track.uri.startsWith("http")) track.uri
                                  else queue.stationRef.resolveStream(track.id)
                        if (url == null || !fetchAudio(context, url, file)) {
                            envNote = "could not fetch this song's audio — the times still work"
                            return@runCatching null
                        }
                    }
                    file.setLastModified(System.currentTimeMillis())
                    Uri.fromFile(file)
                }
                envNote = "reading the audio…"
                envelope(context, uri).also { envNote = null }
            }.getOrElse { envNote = "could not read this song's audio — the times still work"; null }
        }
    }
    var exportFmt by remember { mutableStateOf("ttml") }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = render(toBody(state.doc), exportFmt, background = true)
        runCatching {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
        }.onSuccess { toast(context, "Exported") }
            .onFailure { toast(context, "Could not export: ${it.message}") }
    }
    fun save() {
        if (!state.dirty) return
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
            LyricColumn(rows, at - offset, set, art.palette, modifier = m,
                onSeek = { transport.seek(it + offset) }, onToggle = { transport.toggle() })
        },
        onSave = { save() },
        onExport = { fmt ->
            exportFmt = fmt
            val ext = if (fmt == "text") "txt" else fmt
            export.launch("$artist - $title.$ext".replace('/', '_'))
        },
        onClose = onClose,
    )
}

private fun toast(context: Context, said: String) =
    Toast.makeText(context, said, Toast.LENGTH_SHORT).show()
