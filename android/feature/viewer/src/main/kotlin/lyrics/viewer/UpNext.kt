package lyrics.viewer

/**
 * When the next song is named -- the desktop's `upnext_pop.UpNext`: once a
 * song, as [at] seconds are left of it, for [stay] seconds.
 */
class UpNext {
    /** When the card went up, in seconds on the caller's clock; null while it is down. */
    var since: Double? = null; private set
    private var doneFor: String? = null

    fun hide() { since = null }

    /**
     * One look at the song [tid] at [pos] of [length]; true as the card goes up.
     * It shows only where [ready] says the next song is known.
     */
    fun step(now: Double, tid: String, length: Double, pos: Double, playing: Boolean, at: Double, stay: Double,
             ready: () -> Boolean): Boolean {
        if (tid.isEmpty() || length <= 0 || !playing) { hide(); return false }
        val left = length - pos
        since?.let {
            if (tid != doneFor || now - it >= stay || left > at + REARM) hide()
            return false
        }
        if (doneFor == tid && left > at + REARM) doneFor = null      // sought back: it may show again
        if (doneFor == tid || left <= 1.0 || left > at || length <= at + REARM || !ready()) return false
        since = now; doneFor = tid
        return true
    }

    companion object {
        /** Seconds back past the mark that let it show again for the song. */
        const val REARM = 5.0
    }
}
