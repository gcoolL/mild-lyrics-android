package lyrics.viewer

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.compose.ui.graphics.Color

/**
 * The colours a cover is made of.
 *
 * Ported from `palette_of` in `aligner/lyrics_gui.py`. A single averaged pixel
 * -- which is what the accent used to be -- turns any cover with more than one
 * hue into the same brown-grey, so this buckets by hue/saturation/value
 * instead and keeps the biggest clusters. Near-black and near-grey pixels are
 * dropped: they carry no colour and would swamp the histogram on dark art.
 */
fun paletteOf(cover: Bitmap, want: Int = 4): List<Color> {
    val small = Bitmap.createScaledBitmap(cover, 48, 48, true)
    val buckets = HashMap<Int, IntArray>()
    val hsv = FloatArray(3)
    for (y in 0 until small.height) {
        for (x in 0 until small.width) {
            val p = small.getPixel(x, y)
            AColor.colorToHSV(p, hsv)
            val h = hsv[0].toInt()
            val s = (hsv[1] * 255).toInt()
            val v = (hsv[2] * 255).toInt()
            if (v < 45 || s < 35) continue
            val key = (h / 24) * 10000 + (s / 72) * 100 + (v / 72)
            val b = buckets.getOrPut(key) { IntArray(4) }
            b[0] += AColor.red(p); b[1] += AColor.green(p)
            b[2] += AColor.blue(p); b[3] += 1
        }
    }
    if (small !== cover) small.recycle()

    val out = mutableListOf<Color>()
    val hues = mutableListOf<Float>()
    for (b in buckets.values.sortedByDescending { it[3] }) {
        if (out.size >= want) break
        val n = b[3].coerceAtLeast(1)
        AColor.colorToHSV(AColor.rgb(b[0] / n, b[1] / n, b[2] / n), hsv)
        val h = hsv[0]
        // A hue already taken is not a second colour, it is the same one
        // again at another brightness.
        if (hues.any { minOf(Math.abs(h - it), 360 - Math.abs(h - it)) < 18f }) continue
        hues.add(h)
        out.add(Color(AColor.HSVToColor(floatArrayOf(
            h, minOf(1f, hsv[1] * 1.35f), (hsv[2] * 255f).coerceIn(70f, 205f) / 255f))))
    }
    if (out.isEmpty()) {
        // A cover with no colour in it at all: take its average and lift that.
        val one = Bitmap.createScaledBitmap(cover, 1, 1, true)
        AColor.colorToHSV(one.getPixel(0, 0), hsv)
        one.recycle()
        out.add(Color(AColor.HSVToColor(floatArrayOf(
            hsv[0], minOf(1f, hsv[1] * 1.25f),
            (hsv[2] * 255f).coerceIn(60f, 135f) / 255f))))
    }
    return out
}

/** The default palette, for a song with no cover yet. */
val FALLBACK_PALETTE = listOf(
    Color(0xFF783C50), Color(0xFF463C78), Color(0xFF785A3C))

/**
 * The colour a sung word takes when the setting says `auto`.
 *
 * The cover's dominant hue, desaturated hard and taken to full value: a pale
 * tint that belongs to the artwork without competing with it. A fill at the
 * cover's own saturation is a second album cover written across the words.
 */
fun autoSung(palette: List<Color>): Color {
    val c = palette.firstOrNull() ?: FALLBACK_PALETTE[0]
    val hsv = FloatArray(3)
    AColor.colorToHSV(c.toArgb(), hsv)
    return Color(AColor.HSVToColor(floatArrayOf(
        hsv[0], minOf(90f / 255f, hsv[1] * 0.45f), 1f)))
}

/**
 * The colour a sung line takes: white, or lifted from the cover ([sung], the
 * `sung_color` setting); a duet's second voice ([opposite]) the cover's next
 * hue unless [duet] (`duet_color`) is off. The lyrics page's and the strip's.
 */
fun sungOf(palette: List<Color>, sung: String, duet: String, opposite: Boolean): Color = when {
    opposite && duet != "off" -> autoSung(listOf(palette.getOrNull(1) ?: palette.firstOrNull() ?: FALLBACK_PALETTE[1]))
    sung == "album tint" || sung == "auto" -> autoSung(palette)
    else -> Color.White
}

internal fun Color.toArgb(): Int = AColor.argb(
    (alpha * 255).toInt(), (red * 255).toInt(),
    (green * 255).toInt(), (blue * 255).toInt())
