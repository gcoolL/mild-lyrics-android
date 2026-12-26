package lyrics.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spicy Lyrics' renderer, as the Spicetify extension draws it -- the
 * desktop's `Spicy` class in `renderers.py`, which is itself a port of
 * Spicy's LyricsAnimator.ts and its Mixed.css.
 *
 * Every syllable is its own element with three springs (scale, a lift in font
 * sizes, a glow) aimed each frame at a natural cubic spline read at its
 * progress: idle at 95% and a hundredth of an em low, it swells to 105% as it
 * is sung and settles. A syllable held a second or more is sung letter by
 * letter. The fill is a gradient carried across each syllable. A line not
 * being sung is drawn faint and blurred by its distance; a long gap opens a
 * line of three dots that swell in turn. The column is pinned and scrolled
 * here, on Spicy's own eased scroll, to the screen's own focus line.
 */
class Spicy(private val v: View) : Renderer() {
    override val name = "spicy"
    override val scrolls = false

    // ---- Spicy's spring (Fraktality's spr) --------------------------------
    private class Spr(p: Double, val f: Double, var d: Double) {
        var p = p; var v = 0.0; var g = p
        fun goal(to: Double) { g = to }
        fun settle() { if (d < 1.0) d = 1.0 }
        fun step(dt: Double): Double {
            val w = f * 2.0 * PI
            val o = p - g
            if (d == 1.0) {
                val q = exp(-w * dt); val ww = dt * q
                val np = o * (q + ww * w) + v * ww + g
                v = v * (q - ww * w) - o * (ww * w * w)
                p = np
            } else if (d < 1.0) {
                val q = exp(-d * w * dt)
                val c = sqrt(1.0 - d * d)
                val i = cos(dt * w * c); val j = sin(dt * w * c)
                val z = if (c > 1e-5) j / c else dt * w
                val y = if (w * c > 1e-5) j / (w * c) else dt
                val np = (o * (i + z * d) + v * y) * q + g
                v = (v * (i - z * d) - o * (z * w)) * q
                p = np
            } else {
                val c = sqrt(d * d - 1.0)
                val r1 = -w * (d + c); val r2 = -w * (d - c)
                val co2 = (v - o * r1) / (2 * w * c)
                val co1 = exp(r1 * dt) * (o - co2)
                val e2 = exp(r2 * dt)
                p = co1 + co2 * e2 + g
                v = co1 * r1 + co2 * e2 * r2
            }
            return p
        }
        fun asleep() = v * v <= 1e-4 && (p - g) * (p - g) <= (1.0 / 3840) * (1.0 / 3840)
    }

    // ---- the `cubic-spline` package Spicy draws its keyframes through -----
    private class Curve(pts: List<Pair<Double, Double>>) {
        val xs = pts.map { it.first }; val ys = pts.map { it.second }
        val ks: DoubleArray
        init {
            val n = xs.size - 1
            val a = Array(n + 1) { DoubleArray(n + 2) }
            for (i in 1 until n) {
                val l = xs[i] - xs[i - 1]; val r = xs[i + 1] - xs[i]
                a[i][i - 1] = 1 / l; a[i][i] = 2 * (1 / l + 1 / r); a[i][i + 1] = 1 / r
                a[i][n + 1] = 3 * ((ys[i] - ys[i - 1]) / (l * l) + (ys[i + 1] - ys[i]) / (r * r))
            }
            val l0 = xs[1] - xs[0]; val ln = xs[n] - xs[n - 1]
            a[0][0] = 2 / l0; a[0][1] = 1 / l0; a[0][n + 1] = 3 * (ys[1] - ys[0]) / (l0 * l0)
            a[n][n - 1] = 1 / ln; a[n][n] = 2 / ln; a[n][n + 1] = 3 * (ys[n] - ys[n - 1]) / (ln * ln)
            val m = n + 1
            for (c in 0 until m) {
                val piv = (c until m).maxByOrNull { abs(a[it][c]) }!!
                val t = a[c]; a[c] = a[piv]; a[piv] = t
                for (r in c + 1 until m) {
                    val k = a[r][c] / a[c][c]
                    for (j in c..m) a[r][j] -= k * a[c][j]
                }
            }
            ks = DoubleArray(m)
            for (r in m - 1 downTo 0) {
                var s = a[r][m]
                for (j in r + 1 until m) s -= a[r][j] * ks[j]
                ks[r] = s / a[r][r]
            }
        }
        fun at(x: Double): Double {
            var i = 1
            while (i < xs.size - 1 && xs[i] < x) i++
            val span = xs[i] - xs[i - 1]
            val t = (x - xs[i - 1]) / span
            val aa = ks[i - 1] * span - (ys[i] - ys[i - 1])
            val bb = -ks[i] * span + (ys[i] - ys[i - 1])
            return (1 - t) * ys[i - 1] + t * ys[i] + t * (1 - t) * (aa * (1 - t) + bb * t)
        }
    }

    private companion object {
        val SCALE = Curve(listOf(0.0 to 0.95, 0.7 to 1.0505, 1.0 to 1.0))
        val YOFF = Curve(listOf(0.0 to 0.01, 0.9 to -(1.0 / 60), 1.0 to 0.0))
        val GLOW = Curve(listOf(0.0 to 0.0, 0.15 to 1.0, 0.6 to 1.0, 1.0 to 0.0))
        val L_SCALE = Curve(listOf(0.0 to 0.95, 0.7 to 1.175, 1.0 to 1.0))
        val L_YOFF = Curve(listOf(0.0 to 0.01, 0.9 to -(1.0 / 56), 1.0 to 0.0))
        val D_SCALE = Curve(listOf(0.0 to 0.75, 0.7 to 1.05, 1.0 to 1.0))
        val D_YOFF = Curve(listOf(0.0 to 0.0, 0.9 to -0.12, 1.0 to 0.0))
        val D_GLOW = Curve(listOf(0.0 to 0.0, 0.6 to 1.0, 1.0 to 1.0))
        val D_OP = Curve(listOf(0.0 to 0.35, 0.6 to 1.0, 1.0 to 1.0))
        const val LETTER_MIN = 1.0
        const val LETTER_TRIM = 0.25
        const val PRE_HIDDEN = 0.5
        const val DOT_PAD = -0.55
        const val BLUR_STEP = 1.25f
        const val BLUR_MAX = BLUR_STEP * 5 + BLUR_STEP * 0.465f
        const val NOT_SUNG_OP = 0.51f
        const val SUNG_OP = 0.497f
        const val LINE_GAP = 0.3f
        /** An unsynced page's type against a timed one's: 5cqw to 7cqw. */
        const val STATIC_EM = 5f / 7f
        const val SUNG_LETTER_GLOW = 0.2
        const val LETTER_GLOW_OP = 1.85f
        const val DRASTIC = 1.0
        val LINE_EASE = bezier(0.61, 1.0, 0.88, 1.0)
        val CSS_EASE = bezier(0.25, 0.1, 0.25, 1.0)
        val SCROLL_EASE = bezier(0.42, 0.0, 0.58, 1.0)
        /** CSS linear(): the dots' spring shut, overshooting below zero. */
        private val DOT_HIDE_PTS = listOf(0.0 to 0.0, -0.006 to .094, -0.029 to .18, -0.157 to .433,
            -0.185 to .514, -0.189 to .559, -0.182 to .60, -0.163 to .639, -0.133 to .676, -0.074 to .723,
            0.006 to .767, 0.238 to .85, 0.566 to .927, 1.0 to 1.0)
        val DOT_HIDE: (Double) -> Double = { x ->
            val p = DOT_HIDE_PTS
            if (x <= 0) p[0].first else if (x >= 1) p.last().first else {
                var k = 1
                while (k < p.size - 1 && p[k].second < x) k++
                val (y0, x0) = p[k - 1]; val (y1, x1) = p[k]
                y0 + (y1 - y0) * ((x - x0) / (x1 - x0).coerceAtLeast(1e-9))
            }
        }
    }

    /** A CSS transition: from wherever it has got to, on a curve (renderers.py _Tween). */
    private class Tween(v: Double) {
        var a = v; var b = v; var t0 = 0.0; var dur = 0.0; var ease: (Double) -> Double = { it }
        fun value(now: Double): Double = if (dur <= 0 || now >= t0 + dur) b
            else a + (b - a) * ease(((now - t0) / dur).coerceAtLeast(0.0))
        fun to(nb: Double, d: Double, e: (Double) -> Double, now: Double) {
            if (abs(nb - b) < 1e-6) return
            a = value(now); b = nb; t0 = now; dur = d; ease = e
        }
    }

    /** One timed fragment of a line: a word, a letter group, or a dot. */
    private class Frag(val row: Int, val x: Float, val w: Float, val core: String,
                       val s: Double?, val e: Double?, val origin: Float, val letters: List<Letter>?) {
        var sc: Spr? = null; var y: Spr? = null; var g: Spr? = null; var op: Spr? = null
        var rest = false
    }
    private class Letter(val ch: String, val x: Float, val w: Float) {
        var sc: Spr? = null; var y: Spr? = null; var g: Spr? = null
    }

    private data class Lay(val rows: List<List<Stamped>>, val face: Face, val h: Float, val pitch: Float,
                           val shift: Float, val roman: List<List<Stamped>>, val romanFace: Face?, val reads: Reads? = null
    ) {
        /** Where each row of words starts, its readings' room included, and after the last one the end of them all. */
        val tops = FloatArray(rows.size + 1).also { for (r in rows.indices) it[r + 1] = it[r] + pitch + (reads?.band(r) ?: 0f) }

        /** Where row [r]'s text starts: under its readings, unless they go under it. */
        fun text(r: Int): Float = tops[r.coerceIn(0, rows.size)] + (reads?.lead(r) ?: 0f)
    }

    private var key: Any? = null
    private val lays = HashMap<Int, Lay>()
    private val frags = HashMap<Int, List<Frag>>()
    private val opac = HashMap<Int, Tween>()
    private val dotline = HashMap<Int, Pair<Tween, Tween>>()
    private var sy: Float? = null
    private var tween: DoubleArray? = null   // from, to, t0, dur
    private var lastLine = -1
    private var lastPos: Double? = null
    private var lastT: Double? = null
    private var blurFrom: Int? = null
    /** Blurred pictures that may still be drawn this frame (the desktop's `_builds`). */
    private var builds = 0
    private val pics = HashMap<Pair<Int, Int>, Pair<Bitmap, Int>>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun state(pos: Double, s: Double?, e: Double?) =
        if (s == null || pos < s) 'N' else if (e == null || pos >= e) 'S' else 'A'

    private fun progress(pos: Double, s: Double?, e: Double?): Double =
        if (s == null || e == null || pos <= s) 0.0 else if (pos >= e) 1.0 else (pos - s) / (e - s)

    private fun rebase() {
        val k = listOf(System.identityHashCode(v.lines), v.lines.size, v.lyricWidth.toInt(),
            v.face(false).paint.textSize, v.align, v.synced, v.periodic, v.rubyFace(false) != null)
        if (k != key) {
            key = k; lays.clear(); frags.clear(); opac.clear(); dotline.clear()
            pics.values.forEach { it.first.recycle() }; pics.clear()
            sy = null; tween = null; lastLine = -1; lastPos = null; blurFrom = null
        }
    }

    private fun alignOf(ln: Line) = if (!ln.opposite) v.align
        else when (v.align) { "left" -> "right"; "center" -> "right"; else -> "left" }

    private fun lay(i: Int, width: Float): Lay = lays.getOrPut(i) {
        val ln = v.lines[i]
        // An unsynced page is set smaller, as Spicy's own static page is
        // (renderers.py Spicy.em: 5cqw against 7cqw).
        val face = v.face(ln.background).let { if (v.synced) it else v.faceAt(it.paint.textSize * STATIC_EM) }
        val px = face.paint.textSize
        val pitch = px * 1.1818f
        val align = alignOf(ln)
        val shift = when (align) { "left" -> 0f; "center" -> width * 0.025f; else -> width * 0.05f }
        if (ln.dots || ln.credits.isNotEmpty()) return@getOrPut Lay(emptyList(), face,
            if (ln.credits.isNotEmpty()) pitch * (1 + creditRows(ln.credits, v.creditFace(), v.lyricWidth).size) * 0.6f else pitch, pitch, shift, emptyList(), null)
        val rows = stampRows(wrapShape(ln.syls, face, width * 0.95f, align), ln.syls)
        val rface = if (ln.roman.isNotEmpty()) v.romanFace(ln.background) else null
        val rrows = if (rface == null) emptyList() else stampRows(wrapShape(ln.roman, rface, width * 0.95f, romanAlign(ln.syls, align)), ln.roman)
        val reads = readsFor(v, ln, rows, face, px)
        var h = rows.size * pitch + rows.indices.sumOf { (reads?.band(it) ?: 0f).toDouble() }.toFloat()
        if (rface != null) h += pitch * 0.1f + rrows.size * rface.height() * 1.04f
        Lay(rows, face, h, pitch, shift, rrows, rface, reads)
    }

    private fun rtl(s: String) = s.any { Character.getDirectionality(it).let { d ->
        d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }

    private fun fragsOf(i: Int, lay: Lay): List<Frag> = frags.getOrPut(i) {
        val ln = v.lines[i]
        if (ln.dots) {
            val s = ln.start ?: 0.0; val e = ln.end ?: s
            val total = e - s; val base = total / 3; val pad = DOT_PAD / 3
            val d1 = maxOf(s, s + base + pad); val d2 = maxOf(d1, s + base * 2 + pad * 2); val d3 = maxOf(d2, s + total + DOT_PAD)
            return@getOrPut listOf(Frag(0, 0f, 0f, "•", s, d1, .5f, null), Frag(0, 0f, 0f, "•", d1, d2, .5f, null),
                Frag(0, 0f, 0f, "•", d2, d3, .5f, null))
        }
        val out = mutableListOf<Frag>()
        val anyRtl = lay.rows.any { row -> row.any { rtl(it.text) } }
        for ((r, row) in lay.rows.withIndex()) {
            val inked = row.filter { it.text.isNotBlank() }
            for ((n, f) in inked.withIndex()) {
                val core = f.text.trim()
                // A row's first word starts at the row's edge: the space a
                // syllable carried in front of it does not indent the row.
                val lead = f.text.substring(0, f.text.length - f.text.trimStart().length)
                val x = if (n == 0) f.x else f.x + lay.face.advance(lead)
                val w = lay.face.advance(core)
                val origin = when {
                    inked.size == 1 -> .5f
                    n == 0 -> if (anyRtl) 0f else 1f
                    n == inked.size - 1 -> if (anyRtl) 1f else 0f
                    else -> .5f
                }
                val letters = if (f.start != null && f.end != null && f.end - f.start >= LETTER_MIN && core.length > 1 && !rtl(core)) {
                    // Kerned places, as the word drawn whole has them.
                    val chs = core.map { it.toString() }
                    val xs = lay.face.offsets(core, chs)
                    val all = lay.face.advance(core)
                    chs.mapIndexed { k, ch -> Letter(ch, xs[k], maxOf(0f, (if (k + 1 < chs.size) xs[k + 1] else all) - xs[k])) }
                } else null
                out.add(Frag(r, x, w, core, f.start, f.end, origin, letters))
            }
        }
        out
    }

    // ---- the animator -----------------------------------------------------
    private fun word(fr: Frag, st: Char, pct: Double, dt: Double) {
        if (fr.sc == null) { fr.sc = Spr(SCALE.at(0.0), 0.88, 0.64); fr.y = Spr(YOFF.at(0.0), 1.45, 0.4); fr.g = Spr(GLOW.at(0.0), 1.18, 0.56) }
        val at = if (st == 'A') pct else if (st == 'N') 0.0 else 1.0
        fr.sc!!.goal(SCALE.at(at)); fr.y!!.goal(YOFF.at(at)); fr.g!!.goal(GLOW.at(at))
        if (st == 'S') { fr.sc!!.settle(); fr.y!!.settle(); fr.g!!.settle() }
        fr.sc!!.step(dt); fr.y!!.step(dt); fr.g!!.step(dt)
    }

    private fun group(fr: Frag, pos: Double, dt: Double) {
        val s = fr.s!!; val e = fr.e!! - LETTER_TRIM
        val st = state(pos, s, e)
        word(fr, st, progress(pos, s, e), dt)
        val ls = fr.letters!!
        val n = ls.size
        val step = (e - s) / n
        var act = -1; var actP = 0.0
        if (st == 'A') for (k in 0 until n) {
            if (state(pos, s + k * step, s + (k + 1) * step) == 'A') { act = k; actP = progress(pos, s + k * step, s + (k + 1) * step); break }
        }
        for ((k, lt) in ls.withIndex()) {
            if (lt.sc == null) { lt.sc = Spr(L_SCALE.at(0.0), 0.88, 0.64); lt.y = Spr(L_YOFF.at(0.0), 1.45, 0.4); lt.g = Spr(GLOW.at(0.0), 1.18, 0.56) }
            var tsc: Double; var ty: Double; var tg: Double
            if (st == 'A') {
                val rsc = L_SCALE.at(0.0); val ry = L_YOFF.at(0.0); val rg = GLOW.at(0.0)
                tsc = rsc; ty = ry; tg = rg
                val lst = state(pos, s + k * step, s + (k + 1) * step)
                if (act >= 0) {
                    val d = abs(k - act).toDouble()
                    val fall = 1 / (1 + Math.pow(d, 2.8)); val gfall = 1 / (1 + d * 0.9)
                    tsc = rsc + (L_SCALE.at(actP) - rsc) * fall; ty = ry + (L_YOFF.at(actP) - ry) * fall
                    tg = rg + (GLOW.at(actP) - rg) * gfall
                }
                if (lst == 'N') { tsc = rsc; ty = ry; tg = rg }
                else if (lst == 'S' && act == -1) tg = GLOW.at(SUNG_LETTER_GLOW)
            } else {
                val at = if (st == 'N') 0.0 else 1.0
                tsc = L_SCALE.at(at); ty = L_YOFF.at(at); tg = GLOW.at(at)
            }
            lt.sc!!.goal(tsc); lt.y!!.goal(ty); lt.g!!.goal(tg)
            if (st == 'S') { lt.sc!!.settle(); lt.y!!.settle(); lt.g!!.settle() }
            lt.sc!!.step(dt); lt.y!!.step(dt); lt.g!!.step(dt)
        }
    }

    private fun dot(fr: Frag, st: Char, pct: Double, dt: Double) {
        if (fr.sc == null) { fr.sc = Spr(D_SCALE.at(0.0), 0.7, 0.6); fr.y = Spr(D_YOFF.at(0.0), 1.25, 0.4)
            fr.g = Spr(D_GLOW.at(0.0), 1.0, 0.5); fr.op = Spr(D_OP.at(0.0), 1.0, 0.5) }
        val at = if (st == 'A') pct else if (st == 'N') 0.0 else 1.0
        for ((spr, c) in listOf(fr.sc!! to D_SCALE, fr.y!! to D_YOFF, fr.g!! to D_GLOW, fr.op!! to D_OP)) {
            spr.goal(c.at(at)); if (st == 'S') spr.settle(); spr.step(dt)
        }
    }

    /** Springs already settled at the end of the syllable (renderers.py _rest). */
    private fun rest(fr: Frag, dots: Boolean) {
        if (dots) {
            fr.sc = Spr(D_SCALE.at(1.0), 0.7, 0.6); fr.y = Spr(D_YOFF.at(1.0), 1.25, 0.4)
            fr.g = Spr(D_GLOW.at(1.0), 1.0, 0.5); fr.op = Spr(D_OP.at(1.0), 1.0, 0.5).also { it.settle() }
        } else {
            fr.sc = Spr(SCALE.at(1.0), 0.88, 0.64); fr.y = Spr(YOFF.at(1.0), 1.45, 0.4); fr.g = Spr(GLOW.at(1.0), 1.18, 0.56)
            fr.letters?.forEach { lt ->
                lt.sc = Spr(L_SCALE.at(1.0), 0.88, 0.64).also { it.settle() }
                lt.y = Spr(L_YOFF.at(1.0), 1.45, 0.4).also { it.settle() }
                lt.g = Spr(GLOW.at(1.0), 1.18, 0.56).also { it.settle() }
            }
        }
        fr.sc!!.settle(); fr.y!!.settle(); fr.g!!.settle()
    }

    /** A gap line's room: all of it, unless Hide idle gaps folds it away when not on. */
    private fun gapOpen(ln: Line, pos: Double): Float {
        if (!v.hideGaps) return 1f
        val s = ln.start ?: return 1f; val e = ln.end ?: return 1f
        val t = ((min(pos - s, e - pos)) / 0.1).coerceIn(0.0, 1.0).toFloat()
        return t * t * (3 - 2 * t)
    }

    // ---- drawing ----------------------------------------------------------
    override fun paint(c: Canvas, x0: Float, width: Float, height: Int, at: Double) {
        rebase()
        clearMarks()
        tookHeight(0f)
        builds = 2
        val lines = v.lines
        if (lines.isEmpty()) return
        if (!v.synced) { staticPage(c, x0, width, height); return }
        val now = v.now
        val dt = lastT?.let { (now - it).coerceIn(0.0, 1.0) } ?: 0.0
        lastT = now
        val pos = at
        val em = v.face(false).paint.textSize
        val all = lines.indices.map { lay(it, width) }
        val fr = lines.indices.map { fragsOf(it, all[it]) }
        // A line is being sung while any of its own words is, whatever its
        // line times say: an ad-lib whose times did not cover its words was
        // drawn faint and blurred through the words being sung.
        val states = lines.mapIndexed { i, ln ->
            when {
                ln.credits.isNotEmpty() -> ' '
                fr[i].any { f -> state(pos, f.s, f.e) == 'A' } -> 'A'
                else -> state(pos, ln.start, ln.end)
            }
        }.toMutableList()
        // Where a line sits says how it is drawn: above the current line is
        // finished, below it untouched -- even one already sung. A line still
        // live by its own clock above the current one, all its words done,
        // snaps to finished (renderers.py _by_place).
        var cur = -1
        for ((i, ln) in lines.withIndex()) if (states[i] != ' ' && ln.start != null && ln.start!! <= pos) cur = i
        val snap = HashSet<Int>()
        for (i in lines.indices) {
            val st = states[i]
            if (st == ' ') continue
            if (st == 'A') {
                val ends = fr[i].mapNotNull { it.e }
                if (i < cur && ends.isNotEmpty() && ends.max() <= pos) { states[i] = 'S'; snap.add(i) }
                continue
            }
            val begun = lines[i].start == null || lines[i].start!! <= pos
            states[i] = if (i <= cur && begun) 'S' else 'N'
        }
        // One Animate(): a finished line with a finished line after it is put
        // at rest at once; the last one finished settles on its springs.
        val order = lines.indices.filter { states[it] != ' ' }
        for ((k, i) in order.withIndex()) {
            val ln = lines[i]
            when (states[i]) {
                'A' -> for (f in fr[i]) {
                    f.rest = false
                    if (ln.dots) dot(f, state(pos, f.s, f.e), progress(pos, f.s, f.e), dt)
                    else if (f.letters != null) group(f, pos, dt)
                    else word(f, state(pos, f.s, f.e), progress(pos, f.s, f.e), dt)
                }
                'S' -> {
                    val nxt = order.getOrNull(k + 1)
                    if (nxt != null && states[nxt] == 'S') {
                        for (f in fr[i]) if (!f.rest) { rest(f, ln.dots); f.rest = true }
                    } else for (f in fr[i]) {
                        f.rest = false
                        if (f.sc == null) { rest(f, ln.dots); continue }
                        if (ln.dots) dot(f, 'S', 1.0, dt) else if (f.letters != null) group(f, maxOf(pos, f.e ?: pos), dt)
                        else word(f, 'S', 1.0, dt)
                    }
                }
                'N' -> for (f in fr[i]) { f.rest = false; f.sc = null; f.y = null; f.g = null; f.op = null; f.letters?.forEach { it.sc = null; it.y = null; it.g = null } }
            }
        }
        for (i in snap) for (f in fr[i]) rest(f, lines[i].dots)

        // Heights; a gap line keeps its room unless Hide idle gaps folds it.
        val hs = FloatArray(lines.size)
        val gaps = FloatArray(lines.size)
        val shows = HashMap<Int, Pair<Float, Float>>()
        for ((i, ln) in lines.withIndex()) {
            if (ln.dots) {
                shows[i] = dotState(i, ln, states[i], pos, now)
                val room = gapOpen(ln, pos)
                hs[i] = em * 1.1818f * room; gaps[i] = em * LINE_GAP * v.lineSpacing * room
                continue
            }
            hs[i] = all[i].h
            val nextBg = i + 1 < lines.size && lines[i + 1].background
            gaps[i] = if (nextBg) width * 0.002f else em * LINE_GAP * v.lineSpacing
        }
        val offs = FloatArray(lines.size)
        var off = 0f
        for (i in lines.indices) { offs[i] = off; off += hs[i] + gaps[i] }

        // The scroll: the screen's own focus line, on Spicy's eased move.
        // Held by the reader, it stays on the line they took the page at, so
        // nothing moves under them; letting go is one glide back.
        val sung = v.focusIdx.takeIf { it in lines.indices } ?: v.focusLine(pos).takeIf { it in lines.indices }
        val aim = v.held.takeIf { it in lines.indices } ?: sung?.let { troll.aim(v, it) }
        val drastic = lastPos != null && abs(pos - lastPos!!) > DRASTIC
        lastPos = pos
        if (aim != null) {
            val want = (height * v.focusHeight - hs[aim] / 2 - offs[aim]).toDouble()
            if (sy == null || drastic) { sy = want.toFloat(); tween = null; lastLine = aim }
            else if (aim != lastLine) {
                lastLine = aim
                val from = sy!!.toDouble()
                val dur = min(sqrt(abs(want - from)), 12.0) / 60.0
                tween = doubleArrayOf(from, want, now, dur)
            }
        }
        tween?.let { t ->
            val k = if (t[3] <= 0.0) 1.0 else ((now - t[2]) / t[3]).coerceIn(0.0, 1.0)
            sy = (t[0] + (t[1] - t[0]) * SCROLL_EASE(k)).toFloat()
            if (k >= 1.0) tween = null
        }
        if (sy == null) sy = height * 0.4f
        val hunt = troll.shift(v, height * v.focusHeight - sy!!, -height * 0.25f, maxOf(height * 0.25f, off - height * 0.30f))
        val base = sy!! - hunt

        // Distance in lead lines from the one being sung, for the blur.
        val rank = IntArray(lines.size)
        var r = -1
        for ((i, ln) in lines.withIndex()) { if (!(ln.background || ln.dots || ln.credits.isNotEmpty())) r++; rank[i] = maxOf(0, r) }
        lines.indices.lastOrNull { states[it] == 'A' }?.let { blurFrom = it }
        val here = v.held.takeIf { it in lines.indices } ?: sung ?: blurFrom
        // Looking around by hand: every line sharp and shown, as the desktop
        // does while its wheel holds the page -- the focus band would
        // otherwise leave nothing to scroll to past a few lines.
        val browsing = v.browse > 0.5f
        val adrift = v.zeroG > 0f || v.clouds > 0f
        troll.step(v, x0 * 2 + width, height.toFloat())
        val last = ArrayList<() -> Unit>()

        for ((i, ln) in lines.withIndex()) {
            val top = base + offs[i]
            val h = hs[i]
            val lay = all[i]
            markAt(i, top, maxOf(h, 1f), x0, x0 + width)
            val seen = top + v.pinnedShift
            if (ln.dots) {
                val (a, gs) = shows[i]!!
                if (seen <= height + 40 && seen + h >= -40) dotLine(c, ln, fr[i], x0, width, top, em, a, gs)
                continue
            }
            val st = states[i]
            if (adrift && ln.credits.isEmpty()) {
                val dist = if (here != null) abs(rank[i] - rank[here]) else 0
                // The line being sung goes over the clouds of the rest.
                if (v.clouds > 0f && st == 'A') last.add { trollLine(c, i, ln, lay, x0, width, top, pos, st, dist, height) }
                else trollLine(c, i, ln, lay, x0, width, top, pos, st, dist, height)
                continue
            }
            if (ln.credits.isNotEmpty() && v.creditsPin) { credits(c, ln, x0, pinCredits(v, top, h, height), width); continue }
            val want = if (st == 'A') 1.0 else if (st == 'N') NOT_SUNG_OP.toDouble() else SUNG_OP.toDouble()
            if (seen > height + 40 || seen + h < -40) {
                if (st != ' ') { val t = opac[i]; if (t == null || t.b != want || t.dur > 0.0) opac[i] = Tween(want) }
                continue
            }
            if (ln.credits.isNotEmpty()) { credits(c, ln, x0, top, width); continue }
            val tw = opac.getOrPut(i) { Tween(want) }
            tw.to(want, if (i in snap) 0.0 else 0.2, LINE_EASE, now)
            var o = tw.value(now).toFloat()
            val dist = if (here != null) abs(rank[i] - rank[here]) else 0
            val band = v.focus
            if (band > 0 && st != 'A' && !browsing) { if (dist > band + 1) continue; if (dist == band + 1) o *= 0.35f }
            // Float away: a sung line stays live, its words flipping off,
            // until the last of them is gone (renderers.py float_gone).
            val gone = if (st == 'S') floatGone(v.floatUp, ln.end, pos) else null
            if (gone != null) {
                if (gone > 0.0) activeLine(c, ln, lay, fr[i], x0, top, pos, 1f, em)
                continue
            }
            if (st == 'A') activeLine(c, ln, lay, fr[i], x0, top, pos, o, em)
            else {
                var lvl = min(BLUR_STEP * dist, BLUR_MAX) * v.blurScale
                lvl = Math.round(lvl * 4) / 4f
                if (lvl < 0.3f || browsing) lvl = 0f
                restingLine(c, i, ln, lay, fr[i], x0, width, top, st, lvl, o, em)
            }
        }
        for (draw in last) draw()
    }

    override val hunts = true

    /** One line under No gravity or Clouds; sung and past words in the sung colour, as Spicy shows them. */
    private fun trollLine(c: Canvas, i: Int, ln: Line, lay: Lay, x0: Float, width: Float, top: Float, pos: Double,
                          st: Char, dist: Int, height: Int) {
        if (lay.rows.isEmpty()) return
        val clouds = v.clouds > 0f
        if (clouds && dist > 3 || !clouds && (top > 2 * height || top + lay.h < -height)) return
        val act = if (st == 'N') 0f else 1f
        val alpha = if (st == 'A') 1f else if (st == 'N') NOT_SUNG_OP else SUNG_OP
        val rf = lay.romanFace
        val sheet = Sheet(lay.rows, lay.face, baseline(lay, 0f, 0),
                          if (lay.rows.size > 1) lay.text(1) - lay.text(0) else lay.pitch, lay.roman, rf,
                          lay.tops.last() + lay.pitch * 0.1f + (rf?.ascent() ?: 0f), (rf?.height() ?: 0f) * 1.04f)
        val w = x0 * 2 + width
        val white = 0xFFFFFFFF.toInt()
        if (clouds) troll.cloud(c, v, i, ln.text, sheet, x0 + lay.shift, top, pos, act, alpha, dist, x0, width, w, height.toFloat(), white, v.sungColor(ln))
        else troll.loose(c, v, i, sheet, x0 + lay.shift, top, pos, act, alpha, w, height.toFloat(), white, v.sungColor(ln))
    }

    /**
     * An unsynced document: every line solid white, scrolled by hand from
     * near the top (renderers.py Spicy._static). Nothing lit, dimmed or
     * blurred, so a page with no clock reads as one.
     */
    private fun staticPage(c: Canvas, x0: Float, width: Float, height: Int) {
        val lines = v.lines
        val top0 = v.anchor() - v.scroll
        var off = 0f
        for (i in lines.indices) {
            val ln = lines[i]
            val lay = lay(i, width)
            val y = if (ln.credits.isEmpty()) top0 + off else pinCredits(v, top0 + off, lay.h, height)
            markAt(i, v.anchor() + off, maxOf(lay.h, 1f), x0, x0 + width)
            if (y + lay.h > -40 && y < height + 40) {
                if (ln.credits.isNotEmpty()) credits(c, ln, x0, y, width)
                else if (!ln.dots) {
                    val ox = x0 + lay.shift
                    paint.set(lay.face.paint); paint.shader = null
                    paint.color = 0xFFFFFFFF.toInt()
                    for (f in fragsOf(i, lay)) c.drawText(f.core, ox + f.x, baseline(lay, y, f.row), paint)
                    lay.reads?.let { rd ->
                        paint.set(rd.face.paint); paint.color = 0xFFFFFFFF.toInt()
                        for (r in lay.rows.indices) rd.each(r, ox, baseline(lay, y, r), lay.face) { m, mx, my, _ -> c.drawText(m.text, mx, my, paint) }
                    }
                    roman(c, lay, ox, y, 1f)
                }
            }
            off += lay.h + lay.face.paint.textSize * LINE_GAP * v.lineSpacing
        }
        tookHeight(off)
    }

    /** (line opacity, group scale) of a gap line this frame (renderers.py _dot_state). */
    private fun dotState(i: Int, ln: Line, st: Char, pos: Double, now: Double): Pair<Float, Float> {
        val (op, grp) = dotline.getOrPut(i) { Tween(0.0) to Tween(0.0) }
        val on = st == 'A'
        val early = on && ln.end != null && pos > ln.end - PRE_HIDDEN
        op.to(if (on) 1.0 else 0.0, 0.14, CSS_EASE, now)
        if (on && !early) grp.to(1.0, 0.3, CSS_EASE, now) else grp.to(0.0, 0.4, DOT_HIDE, now)
        return op.value(now).toFloat() to grp.value(now).toFloat()
    }

    private fun baseline(lay: Lay, top: Float, row: Int): Float {
        val fm = lay.face
        return top + lay.text(row) + (lay.pitch - fm.height()) / 2 + fm.ascent()
    }

    private fun gate(f: Frag): Float = if (v.popMin <= 0f || f.s == null || f.e == null) 1f
        else ((f.e - f.s - v.popMin) / 0.2).toFloat().coerceIn(0f, 1f)

    /** Word pop scales how far a size strays from 100%, idle 95% too. */
    private fun pop(sc: Float, f: Frag) = 1f + (sc - 1f) * v.pop * gate(f)

    /** (scale, lift in ems) as drawn: the springs, through the knobs. */
    private fun look(f: Frag): Pair<Float, Float> {
        val sc = (f.sc?.p ?: 0.95).toFloat()
        val yo = (f.y?.p ?: (if (f.letters != null) 0.02 else 0.01)).toFloat()
        return pop(sc, f) to yo * v.rise
    }

    private fun letterLook(f: Frag, lt: Letter): Pair<Float, Float> =
        pop((lt.sc?.p ?: L_SCALE.at(0.0)).toFloat(), f) to ((lt.y?.p?.times(2) ?: 0.02).toFloat() * v.rise)

    /** How far into its swell a held syllable is (renderers.py swell_of). */
    private fun swell(s: Double?, e: Double?, pos: Double): Float {
        if (s == null || e == null || pos < s || pos >= e) return 0f
        val bar = v.popMin
        val g = if (bar <= 0f) 1.0 else min(1.0, (e - s - bar) / 0.2)
        if (g <= 0) return 0f
        return (sin(PI * (pos - s) / maxOf(1e-6, e - s)) * g).toFloat()
    }

    private fun gradient(x: Float, w: Float, gp: Float, a1: Float, a2: Float, sung: Int, rtl: Boolean = false): Shader {
        val soft = 20f * v.edge
        var xa: Float; var xb: Float
        if (rtl) { xa = x + w - w * gp / 100f; xb = x + w - w * (gp + soft) / 100f }
        else { xa = x + w * gp / 100f; xb = x + w * (gp + soft) / 100f }
        if (abs(xb - xa) < 0.5f) xb = xa + (if (xb >= xa) 0.5f else -0.5f)
        val c1 = (sung and 0x00FFFFFF) or ((255 * a1.coerceIn(0f, 1f)).toInt() shl 24)
        val c2 = 0x00FFFFFF or ((255 * a2.coerceIn(0f, 1f)).toInt() shl 24)
        return LinearGradient(xa, 0f, xb, 0f, c1, c2, Shader.TileMode.CLAMP)
    }

    /**
     * A text-shadow: the glyphs blurred, white at [alpha] (past 1 it stacks,
     * as the desktop draws it again); [lit] (lit x, dark x) keeps it to the
     * part already sung.
     */
    private fun glow(c: Canvas, text: String, x: Float, y: Float, radius: Float, alpha0: Float, face: Face,
                     lit: Pair<Float, Float>? = null, ink: Int = 0xFFFFFFFF.toInt()) {
        var a = alpha0 * v.glowScale
        if (a <= 0.004f || radius <= 0.5f) return
        glowPaint.set(face.paint)
        glowPaint.shader = lit?.let { (xa, xb) ->
            LinearGradient(xa, 0f, if (abs(xb - xa) < 0.5f) xa + 0.5f else xb, 0f,
                ink or 0xFF000000.toInt(), ink and 0x00FFFFFF, Shader.TileMode.CLAMP) }
        glowPaint.color = ink or 0xFF000000.toInt()
        glowPaint.maskFilter = android.graphics.BlurMaskFilter(radius * v.density, android.graphics.BlurMaskFilter.Blur.NORMAL)
        while (a > 0.004f) {
            glowPaint.alpha = (255 * min(1f, a)).toInt()
            c.drawText(text, x, y, glowPaint)
            a -= 1f
        }
        glowPaint.maskFilter = null; glowPaint.shader = null
    }

    /** (lit x, dark x) of the fill's soft edge across [f] now, or null when all of it is lit. */
    private fun litSpan(f: Frag, bx: Float, pos: Double, rtl: Boolean): Pair<Float, Float>? {
        val soft = 20f * v.edge
        var x = bx; var w = f.w; var gp: Float? = null
        val ls = f.letters
        if (ls != null) {
            val s = f.s!!; val e = f.e!! - LETTER_TRIM
            val step = (e - s) / ls.size
            for ((k, lt) in ls.withIndex()) {
                val a = s + k * step; val b = s + (k + 1) * step
                if (state(pos, a, b) == 'A') { x = bx + lt.x; w = lt.w; gp = (-20 + 120 * sin(progress(pos, a, b) * PI / 2)).toFloat(); break }
            }
            if (gp == null && pos < s) { gp = -20f; x = bx + ls[0].x; w = ls[0].w }
        } else if (state(pos, f.s, f.e) == 'A') gp = (-20 + 120 * progress(pos, f.s, f.e)).toFloat()
        else if (pos < (f.s ?: (pos + 1))) gp = -20f
        val g = gp ?: return null
        return if (rtl) (x + w - w * g / 100) to (x + w - w * (g + soft) / 100)
               else (x + w * g / 100) to (x + w * (g + soft) / 100)
    }

    private fun activeLine(c: Canvas, ln: Line, lay: Lay, frs: List<Frag>, x0: Float, top: Float, pos: Double, o0: Float, em: Float) {
        val (a1, a2) = if (ln.background) 0.6f to 0.3f else 0.85f to 0.5f
        val sung = v.sungColor(ln)
        val ox = x0 + lay.shift
        val fm = lay.face
        val rtl = frs.any { rtl(it.core) }
        // Glow colour: the line's sung colour at full value, or white (the desktop's
        // glow_tint_of, 2026-12-13); the dots stay white.
        val gink = glowInk(v, sung)
        val every = v.wordGlow
        val longGlow = v.popGlow
        paint.set(fm.paint)
        for (f in frs) {
            val base = baseline(lay, top, f.row)
            val bx = ox + f.x
            val cy = base - fm.ascent() + fm.height() / 2
            val (scale, yoff) = look(f)
            // CSS's translateY: a positive offset is DOWN -- idle a hair low, rising as sung.
            val lift = yoff * em
            val orx = bx + f.w * f.origin
            // Float away: lifted and scaled (through zero to upside down) about
            // the word's middle, and faded (renderers.py _flown).
            val fl = flightOf(v.floatUp, f.s, pos, f.e, fm.height())
            if (fl != null && (fl.left <= 0.01f || abs(fl.grow) < 0.002f)) continue
            val o = if (fl != null) o0 * fl.left else o0
            c.save()
            if (fl != null) {
                val fcx = bx + f.w / 2
                c.translate(fcx, cy - fl.lift); c.scale(fl.grow, fl.grow); c.translate(-fcx, -cy)
            }
            c.translate(orx, cy)
            c.scale(scale, scale)
            c.translate(-orx, -cy)
            // The other glows: every word the voice has passed, and the held notes.
            val held = if (longGlow > 0f) swell(f.s, f.e, pos) else 0f
            val passed = every > 0f && f.s != null && pos >= f.s
            if (passed || held > 0.004f) {
                val lit = litSpan(f, bx, pos, rtl)
                if (passed) glow(c, f.core, bx, base + lift, 6f, 0.25f * every * o, fm, lit, gink)
                if (held > 0.004f) glow(c, f.core, bx, base + lift, 6f, 0.35f * longGlow * held.toDouble().pow(0.7).toFloat() * o, fm, lit, gink)
            }
            if (f.letters != null) {
                val s = f.s!!; val e = f.e!! - LETTER_TRIM
                val step = (e - s) / f.letters.size
                var act = -1
                for (k in f.letters.indices) if (state(pos, s + k * step, s + (k + 1) * step) == 'A') { act = k; break }
                for ((k, lt) in f.letters.withIndex()) {
                    val ls = s + k * step; val le = ls + step
                    val gp = when (state(pos, ls, le)) { 'N' -> -20f; 'S' -> 100f
                        else -> if (k == act) (-20 + 120 * sin(progress(pos, ls, le) * PI / 2)).toFloat() else -20f }
                    val (lsc, lyo) = letterLook(f, lt)
                    val lg = (lt.g?.p ?: 0.0).toFloat()
                    val x = bx + lt.x
                    val lcx = x + lt.w / 2
                    val y = base + lift + lyo * em
                    c.save()
                    c.translate(lcx, cy); c.scale(lsc, lsc); c.translate(-lcx, -cy)
                    paint.shader = gradient(x, lt.w, gp, a1 * o, a2 * o, sung)
                    c.drawText(lt.ch, x, y, paint)
                    glow(c, lt.ch, x, y, 4 + 12 * lg, lg * LETTER_GLOW_OP * o, fm, ink = gink)
                    c.restore()
                }
            } else {
                val st = state(pos, f.s, f.e)
                val gp = when (st) { 'N' -> -20f; 'S' -> 100f; else -> (-20 + 120 * progress(pos, f.s, f.e)).toFloat() }
                val g = (f.g?.p ?: 0.0).toFloat()
                paint.shader = gradient(bx, f.w, gp, a1 * o, a2 * o, sung, rtl)
                c.drawText(f.core, bx, base + lift, paint)
                glow(c, f.core, bx, base + lift, 4 + 2 * g, g * 0.35f * o, fm, ink = gink)
            }
            c.restore()
        }
        paint.shader = null
        // Each reading rides the word under it, and lights as the wipe crosses its own characters.
        lay.reads?.let { rd ->
            paint.set(rd.face.paint)
            for (r in lay.rows.indices) rd.each(r, ox, baseline(lay, top, r), fm) { m, mx, my, mw ->
                val at = readAt(m, rd.face, rd.place)
                val f = frs.firstOrNull { it.row == r && at >= it.x && at <= it.x + it.w }
                val fl = f?.let { flightOf(v.floatUp, it.s, pos, it.e, fm.height()) }
                val left = fl?.left ?: 1f
                if (left > 0.01f) {
                    val frac = if (f == null) progress(pos, m.start, m.end).toFloat()
                               else ((ox + f.x + f.w * progress(pos, f.s, f.e).toFloat() - mx) / maxOf(1e-6f, mw)).coerceIn(0f, 1f)
                    paint.shader = gradient(mx, mw, -20f + 120f * frac, a1 * o0 * left, a2 * o0 * left, sung)
                    c.drawText(m.text, mx, my + (f?.let { look(it).second * em } ?: 0f) - (fl?.lift ?: 0f), paint)
                }
            }
            paint.shader = null
        }
        roman(c, lay, ox, top, o0)
    }

    private fun roman(c: Canvas, lay: Lay, ox: Float, top: Float, o: Float, soft: android.graphics.MaskFilter? = null) {
        val rf = lay.romanFace ?: return
        paint.set(rf.paint); paint.shader = null
        paint.maskFilter = soft
        paint.color = 0xFFFFFFFF.toInt(); paint.alpha = (255 * 0.7f * o).toInt().coerceIn(0, 255)
        var y = top + lay.tops.last() + lay.pitch * 0.1f + rf.ascent()
        for (row in lay.roman) {
            for ((n, f) in row.withIndex()) c.drawText(if (n == 0) f.text.trimStart() else f.text, ox + f.x, y, paint)
            y += rf.height() * 1.04f
        }
    }

    /**
     * A line not being sung: faint, and blurred by its distance -- drawn once
     * per blur level and kept (renderers.py _shadow_line).
     *
     * The blur is a true Gaussian at the level in device pixels, as the
     * desktop's `_gauss(lvl * dpr)` and Spicy's own CSS blur draw it. It was a
     * shrink-and-stretch (softScale), whose stretch of a small picture showed
     * as blocks more the further a line sat from the middle; and its picture
     * was cut to the rows' pitch plus a pad in raw pixels, so a face whose ink
     * ran past the pitch lost the bottom of its letters.
     */
    private fun restingLine(c: Canvas, i: Int, ln: Line, lay: Lay, frs: List<Frag>, x0: Float, width: Float,
                            top: Float, st: Char, blur: Float, o: Float, em: Float) {
        val (a1, a2) = if (ln.background) 0.6f to 0.3f else 0.85f to 0.5f
        val alpha = (if (st == 'N') a2 else a1) * o
        val settled = frs.all { f ->
            (f.rest || f.sc == null || (f.sc!!.asleep() && f.y!!.asleep())) &&
                f.letters.orEmpty().all { it.sc == null || (it.sc!!.asleep() && it.y!!.asleep()) }
        }
        val color = if (st == 'S') v.sungColor(ln) else 0xFFFFFFFF.toInt()
        // CSS blur(px) is a standard deviation; Skia's radius is 1.732 of one past half a pixel.
        val sigma = blur * v.density / 2f
        if (sigma <= 0.5f || !settled) {
            ink(c, ln, lay, frs, x0, top, color, alpha, em)
            return
        }
        val k = i to Math.round(blur * 4) * 2 + (if (st == 'S') 1 else 0)
        var hit = pics[k]
        if (hit == null && builds <= 0) {
            // Out of ration this frame: the same line at the nearest level already drawn.
            val want = Math.round(blur * 4)
            hit = pics.entries.filter { it.key.first == i && it.key.second % 2 == k.second % 2 }
                .minByOrNull { abs(it.key.second / 2 - want) }?.value
        }
        if (hit == null) {
            builds--
            val fm = lay.face
            // The ink's own reach past the rows (a tall face, the 105% swell,
            // the lift) and the blur's three deviations.
            val over = maxOf(0f, (fm.height() - lay.pitch) / 2f) + em * 0.12f
            val pad = Math.ceil((over + sigma * 3f + 2f).toDouble()).toInt()
            val w = (width + pad * 2).toInt().coerceAtLeast(1)
            val h = (lay.h + pad * 2).toInt().coerceAtLeast(1)
            val bmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: run {
                ink(c, ln, lay, frs, x0, top, color, alpha, em); return
            }
            val bc = Canvas(bmp)
            bc.translate(pad - x0, pad - top)
            ink(bc, ln, lay, frs, x0, top, color, 1f, em,
                android.graphics.BlurMaskFilter((sigma - 0.5f) / 0.57735f, android.graphics.BlurMaskFilter.Blur.NORMAL))
            if (pics.size > 80) { pics.values.first().first.recycle(); pics.remove(pics.keys.first()) }
            hit = (bmp to pad).also { pics[k] = it }
        }
        paint.shader = null
        paint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
        c.drawBitmap(hit.first, x0 - hit.second, top - hit.second, paint)
        paint.alpha = 255
    }

    private fun ink(c: Canvas, ln: Line, lay: Lay, frs: List<Frag>, x0: Float, top: Float, color: Int, alpha: Float, em: Float,
                    soft: android.graphics.MaskFilter? = null) {
        val ox = x0 + lay.shift
        val fm = lay.face
        paint.set(fm.paint); paint.shader = null
        paint.maskFilter = soft
        paint.color = color; paint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
        for (f in frs) {
            val base = baseline(lay, top, f.row)
            val (scale, yoff) = look(f)
            val bx = ox + f.x
            val cy = base - fm.ascent() + fm.height() / 2
            val orx = bx + f.w * f.origin
            c.save()
            c.translate(orx, cy); c.scale(scale, scale); c.translate(-orx, -cy)
            if (f.letters == null) c.drawText(f.core, bx, base + yoff * em, paint)
            else for (lt in f.letters) {
                // Each letter where its own springs left it, so a group just
                // sung does not jump back into a plain word.
                val (lsc, lyo) = letterLook(f, lt)
                val x = bx + lt.x; val lcx = x + lt.w / 2
                c.save()
                c.translate(lcx, cy); c.scale(lsc, lsc); c.translate(-lcx, -cy)
                c.drawText(lt.ch, x, base + yoff * em + lyo * em, paint)
                c.restore()
            }
            c.restore()
        }
        lay.reads?.let { rd ->
            paint.set(rd.face.paint); paint.maskFilter = soft
            paint.color = color; paint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
            for (r in lay.rows.indices) rd.each(r, ox, baseline(lay, top, r), fm) { m, mx, my, _ -> c.drawText(m.text, mx, my, paint) }
        }
        roman(c, lay, ox, top, alpha, soft)
        paint.maskFilter = null
    }

    /** A gap line: shown only while it is on, springing shut early (renderers.py _dot_line). */
    private fun dotLine(c: Canvas, ln: Line, frs: List<Frag>, x0: Float, width: Float, top: Float, em: Float, a: Float, gs: Float) {
        if (a <= 0.004f || abs(gs) <= 0.004f) return
        val face = v.faceAt(em * 1.3f, true)
        val adv = face.advance("•")
        val gap = maxOf(0.08f, min(width / 100f * 1.7f, 2.88f * v.density))
        val gw = adv * 3 + gap * 2
        val gx = when (alignOf(ln)) { "left" -> x0; "right" -> x0 + width - gw; else -> x0 + (width - gw) / 2 }
        val cy = top + em * 1.1818f / 2
        val base = cy + (face.ascent() - face.paint.descent()) / 2
        c.save()
        c.translate(gx + gw / 2, cy); c.scale(gs, gs); c.translate(-(gx + gw / 2), -cy)
        paint.set(face.paint); paint.shader = null
        for ((k, f) in frs.withIndex()) {
            val sc = (f.sc?.p ?: D_SCALE.at(0.0)).toFloat()
            val yo = (f.y?.p ?: 0.0).toFloat()
            val g = (f.g?.p ?: 0.0).toFloat()
            val o = a * (f.op?.p ?: D_OP.at(0.0)).toFloat().coerceIn(0f, 1f)
            val x = gx + k * (adv + gap)
            val cx = x + adv / 2
            c.save()
            c.translate(cx, cy); c.scale(sc, sc); c.translate(-cx, -cy)
            paint.color = 0xFFFFFFFF.toInt(); paint.alpha = (255 * 0.85f * o).toInt().coerceIn(0, 255)
            c.drawText("•", x, base + yo * em, paint)
            glow(c, "•", x, base + yo * em, 4 + 6 * g, g * 0.9f * o, face)
            c.restore()
        }
        c.restore()
    }

    private fun credits(c: Canvas, ln: Line, x0: Float, top: Float, width: Float) {
        val cf = v.creditFace()
        paint.set(cf.paint); paint.shader = null
        var y = top + cf.height() * 1.4f
        for ((row, k) in creditRows(ln.credits, cf, width)) {
            paint.color = ((if (k == 0) 120 else 88) shl 24) or 0x00EAEAEA
            val w = cf.advance(row)
            val x = when (v.align) { "center" -> x0 + (width - w) / 2; "right" -> x0 + width - w; else -> x0 }
            c.drawText(row, x, y, paint)
            drawCreditLinks(c, row, k, x, y, cf, if (k == 0) 120 else 88, v.creditLinks, v.creditHot)
            drawCreditFaces(c, row, x, y, cf, v.creditFaces)
            y += cf.height() * 1.4f
        }
    }
}
