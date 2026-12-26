package lyrics.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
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
                   val length: Double = 0.0, val track: Track? = null,
                   /** The playlist of the reader's own it was opened from (its id), and its row there. */
                   val from: Pair<String, lyrics.player.ListSong>? = null,
                   val spotify: String = "")

fun Track.ref(art: String? = null) = SongRef(title, artist, album, art, length, this)
fun SpTrack.ref() = SongRef(title, artist, album, art.ifEmpty { null }, length, spotify = uri.substringAfter("spotify:track:", ""))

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
fun SongMenuHost(queue: Queue, kinds: Kinds, nav: Nav, likes: Likes, playIn: String, nowTitle: String, nowArtist: String,
                 openLyrics: () -> Unit) {
    PlaylistHost(queue, nav, likes)
    DownloadHost()
    SmartHost(queue, kinds, nav, likes)
    EditDetailsHost(queue, likes, kinds)
    val ref = SongMenu.open ?: return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun close() { SongMenu.open = null }
    fun track() = ref.track ?: queue.trackFor(Queue.Named(ref.title, ref.artist, ref.album, ref.length, ref.art.orEmpty()))
    val playing = ref.title.equals(nowTitle, ignoreCase = true) && ref.artist.equals(nowArtist, ignoreCase = true)
    MildSheet(onClose = ::close, color = Mild.card, overWords = false) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val art = ref.art ?: ref.track?.let { queue.artOf(it) }
            Art(ref.track?.uri ?: art, art, 96, ref.album.ifBlank { ref.title }, Modifier.size(52.dp), radius = 8.dp)
            TwoLines(ref.title, listOf(ref.artist, ref.album).filter { it.isNotBlank() }.joinToString(" · "),
                     Modifier.weight(1f).padding(start = 14.dp))
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Item(Icons.playNext, "Play next") { queue.enqueue(track(), next = true); close() }
            Item(Icons.addQueue, "Add to queue") { queue.enqueue(track(), next = false); close() }
            val listen = remember { ListenAlong.get(ctx) }
            @Suppress("UNUSED_EXPRESSION") listen.version
            if (listen.canSuggest()) Item(Icons.plus, "Suggest to the sharer") {
                close(); listen.suggest(ref.title, ref.artist, ref.length.takeIf { it > 0 } ?: ref.track?.length ?: 0.0, ref.spotify)
            }
            if (playIn != "Mild Lyrics" && (ref.track == null || ref.track.id < 0))
                Item(Icons.music, "Play in Mild Lyrics") { queue.play(track()); close() }
            Rule()
            val liked = likes.has(ref.title, ref.artist)
            Item(if (liked) Icons.heartFilled else Icons.heart, if (liked) "Remove from Liked songs" else "Like") {
                likes.toggle(ref.title, ref.artist, ref.album); close()
            }
            Item(Icons.plus, "Add to playlist") { close(); PlaylistMenu.adding = listOf(ref.listSong(queue)) }
            downloadRow(queue, nav, ref, ::close)?.let { (icon, label, go) -> Item(icon, label, go) }
            ref.from?.let { (id, song) -> Item(Icons.close, "Remove from this playlist") { close(); Mine.remove(id, song) } }
            Rule()
            if (ref.artist.isNotBlank()) Item(Icons.user, "Go to artist") { close(); openArtist(nav, queue, ref.artist) }
            if (ref.album.isNotBlank()) Item(Icons.disc, "Go to album") { close(); openAlbum(nav, queue, ref.album, ref.artist) }
            Item(Icons.lyricsBubble, if (playing) "Open lyrics" else "Play with lyrics") {
                if (!playing) queue.play(track())
                close(); openLyrics()
            }
            Item(Icons.shuffle, "Make a queue from this song") { queue.play(track()); close() }
            if (FileCare.editable(ref.track)) Item(Icons.pencil, "Edit details") { close(); FileCare.editing = ref.track }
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
