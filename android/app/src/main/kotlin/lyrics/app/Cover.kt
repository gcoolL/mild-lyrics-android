package lyrics.app

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.clock.Reading
import lyrics.viewer.Artwork
import lyrics.viewer.FALLBACK_PALETTE
import lyrics.viewer.paletteOf
import java.io.File

/**
 * The cover for whatever is playing, and the wall built from it.
 *
 * One fetch per artwork, off the main thread, at the size the screen can
 * actually show: a phone showing a 54dp thumbnail and a blurred wall has no
 * use for the 1000x1000 the desktop keeps.
 */
@Composable
fun rememberCover(reading: Reading?, screenWidthPx: Int,
                  nowPlaying: lyrics.media.NowPlaying): Cover {
    val context: Context = androidx.compose.ui.platform.LocalContext.current
    val art = remember {
        // Never wider than 640, whatever the screen is: the display copy is
        // for a thumbnail and a blurred wall, and neither can tell.
        Artwork(File(context.cacheDir, "art"),
                displayPx = minOf(screenWidthPx.coerceAtLeast(1), 640),
                openLocal = { u ->
                    if (u.startsWith("/")) File(u).takeIf { it.isFile }?.inputStream()
                    else context.contentResolver.openInputStream(android.net.Uri.parse(u))
                })
    }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var wall by remember { mutableStateOf<Bitmap?>(null) }
    var palette by remember { mutableStateOf(FALLBACK_PALETTE) }
    val url = reading?.meta?.art ?: ""
    // A paired device's song has no id until its link is found there; its cover shows before that.
    val tid = reading?.let { it.tid ?: if (it.source == "connect") lyrics.clock.songKey(it.meta.title, it.meta.artist) else null }.orEmpty()

    LaunchedEffect(tid, url, Sends.held) {
        if (tid.isEmpty()) {
            cover = null; wall = null; palette = FALLBACK_PALETTE
            return@LaunchedEffect
        }
        var shown = false
        suspend fun show(got: Bitmap?) {
            if (got == null) return
            shown = true
            cover = got
            wall = withContext(Dispatchers.Default) { art.wall(got) }
            palette = withContext(Dispatchers.Default) {
                runCatching { paletteOf(got) }.getOrDefault(FALLBACK_PALETTE)
            }
        }
        var raw: Bitmap? = null
        // The session's own bitmap first: it is already decoded and it is
        // certainly for this recording, which a URL need not be. Players
        // publish the title first and the picture a moment later (and some
        // the old song's picture in between), so it is looked at again for a
        // while, and a picture that changes replaces the one shown.
        val start = System.nanoTime()
        var fromUrl = false
        while (true) {
            // A song heard around the phone has no session of its own: the
            // session there is the player's paused song, not this one.
            // Nor does a song on another device (Mild Connect): the session here is this phone's
            // own paused player, still holding its last song's picture.
            val b = if (reading?.who == "heard" || reading?.who?.startsWith("Mild Lyrics on ") == true) null
                    else withContext(Dispatchers.IO) { runCatching { nowPlaying.coverOf() }.getOrNull() }
            if (b != null && (raw == null || !(b.width == raw.width && b.height == raw.height &&
                                               runCatching { b.sameAs(raw) }.getOrDefault(false)))) {
                raw = b
                show(withContext(Dispatchers.IO) {
                    art.keep(url.ifEmpty { tid }, b).also { kept ->
                        if (!url.startsWith("http")) reading?.meta?.let { KeptCovers.keep(context.filesDir, it.title, it.artist, kept) }
                    }
                })
            } else if (b == null && raw == null && !fromUrl) {
                fromUrl = true
                show(withContext(Dispatchers.IO) { art.get(url) })
            }
            // Nothing for the new song on the first look: the last song's
            // picture goes rather than standing in for this one.
            if (!shown) { cover = null; wall = null; palette = FALLBACK_PALETTE }
            val secs = (System.nanoTime() - start) / 1e9
            if (secs > 12) break
            kotlinx.coroutines.delay(if (secs < 3) 400 else 1500)
        }
    }
    // The animated cover's own colours where one is showing for this song.
    val moving = Motion.palette?.takeIf { (k, _) ->
        reading?.meta?.let { k == Motion.songKey(it.artist, it.album, it.title) } == true }?.second
    return Cover(cover, wall, moving ?: palette)
}

/** What a cover gives the screen: the picture, the wall, and its colours. */
data class Cover(
    val bitmap: Bitmap?,
    val wall: Bitmap?,
    val palette: List<androidx.compose.ui.graphics.Color>,
)
