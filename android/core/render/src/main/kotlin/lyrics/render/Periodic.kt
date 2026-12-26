package lyrics.render

import lyrics.syllables.Piece

/**
 * The Periodic table troll: the lyrics spelt in chemical element symbols.
 * Ported from the desktop's `periodic.py` and its `periodic_pieces` and
 * `periodic_rows`.
 *
 * "mistake" reads m I S Ta K e: each symbol in its own case, the letters no
 * element covers in lower case, and each symbol's atomic number to draw with it.
 */
object Periodic {
    val SYMBOLS: List<String> = (
        "H He Li Be B C N O F Ne Na Mg Al Si P S Cl Ar K Ca Sc Ti V Cr Mn Fe Co Ni " +
        "Cu Zn Ga Ge As Se Br Kr Rb Sr Y Zr Nb Mo Tc Ru Rh Pd Ag Cd In Sn Sb Te I " +
        "Xe Cs Ba La Ce Pr Nd Pm Sm Eu Gd Tb Dy Ho Er Tm Yb Lu Hf Ta W Re Os Ir Pt " +
        "Au Hg Tl Pb Bi Po At Rn Fr Ra Ac Th Pa U Np Pu Am Cm Bk Cf Es Fm Md No Lr " +
        "Rf Db Sg Bh Hs Mt Ds Rg Cn Nh Fl Mc Lv Ts Og").split(" ")
    private val NUMBER: Map<String, Pair<String, Int>> =
        SYMBOLS.withIndex().associate { (n, s) -> s.lowercase() to (s to n + 1) }

    val MODES = listOf("off", "under", "top right", "numbers", "symbols only", "numbers only")
    /** The modes with a small row of readings. */
    private val READS = setOf("under", "top right", "numbers")
    /** The modes with numbers in the lyric itself. */
    private val NUMBERED = setOf("numbers", "numbers only")
    /** A little wider than Outfit's own middle dot. */
    const val SEP = "\u2027"

    fun reads(mode: String) = mode in READS

    private val WORD = Regex("[A-Za-z]+")
    private val DIGITS = Regex("[0-9]+")

    /** One symbol: characters [from] up to [to], and its atomic number. */
    data class Mark(val from: Int, val to: Int, val number: Int)

    private class Best(val uncovered: Int, val symbols: Int, val cuts: List<Pair<Int, Int>>) : Comparable<Best> {
        override fun compareTo(other: Best): Int {
            if (uncovered != other.uncovered) return uncovered - other.uncovered
            if (symbols != other.symbols) return symbols - other.symbols
            for ((a, b) in cuts.zip(other.cuts)) {
                if (a.first != b.first) return a.first - b.first
                if (a.second != b.second) return a.second - b.second
            }
            return cuts.size - other.cuts.size
        }
    }

    /** The symbols to read a word as: most letters covered, then fewest symbols. */
    private fun cover(word: String): List<Pair<Int, Int>> {
        val low = word.lowercase()
        val n = low.length
        val best = arrayOfNulls<Best>(n + 1)
        best[n] = Best(0, 0, emptyList())
        for (i in n - 1 downTo 0) {
            val next = best[i + 1]!!
            var pick = Best(next.uncovered + 1, next.symbols, next.cuts)
            for (size in 1..2) if (i + size <= n && low.substring(i, i + size) in NUMBER) {
                val rest = best[i + size]!!
                val got = Best(rest.uncovered, rest.symbols + 1, listOf(i to i + size) + rest.cuts)
                if (got < pick) pick = got
            }
            best[i] = pick
        }
        return best[0]!!.cuts
    }

    /** The text re-cased as symbols, and a mark per symbol. */
    fun spell(text: String): Pair<String, List<Mark>> {
        val out = StringBuilder()
        for (c in text) out.append(c.toString().lowercase().let { if (it.length == 1) it else c.toString() })
        val marks = ArrayList<Mark>()
        for (m in WORD.findAll(text)) for ((a, b) in cover(m.value)) {
            val (sym, num) = NUMBER.getValue(m.value.substring(a, b).lowercase())
            val at = m.range.first
            out.replace(at + a, at + b, sym)
            marks.add(Mark(at + a, at + b, num))
        }
        return out.toString() to marks
    }

    /**
     * Pieces with each symbol written as its atomic number, dotted apart.
     * [ends] says whether a piece ends its word. A symbol cut across two
     * pieces is written in the piece it starts in, and a dot between two
     * pieces ends the first of them.
     */
    fun numbered(texts: List<String>, ends: List<Boolean>): List<String> {
        val joined = texts.zip(ends).joinToString("") { (t, e) -> t + if (e) " " else "" }
        val (spelt, marks) = spell(joined)
        val starts = marks.associateBy { it.from }
        val out = ArrayList<StringBuilder>()
        var g = 0
        var skip = 0
        var prev = ' '                  // 'n' a number, 'l' a letter, ' ' neither
        var held = -1                   // the piece prev is in
        for ((t, e) in texts.zip(ends)) {
            val bits = StringBuilder()
            out.add(bits)
            for (unused in t) {
                if (g < skip) { g++; continue }
                val here = starts[g]
                val tok: String
                val kind: Char
                val dot: Boolean
                if (here != null) { skip = here.to; tok = here.number.toString(); kind = 'n'; dot = prev != ' ' }
                else if (spelt[g].isLetter()) { tok = spelt[g].toString(); kind = 'l'; dot = prev == 'n' }
                else { tok = spelt[g].toString(); kind = ' '; dot = false }
                if (dot) out[held].append(SEP)
                bits.append(tok)
                prev = kind; held = out.size - 1
                g++
            }
            if (e) { g++; prev = ' ' }
        }
        return out.map { it.toString() }
    }

    /** A line's pieces re-cased or numbered for [mode]. */
    fun pieces(base: List<Piece>, mode: String): List<Piece> {
        if (mode == "off" || mode !in MODES || base.isEmpty()) return base
        if (mode in NUMBERED) {
            val texts = numbered(base.map { it.text }, base.map { !it.part })
            val out = ArrayList<Piece>()
            for ((pc, txt) in base.zip(texts)) {
                // All of it went into the symbol before.
                if (txt.isEmpty() && out.isNotEmpty()) out[out.size - 1] = out.last().copy(end = pc.end, part = pc.part)
                else out.add(pc.copy(text = txt))
            }
            return out
        }
        // A piece not glued to the next ends its word, with no space written.
        val (spelt, _) = spell(base.joinToString("") { it.text + if (it.part) "" else " " })
        var at = 0
        return base.map { pc ->
            val txt = spelt.substring(at, at + pc.text.length)
            at += pc.text.length + if (pc.part) 0 else 1
            pc.copy(text = txt)
        }
    }

    /**
     * Atomic numbers for the wrapped [rows]' symbols, or in numbers mode the
     * symbols for their numbers: per row, (centre, reading, start, end). In
     * "top right" the centre is right of the symbol's own end.
     */
    fun readings(rows: List<List<Stamped>>, fm: Face, small: Face, mode: String): List<List<Reading>> {
        class Frag(val row: Int, val f: Stamped)
        val frags = rows.flatMapIndexed { ri, row -> row.map { Frag(ri, it) } }
        val where = ArrayList<Pair<Int, Int>?>()        // per character: (fragment, offset)
        val text = StringBuilder()
        for ((k, fr) in frags.withIndex()) {
            if (k > 0 && fr.row != frags[k - 1].row) { where.add(null); text.append('\n') }     // a row ends its word
            for (o in fr.f.text.indices) where.add(k to o)
            text.append(fr.f.text)
        }
        val marks: List<Triple<Int, Int, String>> = if (mode == "numbers")
            DIGITS.findAll(text).mapNotNull { m ->
                m.value.toIntOrNull()?.takeIf { it in 1..SYMBOLS.size }
                    ?.let { Triple(m.range.first, m.range.last + 1, SYMBOLS[it - 1]) }
            }.toList()
        else spell(text.toString()).second.map { Triple(it.from, it.to, it.number.toString()) }
        val out = List(rows.size) { ArrayList<Reading>() }
        for ((a, b, read) in marks) {
            val (ka, oa) = where[a] ?: continue
            val (kb, ob) = where[b - 1] ?: continue
            val first = frags[ka]
            val last = frags[kb]
            val left = first.f.x + fm.advance(first.f.text.substring(0, oa))
            val right = if (last.row == first.row) last.f.x + fm.advance(last.f.text.substring(0, ob + 1))
                        else first.f.x + fm.advance(first.f.text)
            val cx = if (mode == "top right") right + small.advance(read) / 2 else (left + right) / 2
            out[first.row].add(Reading(cx, read, first.f.start, first.f.end))
        }
        return out.mapIndexed { ri, got -> spread(got, small, rows[ri].lastOrNull()?.let { it.x + it.w } ?: 0f) }
    }
}
