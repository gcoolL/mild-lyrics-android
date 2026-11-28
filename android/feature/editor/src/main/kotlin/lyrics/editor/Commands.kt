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

/** One command: what it says, and what it does. */
data class Cmd(val label: String, val danger: Boolean = false, val go: () -> Unit)

/** What a command may ask the screen to open: a prompt, a dialogue. */
sealed interface Ask {
    data class Words(val title: String, val hint: String, val initial: String, val apply: (String) -> Unit) : Ask
    data object Info : Ask
    data object Offset : Ask
    data object AsText : Ask
    data object AutoSplit : Ask
    data class Split(val line: Int, val voice: Int, val word: Int) : Ask
    data object Settings : Ask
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
        out += Cmd("Edit text…") {
            ask(Ask.Words("Edit syllable", "A space makes two words; its time is shared out between them.", syl.text) { txt ->
                s.perform { Ops.setText(it, line, voice, k, txt) }
            })
        }
        out += Cmd("Play from here") { play(syl.start ?: s.doc.lines[line].span().first) }
        out += Cmd(if (run.size > 1) "Cut this word again into syllables" else "Cut this word into syllables") {
            s.perform { Ops.syllabify(it, line, voice, listOf(wi), resplit = true) }
        }
        out += Cmd("Split this word…") { ask(Ask.Split(line, voice, wi)) }
        if (k + 1 < g.syls.size && syl.part) out += Cmd("Merge with the next syllable") {
            s.perform { Ops.mergeSyllables(it, line, voice, k, k + 1) }
        }
        if (wi + 1 < words.size) {
            out += Cmd("Join with the next word") { s.perform { Ops.joinWords(it, line, voice, wi) } }
            out += Cmd("Time as one with the next word") { s.perform { Ops.joinAsOne(it, line, voice, wi) } }
        }
        if (syl.part) out += Cmd("Break the word after this syllable") { s.perform { Ops.endWord(it, line, voice, k) } }
        out += Cmd("Insert a word before") {
            ask(Ask.Words("Insert a word", "Goes in before “${g.wordText(run)}”, untimed.", "") { txt ->
                s.perform { d -> Ops.insertSyllable(d, line, voice, run.first(), txt.ifBlank { "word" }) }
            })
        }
        out += Cmd("Insert a word after") {
            ask(Ask.Words("Insert a word", "Goes in after “${g.wordText(run)}”, untimed.", "") { txt ->
                s.perform { d -> Ops.insertSyllable(d, line, voice, run.last() + 1, txt.ifBlank { "word" }) }
            })
        }
        if (syl.timed) out += Cmd("Clear this word's times") { s.perform { Ops.untime(it, line, voice, run) } }
        if (run.size > 1) out += Cmd("Delete this syllable", danger = true) { s.perform { Ops.deleteSyllables(it, line, voice, k, k) } }
        out += Cmd("Delete this word", danger = true) { s.perform { Ops.deleteWords(it, listOf(Pick(line, voice, wi))) } }
        if (voice == 0) {
            if (line > 0 && wi == 0) out += Cmd("Move the word up a line") { s.perform { Ops.moveWord(it, line, voice, wi, -1) } }
            if (line + 1 < s.doc.lines.size && wi == words.size - 1) out += Cmd("Move the word down a line") { s.perform { Ops.moveWord(it, line, voice, wi, 1) } }
            if (wi > 0) out += Cmd("Split the line here") { s.perform { Ops.splitLine(it, line, wi) } }
            out += Cmd("From here on is a backing vocal") { s.perform { Ops.toBackground(it, line, k, g.syls.size - 1) } }
            if (line > 0) out += Cmd("Make this line an ad-lib of the line above") { s.perform { Ops.toBacking(it, line, 0, line - 1) } }
            if (line + 1 < s.doc.lines.size) out += Cmd("Make it an ad-lib of the line below") { s.perform { Ops.toBacking(it, line, 0, line + 1) } }
        } else {
            if (line > 0) out += Cmd("Move this ad-lib to the line above") { s.perform { Ops.moveBacking(it, line, voice, line - 1) } }
            if (line + 1 < s.doc.lines.size) out += Cmd("Move this ad-lib to the line below") { s.perform { Ops.moveBacking(it, line, voice, line + 1) } }
            val n = s.doc.lines[line].bg.size
            if (voice > 1) out += Cmd("Move it up among this line's ad-libs") { s.perform { Ops.moveBacking(it, line, voice, line, voice - 2) } }
            if (voice < n) out += Cmd("Move it down among them") { s.perform { Ops.moveBacking(it, line, voice, line, voice) } }
            out += Cmd("Give it a line of its own") { s.perform { Ops.splitOffBacking(it, line, voice) } }
            out += Cmd("Make it an ordinary line") { s.perform { Ops.adlibToLine(it, line, voice) } }
            if (g.syls.any { ';' in it.text }) out += Cmd("Split it at the ; into separate ad-libs") { s.perform { Ops.splitBackingOn(it, line, voice) } }
            out += Cmd("Fold this backing vocal into the lead") { s.perform { Ops.toLead(it, line, voice - 1) } }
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
            Cmd("Cut these $n words into syllables") {
                s.perform { d ->
                    var k = 0
                    for ((lv, ps) in p.groupBy { it.line to it.voice }) if (Ops.syllabify(d, lv.first, lv.second, ps.map { it.word }, resplit = true) != null) k++
                    if (k > 0) "cut the picked words in $k voice(s)" else null
                }
            },
            Cmd("Join these $n words") { s.perform { Ops.joinRun(it, p) }; done() },
            Cmd("Time these $n words as one") { s.perform { Ops.joinRunAsOne(it, p) }; done() },
            Cmd("Break the picked words apart") { s.perform { Ops.breakWords(it, p) }; done() },
            Cmd("Clear the times of these $n words") {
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
            Cmd("Delete these $n words", danger = true) { s.perform { Ops.deleteWords(it, p) }; done() },
            Cmd("Unpick them") { done() },
        )
    }

    // ------------------------------------------------------------- one line

    fun line(i: Int): List<Cmd> {
        val ln = s.doc.lines.getOrNull(i) ?: return emptyList()
        val w = s.doc.working()
        val out = mutableListOf<Cmd>()
        out += Cmd("Play from this line") { play(ln.span().first) }
        out += Cmd("Rewrite the line…") {
            ask(Ask.Words("Line ${i + 1}", "Words still there keep their times; > for the duet voice, (brackets) for ad-libs.",
                lyrics.document.asText(lyrics.document.Doc(listOf(ln)))) { txt -> s.perform { Ops.rewriteLine(it, i, txt) } })
        }
        out += Cmd("Select") { s.toggleSelect(i, 0) }
        out += Cmd("Insert a line below") {
            ask(Ask.Words("New line", "Goes in under line ${i + 1}, untimed.", "") { txt ->
                if (txt.isNotBlank()) s.perform { Ops.insertLine(it, i + 1, txt) }
            })
        }
        out += Cmd("Add an ad-lib") {
            ask(Ask.Words("New ad-lib", "A backing vocal under line ${i + 1}.", "") { txt ->
                if (txt.isNotBlank()) s.perform { Ops.insertAdlib(it, i, txt) }
            })
        }
        if (repeatSource(w, i) != null) out += Cmd("Copy the times from line ${repeatSource(w, i)!! + 1}") {
            s.perform { d ->
                Ops.fillFromRepeat(d, i) ?: run { s.said = "tap its first word first, then this"; null }
            }
        }
        val runs = ln.lead.words()
        if (runs.size > 1 && ln.lead.syls[runs[0][0]].timed && runs.drop(1).none { ln.lead.syls[it[0]].timed })
            out += Cmd("Time the rest from the first word") { s.perform { Ops.fromFirst(it, i, 0) } }
        if (ln.span().first != null) {
            out += Cmd("Spread the line's time over its syllables") { s.perform { Ops.spread(it, i, 0) } }
            out += Cmd("Close gaps between its words") { s.perform { Ops.fillGaps(it, listOf(Row(i))) } }
        }
        if (inlineAdlibs(w, i).isNotEmpty()) {
            out += Cmd("Take the (bracketed) words out as one ad-lib") { s.perform { Ops.gatherAdlibs(it, i, "gather") } }
            out += Cmd("…as separate ad-libs") { s.perform { Ops.gatherAdlibs(it, i, "separate") } }
        }
        out += Cmd(if (ln.agent == "v1") "Make it the duet voice" else "Make it the main voice") {
            s.perform { Ops.setAgent(it, listOf(i), if (ln.agent == "v1") "v2" else "v1") }
        }
        if (i + 1 < s.doc.lines.size) out += Cmd("Merge with the next line") { s.perform { Ops.mergeLines(it, i, 2) } }
        if (i > 0) out += Cmd("Make it an ad-lib of the line above") { s.perform { Ops.toBacking(it, i, 0, i - 1) } }
        if (i > 0) out += Cmd("Move up") { s.perform { Ops.moveLines(it, listOf(i), -1) } }
        if (i + 1 < s.doc.lines.size) out += Cmd("Move down") { s.perform { Ops.moveLines(it, listOf(i), 1) } }
        out += Cmd("Duplicate") { s.perform { Ops.duplicateLines(it, listOf(i)) } }
        if (ln.span().first != null) out += Cmd("Clear its times") { s.perform { Ops.clearTimes(it, listOf(Row(i))) } }
        out += Cmd("Delete the line", danger = true) { s.perform { Ops.deleteLines(it, listOf(i)) } }
        return out
    }

    // ------------------------------------------------------ the toolbar menus

    fun lines(): List<Pair<String, () -> Unit>> = buildList {
        val c = cur
        if (c != null && c.second == 0) add("Split at the cursor" to { s.perform { Ops.splitLine(it, c.first, wordOf(c)) } })
        add("Merge" to {
            val ls = lines
            if (ls.size > 1) s.perform { Ops.mergeRuns(it, ls) } else if (ls.size == 1) s.perform { Ops.mergeLines(it, ls[0], 2) }
            s.selected = emptySet()
        })
        add("Insert a line" to {
            val at = (lines.maxOrNull() ?: -1) + 1
            ask(Ask.Words("New line", "Goes in at line ${at + 1}, untimed.", "") { txt ->
                if (txt.isNotBlank()) s.perform { Ops.insertLine(it, at, txt) }
            })
        })
        add("Duplicate" to { s.perform { Ops.duplicateRows(it, rows) }; s.selected = emptySet() })
        add("Move up ↑" to { s.perform { Ops.moveRows(it, rows, -1) } })
        add("Move down ↓" to { s.perform { Ops.moveRows(it, rows, 1) } })
        add("Delete" to { s.perform { Ops.deleteRows(it, rows) }; s.selected = emptySet() })
        add("Select every line" to { s.selected = s.doc.lines.indices.map { it to 0 }.toSet() })
    }

    fun words(): List<Pair<String, () -> Unit>> = buildList {
        add("Auto split…" to { ask(Ask.AutoSplit) })
        val c = cur
        if (c != null) {
            val wi = wordOf(c)
            add("Split word…" to { ask(Ask.Split(c.first, c.second, wi)) })
            add("Merge syllables" to { s.perform { Ops.mergeSyllables(it, c.first, c.second, c.third, c.third + 1) } })
            add("Join words" to { s.perform { Ops.joinWords(it, c.first, c.second, wi) } })
            add("Break word" to { s.perform { Ops.endWord(it, c.first, c.second, c.third) } })
            add("Time as one" to { s.perform { Ops.joinAsOne(it, c.first, c.second, wi) } })
        }
        add("Syllabify the selected lines" to {
            val rs = rows
            s.perform { d ->
                val n = rs.count { r -> Ops.syllabify(d, r.line, r.voice ?: 0) != null }
                if (n > 0) "split words on $n row(s)" else null
            }
        })
        add("Attach punctuation" to { s.perform { Ops.absorbMarks(it) } })
    }

    fun voices(): List<Pair<String, () -> Unit>> = buildList {
        val c = cur
        if (c != null && c.second == 0) add("Make backing (from the cursor on)" to {
            val n = s.doc.lines[c.first].lead.syls.size
            s.perform { Ops.toBackground(it, c.first, c.third, n - 1) }
        })
        add("Make lead" to { s.perform { Ops.toLeads(it, lines.map { Row(it) }) } })
        add("Main / duet" to {
            val ls = lines
            val duet = ls.all { s.doc.lines.getOrNull(it)?.agent == "v1" }
            s.perform { Ops.setAgent(it, ls, if (duet) "v2" else "v1") }
        })
        add("Find ad-libs" to { s.perform { Ops.gatherAllAdlibs(it) } })
        add("Swap voices" to { s.perform { d -> Ops.swapAgents(d, s.selectedLines.ifEmpty { null }) } })
    }

    fun timing(): List<Pair<String, () -> Unit>> = buildList {
        add("Clear" to { s.perform { Ops.clearTimes(it, rows) } })
        add("Copy from repeat" to {
            val ls = lines
            s.perform { d ->
                val said = ls.mapNotNull { Ops.fillFromRepeat(d, it) }
                when {
                    said.size == 1 -> said[0]
                    said.isNotEmpty() -> "${said.size} lines timed from earlier repeats"
                    else -> { s.said = "nothing repeats a timed line here — or tap its first word first"; null }
                }
            }
        })
        add("Time from first word" to { val ls = lines; s.perform { d -> ls.mapNotNull { Ops.fromFirst(d, it, 0) }.firstOrNull() } })
        add("Spread" to { s.perform { Ops.spreadRows(it, rows) } })
        add("Close gaps" to {
            val rs = s.selectedRows.ifEmpty { s.doc.lines.indices.map { Row(it) } }
            s.perform { Ops.fillGaps(it, rs) }
        })
        add("Tidy ends" to { s.perform { Ops.snapLineEnds(it) } })
        add("Offset…" to { ask(Ask.Offset) })
    }

    fun drag(): List<Pair<String, () -> Unit>> = buildList {
        add("Play the row" to { s.replay(t) })
        add("Skip it" to { s.skipRow() })
        add("Previous row" to { s.armBy(-1) })
        add("Next row" to { s.armBy(1) })
    }

    fun file(): List<Pair<String, () -> Unit>> = listOf(
        "Song info…" to { ask(Ask.Info) },
        "Edit as text…" to { ask(Ask.AsText) },
        "Find and replace…" to { s.finding = true },
        "Timing settings…" to { ask(Ask.Settings) },
    )

    /** Shift [rows] (or the cursor's row) by [delta]. */
    fun shift(delta: Double) {
        val rs = rows
        if (rs.isEmpty()) { s.said = "tap a word first"; return }
        s.perform { Ops.shift(it, rs, delta) }
    }

    fun applyText(text: String) = s.perform { Ops.applyText(it, text) }
}
