package lyrics.edit

/**
 * The editor's actions by NAME -- `keys.py`'s `ACTIONS` without the keys.
 *
 * A touch UI binds a button to a name and asks [why] before drawing it: null
 * means go, a sentence means grey it out and say that sentence. That reason
 * is the desktop's own `key_possible`, which already answered in words.
 */
data class Action(val name: String, val label: String, val group: String)

object Actions {
    val ALL = listOf(
        Action("sync_start", "Start this word here", "Timing"),
        Action("sync_next", "Commit: end it and start the next", "Timing"),
        Action("sync_end", "End this word here", "Timing"),
        Action("drag_replay", "Play this row's line again", "Timing"),
        Action("drag_skip", "Leave this row, arm the next", "Timing"),
        Action("prev_word", "Previous word", "Moving"),
        Action("next_word", "Next word", "Moving"),
        Action("prev_line", "Previous line", "Moving"),
        Action("next_line", "Next line", "Moving"),
        Action("play_pause", "Play / pause", "Transport"),
        Action("seek_back", "Back a quarter second", "Transport"),
        Action("seek_fwd", "On a quarter second", "Transport"),
        Action("rate_down", "Slower", "Transport"),
        Action("rate_up", "Faster", "Transport"),
        Action("rate_reset", "Back to full speed", "Transport"),
        Action("nudge_back", "Nudge this word back 20 ms", "Timing"),
        Action("nudge_on", "Nudge it on 20 ms", "Timing"),
        Action("split_line", "Split the line here", "Editing"),
        Action("merge_lines", "Merge the selected lines", "Editing"),
        Action("duplicate", "Duplicate the selected lines", "Editing"),
        Action("flip_agent", "Main voice / duet voice", "Editing"),
    )
    private val byName = ALL.associateBy { it.name }

    fun label(name: String) = byName[name]?.label ?: name

    /** What the editor is doing right now, as far as availability cares. */
    data class State(val mode: String, val hasAudio: Boolean, val hasCursor: Boolean,
                     val selectedLines: Int = 0)

    /** Null when [name] can run now; otherwise the reason it cannot. */
    fun why(name: String, s: State): String? = when {
        name.startsWith("rate_") && !s.hasAudio -> "speed needs the song's audio open"
        name.startsWith("drag_") && s.mode != "drag" -> "drag sync only — switch the mode to Drag sync"
        name.startsWith("sync_") && !s.hasAudio -> "nothing to time against — open the audio first"
        name.startsWith("sync_") && !s.hasCursor -> "nothing to time — tap a word first"
        name.startsWith("nudge_") && !s.hasCursor -> "tap a word first"
        name == "merge_lines" && s.selectedLines < 2 -> "select two lines or more"
        else -> null
    }
}
