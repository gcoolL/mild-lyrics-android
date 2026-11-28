package lyrics.player

/**
 * Where the song is, between the player's own answers.
 *
 * Ported from `LocalPlayer`'s clock in `editor/player.py` -- `_restart`,
 * `_moved`, `_reading`. A player reports its position a few times a second at
 * best, and lyric time is drawn sixty times a second: taken raw, the fill
 * steps instead of sweeping. So the position is carried forward on a
 * monotonic clock and only CORRECTED by what the player says, and only when
 * what it says has drifted far enough to be a real disagreement.
 *
 * Two guards, both from the desktop and both earned:
 *
 *  * [GRACE] -- a move of ours is not argued with for half a second. A seek
 *    takes time to land, and the readings arriving in the meantime are from
 *    before it.
 *  * [JUMP] -- under a quarter of a second the player and this clock are
 *    saying the same thing in different words, and snapping to every one of
 *    those makes the words jitter.
 */
class Clockwork(private val now: () -> Double = { System.nanoTime() / 1e9 }) {

    /** Past this, the player and this clock genuinely disagree. */
    val JUMP = 0.25

    /** A move of ours is left alone this long. */
    val GRACE = 0.5

    private var pos = 0.0
    private var at = now()
    private var setAt = now()
    private var rate = 1.0
    private var playing = false

    /** Set the clock. Only a move of ours calls this. */
    fun restart(seconds: Double) {
        pos = maxOf(0.0, seconds)
        at = now()
        setAt = at
    }

    /** A position the player reported, in milliseconds. */
    fun moved(ms: Long) {
        val got = maxOf(0.0, ms / 1000.0)
        val t = now()
        if (!playing) { pos = got; at = t; return }
        if (t - setAt < GRACE) return
        if (Math.abs(got - reading(t)) > JUMP) restart(got)
    }

    fun setPlaying(on: Boolean) {
        if (on == playing) return
        // Carry the position across the change before the state moves, or a
        // pause loses however long the last frame was.
        pos = position(Double.MAX_VALUE)
        at = now()
        playing = on
    }

    fun setRate(r: Double) {
        pos = position(Double.MAX_VALUE)
        at = now()
        rate = if (r > 0) r else 1.0
    }

    fun rate(): Double = rate

    private fun reading(t: Double): Double = pos + (t - at) * rate

    /** Where the song is, never past [length]. */
    fun position(length: Double): Double {
        if (!playing) return pos
        return minOf(if (length > 0) length else Double.MAX_VALUE, reading(now()))
    }
}
