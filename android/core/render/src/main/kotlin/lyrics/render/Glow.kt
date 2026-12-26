package lyrics.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min

/**
 * The halo on the syllable being sung right now.
 *
 * Ported from `glow_of` in `aligner/renderers.py` and `glow_pixmap` in
 * `aligner/lyrics_gui.py`. The word is drawn white into a bitmap, blurred
 * through the same mip chain the depth blur uses, and then blitted behind
 * itself -- so the light comes up under the syllable and goes out behind it.
 */

/** How wide and how bright the halo on one word is. */
data class Halo(val radius: Int, val strength: Float)

/**
 * Both answers to the word's LENGTH, measured the way the eye measures it --
 * as the width the word was drawn at, in line heights.
 *
 * Counting characters is a poor stand-in for that in a proportional font
 * ("ill" and "WOW" are both three of them) and a worse one for a script that
 * spells a whole word in a single glyph.
 *
 * Length goes mostly into how far the light CARRIES. Lit from behind, a long
 * word throws a broad soft halo and a short one a tight bright spark; blurring
 * both by the same few pixels made the short one a blob with a letter
 * somewhere in it and left the long one wearing a thin outline. The radius is
 * a fraction of the line height, so the type takes it along.
 *
 * It goes only a little into how BRIGHT the word is: a long word is already
 * putting out more light by having more ink in it, and paying it for its
 * length a second time blows the line out.
 *
 * [held] is how long the note is, which is the other half of both -- a word
 * gone by in a sixteenth has no time to light up.
 */
fun glowOf(core: String, fm: Face, held: Float): Halo {
    val span = fm.advance(core) / max(1.0f, fm.height())
    val lenf = min(1.0f, max(0.0f, (span - 0.35f) / 3.4f))
    val radius = Math.round(fm.height() * (0.055f + 0.13f * lenf) *
                            (0.45f + 0.55f * held)).coerceIn(1, 26)
    return Halo(radius, held * (0.62f + 0.38f * lenf))
}

/** Soft halos, drawn once per word and blur radius. */
class GlowCache(private val budget: Long = 8L shl 20) {
    private val held = LinkedHashMap<Key, Bitmap>(16, 0.75f, true)
    private var bytes = 0L

    data class Key(val text: String, val size: Float, val radius: Int)

    fun get(text: String, fm: Face, radius: Int): Bitmap? {
        val key = Key(text, fm.paint.textSize, radius)
        held[key]?.let { return it }
        val pad = radius * 3
        val w = (fm.advance(text) + pad * 2).toInt()
        val h = (fm.height() + pad * 2).toInt()
        if (w <= 0 || h <= 0) return null
        val bmp = runCatching {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null
        val c = Canvas(bmp)
        val paint = Paint(fm.paint).apply {
            shader = null
            color = 0xFFFFFFFF.toInt()
            isAntiAlias = true
        }
        c.drawText(text, pad.toFloat(), pad + fm.ascent(), paint)
        val soft = softScale(bmp, blurFactor(radius))
        if (soft !== bmp) bmp.recycle()
        held[key] = soft
        bytes += soft.allocationByteCount.toLong()
        while (bytes > budget && held.size > 1) {
            val eldest = held.entries.iterator().next()
            held.remove(eldest.key)
            bytes -= eldest.value.allocationByteCount.toLong()
            eldest.value.recycle()
        }
        return soft
    }

    fun clear() {
        for (b in held.values) b.recycle()
        held.clear()
        bytes = 0
    }
}

/**
 * The ink a line's glow is drawn in: its sung colour at full value, or white
 * under Glow colour "white" -- the desktop's `glow_colour`. Full value keeps
 * the hue and saturation and lifts the brightest channel to 255.
 */
fun glowInk(v: View, sung: Int): Int {
    val a = (sung ushr 24) and 0xFF
    if (v.glowWhite) return (a shl 24) or 0xFFFFFF
    val r = (sung shr 16) and 0xFF
    val g = (sung shr 8) and 0xFF
    val b = sung and 0xFF
    val m = maxOf(r, g, b)
    if (m == 0) return (a shl 24) or 0xFFFFFF
    fun up(x: Int) = (x * 255 + m / 2) / m
    return (a shl 24) or (up(r) shl 16) or (up(g) shl 8) or up(b)
}
