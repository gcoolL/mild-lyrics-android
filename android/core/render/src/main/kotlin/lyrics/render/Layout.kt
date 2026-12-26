package lyrics.render

import android.graphics.Paint
import lyrics.syllables.Piece

/**
 * Where the words go, with no clock in it.
 *
 * Ported from `advance`, `split_to_fit`, `wrap_shape` and `stamp_rows` in
 * `aligner/lyrics_gui.py`. Hand wrapping, deliberately: the column is measured
 * fragment by fragment because every fragment is a syllable with its own
 * timing, and a text engine that laid out the line as a string would give back
 * a line, not the boxes each syllable ended up in.
 */

/** How many shapes one face remembers before the memo is cleared. */
private const val SHAPE_MEMO = 4096

/** How many advances one face remembers. */
private const val ADVANCE_MEMO = 8192

/**
 * One fragment on a row: where it sits, how wide it is, what it says, and the
 * piece and chunk it came out of.
 */
data class Frag(val x: Float, val w: Float, val text: String,
                val piece: Int, val chunk: Int)

/**
 * The same, with this document's times written onto it, and where it was cut
 * from: which of the line's syllables, and the character it starts at there.
 */
data class Stamped(val x: Float, val w: Float, val text: String,
                   val start: Double?, val end: Double?, val piece: Int = -1, val from: Int = 0)

/** A wrapped line: its rows, and the character lengths of every split piece. */
data class Shape(val rows: List<List<Frag>>, val chunks: Map<Int, List<Int>>)

/**
 * Text measurement, remembered per face.
 *
 * Measurement is the whole cost of a cold layout, and a cold layout is not a
 * rare event: the cache is emptied by every resize and every track change, and
 * -- the case this is really for -- by a better source arriving mid-song,
 * which is the same words with a better clock. The fragments are identical
 * across a re-time, so the second cold layout asks the font exactly what the
 * first one did.
 *
 * The memo hangs off the face rather than off the view, so it survives the
 * layout cache being emptied and dies by itself when the type changes.
 */
class Face(val paint: Paint) {
    private val adv = HashMap<String, Float>()
    private val shapes = HashMap<Any, Shape>()

    /** The width of [text] in this face. */
    fun advance(text: String): Float {
        adv[text]?.let { return it }
        if (adv.size > ADVANCE_MEMO) adv.clear()
        val got = paint.measureText(text)
        adv[text] = got
        return got
    }

    /**
     * Where each grapheme of [chars] starts inside [text], as the font shapes
     * the whole run -- kerning included, so letters drawn one at a time land
     * exactly where the word drawn whole puts them.
     */
    fun offsets(text: String, chars: List<String>): FloatArray {
        val out = FloatArray(chars.size)
        val lead = text.length - text.trimStart().length
        var at = lead
        for (i in chars.indices) {
            out[i] = runCatching { paint.getRunAdvance(text, 0, text.length, 0, text.length, false, at) }
                .getOrElse { advance(text.substring(0, at)) }
            at += chars[i].length
            if (at > text.length) at = text.length
        }
        return out
    }

    /** Line height, as the stack spaces its lines by. */
    fun height(): Float = paint.fontMetrics.let { it.descent - it.ascent + it.leading }

    /** How tall a capital is. */
    val capital: Float by lazy {
        android.graphics.Rect().also { paint.getTextBounds("H", 0, 1, it) }.height().toFloat()
    }

    /** How far the letters reach below the baseline, as a positive. */
    fun descent(): Float = paint.fontMetrics.descent

    /** How far the baseline sits below the top of the line, as a positive. */
    fun ascent(): Float = -paint.fontMetrics.ascent

    internal fun shaped(key: Any, make: () -> Shape): Shape {
        shapes[key]?.let { return it }
        if (shapes.size > SHAPE_MEMO) shapes.clear()
        val got = make()
        shapes[key] = got
        return got
    }
}

/**
 * Break one timed fragment into chunks that each fit the column.
 *
 * Japanese and Chinese lines carry no spaces, so the whole line arrives as a
 * single unbreakable token and used to run straight off the right edge. Split
 * it per character and interpolate the timings across the pieces.
 */
internal fun splitToFit(piece: Piece, face: Face, width: Float): List<Piece> = cutToFit(piece, face, width).map { it.first }

/** Where a word too wide for the column may be cut: just after these. */
internal const val BREAK_AFTER = "-\u2010\u2013\u2014/"

/** Drawn after a word cut between two letters. */
private const val HYPHEN = "-"

/**
 * Whether a word cut between these letters is marked with a hyphen: both of an alphabet whose
 * words are (Latin, Greek, Cyrillic), not CJK or Thai, which break anywhere unmarked.
 */
private fun hyphenates(a: Char, b: Char): Boolean =
    listOf(a, b).all { it.isLetter() && (it < '\u0530' || it in '\u1e00'..'\u1fff') }

/** [splitToFit], each piece with whether a hyphen of ours ends it. */
private fun cutToFit(piece: Piece, face: Face, width: Float): List<Pair<Piece, Boolean>> {
    val txt = piece.text
    if (txt.length < 2 || face.advance(txt) <= width) return listOf(piece to false)
    val chunks = mutableListOf<Pair<String, Boolean>>()
    var a = 0
    while (a < txt.length) {
        // The longest run from here that fits...
        var b = a + 1
        while (b < txt.length && face.paint.measureText(txt.substring(a, b + 1)) <= width) b++
        // ...ended after its last hyphen or dash where it has one:
        // "Na-na-na-na-na-na-" / "na", not "Na-na-na-na-na-na-n" / "a".
        var mark = false
        if (b < txt.length) {
            val cut = (b downTo a + 2).firstOrNull { txt[it - 1] in BREAK_AFTER }
            if (cut != null) b = cut
            else if (hyphenates(txt[b - 1], txt[b])) {
                // Cut between two letters: "Supercalifragi-" / "listic", not two words.
                val hy = face.advance(HYPHEN)
                fun fits(k: Int) = face.paint.measureText(txt.substring(a, k)) + hy <= width
                var k = b
                while (k > a + 1 && !fits(k)) k--
                if (fits(k) && hyphenates(txt[k - 1], txt[k])) { b = k; mark = true }
            }
        }
        chunks.add(txt.substring(a, b) to mark)
        a = b
    }
    if (chunks.size < 2) return listOf(piece to false)
    val timed = piece.end > piece.start
    val out = mutableListOf<Pair<Piece, Boolean>>()
    var t = piece.start
    val total = txt.length
    for ((i, one) in chunks.withIndex()) {
        val (c, mark) = one
        val last = i == chunks.size - 1
        val end = if (last || !timed) piece.end
                  else t + (piece.end - piece.start) * c.length / total
        out.add(Piece(t, end, if (mark) c + HYPHEN else c, if (last) piece.part else true) to mark)
        t = end
    }
    return out
}

/** Marks that may not start a row. */
private const val NO_LEAD = ",.!?;:)]}\u2019\u201d\u3001\u3002\uff0c\uff0e\uff01\uff1f\uff1b\uff1a\uff09\u300d\u300f\u3011\u3009\u300b"

private fun said(word: List<Triple<Int, Int, Piece>>) = word.joinToString("") { it.third.text }

/** Whether a word opens with a mark that may not start a row. */
private fun leadsBadly(word: List<Triple<Int, Int, Piece>>): Boolean =
    said(word).trimStart().firstOrNull()?.let { it in NO_LEAD } == true

/** Whether a word is drawn against the one before without a space: only marks, and not ? ! : ; */
private fun gluesBack(word: List<Triple<Int, Int, Piece>>): Boolean {
    val txt = said(word).trim()
    return leadsBadly(word) && txt[0] !in "?!:;" && txt.none { it.isLetterOrDigit() }
}

/**
 * Where the words go, given the face and the width.
 *
 * Rows of (x, advance, text, piece, chunk), plus the character lengths of
 * every piece that had to be split. Nothing here reads a time: the wrapping is
 * decided by the text, the face and the width, so a better clock for the same
 * words costs only the stamping.
 */
fun wrapShape(pieces: List<Piece>, face: Face, width: Float,
              align: String = "left"): Shape {
    val key = listOf(pieces.map { it.text to it.part }, width.toInt(), align)
    return face.shaped(key) { wrapped(pieces, face, width, align) }
}

private fun wrapped(pieces: List<Piece>, face: Face, width: Float,
                    align: String): Shape {
    // A word is the run up to and including the next piece not marked as part
    // of one -- which is the same grouping the document already spells.
    val words = mutableListOf<MutableList<Triple<Int, Int, Piece>>>()
    var cur = mutableListOf<Triple<Int, Int, Piece>>()
    for ((i, pc) in pieces.withIndex()) {
        cur.add(Triple(i, 0, pc))
        if (!pc.part) { words.add(cur); cur = mutableListOf() }
    }
    if (cur.isNotEmpty()) words.add(cur)

    val chunks = HashMap<Int, List<Int>>()
    val rows = mutableListOf<MutableList<Frag>>(mutableListOf())
    var x = 0f
    val lastWord = words.size - 1
    val glued = words.indices.map { it < lastWord && gluesBack(words[it + 1]) }
    // Where the word before this one starts: its row, and its place on it.
    var before: Pair<Int, Int>? = null
    for ((wi, word0) in words.withIndex()) {
        var word = word0
        var adv: List<Float>? = word.map { face.advance(it.third.text) }
        val core = adv!!.sum()
        var atomic = true
        if (core > width) {
            // Too wide even alone: cut it, and let the pieces wrap.
            val grown = mutableListOf<Triple<Int, Int, Piece>>()
            for ((i, _c, pc) in word) {
                val subs = cutToFit(pc, face, width)
                // Its letters' count, our hyphen left out: the timing's share.
                if (subs.size > 1) chunks[i] = subs.map { (sub, mark) -> sub.text.length - (if (mark) 1 else 0) }
                subs.forEachIndexed { ci, (sub, _) -> grown.add(Triple(i, ci, sub)) }
            }
            word = grown
            adv = null
            atomic = false
        } else if (x + core > width && rows.last().isNotEmpty()) {
            // A row never starts with a closing mark: the word before comes down with it.
            var carry = emptyList<Frag>()
            val at = before
            if (leadsBadly(word) && at != null && at.first == rows.size - 1 && at.second > 0) {
                val tail = rows.last().subList(at.second, rows.last().size)
                carry = tail.toList()
                tail.clear()
            }
            rows.add(mutableListOf()); x = 0f
            for (f in carry) { rows.last().add(f.copy(x = x)); x += f.w }
        }
        before = rows.size - 1 to rows.last().size
        val lastPiece = word.size - 1
        for ((j, entry) in word.withIndex()) {
            val (i, ci, pc) = entry
            var txt = pc.text
            val w: Float
            if (j == lastPiece && wi < lastWord && !glued[wi]) {
                // The space between two words belongs to the word before it,
                // so a fill sweeping the word sweeps its gap too.
                txt += " "
                w = face.advance(txt)
            } else if (adv != null) w = adv[j]
            else w = face.advance(txt)
            if (!atomic && x + w > width && rows.last().isNotEmpty()) {
                rows.add(mutableListOf()); x = 0f
            }
            rows.last().add(Frag(x, w, txt, i, ci))
            x += w
        }
    }
    if (isRtl(pieces.joinToString("") { it.text }))
        return Shape(rows.map { rtlRow(it, face, width, align) }, chunks)
    if (align != "left") {
        for (row in rows) {
            if (row.isEmpty()) continue
            val rw = row.last().x + face.advance(row.last().text.trimEnd())
            val slack = maxOf(0f, width - rw)
            val dx = if (align == "right") slack else slack / 2
            for (k in row.indices) row[k] = row[k].copy(x = row[k].x + dx)
        }
    }
    return Shape(rows.map { it.toList() }, chunks)
}

/**
 * A shape, with this document's times written onto it.
 *
 * The arithmetic for a split piece is [splitToFit]'s own, character by
 * character, and the untimed case falls out the same way it does there: the
 * first chunk carries the whole span and the rest are empty at the end of it.
 */
fun stampRows(shape: Shape, pieces: List<Piece>): List<List<Stamped>> {
    val times = HashMap<Int, List<Pair<Double, Double>>>()
    for ((i, lens) in shape.chunks) {
        val pc = pieces[i]
        val timed = pc.end > pc.start
        val total = lens.sum()
        val out = mutableListOf<Pair<Double, Double>>()
        var t = pc.start
        for ((ci, n) in lens.withIndex()) {
            val last = ci == lens.size - 1
            val end = if (last || !timed) pc.end else t + (pc.end - pc.start) * n / total
            out.add(t to end)
            t = end
        }
        times[i] = out
    }
    return shape.rows.map { row ->
        row.map { f ->
            val got = times[f.piece]
            val (s, e) = if (got == null) pieces[f.piece].start to pieces[f.piece].end
                         else got[f.chunk]
            Stamped(f.x, f.w, f.text, s, e, f.piece, shape.chunks[f.piece]?.take(f.chunk)?.sum() ?: 0)
        }
    }
}

/**
 * The credits as rows that fit [width]: a long list of songwriters wraps
 * after a comma between names where it can, at a space where it must. Each
 * row carries which credit it came from, so its first credit stays the
 * brighter one. [indent] is room kept at the start of a row.
 */
fun creditRows(credits: List<String>, face: Face, width: Float, indent: (String) -> Float = { 0f }): List<Pair<String, Int>> {
    val out = ArrayList<Pair<String, Int>>()
    for ((part, text) in credits.withIndex()) {
        val room = (width - indent(text)).coerceAtLeast(width * 0.3f)
        if (width <= 0f || face.advance(text) <= room) { out.add(text to part); continue }
        // Names first: split after ", ", then words inside a name too long alone.
        val names = text.split(", ").let { ns -> ns.mapIndexed { i, n -> if (i < ns.size - 1) "$n," else n } }
        var cur = ""
        fun push(piece: String) {
            val next = if (cur.isEmpty()) piece else "$cur $piece"
            if (cur.isNotEmpty() && face.advance(next) > room) { out.add(cur to part); cur = piece } else cur = next
        }
        for (n in names) {
            if (face.advance(n) <= room) push(n) else n.split(' ').forEach { push(it) }
        }
        if (cur.isNotEmpty()) out.add(cur to part)
    }
    return out
}

/**
 * Where each link lands in one credit row -- the desktop's `_link_cuts`:
 * (text, page, where) for each of [links] found in [row] as a whole word. A
 * name linked twice takes its next appearance each time. A link wrapped
 * across two rows is in neither and stays plain.
 */
fun linkCuts(row: String, links: List<Pair<String, String>>): List<Triple<String, String, Int>> {
    val out = ArrayList<Triple<String, String, Int>>()
    val after = HashMap<String, Int>()
    for ((text, url) in links) {
        if (text.isEmpty() || url.isEmpty()) continue
        val cut = wholeFind(row, text, after[text] ?: 0)
        if (cut < 0) continue
        after[text] = cut + text.length
        out.add(Triple(text, url, cut))
    }
    return out
}

/** [text] in [row] from [from] on, not inside a longer word: "Gary" is not in "Garyson". */
fun wholeFind(row: String, text: String, from: Int = 0): Int {
    var at = row.indexOf(text, from)
    while (at >= 0) {
        val before = row.getOrNull(at - 1)
        val next = row.getOrNull(at + text.length)
        if ((before == null || !before.isLetterOrDigit()) && (next == null || !next.isLetterOrDigit())) return at
        at = row.indexOf(text, at + 1)
    }
    return -1
}

private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG)

/**
 * The links on one credit row, over the plain text already drawn there, as
 * `_credit_ink` draws them: underlined and a little brighter. Each one's box
 * -- the ink and a little, on the screen -- goes into [hot] for a tap to find.
 * [alpha] is the row's own, 0..255.
 */
fun drawCreditLinks(c: android.graphics.Canvas, row: String, part: Int, x: Float, baseline: Float,
                    face: Face, alpha: Int, links: List<List<Pair<String, String>>>,
                    hot: MutableList<Pair<android.graphics.RectF, String>>?) {
    val mine = links.getOrNull(part) ?: return
    if (mine.isEmpty()) return
    linkPaint.set(face.paint)
    linkPaint.shader = null
    linkPaint.isUnderlineText = true
    linkPaint.color = ((alpha + 45).coerceIn(0, 255) shl 24) or 0x00EAEAEA
    @Suppress("DEPRECATION") val m = c.matrix
    val fmx = face.paint.fontMetrics
    for ((text, url, cut) in linkCuts(row, mine)) {
        val lx = x + face.advance(row.substring(0, cut))
        val lw = face.advance(text)
        c.drawText(text, lx, baseline, linkPaint)
        if (hot != null) {
            val box = android.graphics.RectF(lx - 3f, baseline + fmx.ascent, lx + lw + 3f, baseline + fmx.descent)
            m.mapRect(box)
            hot.add(box to url)
        }
    }
}

/**
 * The room left after a credited name for their picture -- the desktop's
 * `FACE_GAP`. Spaces that are not ' ', so a wrap never parts a name from it.
 */
const val FACE_GAP = "\u2002\u2003"

private val facePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

/**
 * Each credited person's face in the gap after their name on this row, as
 * `_credit_ink` places them: maker and uploader alike, every one that has a
 * picture. [x] is where the row starts and [baseline] its baseline.
 */
fun drawCreditFaces(c: android.graphics.Canvas, row: String, x: Float, baseline: Float,
                    face: Face, faces: List<Pair<String, android.graphics.Bitmap>>, alpha: Float = 1f) {
    if (faces.isEmpty() || FACE_GAP !in row) return
    val gw = face.advance(FACE_GAP)
    val d = minOf(face.height() * 0.95f, gw * 0.8f)
    // The middle of the text: halfway between the ascent and descent.
    val fmx = face.paint.fontMetrics
    val mid = baseline + (fmx.ascent + fmx.descent) / 2
    facePaint.alpha = (255 * 0.85f * alpha).toInt().coerceIn(0, 255)
    for ((name, img) in faces) {
        var at = row.indexOf(name + FACE_GAP)
        while (at > 0 && !row[at - 1].isWhitespace() && row[at - 1] != ',') at = row.indexOf(name + FACE_GAP, at + 1)
        if (at < 0) continue
        val gx = x + face.advance(row.substring(0, at + name.length))
        c.drawBitmap(img, null, android.graphics.RectF(gx + (gw - d) / 2, mid - d / 2,
                                                       gx + (gw + d) / 2, mid + d / 2), facePaint)
    }
}
