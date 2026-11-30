package lyrics.player

/**
 * The reader's hearts, as the player's notification sees them: the app's
 * Likes, handed in at start ([source]), and a word back when one changes in
 * the app ([changed]) so the notification's like button follows.
 */
object Hearts {
    interface Source {
        fun has(title: String, artist: String): Boolean
        fun toggle(title: String, artist: String, album: String)
    }

    @Volatile var source: Source? = null

    /** Set by the running player. */
    @Volatile internal var onChange: (() -> Unit)? = null

    /** A heart changed somewhere in the app. Any thread. */
    fun changed() { onChange?.invoke() }
}
