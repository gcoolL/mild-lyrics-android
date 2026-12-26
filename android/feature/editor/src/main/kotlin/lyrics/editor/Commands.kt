package lyrics.editor

import lyrics.edit.Ops
import lyrics.edit.Pick
import lyrics.edit.Row
import lyrics.edit.applyText
import lyrics.edit.fillFromRepeat
import lyrics.edit.fromFirst
import lyrics.edit.gatherAdlibs
import lyrics.edit.gatherAllAdlibs
import lyrics.edit.inlineAdlibs
import lyrics.edit.repeatSource
import lyrics.edit.rewriteLine
import lyrics.edit.working

/**
 * One command: what it says, and what it does. [group] is the heading it is
 * listed under in a sheet; [quick] is its short name when it is one of the
 * sheet's four big keys at the top.
 */
data class Cmd(val label: String, val danger: Boolean = false, val group: String = "", val quick: String? = null,
               val go: () -> Unit)

/** The line sheet's group for its text: shown as the text field, not as a row. */
const val TEXT = "Text"

/** A heading and the commands under it: one card of rows in a sheet. */
data class CmdGroup(val title: String, val items: List<Cmd>)

/** [cmds] as cards, in the order their groups first appear. Quick keys are left out of the cards. */
fun grouped(cmds: List<Cmd>): List<CmdGroup> =
    cmds.filter { it.quick == null }.groupBy { it.group }.map { (g, xs) -> CmdGroup(g, xs) }

/** What a command may ask the screen to open: a prompt, a dialogue. */
sealed interface Ask {
    data class Words(val title: String, val hint: String, val initial: String, val apply: (String) -> Unit) : Ask
    data object Info : Ask
    data object Offset : Ask
    data object AsText : Ask
    data object AutoSplit : Ask
    data class Split(val line: Int, val voice: Int, val word: Int) : Ask
    data object Settings : Ask
    data class Confirm(val title: String, val hint: String, val ok: String, val go: () -> Unit) : Ask
}

/**
 * The editor's commands, as the desktop's menus name them -- built from the
 * state each time a menu opens, so a menu only offers what can act here.
 */
class Commands(private val s: EditorState, private val t: Transport, private val ask: (Ask) -> Unit) {

    private val cur get() = s.cursor
    private fun wordOf(c: Triple<Int, Int, Int>): Int =
        s.doc.group(c.first, c.second)?.words()?.indexOfFirst { c.third in it }?.coerceAtLeast(0) ?: 0

    /** The selected rows, or the cursor's row. */
    private val rows: List<Row> get() = s.selectedRows.ifEmpty { cur?.let { listOf(Row(it.first, it.second)) }.orEmpty() }
    /** The selected lines, or the cursor's line. */
    private val lines: List<Int> get() = s.selectedLines.ifEmpty { cur?.let { listOf(it.first) }.orEmpty() }

    private fun play(at: Double?) {
        if (at == null) { s.said = "nothing here is timed yet"; return }
        t.seek(maxOf(0.0, at - 0.3))
        if (!t.playing) t.toggle()
    }

    // ------------------------------------------------------------- one word

    fun word(): List<Cmd> {
        val c = cur ?: return emptyList()
        val (line, voice, k) = c
        val g = s.doc.group(line, voice) ?: return emptyList()
        val syl = g.syls.getOrNull(k) ?: return emptyList()
        val words = g.words()
        val wi = wordOf(c)
        val run = words[wi]
        val out = mutableListOf<Cmd>()
        out += Cmd("Edit text…", group = "Text", quick = "Edit text…") {
            ask(Ask.Words("Edit syllable", "A space makes two words; its time is shared out between them.", syl.text) { txt ->
                s.perform { Ops.setText(it, line, voice, k, txt) }
            })
        }
        if (syl.timed) out += Cmd(if (run.size > 1) "Play this syllable alone" else "Play this word alone", group = "Times") { s.hearAlone(c, t) }
        out += Cmd("Play from here", group = "Times", quick = "Play from here") { play(syl.start ?: s.doc.lines[line].span().first) }
        out += Cmd(if (run.size > 1) "Cut this word again into syllables" else "Cut this word into syllables", group = "Syllables") {
            s.perform { Ops.syllabify(it, line, voice, listOf(wi), resplit = true) }
        }
        out += Cmd("Split this word…", group = "Syllables", quick = "Split…") { ask(Ask.Split(line, voice, wi)) }
        if (k + 1 < g.syls.size && syl.part) out += Cmd("Merge with the next syllable", group = "Syllables") {
            s.perform { Ops.mergeSyllables(it, line, voice, k, k + 1) }
        }
        if (wi + 1 < words.size) {
            out += Cmd("Join with the next word", group = "Words") { s.perform { Ops.joinWords(it, line, voice, wi) } }
            out += Cmd("Time as one with the next word", group = "Words") { s.perform { Ops.joinAsOne(it, line, voice, wi) } }
        }
        if (syl.part) out += Cmd("Break the word after this syllable", group = "Syllables") { s.perform { Ops.endWord(it, line, voice, k) } }
        out += Cmd("Insert a word before…", group = "Words") {
            ask(Ask.Words("Insert a word", "Goes in before “${g.wordText(run)}”, untimed.", "") { txt ->
                s.perform { d -> Ops.insertSyllable(d, line, voice, run.first(), txt.ifBlank { "word" }) }
            })
        }
        out += Cmd("Insert a word after…", group = "Words") {
            ask(Ask.Words("Insert a word", "Goes in after “${g.wordText(run)}”, untimed.", "") { txt ->
                s.perform { d -> Ops.insertSyllable(d, line, voice, run.last() + 1, txt.ifBlank { "word" }) }
            })
        }
        if (syl.timed) out += Cmd("Clear this word's times", group = "Times") { s.perform { Ops.untime(it, line, voice, run) } }
        if (run.size > 1) out += Cmd("Delete this syllable", danger = true, group = "Times") { s.perform { Ops.deleteSyllables(it, line, voice, k, k) } }
        out += Cmd("Delete this word", danger = true, group = "Times", quick = "Delete word") { s.perform { Ops.deleteWords(it, listOf(Pick(line, voice, wi))) } }
        if (voice == 0) {
            if (line > 0 && wi == 0) out += Cmd("Move the word up a line", group = "Line and voices") { s.perform { Ops.moveWord(it, line, voice, wi, -1) } }
            if (line + 1 < s.doc.lines.size && wi == words.size - 1) out += Cmd("Move the word down a line", group = "Line and voices") { s.perform { Ops.moveWord(it, line, voice, wi, 1) } }
            if (wi > 0) out += Cmd("Split the line here", group = "Line and voices") { s.perform { Ops.splitLine(it, line, wi) } }
            out += Cmd("From here on is a backing vocal", group = "Line and voices") { s.perform { Ops.toBackground(it, line, k, g.syls.size - 1) } }
            if (line > 0) out += Cmd("Make this line an ad-lib of the line above", group = "Line and voices") { s.perform { Ops.toBacking(it, line, 0, line - 1) } }
            if (line + 1 < s.doc.lines.size) out += Cmd("Make it an ad-lib of the line below", group = "Line and voices") { s.perform { Ops.toBacking(it, line, 0, line + 1) } }
        } else {
            if (line > 0) out += Cmd("Move this ad-lib to the line above", group = "Line and voices") { s.perform { Ops.moveBacking(it, line, voice, line - 1) } }
            if (line + 1 < s.doc.lines.size) out += Cmd("Move this ad-lib to the line below", group = "Line and voices") { s.perform { Ops.moveBacking(it, line, voice, line + 1) } }
            val n = s.doc.lines[line].bg.size
            if (voice > 1) out += Cmd("Move it up among this line's ad-libs", group = "Line and voices") { s.perform { Ops.moveBacking(it, line, voice, line, voice - 2) } }
            if (voice < n) out += Cmd("Move it down among them", group = "Line and voices") { s.perform { Ops.moveBacking(it, line, voice, line, voice) } }
            out += Cmd("Give it a line of its own", group = "Line and voices") { s.perform { Ops.splitOffBacking(it, line, voice) } }
            out += Cmd("Make it an ordinary line", group = "Line and voices") { s.perform { Ops.adlibToLine(it, line, voice) } }
            if (g.syls.any { ';' in it.text }) out += Cmd("Split it at the ; into separate ad-libs", group = "Line and voices") { s.perform { Ops.splitBackingOn(it, line, voice) } }
            out += Cmd("Fold this backing vocal into the lead", group = "Line and voices") { s.perform { Ops.toLead(it, line, voice - 1) } }
        }
        return out
    }

    /** The commands over every picked word at once. */
    fun picked(): List<Cmd> {
        val p = s.picks.sortedWith(compareBy({ it.line }, { it.voice }, { it.word }))
        if (p.isEmpty()) return emptyList()
        val n = p.size
        val done = { s.picks = emptySet() }
        return listOf(
            Cmd("Cut these $n words into syllables", group = "Words") {
                s.perform { d ->
                    var k = 0
                    for ((lv, ps) in p.groupBy { it.line to it.voice }) if (Ops.syllabify(d, lv.first, lv.second, ps.map { it.word }, resplit = true) != null) k++
                    if (k > 0) "cut the picked words in $k voice(s)" else null
                }
            },
            Cmd("Join these $n words", group = "Words", quick = "Join") { s.perform { Ops.joinRun(it, p) }; done() },
            Cmd("Time these $n words as one", group = "Words", quick = "Time as one") { s.perform { Ops.joinRunAsOne(it, p) }; done() },
            Cmd("Break the picked words apart", group = "Words") { s.perform { Ops.breakWords(it, p) }; done() },
            Cmd("Clear the times of these $n words", group = "Words", quick = "Clear times") {
                s.perform { d ->
                    var hit = 0
                    for (q in p.sortedWith(compareBy({ -it.line }, { -it.voice }, { -it.word }))) {
                        val g = d.group(q.line, q.voice) ?: continue
                        val run = g.words().getOrNull(q.word) ?: continue
                        if (Ops.untime(d, q.line, q.voice, run) != null) hit++
                    }
                    if (hit > 0) "forgot the times of $hit words" else null
                }
            },
            Cmd("Delete these $n words", danger = true, group = "Words", quick = "Delete") { s.perform { Ops.deleteWords(it, p) }; done() },
            Cmd("Unpick them", group = "Words") { done() },
        )
    }

    // ------------------------------------------------------------- one line

    fun line(i: Int): List<Cmd> {
        val ln = s.doc.lines.getOrNull(i) ?: return emptyList()
        val w = s.doc.working()
        val out = mutableListOf<Cmd>()
        out += Cmd("Play from this line", group = "Play", quick = "Play from here") { play(ln.span().first) }
        out += Cmd("Rewrite the line…", group = TEXT) {
            ask(Ask.Words("Line ${i + 1}", "Words still there keep their times; > for the duet voice, (brackets) for ad-libs.",
                lyrics.document.asText(lyrics.document.Doc(listOf(ln)))) { txt -> s.perform { Ops.rewriteLine(it, i, txt) } })
        }
        out += Cmd("Select", group = "Order") { s.toggleSelect(i, 0) }
        out += Cmd("Insert a line below…", group = "Order") {
            ask(Ask.Words("New line", "Goes in under line ${i + 1}, untimed.", "") { txt ->
                if (txt.isNotBlank()) s.perform { Ops.insertLine(it, i + 1, txt) }
            })
        }
        out += Cmd("Add an ad-lib…", group = "Voices", quick = "Add an ad-lib") {
            ask(Ask.Words("New ad-lib", "A backing vocal under line ${i + 1}.", "") { txt ->
                if (txt.isNotBlank()) s.perform { Ops.insertAdlib(it, i, txt) }
            })
        }
        if (repeatSource(w, i) != null) out += Cmd("Copy the times from line ${repeatSource(w, i)!! + 1}", group = "Timing") {
            s.perform { d ->
                Ops.fillFromRepeat(d, i) ?: run { s.said = "tap its first word first, then this"; null }
            }
        }
        val runs = ln.lead.words()
        if (runs.size > 1 && ln.lead.syls[runs[0][0]].timed && runs.drop(1).none { ln.lead.syls[it[0]].timed })
            out += Cmd("Time the rest from the first word", group = "Timing") { s.perform { Ops.fromFirst(it, i, 0) } }
        if (ln.span().first != null) {
            out += Cmd("Spread the line's time over its syllables", group = "Timing") { s.perform { Ops.spread(it, i, 0) } }
            out += Cmd("Close gaps between its words", group = "Timing") { s.perform { Ops.fillGaps(it, listOf(Row(i))) } }
        }
        if (inlineAdlibs(w, i).isNotEmpty()) {
            out += Cmd("Take the (bracketed) words out as one ad-lib", group = "Voices") { s.perform { Ops.gatherAdlibs(it, i, "gather") } }
            out += Cmd("…as separate ad-libs", group = "Voices") { s.perform { Ops.gatherAdlibs(it, i, "separate") } }
        }
        out += Cmd(if (ln.agent == "v1") "Make it the duet voice" else "Make it the main voice", group = "Voices") {
            s.perform { Ops.setAgent(it, listOf(i), if (ln.agent == "v1") "v2" else "v1") }
        }
        if (i + 1 < s.doc.lines.size) out += Cmd("Merge with the next line", group = "Order") { s.perform { Ops.mergeLines(it, i, 2) } }
        if (i > 0) out += Cmd("Make it an ad-lib of the line above", group = "Voices") { s.perform { Ops.toBacking(it, i, 0, i - 1) } }
        if (i > 0) out += Cmd("Move up", group = "Order") { s.perform { Ops.moveLines(it, listOf(i), -1) } }
        if (i + 1 < s.doc.lines.size) out += Cmd("Move down", group = "Order") { s.perform { Ops.moveLines(it, listOf(i), 1) } }
        out += Cmd("Duplicate", group = "Order", quick = "Duplicate") { s.perform { Ops.duplicateLines(it, listOf(i)) } }
        if (ln.span().first != null) out += Cmd("Clear its times", group = "Timing") { s.perform { Ops.clearTimes(it, listOf(Row(i))) } }
        out += Cmd("Delete the line", danger = true, group = "Order", quick = "Delete line") { s.perform { Ops.deleteLines(it, listOf(i)) } }
        return out
    }

    // ------------------------------------------------------ the toolbar menus

    fun lines(): List<Cmd> = buildList {
        val c = cur
        if (c != null && c.second == 0) add(Cmd("Split at the cursor") { s.perform { Ops.splitLine(it, c.first, wordOf(c)) } })
        add(Cmd("Merge") {
            val ls = lines
            if (ls.size > 1) s.perform { Ops.mergeRuns(it, ls) } else if (ls.size == 1) s.perform { Ops.mergeLines(it, ls[0], 2) }
            s.selected = emptySet()
        })
        add(Cmd("Insert a line") {
            val at = (lines.maxOrNull() ?: -1) + 1
            ask(Ask.Words("New line", "Goes in at line ${at + 1}, untimed.", "") { txt ->
                if (txt.isNotBlank()) s.perform { Ops.insertLine(it, at, txt) }
            })
        })
        add(Cmd("Duplicate") { s.perform { Ops.duplicateRows(it, rows) }; s.selected = emptySet() })
        add(Cmd("Move up ↑") { s.perform { Ops.moveRows(it, rows, -1) } })
        add(Cmd("Move down ↓") { s.perform { Ops.moveRows(it, rows, 1) } })
        add(Cmd("Delete") { s.perform { Ops.deleteRows(it, rows) }; s.selected = emptySet() })
        add(Cmd("Select every line") { s.selected = s.doc.lines.indices.map { it to 0 }.toSet() })
    }

    fun words(): List<Cmd> = buildList {
        add(Cmd("Auto split…") { ask(Ask.AutoSplit) })
        val c = cur
        if (c != null) {
            val wi = wordOf(c)
            add(Cmd("Split word…") { ask(Ask.Split(c.first, c.second, wi)) })
            add(Cmd("Merge syllables") { s.perform { Ops.mergeSyllables(it, c.first, c.second, c.third, c.third + 1) } })
            add(Cmd("Join words") { s.perform { Ops.joinWords(it, c.first, c.second, wi) } })
            add(Cmd("Break word") { s.perform { Ops.endWord(it, c.first, c.second, c.third) } })
            add(Cmd("Time as one") { s.perform { Ops.joinAsOne(it, c.first, c.second, wi) } })
        }
        add(Cmd("Syllabify the selected lines") {
            val rs = rows
            s.perform { d ->
                val n = rs.count { r -> Ops.syllabify(d, r.line, r.voice ?: 0) != null }
                if (n > 0) "split words on $n row(s)" else null
            }
        })
        add(Cmd("Attach punctuation") { s.perform { Ops.absorbMarks(it) } })
    }

    fun voices(): List<Cmd> = buildList {
        val c = cur
        if (c != null && c.second == 0) add(Cmd("Make backing (from the cursor on)") {
            val n = s.doc.lines[c.first].lead.syls.size
            s.perform { Ops.toBackground(it, c.first, c.third, n - 1) }
        })
        add(Cmd("Make lead") { s.perform { Ops.toLeads(it, lines.map { Row(it) }) } })
        add(Cmd("Main / duet") {
            val ls = lines
            val duet = ls.all { s.doc.lines.getOrNull(it)?.agent == "v1" }
            s.perform { Ops.setAgent(it, ls, if (duet) "v2" else "v1") }
        })
        add(Cmd("Find ad-libs") { s.perform { Ops.gatherAllAdlibs(it) } })
        add(Cmd("Swap voices") { s.perform { d -> Ops.swapAgents(d, s.selectedLines.ifEmpty { null }) } })
    }

    fun timing(): List<Cmd> = buildList {
        add(Cmd("Clear") { s.perform { Ops.clearTimes(it, rows) } })
        add(Cmd("Copy from repeat") {
            val ls = lines
            s.perform { d ->
                val said = ls.mapNotNull { Ops.fillFromRepeat(d, it) }
                when {
                    said.size == 1 -> said[0]
                    said.isNotEmpty() -> "${said.size} lines timed from earlier repeats"
                    else -> { s.said = "no earlier repeat with times"; null }
                }
            }
        })
        add(Cmd("Time from first word") { val ls = lines; s.perform { d -> ls.mapNotNull { Ops.fromFirst(d, it, 0) }.firstOrNull() } })
        add(Cmd("Spread") { s.perform { Ops.spreadRows(it, rows) } })
        add(Cmd("Close gaps") {
            val rs = s.selectedRows.ifEmpty { s.doc.lines.indices.map { Row(it) } }
            s.perform { Ops.fillGaps(it, rs) }
        })
        add(Cmd("Tidy ends") { s.perform { Ops.snapLineEnds(it) } })
        add(Cmd("Offset…") { ask(Ask.Offset) })
    }

    fun drag(): List<Cmd> = buildList {
        add(Cmd("Play the row") { s.replay(t) })
        add(Cmd("Skip it") { s.skipRow() })
        add(Cmd("Previous row") { s.armBy(-1) })
        add(Cmd("Next row") { s.armBy(1) })
    }

    fun file(): List<Cmd> = listOf(
        Cmd("Song info…") { ask(Ask.Info) },
        Cmd("Edit as text…") { ask(Ask.AsText) },
        Cmd("Find and replace…") { s.finding = true },
    )

    /** What can be done to the selected rows: the selection bar's "More…". */
    fun selection(): List<Cmd> = buildList {
        val rs = s.selectedRows
        val ls = s.selectedLines
        val clear = { s.selected = emptySet() }
        if (ls.size > 1) add(Cmd("Merge", group = "Lines", quick = "Merge") { s.perform { Ops.mergeRuns(it, ls) }; clear() })
        add(Cmd("Duplicate", group = "Lines", quick = "Duplicate") { s.perform { Ops.duplicateRows(it, rs) }; clear() })
        add(Cmd("Move up", group = "Lines") { s.perform { Ops.moveRows(it, rs, -1) } })
        add(Cmd("Move down", group = "Lines") { s.perform { Ops.moveRows(it, rs, 1) } })
        add(Cmd("Select every line", group = "Lines") { s.selected = s.doc.lines.indices.map { it to 0 }.toSet() })
        add(Cmd("Spread", group = "Timing") { s.perform { Ops.spreadRows(it, rs) } })
        add(Cmd("Clear times", group = "Timing", quick = "Clear times") { s.perform { Ops.clearTimes(it, rs) } })
        add(Cmd("Offset…", group = "Timing") { ask(Ask.Offset) })
        add(Cmd("Main / duet", group = "Voices") { s.perform { d -> Ops.swapAgents(d, ls) } })
        if (rs.all { it.voice == 0 }) {
            add(Cmd("Ad-lib of line above", group = "Voices") { s.perform { Ops.linesToBacking(it, rs, -1) }; clear() })
            add(Cmd("Take ad-lib into lead", group = "Voices") { s.perform { Ops.toLeads(it, rs) } })
        } else {
            add(Cmd("Make ordinary line", group = "Voices") { s.perform { Ops.adlibsToLines(it, rs) }; clear() })
            add(Cmd("Own row", group = "Voices") { s.perform { Ops.splitOffBackings(it, rs) }; clear() })
        }
        add(Cmd("Delete", danger = true, group = "Lines", quick = "Delete") { s.perform { Ops.deleteRows(it, rs) }; clear() })
    }

    /** The nudges the old Timing toolbar had, first in the ⋯ sheet's Timing group. */
    fun nudges(): List<Cmd> = listOf(-0.05, -0.01, 0.01, 0.05).map { d ->
        Cmd("%+.2fs".format(java.util.Locale.ROOT, d).replace("-", "−")) { shift(d) }
    }

    /** Shift [rows] (or the cursor's row) by [delta]. */
    fun shift(delta: Double) {
        val rs = rows
        if (rs.isEmpty()) { s.said = "tap a word first"; return }
        s.perform { Ops.shift(it, rs, delta) }
    }

    fun applyText(text: String) = s.perform { Ops.applyText(it, text) }
}
