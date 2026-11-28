package lyrics.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest

/**
 * Cover art, at a size a phone has a use for.
 *
 * Measured on the machine this was ported from: `~/.cache/mild-lyrics/art`
 * holds 1210 JPEGs up to 1000x1000 and 650 kB each, 110 MB in all, and the
 * motion cache holds 1.4 GB -- 104 tracks of 80 to 120 ffmpeg-extracted
 * 720x720 frames, up to 17 MB per track. None of that belongs on a phone, and
 * none of it is needed: the blurred wall behind the words is downscaled to
 * 40x40 before it is used at all.
 *
 * So: one display copy at `min(screenWidth, 640)` and one 96px thumb, JPEG
 * q85, decoded through `inSampleSize` computed from the target rather than
 * decoded whole and scaled after -- a 1000x1000 ARGB_8888 decode is 4 MB of
 * heap to throw away. The key is `sha1(url)`, flat, as on the desktop.
 */
class Artwork(
    private val dir: File,
    /** The widest a display copy is ever kept. */
    private val displayPx: Int = 640,
    /** How many bytes of decoded bitmaps to hold in memory. */
    memoryBytes: Int = 12 shl 20,
    /** Opens what is not a web link (`content://`, `android.resource://`, a file), or null when it cannot. */
    private val openLocal: ((String) -> java.io.InputStream?)? = null,
) {
    /** The small one, for a header thumbnail or a grid cell. */
    val thumbPx = 96

    private val held = object : LruCache<String, Bitmap>(memoryBytes) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        override fun entryRemoved(evicted: Boolean, key: String, old: Bitmap,
                                  new: Bitmap?) {
            // Not recycled: a bitmap evicted from here may still be on screen
            // in a frame that has already been composed.
        }
    }

    init { dir.mkdirs() }

    private fun key(url: String, wide: Int): String {
        val sha = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
        return sha.joinToString("") { "%02x".format(it) } + "-" + wide
    }

    private fun fileFor(url: String, wide: Int) = File(dir, key(url, wide) + ".jpg")

    /**
     * The cover for [url] at [wide] pixels, from memory, from disk, or from
     * the network -- in that order, and null if none of the three has it.
     *
     * Blocking: it reads a file and may open a socket. The caller runs it off
     * the main thread.
     */
    fun get(url: String, wide: Int = displayPx): Bitmap? {
        if (url.isEmpty()) return null
        val k = key(url, wide)
        held[k]?.let { return it }
        val f = fileFor(url, wide)
        if (f.isFile) {
            decode(f, wide)?.let { held.put(k, it); return it }
            f.delete()
        }
        // Other players hand over `content://` and `android.resource://`
        // links as often as web ones; those go through the resolver.
        val web = url.startsWith("http://") || url.startsWith("https://")
        val raw = runCatching {
            if (web) URL(url).openStream().use { it.readBytes() }
            else openLocal?.invoke(url)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        val small = shrink(raw, wide) ?: return null
        runCatching {
            FileOutputStream(f).use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        held.put(k, small)
        return small
    }

    /**
     * A bitmap the session handed over directly, shrunk and kept -- in place
     * of whatever was kept under [url] before: a player hands over the
     * previous song's picture for a moment after a change, and the later,
     * right one has to win.
     */
    fun keep(url: String, bmp: Bitmap, wide: Int = displayPx): Bitmap {
        val k = key(url, wide)
        val small = if (maxOf(bmp.width, bmp.height) <= wide) bmp
                    else Bitmap.createScaledBitmap(
                        bmp, scaled(bmp.width, bmp.height, wide).first,
                        scaled(bmp.width, bmp.height, wide).second, true)
        held.put(k, small)
        runCatching {
            FileOutputStream(fileFor(url, wide)).use {
                small.compress(Bitmap.CompressFormat.JPEG, 85, it)
            }
        }
        return small
    }

    private fun scaled(w: Int, h: Int, wide: Int): Pair<Int, Int> {
        val big = maxOf(w, h).coerceAtLeast(1)
        if (big <= wide) return w to h
        val k = wide.toFloat() / big
        return maxOf(1, (w * k).toInt()) to maxOf(1, (h * k).toInt())
    }

    /**
     * Decode at no more than [wide], through `inSampleSize`.
     *
     * Bounds first, then a power-of-two subsample, which is the only way the
     * decoder will skip pixels rather than read them all and throw them away.
     */
    private fun decode(f: File, wide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        if (bounds.outWidth <= 0) return null
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = sample(bounds.outWidth, bounds.outHeight, wide)
        })
    }

    private fun shrink(raw: ByteArray, wide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0) return null
        val once = BitmapFactory.decodeByteArray(raw, 0, raw.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample(bounds.outWidth, bounds.outHeight, wide)
            }) ?: return null
        val (w, h) = scaled(once.width, once.height, wide)
        if (w == once.width && h == once.height) return once
        val out = Bitmap.createScaledBitmap(once, w, h, true)
        if (out !== once) once.recycle()
        return out
    }

    internal fun sample(w: Int, h: Int, wide: Int): Int {
        var k = 1
        while (maxOf(w, h) / (k * 2) >= wide) k *= 2
        return k
    }

    /**
     * The wall behind the words: the cover at 40x40, blown back up.
     *
     * Forty pixels because that is what the desktop uses, and it uses it
     * because nothing past it survives the blur -- a wall built from a 1000px
     * cover and one built from a 40px cover are the same wall, and one of them
     * costs 4 MB of heap.
     */
    fun wall(cover: Bitmap): Bitmap {
        val tiny = Bitmap.createScaledBitmap(cover, 40, 40, true)
        var out = tiny
        repeat(4) {
            val next = Bitmap.createScaledBitmap(out, out.width * 2, out.height * 2, true)
            if (out !== tiny) out.recycle()
            out = next
        }
        if (tiny !== out) tiny.recycle()
        return out
    }

    fun clear() { held.evictAll() }
}
