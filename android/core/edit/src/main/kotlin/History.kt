package lyrics.edit

import lyrics.document.Doc

/**
 * Undo, the desktop's way: snapshots, not commands (`push_undo`, `do`,
 * `undo`, `redo` in `editor/app.py`).
 *
 * A [Doc] is immutable, so a snapshot is a reference rather than the deep
 * copy the desktop has to take -- keeping [depth] of them costs whatever the
 * edits between them changed, not [depth] whole documents.
 *
 * [apply] is the one funnel: it snapshots, runs the op, and when the op
 * answers null (it did nothing) it drops the snapshot again, so a button that
 * changed nothing leaves nothing behind to undo.
 */
class History(start: Doc, private val depth: Int = 80) {
    var doc: Doc = start
        private set
    private val undos = ArrayDeque<Doc>()
    private val redos = ArrayDeque<Doc>()

    /** Bumped on every change, so a UI can key off it cheaply. */
    var version = 0
        private set

    val canUndo get() = undos.isNotEmpty()
    val canRedo get() = redos.isNotEmpty()

    /** Run [op] as one undoable step; its sentence, or null if nothing changed. */
    fun apply(op: (WDoc) -> String?): String? {
        val got = edit(doc, op) ?: return null
        push()
        doc = got.doc
        version++
        return got.said
    }

    /** Replace the document as one undoable step (a load, a paste, a gesture's result). */
    fun replace(next: Doc) {
        if (next == doc) return
        push()
        doc = next
        version++
    }

    /**
     * Change the document WITHOUT a new undo step -- the moves inside one drag.
     * The drag took its snapshot when it began ([mark]), so the whole pass
     * undoes as one.
     */
    fun amend(op: (WDoc) -> String?) {
        val got = edit(doc, op) ?: return
        doc = got.doc
        version++
    }

    /** Take a snapshot now, for a gesture that will [amend] several times. */
    fun mark() = push()

    /** Throw away the last snapshot without going back to it (the gesture changed nothing). */
    fun unmark() {
        undos.removeLastOrNull()
    }

    fun undo(): Boolean {
        val prev = undos.removeLastOrNull() ?: return false
        redos.addLast(doc)
        doc = prev
        version++
        return true
    }

    fun redo(): Boolean {
        val next = redos.removeLastOrNull() ?: return false
        undos.addLast(doc)
        doc = next
        version++
        return true
    }

    private fun push() {
        undos.addLast(doc)
        while (undos.size > depth) undos.removeFirst()
        redos.clear()
    }
}
