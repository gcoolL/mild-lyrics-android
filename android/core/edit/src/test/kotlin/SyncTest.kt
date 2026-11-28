package lyrics.edit

import lyrics.document.*
import kotlin.test.*

class SyncTest {
    private fun doc() = Doc(listOf(
        Line(Group(listOf(Syl("I"), Syl("can"), Syl("not"), Syl("go")))),
        Line(Group(listOf(Syl("la"), Syl("la"))), bg = listOf(Group(listOf(Syl("ooh"))))),
    ))

    @Test
    fun sharePinsTheShortOnes() {
        val got = share(listOf(10.0, 100.0, 100.0), 150.0, 40.0)
        assertEquals(40.0, got[0])
        assertEquals(150.0, got.sum(), 1e-9)
    }

    @Test
    fun cellAtNeverFallsBetween() {
        val bar = Bar(width = 400.0, pad = 10.0, gap = 4.0, cellH = 40.0, cell = 60.0, minCell = 48.0).layout(4)
        val c = bar.cells
        assertEquals(0, bar.cellAt(-50.0, 20.0))
        // A point in the gap before slice 2 belongs to slice 2.
        assertEquals(2, bar.cellAt(c[2].left - 2.0, 20.0))
        assertEquals(3, bar.cellAt(9999.0, 20.0))
    }

    @Test
    fun wrapsIntoRowsAndKeepsTheFloor() {
        val bar = Bar(width = 200.0, pad = 0.0, gap = 0.0, cellH = 40.0, cell = 60.0, minCell = 48.0).layout(10)
        assertTrue(bar.rows > 1)
        assertTrue(bar.cells.all { it.width >= 48.0 })
    }

    @Test
    fun aDragStampsAndCancelUndoesTheWholePass() {
        val h = History(doc())
        val sweep = Sweep(h)
        sweep.begin(0, 0, 0, 1.0)
        assertTrue(sweep.moved(2, 1.6, from = 0))
        assertTrue(sweep.moved(1, 1.8, from = 0))
        assertEquals(2, sweep.pass!!.stamped.size)
        assertNull(h.doc.lines[0].lead.syls[2].start)
        assertEquals(2, sweep.done(2.0))
        val s = h.doc.lines[0].lead.syls
        assertEquals(1.0, s[0].start)
        assertEquals(2.0, s[1].end)
        assertTrue(h.undo())
        assertFalse(h.doc.lines[0].lead.syls[0].timed)

        sweep.begin(0, 0, 0, 1.0)
        sweep.cancel()
        assertFalse(h.doc.lines[0].lead.syls[0].timed)
    }

    @Test
    fun advanceGoesToTheAdlibAndReplays() {
        var d = doc()
        d = edit(d) { Ops.spread(it, 0); Ops.setTime(it, 1, 0, 0, 5.0, 5.5); Ops.setTime(it, 1, 0, 1, 5.5, 6.0) }!!.doc
        val h = History(Doc(d.lines.mapIndexed { i, ln ->
            if (i == 0) ln.copy(lead = Group(ln.lead.syls.map { it.copy(start = 1.0, end = 1.0) })) else ln
        }))
        assertEquals(Next.Arm(1, 1, replay = false), advanceDrag(h.doc, 0, 0))
        assertEquals(Next.Arm(1, 1, replay = true), advanceDrag(h.doc, 1, 0))
    }

    @Test
    fun nullOpsLeaveNoUndo() {
        val h = History(doc())
        assertNull(h.apply { Ops.moveLines(it, listOf(0), -1) })
        assertFalse(h.canUndo)
        assertNotNull(h.apply { Ops.swapAgents(it) })
        assertTrue(h.canUndo)
    }

    @Test
    fun actionsExplainThemselves() {
        val s = Actions.State(mode = "tap", hasAudio = true, hasCursor = false)
        assertNotNull(Actions.why("drag_replay", s))
        assertNotNull(Actions.why("sync_start", s))
        assertNull(Actions.why("play_pause", s))
    }
}
