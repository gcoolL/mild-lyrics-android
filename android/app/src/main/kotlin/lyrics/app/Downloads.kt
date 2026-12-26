package lyrics.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.RandomAccessFile
import lyrics.player.Autoplay
import lyrics.player.Filing
import lyrics.player.Net
import lyrics.player.Station
import lyrics.tags.endingOf
import lyrics.tags.webmToOpus
import lyrics.tags.writeSong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Songs downloaded to Music/Mild Lyrics, with their names, covers and lyrics: the desktop's
 * `downloads.py`. Nothing is encoded again: a WebM's Opus is moved into an .opus file as it is.
 */
@UnstableApi
object Downloads {
    /** Songs in hand together: each is mostly waiting on lookups. */
    private const val AT_ONCE = 3
    /** Songs in one go from which the size is said first. */
    const val BIG = 25
    /** What a song takes, about, kbps. */
    const val RATE = 160
    private const val WAIT_MS = 2000L
    private const val READ_MS = 10_000L

    private class Hand(val song: Queue.Named, @Volatile var part: Float = 0f)

    private lateinit var ctx: Context
    private lateinit var station: Station
    private val lock = Any()
    private val todo = ArrayDeque<Queue.Named>()
    private val hand = LinkedHashMap<Int, Hand>()
    private var stop = false
    private var saved = 0

    /** Bumped on every change a screen should redraw for. */
    var rev by mutableIntStateOf(0)
        private set
    @Volatile var done = 0
        private set
    @Volatile var total = 0
        private set
    /** Waiting for a connection. */
    @Volatile var held = false
        private set
    var failed by mutableStateOf<List<Pair<Queue.Named, String>>>(emptyList())
        private set
    val running: Boolean get() = synchronized(lock) { hand.isNotEmpty() || todo.isNotEmpty() }
    /** The first song in hand, and how many more there are. */
    val now: Pair<Queue.Named, Int>? get() = synchronized(lock) { hand.values.firstOrNull()?.let { it.song to hand.size - 1 } }
    /** How many songs have come, the ones in hand in part. */
    val come: Float get() = synchronized(lock) { done + hand.values.sumOf { it.part.toDouble() }.toFloat() }

    /** A song's lyrics as LRC, to put in its file, or "". Set by the screen that asks the sources. */
    @Volatile var words: ((title: String, artist: String, album: String, length: Double) -> String)? = null

    /** Reads the library again once songs have come; the station's own where no screen is up. */
    @Volatile var landed: () -> Unit = { station.rescan() }
    private var readAt = 0L

    /** Told, on a worker's thread, when a run is over: songs saved, songs that failed. */
    @Volatile var over: (Int, Int) -> Unit = { _, _ -> }

    fun init(context: Context) {
        if (::ctx.isInitialized) return
        ctx = context.applicationContext
        station = Station.get(ctx)
    }

    private fun key(t: Queue.Named) = t.stream.ifEmpty { Autoplay.norm(t.title) + "|" + t.title.lowercase() + "|" + t.artist.lowercase() }
    fun waiting(t: Queue.Named): Boolean = synchronized(lock) { val k = key(t); todo.any { key(it) == k } || hand.values.any { key(it.song) == k } }
    /** How much of a song in hand has come, or null where it is not. */
    fun partOf(t: Queue.Named): Float? = synchronized(lock) { val k = key(t); hand.values.firstOrNull { key(it.song) == k }?.part }

    /** Whether the phone lets songs be saved without asking first. */
    fun allowed(): Boolean = Build.VERSION.SDK_INT >= 29 ||
        ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Queue songs not queued yet; how many were. */
    fun add(songs: List<Queue.Named>): Int {
        val new = songs.distinctBy(::key).filter { !waiting(it) }
        if (new.isEmpty()) return 0
        synchronized(lock) {
            if (hand.isEmpty()) { done = 0; total = 0; saved = 0; stop = false }
            val keys = new.map(::key).toSet()
            failed = failed.filter { key(it.first) !in keys }
            todo.addAll(new)
            total += new.size
            for (lane in 0 until AT_ONCE) if (lane !in hand && todo.isNotEmpty()) {
                hand[lane] = Hand(todo.removeFirst())
                Thread({ run(lane) }, "download-$lane").apply { isDaemon = true; start() }
            }
        }
        keep()
        rev++
        runCatching { androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) }
            .onFailure { android.util.Log.w("MildDownload", "no service: $it") }
        return new.size
    }

    fun cancel() { synchronized(lock) { todo.clear(); stop = true }; keep(); rev++ }

    fun retry() { val again = failed.map { it.first }; failed = emptyList(); add(again) }
    fun forgetFailed() { failed = emptyList(); rev++ }

    // ---- across a restart --------------------------------------------------

    private val left get() = File(ctx.filesDir, "downloads-left.json")

    /** The songs in hand and still to come, written down for [resume]. */
    private fun keep() = synchronized(left.path.intern()) {
        val songs = synchronized(lock) { hand.values.map { it.song } + todo }
        runCatching {
            if (songs.isEmpty()) { left.delete(); return@runCatching }
            val a = JSONArray()
            for (s in songs) a.put(JSONObject().put("t", s.title).put("a", s.artist).put("l", s.album).put("len", s.length).put("art", s.art).put("s", s.stream))
            val tmp = File(left.path + ".tmp")
            tmp.writeText(a.toString()); tmp.renameTo(left)
        }
        Unit
    }

    /** The songs a closed app left unsaved, queued again; how many. */
    fun resume(): Int {
        if (running || !allowed()) return 0
        work.listFiles()?.forEach { it.delete() }
        val a = runCatching { JSONArray(left.readText()) }.getOrNull() ?: return 0
        return add((0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("t").isNotEmpty() }.map {
            Queue.Named(it.optString("t"), it.optString("a"), it.optString("l"), it.optDouble("len", 0.0), it.optString("art"), it.optString("s"))
        })
    }

    // ---- one lane ----------------------------------------------------------

    private class Stopped : Exception()

    private fun run(lane: Int) {
        while (true) {
            val h = synchronized(lock) { hand.getValue(lane) }
            rev++
            var again = false
            if (online(false)) try {
                one(h)
                synchronized(lock) { saved++ }
            } catch (e: Stopped) {
            } catch (e: Throwable) {
                // The connection went, not the song: once it is back.
                if (!Net.up && e !is OutOfMemoryError) again = online(true)
                else {
                    android.util.Log.w("MildDownload", "${h.song.title}: $e")
                    synchronized(lock) {
                        failed = failed + (h.song to why(e))
                        // A full phone fails the rest alike.
                        if (full(e)) { failed = failed + todo.map { it to why(e) }; todo.clear() }
                    }
                }
            }
            if (again) { h.part = 0f; continue }
            val last = synchronized(lock) {
                done++
                if (!stop && todo.isNotEmpty()) { hand[lane] = Hand(todo.removeFirst()); null }
                else { hand.remove(lane); hand.isEmpty() }
            }
            keep()
            rev++
            // A long run shows its songs as they come, a few seconds apart.
            val t = android.os.SystemClock.elapsedRealtime()
            if (last == true || t - readAt > READ_MS) { readAt = t; landed() }
            if (last == null) continue
            if (last) over(saved, failed.size)
            return
        }
    }

    /** Waits until there is a connection ([down]: one that answers); false once cancelled. */
    private fun online(down: Boolean): Boolean {
        while (!stop && (station.offline || down && !Net.up)) {
            if (!held) { held = true; rev++ }
            Thread.sleep(WAIT_MS)
        }
        if (held) { held = false; rev++ }
        return !stop
    }

    private fun full(e: Throwable) = generateSequence(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() || "No space left" in it.message.orEmpty() }
    private fun why(e: Throwable): String = if (full(e)) "the phone is full" else e.message?.take(140)?.ifBlank { null } ?: e.javaClass.simpleName

    private val work get() = File(ctx.cacheDir, "downloads").apply { mkdirs() }

    /** One song, looked up, fetched, tagged and moved into place. */
    private fun one(h: Hand) {
        val song = h.song
        val dz = runCatching { Catalogue.recording(song.title, song.artist, song.length) }.getOrNull()
        val title = Filing.ownTitle(song.title, dz?.title.orEmpty())
        // The album it was downloaded from, else the recording's own.
        val album = song.album.ifEmpty { dz?.album.orEmpty().replace(Regex("\\s-\\s(single|ep)$", RegexOption.IGNORE_CASE), "") }
        val (dir, name) = Filing.place(title, song.artist, album)
        if (Shelf.has(ctx, dir, name)) return
        val at = File(work, "${System.nanoTime()}")
        val files = mutableListOf(at)
        fun file(end: String) = File(at.path + end).also { files.add(it) }
        try {
            val t = station.streamed.values.firstOrNull { it.uri == song.stream } ?: lyrics.player.streamedTrack(
                key = song.stream.ifEmpty { song.title + song.artist }, title = song.title, artist = song.artist, album = song.album, length = song.length,
                uri = song.stream.ifEmpty { "${Station.FIND}${song.title}\u0001${song.artist}" })
            station.copySong(t, at) { got, of ->
                if (stop) throw Stopped()
                val part = if (of > 0) 0.9f * got / of else 0f
                if (part - h.part >= 0.02f) { h.part = part; rev++ }
            }
            var raw = at
            var end = at.inputStream().use { s -> endingOf(ByteArray(16).also { s.read(it) }) }
            if (end == ".webm") {
                raw = file(".opus"); end = ".opus"
                open(at) { a -> open(raw, true) { b -> webmToOpus(a, b) } }
            }
            if (end.isEmpty()) throw java.io.IOException("the stream is no song file")
            h.part = 0.93f; rev++
            val cover = listOf(song.art, dz?.art.orEmpty()).firstNotNullOfOrNull { u -> if (u.isEmpty()) null else runCatching { picture(u) }.getOrNull() }
            val lrc = runCatching { words?.invoke(title, song.artist, album, song.length.takeIf { it > 0 } ?: dz?.length ?: 0.0) }.getOrNull().orEmpty()
            if (stop) throw Stopped()
            val made = file(".made")
            val names = mapOf("title" to title, "artist" to song.artist, "album" to album, "isrc" to dz?.isrc.orEmpty(), "lyrics" to lrc)
            runCatching { open(raw) { a -> open(made, true) { b -> writeSong(a, b, names.filterValues { it.isNotEmpty() }, cover) } } }
                .onFailure { android.util.Log.w("MildDownload", "no tags: $it"); raw.copyTo(made, overwrite = true) }
            Shelf.put(ctx, made, dir, name, end, names)
        } finally { files.forEach { it.delete() } }
    }

    private fun <T> open(f: File, write: Boolean = false, use: (java.nio.channels.FileChannel) -> T): T =
        RandomAccessFile(f, if (write) "rw" else "r").use { use(it.channel) }

    private fun picture(url: String): ByteArray? {
        val raw = if (url.startsWith("content:") || url.startsWith("file:")) ctx.contentResolver.openInputStream(Uri.parse(url))!!.use { it.readBytes() }
        else {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        }
        // As the tags name it, a JPEG or a PNG: anything else (WebP) is made into one.
        val known = raw.size > 4 && (raw[0] == 0xff.toByte() && raw[1] == 0xd8.toByte() || raw[1] == 'P'.code.toByte() && raw[2] == 'N'.code.toByte())
        if (known) return raw
        val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
        return java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    }

    /** The folder downloads are in, as the phone keeps its songs. */
    private object Shelf {
        private val base = "${Environment.DIRECTORY_MUSIC}/${Filing.FOLDER}/"
        private val songs = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        private val ENDS = listOf(".opus", ".m4a", ".mp3")

        @Suppress("DEPRECATION")
        private fun old(dir: String) = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "${Filing.FOLDER}/$dir")

        fun has(ctx: Context, dir: String, name: String): Boolean {
            if (Build.VERSION.SDK_INT < 29) return ENDS.any { File(old(dir), name + it).exists() }
            return ctx.contentResolver.query(songs, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} IN (?, ?, ?)",
                arrayOf("$base$dir/") + ENDS.map { name + it }, null)?.use { it.count > 0 } == true
        }

        fun put(ctx: Context, from: File, dir: String, name: String, end: String, names: Map<String, String>) {
            if (Build.VERSION.SDK_INT < 29) {
                val to = File(old(dir).apply { mkdirs() }, name + end)
                from.copyTo(to, overwrite = true)
                android.media.MediaScannerConnection.scanFile(ctx, arrayOf(to.path), null, null)
                return
            }
            val row = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name + end)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$base$dir/")
                put(MediaStore.MediaColumns.MIME_TYPE, android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(end.drop(1))
                    ?: mapOf(".opus" to "audio/ogg", ".m4a" to "audio/mp4")[end] ?: "audio/mpeg")
                put(MediaStore.Audio.Media.TITLE, names["title"])
                put(MediaStore.Audio.Media.ARTIST, names["artist"])
                put(MediaStore.Audio.Media.ALBUM, names["album"])
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val to = ctx.contentResolver.insert(songs, row) ?: throw java.io.IOException("the phone's Music folder cannot be written to")
            try {
                ctx.contentResolver.openOutputStream(to)!!.use { out -> from.inputStream().use { it.copyTo(out, 1 shl 16) } }
                ctx.contentResolver.update(to, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                runCatching { ctx.contentResolver.delete(to, null, null) }
                throw e
            }
        }
    }
}

/** Keeps the app up while songs download, with how far it is and a way to stop. */
@UnstableApi
class DownloadService : Service() {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var shown = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Downloads.init(this)
        if (intent?.action == STOP) Downloads.cancel()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, made(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(ID, made())
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        main.removeCallbacks(tick)
        main.post(tick)
        return START_NOT_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!Downloads.running) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
            val now = "${(Downloads.come * 50).toInt()} ${Downloads.held} ${Downloads.now?.first?.title}"
            if (now != shown) { shown = now; getSystemService(NotificationManager::class.java).notify(ID, made()) }
            main.postDelayed(this, 1000)
        }
    }

    private fun made(): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(downloadSaid()).setContentText(Downloads.now?.first?.let { listOf(it.title, it.artist).filter(String::isNotBlank).joinToString(" · ") })
            .setProgress(1000, (1000 * Downloads.come / Downloads.total.coerceAtLeast(1)).toInt(), Downloads.held)
            .setContentIntent(open).addAction(Notification.Action.Builder(null, "Cancel", stop).build()).build()
    }

    /** Android lets this kind of work run six hours a day; what is left goes on when the app is next opened. */
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() { main.removeCallbacks(tick); super.onDestroy() }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 71
        private const val STOP = "stop"
    }
}

/** How far the run of downloads is, in words. */
@UnstableApi
fun downloadSaid(): String = when {
    Downloads.held -> "Waiting for a connection"
    Downloads.total > 1 -> "Downloading ${minOf(Downloads.come.toInt() + 1, Downloads.total)} of ${Downloads.total}"
    else -> "Downloading ${(Downloads.come * 100).toInt().coerceIn(0, 100)}%"
}
