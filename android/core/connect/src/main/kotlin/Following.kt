package lyrics.connect

/**
 * Whether the screen follows the paired device that plays, or this one's own
 * players: the desktop's `_show_remote` (2026-12-22). Only when that is what is
 * wanted -- a song sent there from here, or a device that plays while nothing
 * plays here. A paused device never takes the screen from a song here (every
 * state it sends, one each 25 s, did), and one left for a player picked here by
 * hand comes back only when it starts a song.
 */
class Following {
    private var shown = ""          // the device followed
    private var left = ""           // ...and one the screen was moved off by hand
    private var pick = ""
    private var seen = Triple("", "", false)

    /**
     * [here]: this device's own player has a song; [playing]: and it sounds;
     * [picked]: the player pinned here by hand, or ""; [sent]: a song went to
     * the device from here just now.
     */
    fun follows(p: Playing?, here: Boolean, playing: Boolean, picked: String = "", sent: Boolean = false): Boolean {
        if (p == null) { shown = ""; left = ""; pick = picked; return false }
        val started = p.playing && (seen.first != p.d || seen.second != p.key || !seen.third)
        seen = Triple(p.d, p.key, p.playing)
        if (picked != pick) {
            pick = picked
            if (picked.isNotEmpty()) { left = p.d; shown = "" }
        }
        if (playing) { shown = ""; return false }
        if (shown == p.d) return true
        // With no song here at all there is nothing else to show, playing or not.
        if (!sent && (!p.playing || (left == p.d && !started))) return !here
        left = ""
        shown = p.d
        return true
    }

    companion object {
        /** Seconds after sending a song there that the screen still follows it. */
        const val HAND_FOLLOW = 15.0
    }
}
