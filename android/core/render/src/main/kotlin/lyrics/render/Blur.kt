package lyrics.render

import android.graphics.Bitmap

/**
 * Blur a bitmap by shrinking and regrowing it through a mip chain.
 *
 * Ported from `soft_scale` in `aligner/lyrics_gui.py`. Collapsing straight to
 * a tenth and stretching back in one step is a bilinear upscale of a tiny
 * image, which reads as blocky pixels rather than blur. Halving and doubling
 * repeatedly keeps every step near 2:1, where smooth scaling actually behaves,
 * and lands on something genuinely soft.
 *
 * Chosen over `RenderEffect` and `RenderScript` deliberately: the first is API
 * 31 and this ships to 26, the second is deprecated, and both would be a
 * different blur from the one the desktop's look was tuned against. This is
 * the same arithmetic on the same pixels.
 */
fun softScale(src: Bitmap, factor: Float): Bitmap {
    val w = src.width
    val h = src.height
    val tw = maxOf(1, (w / factor).toInt())
    val th = maxOf(1, (h / factor).toInt())
    var small = src
    while (small.width / 2 > tw && small.height / 2 > th) {
        val next = Bitmap.createScaledBitmap(small, small.width / 2, small.height / 2, true)
        if (small !== src) small.recycle()
        small = next
    }
    run {
        val next = Bitmap.createScaledBitmap(small, tw, th, true)
        if (small !== src) small.recycle()
        small = next
    }
    while (small.width * 2 < w && small.height * 2 < h) {
        val next = Bitmap.createScaledBitmap(small, small.width * 2, small.height * 2, true)
        if (small !== src) small.recycle()
        small = next
    }
    val out = Bitmap.createScaledBitmap(small, w, h, true)
    if (small !== src && small !== out) small.recycle()
    return out
}

/** How much blur one level of distance is, as [softScale] takes it. */
fun blurFactor(level: Int): Float = 1f + level

/** The lyric size the depth blur was set by (the desktop's BLUR_PX). */
private const val BLUR_PX = 46f

/**
 * The same for a line of lyrics at [textPx]: a level reaches a number of
 * pixels, so small lyrics (a floating window, a cover screen) were blurred,
 * and their glow spread, further for their size than big ones. Bigger text
 * keeps the reach it had (the desktop's `blur_reach`, 2026-12-17).
 */
fun blurFactor(level: Int, textPx: Float): Float = 1f + level * (textPx / BLUR_PX).coerceIn(0.2f, 1f)

/** The padding a bitmap needs around it to hold the blur at [level]. */
fun blurPad(level: Int): Int = 10 + level * 6
