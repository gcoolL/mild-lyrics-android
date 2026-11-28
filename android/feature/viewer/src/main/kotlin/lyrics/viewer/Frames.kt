package lyrics.viewer

/**
 * What the lyric column's frames cost -- the desktop's `debug_hud.FrameStats`:
 * when each paint began and how long it took, over the last two seconds.
 *
 * A ring of plain longs written from the draw, so recording costs nothing
 * anyone could measure whether the debug overlay is up or not; only [stats]
 * does any arithmetic, and only the overlay calls it.
 */
object Frames {
    private const val N = 512
    private const val WINDOW = 2_000_000_000L
    private val began = LongArray(N)
    private val took = LongArray(N)
    private var next = 0
    private var count = 0

    @Synchronized
    fun add(start: Long, end: Long) {
        began[next] = start
        took[next] = end - start
        next = (next + 1) % N
        if (count < N) count++
    }

    data class Stats(val fps: Double, val paintMs: Double, val worstMs: Double)

    /** Frames a second, the mean paint and the longest gap between two frames; null with too few. */
    @Synchronized
    fun stats(now: Long = System.nanoTime()): Stats? {
        var n = 0
        var paint = 0L
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        val times = ArrayList<Long>(count)
        for (j in 0 until count) {
            val i = (next - 1 - j + N) % N
            if (now - began[i] > WINDOW) break
            n++
            paint += took[i]
            times.add(began[i])
            first = minOf(first, began[i]); last = maxOf(last, began[i])
        }
        if (n < 3 || last <= first) return null
        times.sort()
        var worst = 0L
        for (k in 1 until times.size) worst = maxOf(worst, times[k] - times[k - 1])
        return Stats(fps = (n - 1) * 1e9 / (last - first), paintMs = paint / n / 1e6, worstMs = worst / 1e6)
    }
}
