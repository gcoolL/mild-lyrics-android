package lyrics.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Album covers for the browse screens, at the sizes the plan budgets: a
 * 96 px tier for rows and a 160 px tier for grid tiles, nothing larger, and
 * a memory cache sized in bytes that [trim] empties when the system asks.
 */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** Covers that would not load, and when: tried again after [RETRY_MS], so one offline moment does not blank a cover for good. */
    private val missing = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val RETRY_MS = 120_000L
    private fun missed(key: String): Boolean {
        val at = missing[key] ?: return false
        if (System.currentTimeMillis() - at < RETRY_MS) return true
        missing.remove(key); return false
    }

    /** Whatever would not load is tried again now. */
    fun retry() = missing.clear()

    fun trim(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) cache.evictAll()
        else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) cache.trimToSize(cache.maxSize() / 2)
    }

    fun peek(key: String): Bitmap? = cache.get(key)

    /**
     * Where covers are loaded: three at a time. Every row scrolled into view
     * used to start its own decode on the shared IO pool, so a fling set off
     * dozens at once, fighting the screen for the processor. A row scrolled
     * past before its turn is cancelled before it starts.
     */
    val lane = Dispatchers.IO.limitedParallelism(3)
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun load(context: Context, trackUri: String, artUri: String, px: Int): Bitmap? {
        val key = "$artUri@$px"
        cache.get(key)?.let { return it }
        if (missed(key)) return null
        // Rows of one album share a cover: loaded once, not once per row.
        synchronized(locks.getOrPut(key) { Any() }) {
            cache.get(key)?.let { return it }
            if (missed(key)) return null
            val got = runCatching { fetch(context, trackUri, artUri, px) }.getOrNull()?.let { sized(it, px) }
            if (got == null) missing[key] = System.currentTimeMillis() else cache.put(key, got)
            return got
        }
    }

    private fun fetch(context: Context, trackUri: String, artUri: String, px: Int): Bitmap? = when {
        artUri.startsWith("https://") || artUri.startsWith("http://") -> decodeSmall(webBytes(context, artUri), px)
        // The system's thumbnail can come back several times the size asked
        // for (it keeps its own 256-512 px copies); [sized] brings it down.
        // Only a MediaStore track has a system thumbnail; anything else (a
        // cover another app shared, a file) is opened as the picture it is.
        Build.VERSION.SDK_INT >= 29 && trackUri.startsWith("content://media/") ->
            context.contentResolver.loadThumbnail(Uri.parse(trackUri), Size(px, px), null)
        artUri.startsWith("/") -> java.io.File(artUri).takeIf { it.isFile }?.readBytes()?.let { decodeSmall(it, px) }
        else -> context.contentResolver.openInputStream(Uri.parse(artUri))?.use { decodeSmall(it.readBytes(), px) }
    }

    private const val DISK_MAX = 80L * 1024 * 1024

    /**
     * A web cover's file, from disk where it was fetched before. Held only in
     * memory, every cover was fetched again after Android let the app go, and
     * a return to it showed every shelf as coloured squares first.
     */
    private fun webBytes(context: Context, url: String): ByteArray {
        val dir = java.io.File(context.cacheDir, "covers")
        val name = java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val f = java.io.File(dir, name)
        if (f.isFile) runCatching { return f.readBytes().also { f.setLastModified(System.currentTimeMillis()) } }
        val c = java.net.URL(url).openConnection().apply { connectTimeout = 10_000; readTimeout = 15_000 }
        val bytes = c.getInputStream().use { it.readBytes() }
        runCatching {
            dir.mkdirs()
            val tmp = java.io.File(dir, "$name.part")
            tmp.writeBytes(bytes)
            tmp.renameTo(f)
            if (kotlin.random.Random.nextInt(40) == 0) trimDisk(dir)
        }
        return bytes
    }

    /** Oldest-used first, down to three quarters of [DISK_MAX] once over it. */
    private fun trimDisk(dir: java.io.File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= DISK_MAX) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= DISK_MAX * 3 / 4) break
            total -= f.length(); f.delete()
        }
    }

    /** Decoded at the smallest power-of-two step still at least [px]: a 1000 px cover is not decoded whole for a 96 px row. */
    private fun decodeSmall(bytes: ByteArray, px: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /**
     * Exactly [px] square -- the middle of a wide picture, so a video's 16:9
     * thumbnail is not squeezed -- and, where the phone allows, already on
     * the GPU: uploading it at first draw was the render thread's work, one
     * cover per row scrolled into view.
     */
    private fun sized(raw: Bitmap, px: Int): Bitmap {
        val side = minOf(raw.width, raw.height)
        val sq = if (raw.width == raw.height) raw
                 else Bitmap.createBitmap(raw, (raw.width - side) / 2, (raw.height - side) / 2, side, side)
        val out = if (sq.width == px) sq else Bitmap.createScaledBitmap(sq, px, px, true)
        if (sq !== raw && sq !== out) sq.recycle()
        if (raw !== out && raw !== sq) raw.recycle()
        if (Build.VERSION.SDK_INT >= 26) out.copy(Bitmap.Config.HARDWARE, false)?.let { hw -> out.recycle(); return hw }
        return out
    }
}

/** A cover at [px], or the album's initial on a quiet tile while it loads or when there is none. */
@Composable
fun Cover(trackUri: String, artUri: String, px: Int, label: String, shape: Shape, modifier: Modifier) {
    val context = LocalContext.current
    val key = "$artUri@$px"
    var img by remember(key) { mutableStateOf<ImageBitmap?>(Thumbs.peek(key)?.asImageBitmap()) }
    LaunchedEffect(key) {
        if (img == null) img = withContext(Thumbs.lane) {
            Thumbs.load(context, trackUri, artUri, px)?.asImageBitmap()
        }
    }
    Box(modifier.clip(shape).background(Color(0xFF1C1C24)), contentAlignment = Alignment.Center) {
        val i = img
        if (i != null) Image(i, contentDescription = null, contentScale = ContentScale.Crop,
                             modifier = Modifier.matchParentSize())
        else Text(label.take(1).uppercase(), color = Color.White.copy(alpha = 0.35f), fontSize = 20.sp)
    }
}
