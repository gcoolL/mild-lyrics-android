package lyrics.render

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A held word, lit letter by letter.
 *
 * Ported from `Amll.emphasized`, `graphemes`, `emph_of` and the easings in
 * `aligner/renderers.py`. This is the thing that makes the column read as
 * Apple Music rather than as a karaoke bar: a word the singer HOLDS does not
 * simply fill, it lights one character at a time, each a little after the one
 * before it, and the light swells and dies on a curve that is not symmetric.
 */

/** CSS's `cubic-bezier(x1, y1, x2, y2)`, as a function of x. */
internal fun bezier(x1: Double, y1: Double, x2: Double, y2: Double): (Double) -> Double {
    fun bez(a: Double, b: Double, t: Double) =
        3 * (1 - t) * (1 - t) * t * a + 3 * (1 - t) * t * t * b + t * t * t
    fun slope(a: Double, b: Double, t: Double) =
        3 * (1 - t) * (1 - t) * a + 6 * (1 - t) * t * (b - a) + 3 * t * t * (1 - b)
    return f@{ x ->
        if (x <= 0.0) return@f 0.0
        if (x >= 1.0) return@f 1.0
        // Newton first, with bisection kept for the flat stretches Newton
        // cannot climb.
        var t = x
        repeat(6) {
            val d = slope(x1, x2, t)
            if (Math.abs(d) < 1e-6) return@repeat
            val err = bez(x1, x2, t) - x
            if (Math.abs(err) < 1e-6) return@f bez(y1, y2, t)
            t -= err / d
        }
        var lo = 0.0
        var hi = 1.0
        t = x
        repeat(24) {
            if (bez(x1, x2, t) < x) lo = t else hi = t
            t = (lo + hi) / 2
        }
        bez(y1, y2, t)
    }
}

private val BEZ_IN = bezier(0.2, 0.4, 0.58, 1.0)
private val BEZ_OUT = bezier(0.3, 0.0, 0.58, 1.0)
internal val EASE_OUT = bezier(0.0, 0.0, 0.58, 1.0)

/** Up over the first half of the word, down over the second. */
internal fun empEasing(x: Double): Double {
    if (x <= 0.0 || x >= 1.0) return 0.0
    return if (x < 0.5) BEZ_IN(x / 0.5) else 1.0 - BEZ_OUT((x - 0.5) / 0.5)
}

private val CJK_RE =
    Regex("[぀-ヿ⺀-⿟㐀-䶿一-鿿]")

/** Whether [ch] (one character, as a string) is CJK -- the desktop's `_CJK`. */
internal fun isCjk(ch: String): Boolean = CJK_RE.matches(ch)

/** Under this many seconds a word is not being held, it is being said. */
const val EMP_MIN = 1.0

/** The letter count the rate below is measured against. */
const val EMP_CHARS = 7

/** How long after the last character the emphasis is still settling. */
const val EMP_SETTLE = 0.25

/** How far ahead of its own light a character starts moving. */
const val EMP_LEAD = 0.06

/** How far apart the characters of a word set off. */
const val EMP_CHAR_STEP = 0.06

/**
 * Whether this word is being HELD, as against merely being long.
 *
 * A second of "understanding" is a word being pronounced and a second of
 * "stay" is a note. Only the second is a performance, so only the second
 * lights up.
 *
 * The cap is a RATE, not a ceiling, and that is the one place this parts from
 * AMLL. Written as a ceiling it says a word of more than [EMP_CHARS] letters
 * is never a performance however long it is held -- which is how "Titanium",
 * eight letters and four seconds of the chorus, sat there unlit. What the
 * ceiling is really asking is whether the time is being SPENT on saying the
 * word, and that question is per letter.
 *
 * Measured over the 62,180 words in the desktop's own folder: 2,304 lit
 * before and 487 more do now, 0.8% of the words, and not one that lit before
 * goes dark.
 *
 * CJK is exempt because the rate counts the wrong thing there: a whole phrase
 * is a handful of characters.
 */
fun emphasized(core: String, dur: Double, least: Double = EMP_MIN): Boolean {
    // Never right to left: the light runs the wrong way through those words.
    if (core.any { Character.getDirectionality(it).let { d -> d == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }) return false
    // The desktop's per-letter bar since 2026-11 (`emphasised`): held when the
    // time spent is past least * max(EMP_SHORT, (letters / EMP_LETTERS)^EMP_POW);
    // CJK counted by its reading (a kana two, a kanji three).
    val n = if (CJK_RE.containsMatchIn(core)) lettersOf(core)
            else graphemes(core).count { g -> g.any { it.isLetterOrDigit() } }
    return n > 1 && dur >= least * maxOf(EMP_SHORT, Math.pow(n / EMP_LETTERS, EMP_POW))
}

/** The short-word floor, the letters a second's hold is measured against, and the curve (renderers.py). */
const val EMP_SHORT = 0.8
const val EMP_LETTERS = 4.5
const val EMP_POW = 0.6

private val KANA_RE = Regex("[\u3040-\u30FF]")
private const val SMALL_KANA = "ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶー"

/** How many letters [core] reads as: a kana two (a small one or ー one), a kanji three, any other letter or digit one. */
internal fun lettersOf(core: String): Int {
    var n = 0
    for (ch in core) {
        val s = ch.toString()
        n += when {
            KANA_RE.matches(s) -> if (ch in SMALL_KANA) 1 else 2
            CJK_RE.matches(s) -> 3
            ch.isLetterOrDigit() -> 1
            else -> 0
        }
    }
    return n
}

/**
 * A word split the way it is READ, not the way it is stored.
 *
 * A base character keeps whatever hangs off it -- accents, a variation
 * selector, the joiner in a compound emoji -- instead of being torn off it and
 * given a light of its own.
 */
fun graphemes(text: String): List<String> {
    val out = mutableListOf<String>()
    var cur = StringBuilder()
    var join = false
    for (ch in text) {
        val combining = Character.getType(ch).let {
            it == Character.NON_SPACING_MARK.toInt() ||
                it == Character.COMBINING_SPACING_MARK.toInt() ||
                it == Character.ENCLOSING_MARK.toInt()
        }
        if (cur.isNotEmpty() && (join || ch == '‍' || ch == '️' || combining))
            cur.append(ch)
        else {
            if (cur.isNotEmpty()) out.add(cur.toString())
            cur = StringBuilder().append(ch)
        }
        join = ch == '‍'
    }
    if (cur.isNotEmpty()) out.add(cur.toString())
    return out
}

/** One character of a held word, and how lit it is this frame. */
data class Lit(val text: String, val light: Float, val up: Float = 0f, val scale: Float = 1f,
               /** Where the letter stands, from its fragment's left edge (its rest place plus the spread). */
               val dx: Float = Float.NaN)

/** A held word's characters, and the halo the word as a whole is wearing. */
data class Emph(val parts: List<Lit>, val radius: Int, val held: Float, val room: Float = 1f,
                /** When the last letter is back at rest: how long a line the voice has left is held for it. */
                val until: Double? = null,
                /**
                 * The whole WORD's light this frame, which a fragment's own letters do not know: it
                 * spills past the fill edge onto the letter being reached (see [spill]).
                 */
                val lit: Float = parts.maxOfOrNull { it.light } ?: 0f) {
    /** Whether any letter is off its rest place or size, so the word must be drawn a letter at a time. */
    val bends: Boolean get() = room > 1.0001f || parts.any { it.up > 0.05f || it.scale > 1.0005f }
}

/**
 * Where every character of a held word is, this frame.
 *
 * Each one is started a little after the one before it, by a fifth of the
 * word's length divided between them. That stagger is the reason any of this
 * is per character: without it the letters all do the same thing at the same
 * moment, which is a word scaling, which is the pop the stack already has.
 *
 * How MUCH is a curve on the word's length -- cubed while it is under two
 * seconds and square-rooted past it, so a note held briefly barely moves and a
 * long one does not run away with the line. The last word of a line is given
 * half again, which is AMLL putting a button on the end of the phrase.
 */
fun emphOf(
    core: String, s: Double?, e: Double?, pos: Double, fm: Face,
    last: Boolean, glowScale: Float, pop: Float,
    parts: List<String>? = null, arrive: List<Double>? = null,
    voiced: Double? = null,
    rise: Float = 1f, linger: Float = 0f, popGlow: Float = 0f,
    /** The line's own fade: a held word goes out with its line rather than snapping to rest. */
    fade: Float = 1f,
    /**
     * How long a word must be held to bend: Pop words held over, or AMLL's own
     * second where that is 0 (the desktop's `held_bar`). The letter rate still
     * applies on top, so a long word spoken is not a note held.
     */
    least: Double = EMP_MIN,
    /** Jelly lines: every word of the line bends in full, a quick "in" as far as a held note. */
    jelly: Float = 0f,
    /** What makes a word a held note without it, where [jelly] lowered [least]. */
    note: Double = least,
): Emph? {
    // The desktop's `Amll.emph_of` as it is now: the letters of a held word
    // grow, float up on a sine and come down staggered, each a little after
    // the one before it, and the word opens to make room for them. Pop is how
    // far it bends, Pop linger how long it takes to settle, Pop glow light on
    // the held notes only.
    val txt = core.trim()
    if (s == null || e == null || txt.isEmpty()) return null
    if (pos >= e && linger <= 0f) return null
    val heldFor = voiced ?: (e - s)
    if (!emphasized(txt, heldFor, least)) return null
    val chars = parts ?: graphemes(txt)
    val n = chars.size
    if (n == 0) return null
    // A word that is only in because of the jelly moves as one held a second would, however long
    // it really is: by its length, a slow song's ordinary words bent harder than a fast song's.
    val uniform = jelly > 0f && !emphasized(txt, heldFor, note)
    var du = if (uniform) EMP_MIN else max(EMP_MIN, heldFor)

    var amount = du / 2.0
    amount = if (amount > 1.0) sqrt(amount) else amount.pow(3)
    amount *= 0.6

    val held = ((heldFor - 0.18) / 1.1).coerceIn(0.0, 1.0).toFloat()
    val halo = glowOf(txt, fm, held)
    var lit = halo.strength
    if (last) { amount *= 1.6; lit *= 1.5f; du *= 1.2 }
    val reach = if (jelly > 0f) 1.0 else min(1.0, heldFor / EMP_MIN)
    amount = min(1.2, amount) * pop * reach
    lit = min(1.0f, lit) * (glowScale + popGlow)

    val em = fm.height() * 0.83f
    val lin = linger.coerceIn(0f, 1f).toDouble()
    var end = (e - s) + empTail(heldFor)
    end += (max(end, 1.8 * du) - end) * lin

    val at = arrive ?: (0 until n).map { s + (du / 2.5 / n) * it }
    val offs = at.map { max(0.0, it - s) }
    var leans = listOf(0.0) + offs.zipWithNext { a, b -> min(LEAN_MAX, max(0.0, b - a)) }
    var lens = offs.map { o -> max(0.15, min(du, (end - o + EMP_LEAD) / 1.4)) }
    var floats = offs.indices.map { i -> max(0.15, min(du, (end - offs[i] + leans[i] + EMP_LEAD) / 1.4)) }
    if (n > 1 && !uniform) {
        // A late syllable (the y of happ|y) gets as long a pop as the first letter's.
        val past = end + empTail(heldFor) + EMP_LEAD
        val l0 = lens[0]; val f0 = floats[0]
        lens = offs.indices.map { i -> max(lens[i], min(du, min(l0, (past - offs[i]) / 1.4))) }
        floats = offs.indices.map { i -> max(floats[i], min(du, min(f0, (past - offs[i] + leans[i]) / 1.4))) }
    }
    if (uniform) {
        leans = leans.map { min(it, JELLY_LEN * 0.25) }
        lens = List(n) { JELLY_LEN }
        floats = leans.map { JELLY_LEN + it / 1.4 }
    }
    // Pop is how far the word bends, so it scales the bob too; 1 is AMLL's 0.05em.
    val swell = em * 0.05 * min(1f, rise) * (if (jelly > 0f) jelly.toDouble() else max(0f, pop) * reach)

    // At linger 0 the letters rise as ever and the word settles as one over
    // the last 60% of the note, at rest as it ends.
    val heldUp = lin <= 0.0
    val down = if (!heldUp) 1.0 else {
        val w = max(1e-3, (e - s) * 0.6)
        1.0 - BEZ_OUT(((pos - (e - w)) / w).coerceIn(0.0, 1.0))
    }
    var alive = false
    val out = ArrayList<Lit>(n)
    for (i in chars.indices) {
        val de = s + offs[i]
        val k = (if (heldUp) {
            val r = ((pos - de) / lens[i]).coerceIn(0.0, 1.0)
            (if (r > 0.0) BEZ_IN(min(1.0, r / 0.5)) else 0.0) * down
        } else empEasing(((pos - de) / lens[i]).coerceIn(0.0, 1.0))) * fade
        var kg = empEasing(((pos - de) / (lens[i] * EMP_GLOW)).coerceIn(0.0, 1.0)) * fade
        var x = (pos - (de - leans[i] - EMP_LEAD)) / (floats[i] * 1.4)
        if (heldUp) { x = min(x, 0.5); kg *= down }
        val up = if (x > 0.0 && x < 1.0)
            sin(Math.PI * x).pow(2) * (swell + 0.025 * amount * em) * fade * (if (heldUp) down else 1.0) else 0.0
        if (k > 1e-3 || up > 0.01) alive = true
        out.add(Lit(chars[i], (kg * lit).toFloat(), up.toFloat(), (1.0 + k * 0.1 * amount).toFloat()))
    }
    // The word opens on one curve: out with the first letter's grow, back in
    // as the letters come down.
    var until = s + offs.indices.maxOf { i -> max(offs[i] + lens[i], offs[i] - leans[i] - EMP_LEAD + floats[i] * 1.4) }
    val t0 = s - EMP_LEAD
    val p0 = s + offs[0] + lens[0] * 0.5
    val p1 = max(p0, s + offs.last() + lens.last() * 0.5)
    if (heldUp) until = e
    val opens = when {
        heldUp -> BEZ_IN(((pos - t0) / max(1e-6, p0 - t0)).coerceIn(0.0, 1.0)) * down
        pos < p1 -> BEZ_IN(((pos - t0) / max(1e-6, p0 - t0)).coerceIn(0.0, 1.0))
        else -> 1.0 - BEZ_OUT(min(1.0, (pos - p1) / max(1e-6, until - p1)))
    }
    val room = (1.0 + opens * 0.1 * amount * fade).toFloat()
    if (!alive && room - 1f < 1e-5f) return null
    return Emph(out, halo.radius, held, room, until)
}

/**
 * How strongly the light behind one letter is drawn: its [own], or the [word]'s while the fill
 * [edge] is reaching it, handed back to its own as the edge moves on past -- the desktop's
 * `emph_glow`. Switched at once, it was a flash and a drop on every letter in turn. [right] is
 * where the letter's halo ends; a null edge is a fragment filled whole.
 */
internal fun spill(own: Float, word: Float, edge: Float?, soft: Float, right: Float): Float {
    if (edge == null || edge - soft >= right) return own
    val hand = ((right + soft - edge) / max(1e-6f, 2f * soft)).coerceIn(0f, 1f)
    return own + (max(own, word) - own) * hand
}

/** How long a held word goes on moving after the note: 30% of it, 0.3s to 0.6s. */
fun empTail(held: Double): Double = min(0.6, max(0.3, 0.3 * held))

/** A letter's float sets off when the one before it arrives, by at most this. */
const val LEAN_MAX = 0.6

/** Jelly lines: how short a word may be and still bend, and how long each letter of it takes. */
const val JELLY_BAR = 0.05
const val JELLY_LEN = 0.5

/** A letter's light runs this share of its grow. */
const val EMP_GLOW = 0.4
