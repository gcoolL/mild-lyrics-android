package lyrics.render

import android.graphics.Bitmap

/**
 * One line's un-sung text, drawn once and blitted at every level of blur.
 *
 * Ported from `line_pixmap`, `_nearest_blur` and the ration around them in
 * `aligner/lyrics_gui.py`. A line's blur is how far it is from the line being
 * sung, so a switch moves every line in the column to a new level and each
 * level is its own picture -- six to eleven of them on the frame it lands.
 * Building them all on that frame is the stutter the ration exists to stop.
 */
class LineCache(
    /**
     * How many bytes of pictures to keep.
     *
     * The desktop's `PIX_BUDGET` is a flat 96 MB; a phone's share has to come
     * out of what the system gave this app, which is what
     * `ActivityManager.getMemoryClass()` answers. One eighth of it, as the
     * plan has it -- and never less than this, or a line at a big type size
     * does not fit in the cache at all and every frame rebuilds it.
     */
    private val budget: Long = 24L shl 20,
    /** How many pictures may be built on one frame. */
    private val perFrame: Int = 2,
) {
    private val held = LinkedHashMap<Key, Bitmap>(16, 0.75f, true)
    private var bytes = 0L
    private var left = perFrame

    /** Everything about a picture that changes the pixels, and nothing else. */
    data class Key(val ink: Any, val width: Int, val blur: Int,
                   val size: Float, val align: String, val color: Int)

    /** A new frame's worth of ration. */
    fun newFrame() { left = perFrame }

    /**
     * The picture for [key], built with [make] if there is ration for it.
     *
     * Where there is not, the same line at the CLOSEST blur already in hand is
     * handed back instead -- searched outwards from the level actually wanted,
     * so the substitute is the least wrong one available. A frame drawn one
     * step too sharp is invisible; a frame that skipped the line is not.
     */
    fun get(key: Key, make: () -> Bitmap?): Bitmap? {
        held[key]?.let { return it }
        if (left <= 0) {
            nearest(key)?.let { return it }
            return null
        }
        val made = make() ?: return null
        left--
        held[key] = made
        bytes += made.allocationByteCount.toLong()
        while (bytes > budget && held.size > 1) {
            val eldest = held.entries.iterator().next()
            held.remove(eldest.key)
            bytes -= eldest.value.allocationByteCount.toLong()
            eldest.value.recycle()
        }
        return made
    }

    /**
     * The same line at the closest blur already in hand, or null.
     *
     * The key carries the blur at a known place and everything else about the
     * picture, so the family of levels for one line is reached by swapping
     * that one field rather than by keeping a second index beside the cache.
     * Ten probes of a map is nothing next to building a picture, which is the
     * thing being avoided.
     */
    private fun nearest(key: Key): Bitmap? {
        for (step in 1..MAX_BLUR) {
            for (cand in listOf(key.blur - step, key.blur + step)) {
                if (cand < 0 || cand > MAX_BLUR) continue
                held[key.copy(blur = cand)]?.let { return it }
            }
        }
        return null
    }

    /** Everything goes: a new lyric, a new face, a new width. */
    fun clear() {
        for (b in held.values) b.recycle()
        held.clear()
        bytes = 0
    }

    companion object {
        /** The most blur any line is ever drawn with. */
        const val MAX_BLUR = 9
    }
}
