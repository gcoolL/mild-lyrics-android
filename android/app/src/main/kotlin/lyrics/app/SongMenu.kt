package lyrics.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import lyrics.player.Track

/** A song a menu is about: one on this phone or streamed ([track]), or one known only by name. */
data class SongRef(val title: String, val artist: String, val album: String = "", val art: String? = null,
                   val length: Double = 0.0, val track: Track? = null)

fun Track.ref(art: String? = null) = SongRef(title, artist, album, art, length, this)
fun SpTrack.ref() = SongRef(title, artist, album, art.ifEmpty { null }, length)

/** The one song menu, opened from any list: a long press, or the ⋯ at a row's end. */
object SongMenu {
    var open by mutableStateOf<SongRef?>(null)
}

/**
 * The desktop's song context menu (`ctx_items` for a track), as a sheet:
 * queue it, play it here, like it, go to its artist or album, open its words,
 * or make a queue from it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun SongMenuHost(queue: Queue, nav: Nav, likes: Likes, playIn: String, nowTitle: String, nowArtist: String,
                 openLyrics: () -> Unit) {
    val ref = SongMenu.open ?: return
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun close() { SongMenu.open = null }
    fun track() = ref.track ?: queue.trackFor(Queue.Named(ref.title, ref.artist, ref.album, ref.length, ref.art.orEmpty()))
    val playing = ref.title.equals(nowTitle, ignoreCase = true) && ref.artist.equals(nowArtist, ignoreCase = true)
    ModalBottomSheet(onDismissRequest = ::close, sheetState = state,
        modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars), containerColor = Mild.card) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val art = ref.art ?: ref.track?.let { queue.artOf(it) }
            Art(ref.track?.uri ?: art, art, 96, ref.album.ifBlank { ref.title }, Modifier.size(52.dp), radius = 8.dp)
            TwoLines(ref.title, listOf(ref.artist, ref.album).filter { it.isNotBlank() }.joinToString(" · "),
                     Modifier.weight(1f).padding(start = 14.dp))
        }
        Column(Modifier.padding(bottom = 24.dp)) {
            Item(Icons.playNext, "Play next") { queue.enqueue(track(), next = true); close() }
            Item(Icons.addQueue, "Add to queue") { queue.enqueue(track(), next = false); close() }
            if (playIn != "Mild Lyrics" && (ref.track == null || ref.track.id < 0))
                Item(Icons.music, "Play in Mild Lyrics") { queue.play(track()); close() }
            Rule()
            val liked = likes.has(ref.title, ref.artist)
            Item(if (liked) Icons.heartFilled else Icons.heart, if (liked) "Remove from Liked songs" else "Like") {
                likes.toggle(ref.title, ref.artist, ref.album); close()
            }
            Rule()
            if (ref.artist.isNotBlank()) Item(Icons.user, "Go to artist") { close(); openArtist(nav, queue, ref.artist) }
            if (ref.album.isNotBlank()) Item(Icons.disc, "Go to album") { close(); openAlbum(nav, queue, ref.album, ref.artist) }
            Item(Icons.lyricsBubble, if (playing) "Open lyrics" else "Play with lyrics") {
                if (!playing) queue.play(track())
                close(); openLyrics()
            }
            Item(Icons.shuffle, "Make a queue from this song") { queue.play(track()); close() }
        }
    }
}

@Composable
private fun Item(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, 20.dp, Mild.t(0.8f))
        Text(label, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp))
    }
}

@Composable
private fun Rule() = Box(Modifier.padding(horizontal = 22.dp, vertical = 4.dp).fillMaxWidth().height(1.dp)
    .background(Mild.t(0.08f)))
