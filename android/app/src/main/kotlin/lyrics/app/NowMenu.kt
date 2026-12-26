package lyrics.app

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * What the Now Playing dots open: the song first (its people, its page, the
 * queue), then the words (where they came from, and every way to fix them),
 * then how they are drawn, then which player is followed. Line-level things
 * -- copy this line, share it, its romanisation -- stay on a held line.
 */
class NowMenu(
    val title: String, val artist: String, val album: String, val cover: Bitmap?,
    val liked: Boolean, val onLike: () -> Unit,
    val onArtist: () -> Unit, val onAlbum: () -> Unit, val onSongPage: () -> Unit, val onQueue: () -> Unit,
    val onShareSong: () -> Unit, val onPlaylist: () -> Unit,
    /** One line on where the words came from; [detail] is what each source said. */
    val status: String, val detail: String, val timedBy: String,
    val hasWords: Boolean, val hasDoc: Boolean,
    val onEdit: () -> Unit, val onSearch: () -> Unit, val onReload: () -> Unit, val onCopyAll: () -> Unit,
    val onSave: () -> Unit, val onImport: () -> Unit,
    val reviewCount: Int, val onReview: () -> Unit,
    /** The person who timed this sync, and whether they are on the prefer / refuse lists. */
    val maker: String, val preferred: Boolean, val refused: Boolean,
    val onPrefer: () -> Unit, val onRefuse: () -> Unit,
    val mode: String, val onLook: () -> Unit,
    val onTiming: () -> Unit, val onGestures: () -> Unit,
    val following: String, val players: () -> List<Triple<String, String, Boolean>>, val current: String,
    val pinned: Boolean, val onPin: (String) -> Unit,
    val onReport: () -> Unit, val onSettings: () -> Unit,
    /** The listening extras: loop, games, sleep, speed, recognise. */
    val extras: List<MenuEntry> = emptyList(),
    /** Swaps a file's own lyrics and the sources', where the file has some. */
    val fileWords: MenuEntry? = null,
)

/** One row the caller adds to a menu. */
class MenuEntry(val icon: ImageVector, val label: String, val sub: String? = null, val onClick: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowMenuSheet(m: NowMenu, onClose: () -> Unit) {
    fun go(f: () -> Unit) = { onClose(); f() }
    MildSheet(onClose = onClose, color = Mild.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            // The song, as the song menu shows it, with its heart.
            Row(Modifier.padding(start = 20.dp, end = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val bmp = remember(m.cover) { m.cover?.asImageBitmap() }
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Mild.t(0.08f))) {
                    if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                TwoLines(m.title.ifEmpty { "Nothing playing" },
                         listOf(m.artist, m.album).filter { it.isNotBlank() }.joinToString(" · "),
                         Modifier.weight(1f).padding(start = 14.dp))
                if (m.title.isNotEmpty())
                    RoundIcon(if (m.liked) Icons.heartFilled else Icons.heart, if (m.liked) "Remove from Liked songs" else "Like",
                              glyph = 22.dp, tint = if (m.liked) Mild.t else Mild.t(0.8f), onClick = m.onLike)
            }

            if (m.title.isNotEmpty()) {
                Group("Song")
                if (m.artist.isNotBlank()) Item(Icons.user, "Go to artist", m.artist, onClick = go(m.onArtist))
                if (m.album.isNotBlank()) Item(Icons.disc, "Go to album", m.album, onClick = go(m.onAlbum))
                Item(Icons.info, "Song page and credits", null, onClick = go(m.onSongPage))
                Item(Icons.queue, "Up next", null, onClick = go(m.onQueue))
                Item(Icons.plus, "Add to playlist", null, onClick = go(m.onPlaylist))
                Item(Icons.share, "Share song", null, onClick = go(m.onShareSong))

                Group("Lyrics")
                Status(m)
                Item(Icons.pencil, if (m.hasDoc) "Edit lyrics" else "Write lyrics", null, onClick = go(m.onEdit))
                Item(Icons.search, "Search by hand", "When the song's name is not what it is called", onClick = go(m.onSearch))
                Item(Icons.refresh, "Ask the sources again", null, onClick = go(m.onReload))
                m.fileWords?.let { e -> Item(e.icon, e.label, e.sub, onClick = go(e.onClick)) }
                if (m.reviewCount > 0) Item(Icons.flag, "Check the timing",
                    "${m.reviewCount} place${if (m.reviewCount == 1) "" else "s"} that may be off", onClick = go(m.onReview))
                if (m.hasWords) Item(Icons.copy, "Copy all lyrics", null, onClick = go(m.onCopyAll))
                if (m.hasDoc) Item(Icons.download, "Save as .ttml", null, onClick = go(m.onSave))
                Item(Icons.upload, "Use a lyrics file", "A .ttml, .lrc or .json from this phone", onClick = go(m.onImport))
                if (m.maker.isNotEmpty()) {
                    Item(if (m.preferred) Icons.check else Icons.thumbUp,
                         if (m.preferred) "Stop preferring ${m.maker}" else "Prefer ${m.maker}'s syncs", null, onClick = go(m.onPrefer))
                    Item(Icons.ban, if (m.refused) "Stop refusing ${m.maker}" else "Refuse ${m.maker}'s syncs", null, onClick = go(m.onRefuse))
                }
            }

            if (m.extras.isNotEmpty()) {
                Group("Listen")
                for (e in m.extras) Item(e.icon, e.label, e.sub, onClick = go(e.onClick))
            }

            Group("View")
            Item(Icons.palette, "Look", styleName(m.mode) + " · size, romanisation, colours", onClick = go(m.onLook))
            Item(Icons.sliders, "Timing", "Nudge the words earlier or later", onClick = go(m.onTiming))
            Item(Icons.hand, "Gestures", null, onClick = go(m.onGestures))

            Group("Player")
            var picking by remember { mutableStateOf(false) }
            Item(Icons.speaker, m.following + if (m.pinned) " (pinned)" else "", "Which player the words follow",
                 trailing = if (picking) Icons.chevronDown else Icons.chevronRight) { picking = !picking }
            AnimatedVisibility(picking) {
                val players = remember { m.players() }
                Column(Modifier.padding(start = 58.dp, end = 20.dp)) {
                    if (players.isEmpty()) Text("Nothing is playing anywhere", color = Mild.t(0.5f), fontSize = 13.sp,
                                                modifier = Modifier.padding(vertical = 8.dp))
                    for ((pkg, label, playing) in players) {
                        val mine = pkg == m.current
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { m.onPin(pkg); picking = false }
                            .padding(vertical = 9.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(label + if (playing) "" else " · paused", color = Mild.t(if (mine) 1f else 0.7f), fontSize = 14.sp,
                                 fontWeight = if (mine) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.weight(1f),
                                 maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (mine) Glyph(Icons.check, 16.dp, Mild.t)
                        }
                    }
                    if (m.pinned) Text("Follow whichever is playing", color = Mild.t(0.8f), fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { m.onPin(""); picking = false }
                            .padding(vertical = 9.dp, horizontal = 4.dp))
                }
            }
            Item(Icons.bug, "Copy a report", "Everything about why the words are what they are", onClick = go(m.onReport))
            Item(Icons.settings, "Settings", null, onClick = go(m.onSettings))
        }
    }
}

/** Where the words came from, and -- tapped -- what every source said. */
@Composable
private fun Status(m: NowMenu) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(enabled = m.detail.isNotEmpty()) { open = !open }
        .padding(start = 22.dp, end = 22.dp, top = 2.dp, bottom = 8.dp)) {
        Text(m.status, color = Mild.t(0.75f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        if (m.timedBy.isNotEmpty()) Text("Timed by ${m.timedBy}", color = Mild.t(0.55f), fontSize = 12.5.sp)
        if (open) Text(m.detail, color = Mild.t(0.5f), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Group(name: String) = Text(name.uppercase(), color = Mild.t(0.45f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
    letterSpacing = 1.sp, modifier = Modifier.padding(start = 22.dp, top = 16.dp, bottom = 4.dp))

@Composable
private fun Picks(options: List<Pair<String, String>>, picked: String, onPick: (String) -> Unit) {
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(Modifier.padding(start = 58.dp, end = 20.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((id, name) in options) {
            val on = id == picked
            Box(Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) Mild.t else Mild.t(0.08f))
                .clickable { onPick(id) }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(name, color = if (on) Mild.on else Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** One row of a menu: an icon, a label, a quieter line under it where one helps. */
@Composable
fun MenuItem(icon: ImageVector, label: String, sub: String? = null, trailing: ImageVector? = null, onClick: () -> Unit) =
    Item(icon, label, sub, trailing, onClick)

@Composable
private fun Item(icon: ImageVector, label: String, sub: String? = null, trailing: ImageVector? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, 20.dp, Mild.t(0.8f))
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(label, color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrEmpty()) Text(sub, color = Mild.t(0.55f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) Glyph(trailing, 16.dp, Mild.t(0.45f))
    }
}
