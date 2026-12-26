package lyrics.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import lyrics.player.Lists
import lyrics.player.Track
import lyrics.player.Twice
import lyrics.tags.readSong
import lyrics.tags.said
import lyrics.tags.writeSong
import java.io.File
import java.io.RandomAccessFile

/**
 * The phone's own music files looked after: a file's title, artist, album and cover edited, and
 * songs that are there twice listed. No file is ever deleted. The desktop's `file_care.py`.
 */
@UnstableApi
object FileCare {
    val FIELDS = linkedMapOf("title" to "Title", "artist" to "Artist", "album" to "Album")
    /** The song whose details are being edited. */
    var editing by mutableStateOf<Track?>(null)

    fun editable(t: Track?) = t != null && t.id >= 0 && t.uri.startsWith("content://")

    /**
     * [t]'s file with [new] fields ("" takes one out) and [cover] (empty takes it out, null leaves
     * it), beside it in the app's own folder and read back; every other tag stays. Blocking.
     */
    fun made(ctx: Context, t: Track, new: Map<String, String>, cover: ByteArray?): File {
        val out = File(ctx.cacheDir, "edit-${t.id}")
        ctx.contentResolver.openFileDescriptor(Uri.parse(t.uri), "r")!!.let { fd ->
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { from ->
                val was = readSong(from.channel, t.length) ?: throw IllegalArgumentException("this kind of file cannot be read")
                RandomAccessFile(out, "rw").use { writeSong(from.channel, it.channel, new, cover) }
                val got = RandomAccessFile(out, "r").use { readSong(it.channel, t.length) }
                val back = got != null && new.all { (k, v) -> got.names[k].orEmpty() == v } && Math.abs(got.length - was.length) <= 0.5
                if (!back) { out.delete(); throw IllegalStateException("the file did not read back as written, so it was left as it was") }
            }
        }
        return out
    }

    /** [made] into the song's file. What was there stays beside it until all of it is in. Blocking. */
    fun put(ctx: Context, t: Track, made: File) {
        val uri = Uri.parse(t.uri)
        val old = File(ctx.filesDir, "before-edit-${t.id}")
        fun copy(from: File) = ctx.contentResolver.openFileDescriptor(uri, "rwt")!!.let { fd ->
            ParcelFileDescriptor.AutoCloseOutputStream(fd).use { out -> from.inputStream().use { it.copyTo(out, 1 shl 16) }; out.fd.sync() }
        }
        ctx.contentResolver.openInputStream(uri)!!.use { a -> old.outputStream().use { a.copyTo(it, 1 shl 16) } }
        try { copy(made) } catch (e: Throwable) {
            runCatching { copy(old) }.onSuccess { old.delete() }
            throw e
        }
        old.delete()
        made.delete()
    }

    /** Android reads the file's new names; [then] on some thread once it has. */
    fun scan(ctx: Context, t: Track, then: () -> Unit) {
        if (t.path.isEmpty()) then() else android.media.MediaScannerConnection.scanFile(ctx, arrayOf(t.path), null) { _, _ -> then() }
    }

    /** A picked picture as a JPEG or PNG no wider than players expect, or null. */
    fun picture(raw: ByteArray): ByteArray? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(raw, 0, raw.size, it) }
        val most = maxOf(size.outWidth, size.outHeight)
        if (most <= 0) return null
        if (most <= 1600 && size.outMimeType in setOf("image/jpeg", "image/png")) return raw
        var by = 1
        while (most / (by * 2) >= 1600) by *= 2
        val b = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = by }) ?: return null
        val k = 1600f / maxOf(b.width, b.height)
        val fit = if (k >= 1f) b else Bitmap.createScaledBitmap(b, Math.round(b.width * k), Math.round(b.height * k), true)
        return java.io.ByteArrayOutputStream().also { fit.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    }
}

private fun say(ctx: Context, text: String) = android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_LONG).show()

/** A file's details, to change: what saving does to the file is said first. */
@UnstableApi
@Composable
fun EditDetailsHost(queue: Queue, likes: Likes, kinds: Kinds) {
    val t = FileCare.editing ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun close() { FileCare.editing = null }
    val own by produceState<lyrics.tags.SongFile?>(null, t) {
        value = withContext(Dispatchers.IO) { FileWords.open(ctx, t.uri, t.length) }
        if (value?.kind.isNullOrEmpty()) { say(ctx, "Details cannot be written into this kind of file"); close() }
    }
    val file = own ?: return
    // The names on screen, which may be better than the file's own.
    val text = remember(t) { mutableStateMapOf("title" to t.title, "artist" to t.artist.takeIf { it != "<unknown>" }.orEmpty(), "album" to t.album.takeIf { it != "<unknown>" }.orEmpty()) }
    var cover by remember(t) { mutableStateOf<ByteArray?>(null) }
    var busy by remember(t) { mutableStateOf(false) }
    val new = FileCare.FIELDS.keys.associateWith { text[it].orEmpty().trim() }.filter { (k, v) -> v != file.names[k].orEmpty() }
    val says = new.map { (k, v) -> "${FileCare.FIELDS[k]}: ${file.names[k].orEmpty().ifEmpty { "(none)" }}  →  ${v.ifEmpty { "(none)" }}" } +
        listOfNotNull(cover?.let { if (it.isEmpty()) "Cover: taken out" else "Cover: a new picture" })
    val img by produceState<Bitmap?>(null, cover, file) {
        value = withContext(Dispatchers.IO) { (cover ?: file.cover)?.takeIf { it.isNotEmpty() }?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } }
    }

    var made by remember(t) { mutableStateOf<File?>(null) }
    fun fail(e: Throwable) { busy = false; made?.delete(); say(ctx, "Not changed: ${e.message ?: "the file could not be written"}") }
    fun write() {
        val from = made ?: return
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { FileCare.put(ctx, t, from) } }.onFailure { fail(it); return@launch }
            val title = text["title"].orEmpty().trim(); val artist = text["artist"].orEmpty().trim(); val album = text["album"].orEmpty().trim()
            // Playlists and the heart follow it to its new names.
            // ... unless another copy still goes by the old ones.
            val key = Lists.songKey(t.title, t.artist)
            if (queue.tracks.none { it.id != t.id && Lists.songKey(it.title, it.artist) == key }) {
                Mine.load(ctx)
                Mine.renamed(key, title, artist, album)
                likes.renamed(t.title, t.artist, title, artist, album)
            }
            FileCare.scan(ctx.applicationContext, t) {
                queue.stationRef.edited(t.id)
                android.os.Handler(android.os.Looper.getMainLooper()).post { Thumbs.trim(80); kinds.forget(); queue.rescan() }
            }
            say(ctx, "The file's details are changed")
            close()
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) write() else { busy = false; made?.delete() }
    }
    val permit = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) write() else { busy = false; made?.delete() } }
    fun save() {
        if (queue.playing?.id == t.id || queue.following?.id == t.id) { say(ctx, "It's playing or up next. Change it later"); return }
        busy = true
        scope.launch {
            made = runCatching { withContext(Dispatchers.IO) { FileCare.made(ctx, t, new, cover) } }.getOrElse { fail(it); return@launch }
            val uri = Uri.parse(t.uri)
            // A file another app put there: Android asks the reader first.
            val no = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openFileDescriptor(uri, "rw")!!.close() }.exceptionOrNull() }
            when {
                no == null -> write()
                Build.VERSION.SDK_INT >= 30 && no is SecurityException ->
                    ask.launch(IntentSenderRequest.Builder(MediaStore.createWriteRequest(ctx.contentResolver, listOf(uri)).intentSender).build())
                Build.VERSION.SDK_INT == 29 && no is android.app.RecoverableSecurityException -> ask.launch(IntentSenderRequest.Builder(no.userAction.actionIntent.intentSender).build())
                Build.VERSION.SDK_INT < 29 && no is SecurityException -> permit.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else -> fail(no)
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u ->
        if (u != null) scope.launch {
            val raw = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() }.let(FileCare::picture) }.getOrNull() }
            if (raw == null) say(ctx, "That picture could not be read") else cover = raw
        }
    }
    MildSheet(onClose = ::close, color = Mild.card, overWords = false) {
        Column(Modifier.imePadding()) {
            Row(Modifier.padding(start = 22.dp, end = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Edit details", color = Mild.t, fontSize = 20.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                SmallButton("Change the file", primary = true, enabled = says.isNotEmpty() && !busy) { save() }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val shape = RoundedCornerShape(10.dp)
                    val at = img
                    if (at != null) Image(at.asImageBitmap(), "Cover", Modifier.size(84.dp).clip(shape), contentScale = ContentScale.Crop)
                    else Box(Modifier.size(84.dp).clip(shape).background(Mild.t(0.08f)), contentAlignment = Alignment.Center) { Text("No cover", color = Mild.t(0.55f), fontSize = 12.5.sp) }
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(Modifier.padding(start = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Choose a cover") { pick.pick(ctx, "image/*") }
                        if (img != null) SmallButton("No cover") { cover = ByteArray(0) }
                    }
                }
                for ((k, label) in FileCare.FIELDS) Column {
                    FieldLabel(label)
                    MildField(text[k].orEmpty(), { text[k] = it }, label)
                }
                Text(if (says.isEmpty()) "Nothing changed yet." else "Changes in the file:\n" + says.joinToString("\n"), color = Mild.t(0.72f), fontSize = 13.5.sp, lineHeight = 19.sp,
                     fontWeight = FontWeight.Medium)
                Text(t.path, color = Mild.t(0.42f), fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 24.dp))
            }
        }
    }
}

/** Songs that are on this phone more than once; a tap opens a copy's menu. */
@UnstableApi
@Composable
fun TidyPage(queue: Queue, bottom: Dp) {
    val ctx = LocalContext.current
    class Copy(val t: Track, val sub: String)
    class Group(val copies: List<Copy>, val same: Boolean)
    val got by produceState<List<Group>?>(null, queue.tracks) {
        value = withContext(Dispatchers.IO) {
            Twice.of(queue.tracks).map { g ->
                Group(g.map { t ->
                    val f = File(t.path)
                    val s = t.length.toInt()
                    Copy(t, listOf("%d:%02d".format(s / 60, s % 60), FileWords.open(ctx, t.uri, t.length)?.sound.said(), "%.1f MB".format(f.length() / 1e6), f.parent.orEmpty().substringAfter("/0/"))
                        .filter { it.isNotEmpty() }.joinToString(" · "))
                }, Twice.sameFile(g))
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
        item {
            Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp)) {
                Text("Tidy local music", color = Mild.t, fontSize = 26.sp, fontWeight = FontWeight.Black, lineHeight = 32.sp)
                val n = got?.size
                Text(when (n) { null -> "Looking through your music…"; 0 -> "No song is on this phone more than once."
                                1 -> "1 song is on this phone more than once."; else -> "%,d songs are on this phone more than once.".format(n) } + if (n != null && n > 0) " Nothing is deleted here." else "",
                     color = Mild.t(0.62f), fontSize = 14.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 3.dp))
            }
        }
        itemsIndexed(got.orEmpty()) { _, g ->
            Panel(Modifier.padding(horizontal = 6.dp, vertical = 6.dp)) {
                TwoLines(g.copies[0].t.title, listOf(g.copies[0].t.artist.takeIf { it != "<unknown>" }.orEmpty(), "${g.copies.size} files" + if (g.same) ", exactly the same" else "")
                    .filter { it.isNotEmpty() }.joinToString(" · "), Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp))
                for (c in g.copies) {
                    PanelRule()
                    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "More for this file") { SongMenu.open = c.t.ref(queue.artOf(c.t)) }.padding(horizontal = 14.dp, vertical = 9.dp)) {
                        Text(File(c.t.path).name, color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp)
                        Text(c.sub, color = Mild.t(0.55f), fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp)
                    }
                }
            }
        }
    }
}
