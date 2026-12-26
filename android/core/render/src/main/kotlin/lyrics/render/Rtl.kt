package lyrics.render

/**
 * Lines that read right to left: Arabic, Hebrew and the scripts like them. Ported from
 * `language.py` (`is_rtl`, `strong_ltr`, `joins`) and `rtl_row` in `lyrics_gui.py`.
 */

private fun rightward(cp: Int): Boolean = when (Character.getDirectionality(cp)) {
    Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
    else -> false
}

private inline fun String.codes(each: (Int) -> Unit) {
    var i = 0
    while (i < length) { val cp = codePointAt(i); each(cp); i += Character.charCount(cp) }
}

/** Whether a text holds a character a right-to-left script could be written in. */
private fun maybe(text: String): Boolean = text.any { it >= '\u0590' && (it < '\u0900' || it == '\u200f' || it >= '\ud800') }

/** Whether a line reads right to left: more letters of such a script than of others. */
fun isRtl(text: String): Boolean {
    if (!maybe(text)) return false
    var r = 0
    var l = 0
    text.codes { cp ->
        if (rightward(cp)) r++
        else if (Character.getDirectionality(cp) == Character.DIRECTIONALITY_LEFT_TO_RIGHT) l++
    }
    return r > l
}

/** Whether a wrapped row reads right to left, so its fill comes in from the right. */
internal fun rowRtl(row: List<Stamped>): Boolean =
    row.any { maybe(it.text) } && isRtl(row.joinToString("") { it.text })

/** A word with left-to-right letters in it and no right-to-left ones. */
private fun strongLtr(text: String): Boolean {
    var left = false
    text.codes { cp ->
        if (rightward(cp)) return false
        if (Character.getDirectionality(cp) == Character.DIRECTIONALITY_LEFT_TO_RIGHT) left = true
    }
    return left
}

/** Letters that join only to the one before them. */
private const val RIGHT_JOINING = "\u0621\u0622\u0623\u0624\u0625\u0627\u0629\u062f\u0630\u0631\u0632\u0648\u0671\u0672\u0673\u0675\u0676\u0677\u0688\u0689\u068a\u068b\u068c\u068d\u068e\u068f\u0690\u0691\u0692\u0693\u0694\u0695\u0696\u0697\u0698\u0699\u06c0\u06c3\u06c4\u06c5\u06c6\u06c7\u06c8\u06c9\u06ca\u06cb\u06cd\u06cf"

private fun joining(c: Char): Boolean =
    c in '\u0620'..'\u064a' || c in '\u066e'..'\u06d3' || c in '\u06fa'..'\u06ff' || c in '\u0750'..'\u077f'

/** Whether syllable [a] is written joined to [b] after it, so both keep their connected forms. */
private fun joins(a: String, b: String): Boolean {
    val la = a.lastOrNull { Character.getType(it).toByte() != Character.NON_SPACING_MARK && Character.getType(it).toByte() != Character.FORMAT }
        ?: return false
    val fb = b.firstOrNull() ?: return false
    return joining(la) && la !in RIGHT_JOINING && joining(fb) && fb != '\u0621'
}

private const val ZWJ = "\u200d"

/**
 * A row turned round for a right-to-left line: words from the right, the space of each before
 * it, Arabic joined across its syllables, and runs of left-to-right words kept in their order.
 * [align] is mirrored: "left" is the side the line starts on.
 */
internal fun rtlRow(row: List<Frag>, face: Face, width: Float, align: String): List<Frag> {
    val texts = row.map { it.text }.toMutableList()
    for (i in 0 until row.size - 1) {
        if (!texts[i].endsWith(" ") && joins(texts[i], texts[i + 1])) {
            texts[i] += ZWJ
            texts[i + 1] = ZWJ + texts[i + 1]
        }
    }
    val words = mutableListOf<MutableList<Pair<String, Frag>>>()
    var cur = mutableListOf<Pair<String, Frag>>()
    for ((i, f) in row.withIndex()) {
        val spaced = texts[i].endsWith(" ")
        cur.add((if (spaced) " \u200e" + texts[i].dropLast(1) else texts[i]) to f)
        if (spaced) { words.add(cur); cur = mutableListOf() }
    }
    if (cur.isNotEmpty()) words.add(cur)
    fun said(w: List<Pair<String, Frag>>) = w.joinToString("") { it.first }
    val ltr = words.map { strongLtr(said(it)) }
    val runs = mutableListOf<List<Pair<String, Frag>>>()
    var k = 0
    while (k < words.size) {
        if (ltr[k]) {
            var end = k
            for (j in k + 1 until words.size) {
                if (ltr[j]) end = j else if (isRtl(said(words[j]))) break
            }
            runs.add(words.subList(k, end + 1).flatten())
            k = end + 1
        } else {
            runs.add(words[k].reversed())
            k++
        }
    }
    val out = mutableListOf<Frag>()
    var x = 0f
    for (run in runs.asReversed()) for ((t, f) in run) {
        val w = face.advance(t)
        out.add(f.copy(x = x, w = w, text = t))
        x += w
    }
    if (out.isEmpty()) return out
    val lead = out[0].w - face.advance(out[0].text.trimStart())
    val dx = when (align) {
        "right" -> -lead
        "left" -> maxOf(-lead, width - x)
        else -> maxOf(0f, width - (x - lead)) / 2 - lead
    }
    return out.map { it.copy(x = it.x + dx) }.sortedWith(compareBy({ it.piece }, { it.chunk }))
}

/**
 * The side a romanisation is set from: it reads left to right, but belongs under its line, so it
 * starts from the edge the line does, which [rtlRow] has mirrored.
 */
internal fun romanAlign(pieces: List<lyrics.syllables.Piece>, align: String): String =
    if ((align != "left" && align != "right") || !isRtl(pieces.joinToString("") { it.text })) align
    else if (align == "left") "right" else "left"
