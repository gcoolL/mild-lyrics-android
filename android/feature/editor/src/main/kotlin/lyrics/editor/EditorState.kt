package lyrics.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import lyrics.document.Doc
import lyrics.edit.Actions
import lyrics.edit.History
import lyrics.edit.Next
import lyrics.edit.Row
import lyrics.edit.Sweep
import lyrics.edit.WDoc
import lyrics.edit.advanceDrag
import lyrics.edit.nextToTime
import lyrics.edit.stepSyllable
import lyrics.edit.tap
import lyrics.edit.fillFromRepeat

/**
 * What the editor shows -- the desktop's four modes. They only decide what is
 * SHOWN: a word can be fixed while timing and timed while editing.
 */
enum class Mode(val id: String, val label: String) {
    EDIT("edit", "Edit"), TIMING("timing", "Timing"), DRAG("drag", "Drag sync"), PREVIEW("preview", "Preview")
}

/** Which rows the tap keys walk through: the desktop's "Tapping" choice. */
enum class Tapping(val label: String) { BOTH("Lines and ad-libs"), LINES("Lines only"), ADLIBS("Ad-libs only") }

/**
 * Where the audio is, as far as the editor cares. The editor never owns a
 * player: it times against whatever the viewer is following, so the same
 * screen works over Spotify, the built-in player, or anything else with a
 * session.
 */
interface Transport {
    /** Lyric time now -- the offset already taken off. */
    fun position(): Double
    fun seek(to: Double)
    fun toggle()
    val playing: Boolean
    /** Whether there is a clock to time against at all. */
    val live: Boolean
    /** Playback speed, where the player allows it; null where it does not. */
    fun rate(r: Float): Boolean = false
    /** Play [from] to [to] alone and leave the song where it is. */
    fun hear(from: Double, to: Double) {}
    /** Seconds into what [hear] is playing, or null. */
    fun heard(): Double? = null
}

/**
 * The editor's whole state, outside any composable, so rotating the phone or
 * leaving the screen does not lose a pass half-done. Every change to the
 * document goes through [history]; everything else here is where the fingers
 * are.
 */
class EditorState(start: Doc, val title: String, val artist: String) {
    val history = History(start)
    val sweep = Sweep(history)

    /** Compose reads this to know the document moved. */
    var version by mutableIntStateOf(0)
        private set
    val doc: Doc get() = history.doc

    var mode by mutableStateOf(if (start.timedLines() == 0 && start.lines.isNotEmpty()) Mode.DRAG else Mode.EDIT)
    /** The syllable the tap pad times: (line, voice, syllable). */
    var cursor by mutableStateOf<Triple<Int, Int, Int>?>(if (start.lines.isNotEmpty()) Triple(0, 0, 0) else null)
    /** The row the next drag is for. */
    var armed by mutableStateOf<Pair<Int, Int>?>(nextToTime(start) ?: (0 to 0).takeIf { start.lines.isNotEmpty() })
    /** Which rows the tap keys walk. */
    var tapping by mutableStateOf(Tapping.BOTH)
    /** Playback speed asked of the player (1 = as recorded). */
    var speed by mutableStateOf(1f)
    /** Keep the list on the line being sung. */
    var follow by mutableStateOf(true)
    /** Time a repeat of an earlier line from its first tap. */
    var repeatFill by mutableStateOf(true)
    /** The waveform pane, folded away or not. */
    var waveShown by mutableStateOf(true)
    /** Words picked for the multi-word commands. */
    var picks by mutableStateOf<Set<lyrics.edit.Pick>>(emptySet())
    /** Find / replace. */
    var finding by mutableStateOf(false)
    var query by mutableStateOf("")
    var replacement by mutableStateOf("")
    var hit by mutableIntStateOf(0)
    /** Selected rows, for the ops that take a selection. */
    var selected by mutableStateOf<Set<Pair<Int, Int>>>(emptySet())
    /** The last thing an edit said, for the snackbar line. */
    var said by mutableStateOf("")
    var dirty by mutableStateOf(false)
    /** Your reaction time: tapped and dragged times are moved earlier by this much (the desktop's tap lag). */
    var tapLag by mutableStateOf(0.0)
    /** The time a tap or a drag stamps: the song's position less the tap lag. */
    fun stampAt(t: Transport) = maxOf(0.0, t.position() - tapLag)
    /** The song's beats, lines behind the words, where its audio could be read. */
    var beats by mutableStateOf(DoubleArray(0))
    var showBeats by mutableStateOf(true)
    /** What a dragged edge lands on: 1 beats, 2 half beats too, 0 neither (the desktop's "Snap to beats"). */
    var beatSnap by mutableIntStateOf(2)
    /** The word playing by itself, for the strip to light. */
    var alone by mutableStateOf<Triple<Int, Int, Int>?>(null)
    /** Which playing of it this is. */
    var aloneNo by mutableIntStateOf(0)
        private set

    /** The word's syllable at [c] by itself. */
    fun hearAlone(c: Triple<Int, Int, Int>, t: Transport) {
        val s = doc.group(c.first, c.second)?.syls?.getOrNull(c.third) ?: return
        val from = s.start; val to = s.end
        if (from == null || to == null || to <= from) { said = "this word has no times yet"; return }
        alone = c
        aloneNo++
        t.hear(from, to)
    }

    /** Seconds of lead-in when a row is played again. */
    var preroll = 1.5
    /** How much of the song has times: syllables timed over all syllables. */
    val progress: Float
        get() {
            val all = doc.lines.flatMap { it.groups() }.flatMap { it.syls }
            return if (all.isEmpty()) 0f else all.count { it.timed }.toFloat() / all.size
        }

    private fun changed(msg: String?) {
        version = history.version
        if (msg != null) {
            said = msg
            dirty = true
        }
    }

    /** Run one op as one undo step. */
    fun perform(op: (WDoc) -> String?) = changed(history.apply(op))

    /** The document changed through [History.amend] (a gesture in progress). */
    fun touched() = changed(null)

    fun undo() { if (history.undo()) { changed("undone") } else said = "nothing to undo" }
    fun redo() { if (history.redo()) changed("redone") }

    fun replace(next: Doc, msg: String) { history.replace(next); changed(msg) }

    /** Title, artist, songwriters, language: one undo step. */
    fun setMeta(m: Map<String, Any?>) {
        val meta = doc.meta.toMutableMap()
        for ((k, v) in m) if (v == null || (v is String && v.isBlank())) meta.remove(k) else meta[k] = v
        replace(doc.copy(meta = meta), "song info saved")
    }

    /** Is (line, voice) a row the tap keys walk through? */
    fun walks(voice: Int) = when (tapping) {
        Tapping.BOTH -> true
        Tapping.LINES -> voice == 0
        Tapping.ADLIBS -> voice > 0
    }

    /** The next syllable the tap keys go to, skipping rows the Tapping choice leaves out. */
    fun step(line: Int, voice: Int, k: Int, delta: Int = 1): Triple<Int, Int, Int>? {
        var at = stepSyllable(doc, line, voice, k, delta)
        while (at != null && !walks(at.second)) at = stepSyllable(doc, at.first, at.second, at.third, delta)
        return at
    }

    /** "next: “Do-” (line 1, syllable 1/8)", for the status line. */
    val nextLabel: String get() {
        val c = cursor ?: return ""
        val g = doc.group(c.first, c.second) ?: return ""
        val s = g.syls.getOrNull(c.third) ?: return ""
        return "next: “${s.text}” (${if (c.second > 0) "ad-lib of " else ""}line ${c.first + 1}, syllable ${c.third + 1}/${g.syls.size})"
    }

    /** "70 lines, 64 timed". */
    val summary: String get() = "${doc.lines.size} lines, ${doc.timedLines()} timed"

    /** Every row holding the find query. */
    val hits: List<Pair<Int, Int>> get() = lyrics.edit.findRows(doc, query)

    val selectedRows: List<Row> get() = selected.sortedWith(compareBy({ it.first }, { it.second })).map { Row(it.first, it.second) }
    val selectedLines: List<Int> get() = selected.map { it.first }.distinct().sorted()

    fun toggleSelect(line: Int, voice: Int) {
        val k = line to voice
        selected = if (k in selected) selected - k else selected + k
    }

    fun arm(line: Int, voice: Int) {
        armed = line to voice
        cursor = Triple(line, voice, 0)
    }

    fun can(name: String, t: Transport) = Actions.why(name, Actions.State(
        mode = mode.id, hasAudio = t.live, hasCursor = cursor != null, selectedLines = selectedLines.size))

    // --------------------------------------------------------------- drag sync

    fun sweepBegin(k: Int, t: Transport) {
        val (line, voice) = armed ?: return
        if (!t.playing) t.toggle()
        sweep.begin(line, voice, k, stampAt(t))
        changed(null)
    }

    /** True when the finger crossed into a new slice -- the haptic's cue. */
    fun sweepTo(k: Int, from: Int, t: Transport): Boolean {
        val moved = sweep.moved(k, stampAt(t), from)
        if (moved) changed(null)
        return moved
    }

    fun sweepDone(t: Transport) {
        val armedRow = armed ?: return
        val n = sweep.done(stampAt(t))
        changed("dragged $n syllable${if (n == 1) "" else "s"}")
        when (val next = advanceDrag(doc, armedRow.first, armedRow.second)) {
            is Next.Same -> said = "${next.left} syllable${if (next.left == 1) "" else "s"} left in this line"
            is Next.AllDone -> said = "every row has times now"
            is Next.Arm -> {
                arm(next.line, next.voice)
                if (next.replay) {
                    replay(t)
                    said = "now its ad-lib, playing the line again"
                } else said = "next: line ${next.line + 1}"
            }
        }
    }

    fun sweepCancel() {
        sweep.cancel()
        changed("drag dropped, nothing changed")
    }

    /** Play the armed row's line from a little before it starts. */
    fun replay(t: Transport) {
        val (line, voice) = armed ?: return
        val a = doc.lines.getOrNull(line)?.span()?.first
        if (a == null) {
            said = "no times here yet: drag as it is sung"
            return
        }
        val leadIn = voice > 0 && doc.group(line, voice)?.leadIn == true
        t.seek(maxOf(0.0, a - preroll * (if (leadIn) 3.0 else 1.0)))
        if (!t.playing) t.toggle()
    }

    /** Arm the row before or after the armed one. */
    fun armBy(delta: Int) {
        val order = lyrics.edit.rowOrder(doc)
        val at = order.indexOf(armed ?: return)
        order.getOrNull(at + delta)?.let { arm(it.first, it.second) }
    }

    fun skipRow() {
        val here = armed ?: return
        val nxt = nextToTime(doc, here) ?: nextToTime(doc)
        if (nxt == null) said = "every row has times now" else arm(nxt.first, nxt.second)
    }

    // --------------------------------------------------------------- tap sync

    fun fire(action: String, t: Transport) {
        when (action) {
            "prev_word", "next_word" -> {
                val c = cursor ?: return
                step(c.first, c.second, c.third, if (action == "prev_word") -1 else 1)?.let { cursor = it }
                return
            }
        }
        val c = cursor ?: run { said = "tap a word first"; return }
        val got = tap(history, action, c.first, c.second, c.third, stampAt(t)) { l, v, k ->
            step(l, v, k, 1)
        } ?: return
        cursor = got.second
        changed(got.first)
        // A tap that opened a line sung before: the rest from the earlier one.
        val opened = if (action == "sync_start") c else if (action == "sync_next") got.second else null
        if (repeatFill && opened != null && opened.second == 0 && opened.third == 0) {
            val line = opened.first
            val lead = doc.lines.getOrNull(line)?.lead
            if (lead != null && lead.syls.drop(1).none { it.timed }) {
                val said2 = history.apply { lyrics.edit.Ops.fillFromRepeat(it, line) }
                if (said2 != null) {
                    changed(said2)
                    val last = doc.lines[line].lead.syls.size - 1
                    step(line, 0, last, 1)?.let { cursor = it }
                    said = "$said2, tap on for the next one"
                }
            }
        }
    }

    fun nudge(delta: Double) {
        val c = cursor ?: return
        val s = doc.group(c.first, c.second)?.syls?.getOrNull(c.third) ?: return
        if (!s.timed) { said = "that word has no time to nudge"; return }
        perform { lyrics.edit.Ops.setTime(it, c.first, c.second, c.third, s.start!! + delta, (s.end ?: s.start!!) + delta) }
    }
}
