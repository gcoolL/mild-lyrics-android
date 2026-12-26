package lyrics.viewer

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import lyrics.syllables.Piece
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import lyrics.render.Face
import lyrics.render.GlowCache
import lyrics.render.LineCache
import lyrics.render.rendererNamed
import lyrics.render.Line
import lyrics.render.View
import lyrics.syllables.Row
import lyrics.syllables.activeIndices
import lyrics.syllables.sounding
import lyrics.syllables.ruby
import lyrics.syllables.focusIndex

/**
 * The lyric column, drawn by the renderer rather than laid out as text.
 *
 * Everything the renderer needs that changes between frames comes through the
 * [View] it is given, which is what lets the same renderer be stepped by a
 * test at a fixed rate and by the screen at whatever rate it gets. The view is
 * MUTABLE and the renderer is kept: a new renderer every frame would throw
 * away the column plan, which is the one thing worth keeping between frames.
 */
internal class ColumnView(
    private val lead: Face,
    private val small: Face,
    private val romanFace: Face,
    private val creditFace: Face,
    private val rubyFace: Face,
    override val density: Float,
    override val pictures: LineCache,
    override val halos: GlowCache,
    override var lyricPx: Float,
    private val sizes: MutableMap<Float, Face>,
    private val set: Settings,
) : View {
    /** Stepped by the frame loop rather than read off the wall. */
    override var now: Double = 0.0

    /**
     * Reduce motion: words stop lifting and swelling, and lines move together
     * -- the desktop's `STILL`. The fill still sweeps: that is information,
     * not decoration.
     */
    override var calm = false

    override var lines: List<Line> = emptyList()
    override var lyricWidth: Float = 0f
    override var height: Int = 0
    override var position: Double = 0.0
    override var scroll: Float = 0f
    override var sounding: List<Int> = emptyList()
    override var focusIdx: Int = -1

    val acts = HashMap<Int, Float>()
    override fun activation(i: Int) = acts[i] ?: 0f

    // Every one of these is the reader's, read fresh each frame: they are all
    // preferences held in memory, and a knob that only took effect on the next
    // song is a knob nobody can tell they turned.
    override val align get() = set.align
    override val rise get() = if (calm) 0f else set.rise
    override val pop get() = if (calm) 0f else set.pop
    override val popMin get() = set.popMin
    override val glowScale get() = set.glow
    override val blurScale get() = if (Power.kept(set.batteryBlur)) set.blur else 0f
    override val edge get() = set.edge
    override val lineDrop get() = if (calm) 0f else set.lineDrop
    override val lineSpacing get() = set.lineSpacing
    override val focus get() = set.focus
    override val floatUp get() = set.floatUp
    override val spin get() = set.spin
    override val wordGlow get() = set.wordGlow
    override val popLinger get() = set.popLinger
    override val popGlow get() = set.popGlow
    override val zeroG get() = set.zeroG
    override val clouds get() = set.clouds
    override val offByOne get() = set.offByOne
    override val searching get() = set.searching
    override val peppers get() = set.peppers
    override val jelly get() = set.jelly
    override val periodic get() = set.periodic
    override val creditsPin get() = set.creditsPin
    override val creditsTop get() = set.creditsTop
    override val glowWhite get() = set.glowTint == "white"
    override val scrollLead get() = set.scrollLead
    override val scrollAtStart get() = set.scrollWhen == "next start"
    override val focusHeight get() = set.focusHeight
    override val hideGaps get() = set.hideGaps
    override val adlibsWithLine get() = set.adlibsWithLine
    override var creditFaces: List<Pair<String, android.graphics.Bitmap>> = emptyList()
    override var creditLinks: List<List<Pair<String, String>>> = emptyList()
    override val creditHot = ArrayList<Pair<android.graphics.RectF, String>>()
    /** The canvas's own matrix as the frame began, which [creditHot] is put back into. */
    val frameMatrix = android.graphics.Matrix()
    override var browse = 0f
    override fun face(background: Boolean) = if (background) small else lead
    override fun romanFace(background: Boolean) = romanFace

    /**
     * The footer's face: `credit_font` is 0.30 of the lyric size, not the
     * romanisation's 0.60. Taking the romanisation's put the songwriters on
     * screen at twice the size the desktop draws them, where they read as
     * another verse rather than as a note about the document.
     */
    override fun creditFace() = creditFace
    /** Null turns furigana off outright, which is what the setting means. */
    override fun rubyFace(background: Boolean) =
        if (set.furigana) rubyFace else null

    /**
     * Kept per size, not built per call. The pinned renderers ask for a face
     * several times a frame, and a fresh one each time would throw away the
     * advance memo -- which is the whole cost of a cold layout.
     */
    override fun faceAt(px: Float, bold: Boolean): Face =
        sizes.getOrPut(if (bold) px else -px) {
            Face(paintOf(px, if (bold) LYRIC_WEIGHT else READING_WEIGHT))
        }

    /** Until when the column belongs to the reader rather than to the song. */
    var heldUntil = 0.0

    /**
     * How long a scroll by hand keeps the column: four seconds, or until
     * Resume is tapped with the Resume button on (the desktop's `resume_button`).
     */
    var resumeOnly = false
    fun holdSecs(): Double = if (resumeOnly) 1e9 else 4.0

    /**
     * Put the column on the sung line at once, without easing to it.
     *
     * Set when the renderer changes. Every renderer measures its own content
     * -- `amll` carries its lines and leaves the scroll at zero, `flow` scrolls
     * a tall column -- so the offset that meant "here" under the old one means
     * somewhere else under the new one, and easing from it walks the reader
     * back up the song from wherever the arithmetic landed.
     */
    var snap = true

    /** Pixels a second still to be carried after a fling, or 0. */
    var flingAt = 0f

    /**
     * How far the reader has dragged a renderer that pins its own lines
     * (amll, spicy, karaoke...). Those never scroll themselves, so the whole
     * canvas is shifted instead, and eases back to 0 once the hold runs out.
     */
    override var pinnedShift = 0f

    /**
     * While the reader holds a pinned renderer: the line they are looking at
     * and where on the screen it is. The renderer keeps moving its lines up
     * as the song goes on; the shift follows that line so the page stays
     * where the reader put it. -1 when nothing is held.
     */
    var holdRef = -1
    var holdY = 0f

    /**
     * The line the column was on when the reader took hold of it, kept for
     * as long as they hold it. A renderer that moves its own lines (amll,
     * spicy) stays aimed here, so a new line coming in does not start the
     * page moving only for the hold to pull it back. -1 when not held.
     */
    var heldFocus = -1
    override val held: Int get() = heldFocus

    var says = -1
    override fun focusLine(pos: Double) = says
    override var trackId: String = ""
    override var playing: Boolean = true
    override var synced: Boolean = true
    override fun baseColor(line: Line) = 0xFFFFFFFF.toInt()

    /** The cover's own colours, or the fallback until one has been read. */
    var palette: List<androidx.compose.ui.graphics.Color> = FALLBACK_PALETTE

    /**
     * The colour a sung word takes.
     *
     * `auto` lifts a pale tint out of the cover so the fill belongs to the
     * artwork. A duet's second voice can take one of its own: the flag already
     * moves those lines to the other side of the screen, which says "someone
     * else" only if you know to read it, and a different fill says it outright.
     */
    override fun sungColor(line: Line): Int =
        sungOf(palette, set.sungColor, set.duetColor, line.opposite).toArgb()
}

/**
 * One drawing face, at the weights the desktop uses.
 *
 * `_lyric_face` builds the lyric type at **Black**, the romanisation and the
 * furigana at Bold, and the chrome at DemiBold -- the design leans on the
 * difference between the words and everything around them, and drawing them
 * all at one weight is most of what made the phone look like another app.
 */
private fun paintOf(sizePx: Float, weight: Int): Paint = Paint().apply {
    isAntiAlias = true
    // Glyphs placed at their true x, not the nearest pixel: a word moving a
    // fraction at a time otherwise steps; and the glyph pictures a moving
    // word is drawn from are filtered, so they glide between rows.
    isSubpixelText = true
    isFilterBitmap = true
    // No ligatures, as the desktop sets its lyric faces: "fl" drawn as one
    // glyph and then letter by letter, while a held word moves, had its "l" jump.
    fontFeatureSettings = "'liga' 0, 'clig' 0"
    textSize = sizePx
    typeface = Fonts.face(weight)
}

/** The lyric weight, and the one everything smaller than it takes. */
private const val LYRIC_WEIGHT = 900
private const val READING_WEIGHT = 700
private const val CHROME_WEIGHT = 600

/**
 * What the line pictures may spend, from what the system gave this app.
 *
 * `getMemoryClass` is in megabytes and is the heap this process is promised;
 * an eighth of it for pictures and an eighth for artwork is the plan's split.
 * Floored at 24 MB because a single line at a large type size on a tall screen
 * is over a megabyte, and a cache that cannot hold a screenful rebuilds one
 * every frame -- which is slower than having no cache at all.
 */
private fun pixBudget(context: android.content.Context): Long {
    val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE)
        as? android.app.ActivityManager ?: return 24L shl 20
    val mb = (am.memoryClass / 8).coerceAtLeast(24)
    return mb.toLong() shl 20
}

/**
 * What the column last had up, to tell a new song from the same one's lyrics
 * arriving again: a better source, a paired device's copy of them (Mild Connect;
 * its times differ by a rounding on nearly every song), a video's clock. Started
 * over for those, the page went back to the top and lit up again mid-song.
 */
internal class Up {
    enum class Now { SAME, SONG, NEW }
    private var id = ""
    private var words: List<Triple<String, Boolean, String>> = emptyList()
    private var lead = 0
    private var flow: Any? = null

    private fun wordsOf(rows: List<Row>) = rows.map { Triple(it.text, it.background, it.textRoman) }

    /** The song [rows] are of: the one up where they say what is up, though [trackId] changed (a paired device finding its Spotify id). */
    fun song(trackId: String, rows: List<Row>): String =
        if (id.isNotEmpty() && id != trackId && words.isNotEmpty() && wordsOf(rows) == words) id else trackId

    /** [rows] go up as [song]'s: what that is to the page. */
    fun take(song: String, rows: List<Row>, lead: Int, flow: Any): Now {
        val said = wordsOf(rows)
        val now = when {
            song.isEmpty() || song != id || flow !== this.flow -> Now.NEW
            said == words && lead == this.lead -> Now.SAME
            else -> Now.SONG
        }
        id = song; words = said; this.lead = lead; this.flow = flow
        return now
    }
}

private val KANA_HERE = Regex("[\\u3040-\\u309f\\u30a0-\\u30ff]")

private val SCRIPTED_HERE = Regex(
    "[\u3040-\u30ff\u2e80-\u2fdf\u3400-\u4dbf\u4e00-\u9fff" +
        "\u1100-\u11ff\u3131-\u318e\uac00-\ud7a3\ud7b0-\ud7fb]")

/** When an untimed piece is "sung": never, so it is drawn and never filled. */
private const val NEVER = 1e9

/**
 * `render_pieces` and the open-end clamp of `prepare`, from the desktop.
 *
 * A line-synced line carries one blob of text and no pieces, and every
 * renderer lays out and fills from pieces -- so without this a line sync drew
 * NOTHING: no words, no room, no fill. Its words are spread over the line's
 * span by length, which also turns the fill into a word-by-word sweep. A line
 * with no end borrows the next line's start (or four seconds). Applied to what
 * is drawn only; the timeline's own `syls` stay the document's account.
 */
internal fun prepared(rows: List<Row>): List<Row> = rows.mapIndexed { i, r ->
    val end = r.end ?: r.start?.let { st ->
        rows.drop(i + 1).firstNotNullOfOrNull { it.start?.takeIf { n -> n > st } } ?: (st + 4.0)
    }
    r.copy(
        end = end,
        syls = r.syls.ifEmpty { spreadWords(r.text, r.start, end) },
        sylsRoman = r.sylsRoman.ifEmpty {
            if (r.textRoman.isNotEmpty()) spreadWords(r.textRoman, r.start, end) else emptyList()
        },
    )
}

internal fun spreadWords(text: String, s: Double?, e: Double?): List<Piece> {
    val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    if (s == null || e == null || e <= s) return words.map { Piece(s ?: NEVER, e ?: s ?: NEVER, it, false) }
    val total = words.sumOf { it.length }.coerceAtLeast(1)
    var t: Double = s
    return words.mapIndexed { k, w ->
        val end = if (k == words.lastIndex) e else t + (e - s) * w.length / total
        Piece(t, end, w, false).also { t = end }
    }
}

/**
 * The timeline with instrumental breaks folded in, still as timeline rows.
 *
 * Ported from `prepare` in `aligner/lyrics_gui.py`. A gap of four seconds or
 * more becomes a line of its own, drawn as three filling dots.
 *
 * Done at THIS level, before anything is turned into a renderer's line,
 * because the same list has to answer "which line is sounding" and "which line
 * is drawn where". Two lists meant the break was in the column and not in the
 * clock's answer -- so during an interlude nothing was sounding, and the
 * renderers that build a frame around the line being sung had no frame to
 * build and drew an empty window.
 */
private fun withInterludes(rows: List<Row>, gap: Float): List<Row> {
    if (gap <= 0f) return rows
    val out = mutableListOf<Row>()
    var prevEnd = 0.0
    for (r in rows) {
        val start = r.start
        if (start != null && start - prevEnd >= gap) {
            out.add(Row(prevEnd, start, "", emptyList(), emptyList(), "",
                        r.opposite, false, -1, start))
        }
        out.add(r)
        val e = r.end
        if (e != null) prevEnd = maxOf(prevEnd, e)
        else if (start != null) prevEnd = maxOf(prevEnd, start)
    }
    return out
}

/** A row that stands for an instrumental break rather than for words. */
private fun Row.isBreak(): Boolean = group < 0

/**
 * How the romanisation is shown: off, instead of the words, or under them.
 *
 * The setting existed and nothing read it -- every document that had a reading
 * drew it under the line whatever the reader had chosen.
 */
private fun linesOf(rows: List<Row>, credits: List<String>,
                    roman: String = "under", creditsTop: Boolean = false, periodic: String = "off"): List<Line> {
    val out = mutableListOf<Line>()
    // Credits on top -- `credits_top` -- sit ahead of the first line, which
    // shifts every line one place; the column adds that back wherever it
    // turns a timeline index into a drawn one.
    if (creditsTop && credits.isNotEmpty())
        out.add(Line(0, "", background = false, opposite = false,
                     start = null, end = null, syls = emptyList(),
                     roman = emptyList(), credits = credits))
    // Whether the SONG is Japanese, which is the only place the question can
    // be answered: han characters are shared, and a Japanese lyric has lines
    // that are all kanji.
    val japanese = rows.any { KANA_HERE.containsMatchIn(it.text) }
    for (r in rows) {
        if (r.isBreak()) {
            out.add(Line(out.size, "", background = false, opposite = r.opposite,
                         start = r.start, end = r.end,
                         syls = emptyList(), roman = emptyList(), dots = true))
            continue
        }
        // Furigana over the kanji, where the line is in a script that has a
        // reading. Derived here rather than carried on the timeline row,
        // because it is a question about what goes OVER the words and the
        // timeline answers what goes under them.
        // "instead" swaps the reading in for the words themselves, so there
        // is nothing left to set a reading OVER and nothing to put under.
        val swap = roman == "instead" && r.sylsRoman.isNotEmpty()
        // The Periodic table troll spells the words in element symbols.
        val words = lyrics.render.Periodic.pieces(if (swap) r.sylsRoman else r.syls, periodic)
        val texts = words.map { it.text }
        val over = if (!swap && roman != "off" &&
                       texts.any { SCRIPTED_HERE.containsMatchIn(it) })
            runCatching { ruby(texts, japanese) }.getOrDefault(emptyList())
        else emptyList()
        out.add(Line(out.size, if (swap) r.textRoman.ifEmpty { r.text } else r.text,
                     r.background, r.opposite, r.start, r.end,
                     words,
                     if (roman == "under") lyrics.render.Periodic.pieces(r.sylsRoman, periodic) else emptyList(),
                     over, group = r.group))
    }
    if (!creditsTop && credits.isNotEmpty())
        out.add(Line(out.size, "", background = false, opposite = false,
                     start = null, end = null, syls = emptyList(),
                     roman = emptyList(), credits = credits))
    return out
}

@Composable
fun LyricColumn(
    rows: List<Row>,
    position: Double,
    set: Settings,
    palette: List<androidx.compose.ui.graphics.Color> = FALLBACK_PALETTE,
    modifier: Modifier = Modifier,
    credits: List<String> = emptyList(),
    trackId: String = "",
    onSeek: ((Double) -> Unit)? = null,
    onToggle: (() -> Unit)? = null,
    onLongPress: ((Int, String) -> Unit)? = null,
    /** A double tap whose first tap had gone to a line ([onSeek]): back to where the song was, then as [onToggle]. */
    onToggleBack: (() -> Unit)? = null,
    creditFaces: List<Pair<String, android.graphics.Bitmap>> = emptyList(),
    /** Each credit's links as (text, page), by credit: the names that open a profile. */
    creditLinks: List<List<Pair<String, String>>> = emptyList(),
    /** Draw with this renderer instead of the setting (review mode's own). */
    renderer: String? = null,
    /**
     * How far in from the canvas's sides the words stand. The canvas itself
     * stays wide, so a glow or a held word opening out has room past the
     * text before the edge cuts it.
     */
    sideInset: androidx.compose.ui.unit.Dp = 16.dp,
    /** A TV's remote stands on the words: a soft plate under the line it would move from, as the desktop's under a pointer. */
    plate: Boolean = false,
) {
    val density = LocalDensity.current.density
    val mode = renderer ?: set.renderer
    // The lyric size is a multiple the reader sets, so the faces are rebuilt
    // when it moves -- there is no scaling a face after the fact that does not
    // also scale the advance memo it is carrying.
    // The desktop sizes its type off the WINDOW: `max(19, min(46, width *
    // 0.0255))`. A phone is 411dp wide and 914dp tall, so that rule lands on
    // its floor and hands a phone the smallest type the desktop will ever
    // draw -- fourteen lines at once, where the desktop shows seven. Reading
    // the height as well puts the same number of lines on the screen, which
    // is what "looks like the desktop" actually means here.
    val conf = LocalConfiguration.current
    // A phone on its side is as wide as a tablet and no larger: it takes the
    // phone's rule on its short and long sides, so the type is the size it is
    // upright. By width alone it fell to the desktop's floor, a quarter smaller.
    val short = minOf(conf.screenWidthDp, conf.screenHeightDp)
    val long = maxOf(conf.screenWidthDp, conf.screenHeightDp)
    val wide = short >= 600
    // The phone's coefficients are the desktop's rule re-fitted to a hand:
    // an arm's length away on a 6" screen wants the type the desktop draws on
    // a monitor across a desk, which measured out at about five thirds of the
    // first fitting. Both dimensions are read so a landscape phone does not
    // put four lines on the screen.
    //
    // Brought down a quarter since: at that size a desktop line wrapped two
    // and three times on a phone, so a "1.0" copied over from the desktop
    // showed a third of the lines the desktop shows. Three quarters of it is
    // what readers had been setting by hand, and it keeps most lines on one
    // or two rows -- the same text size now means the same look.
    val dp = if (wide) (conf.screenWidthDp * 0.0255f).coerceIn(19f, 46f)
             else minOf(short * 0.0765f, long * 0.0345f).coerceIn(22f, 42f)
    // The scale in hand: the setting, until a pinch is under way.
    @Suppress("UNUSED_EXPRESSION") set.changed      // a size set elsewhere lays the column out again
    var pinched by remember(set.fontScale) { mutableStateOf(set.fontScale) }
    // The faces are built at the SETTLED size only. A pinch in progress is
    // shown by scaling what is already drawn, and the column is rebuilt once
    // when the fingers lift -- rebuilding on every frame of a pinch threw
    // away the column (and every cached line) sixty times a second.
    val px = dp * density * set.fontScale
    // The face file lives in the app's assets and wants somewhere to read it
    // from; priming here is the first place in the drawing path that has a
    // Context, and it is a no-op after the first call.
    val ctx = LocalContext.current
    remember(ctx) { Fonts.prime(ctx); true }
    // Which family draws the words. Held on the loader rather than passed
    // down, because a `Paint` is built in a dozen places and every one of
    // them wants the same answer.
    Fonts.family = set.font
    // A named font fetched in the background redraws the words in it when it arrives.
    val fontCame = Fonts.arrived.intValue
    val view = remember(density, px, set.font, fontCame) {
        // 1.0 / 0.66 for the background line is the desktop's own ratio; the
        // romanisation and the furigana take its 0.60 and 0.34 of the lyric
        // size, which is why these are not round numbers.
        ColumnView(Face(paintOf(px, LYRIC_WEIGHT)),
                   Face(paintOf(px * 0.66f, LYRIC_WEIGHT)),
                   Face(paintOf(px * 0.60f, READING_WEIGHT)),
                   Face(paintOf(maxOf(9f * density, px * 0.30f), CHROME_WEIGHT)),
                   Face(paintOf(px * 0.34f, READING_WEIGHT)),
                   density, LineCache(pixBudget(ctx)), GlowCache(), px,
                   mutableMapOf(), set)
    }
    DisposableEffect(view) {
        onDispose { view.pictures.clear(); view.halos.clear() }
    }
    view.calm = calm(set)
    // A renderer is built once per mode and kept: they all cache a layout,
    // and `amll` keeps a spring per line whose whole point is where it was
    // last frame.
    val flow = remember(view, mode) { rendererNamed(mode, view) }
    // A change of renderer is not the reader browsing: whatever hold a touch
    // had left on the column is dropped, and the new renderer starts on the
    // line that is being sung rather than at the top of the song.
    LaunchedEffect(flow) {
        view.snap = true
        view.heldUntil = 0.0
        view.flingAt = 0f
        view.holdRef = -1
        view.heldFocus = -1
        view.pictures.clear()
        view.halos.clear()
    }
    // One list, not two: the breaks go in before anything else looks at it,
    // so the index that says which line is sounding is the index the renderer
    // draws at.
    val shown = remember(rows, set.interlude, set.mergeMs) {
        withInterludes(mergeFlat(prepared(rows), set.mergeMs / 1000.0), set.interlude)
    }
    val lead = if (set.creditsTop && credits.isNotEmpty()) 1 else 0
    val lines = remember(shown, credits, set.roman, set.creditsTop, set.periodic) {
        linesOf(shown, credits, set.roman, set.creditsTop, set.periodic)
    }
    var tick by remember { mutableStateOf(0) }
    // `view.focusIdx` is what the renderer publishes; the column is aimed at
    // it, so it is read back rather than computed a second time here.

    // The activation ramp and the scroll are the only state the column keeps,
    // and both EASE rather than jump -- which is why a line that has just been
    // passed settles back instead of dropping the moment the clock leaves it.
    // Keyed on the column and the renderer as well as the lines: a new size
    // builds a new column, and a loop still stepping the OLD one left the new
    // one un-aimed and unlit -- the words vanished after a resize.
    // The view's clock runs on through a new document: started over, a hold still counted on the old one.
    val began = remember(view) { System.nanoTime() }
    val up = remember(view) { Up() }
    val song = up.song(trackId, shown)
    LaunchedEffect(shown, lead, view, flow) {
        val now = up.take(song, shown, lead, flow)
        when (now) {
            // The words already up, with other times: the page and what is lit stay as they are.
            Up.Now.SAME -> {}
            // Another copy of this song's words: the page changes where it stands.
            Up.Now.SONG -> {
                view.acts.clear()
                for (i in sounding(shown, view.position)) view.acts[i + lead] = 1f
                if (view.now >= view.heldUntil) view.snap = true
            }
            Up.Now.NEW -> { view.acts.clear(); view.scroll = 0f }
        }
        // A new document is new pictures; the old ones are of other words. The same words keep theirs:
        // built again a few a frame, a line or two went missing meanwhile.
        if (now != Up.Now.SAME) view.pictures.clear()
        var lastTick = 0L
        // When the song stood still last, and where: a paused song with
        // nothing in hand is a still picture, and redrawing a still picture
        // at the screen's rate was most of what the app cost while paused.
        var stillPos = Double.NaN
        var stillSince = 0L
        // Nothing moving: no fling, no hold, no song going, and none just sent elsewhere (a tapped line
        // in a paused song waited up to a quarter second here).
        fun idleAt(t: Long) = t - stillSince > 1_500_000_000L && view.position == stillPos && view.flingAt == 0f &&
            view.browse < 0.01f && view.pinnedShift == 0f && !view.snap && view.now >= view.heldUntil && !flow.troll.moving(view)
        while (true) {
            // On the display's own frames: a timer of its own slept 16 ms on
            // top of the frame's work, ran under 60 and drifted against the
            // screen. The cap drops whole frames, with 2 ms of slack so a cap
            // at the screen's rate takes every one of them.
            val gap = (1e9 / Power.fps(set).coerceIn(15f, 240f)).toLong() - 2_000_000L
            // Slept through rather than skipped one by one: asking for every
            // frame woke the app at the screen's rate (120 a second) even to
            // draw nothing, which is most of what a still screen cost the
            // battery. Woken a frame early, so the cap still lands on a frame.
            if (lastTick != 0L) {
                val idleNow = idleAt(System.nanoTime())
                val due = lastTick + if (idleNow) 250_000_000L else gap
                while (true) {
                    val left = (due - System.nanoTime()) / 1_000_000L - 6L
                    if (left <= 0) break
                    // A finger on the column (a drag sets the hold, a fling its
                    // speed) ends an idle wait at once.
                    if (idleNow && !idleAt(System.nanoTime())) break
                    kotlinx.coroutines.delay(if (idleNow) minOf(left, 32L) else left)
                }
            }
            val frame = androidx.compose.runtime.withFrameNanos { it }
            if (lastTick != 0L && frame - lastTick < gap) continue
            if (view.position != stillPos) { stillPos = view.position; stillSince = frame }
            val idle = idleAt(frame)
            if (idle && lastTick != 0L && frame - lastTick < 250_000_000L) continue
            // Every step below was tuned at 60 a second; [k] is how many of
            // those this frame stands for, so 120 Hz moves no faster than 60.
            val k = if (lastTick == 0L) 1f else ((frame - lastTick) / 1e9 * 60).toFloat().coerceIn(0.25f, 4f)
            lastTick = frame
            fun ease(f: Float) = 1f - Math.pow((1f - f).toDouble(), k.toDouble()).toFloat()
            fun decay(d: Float) = Math.pow(d.toDouble(), k.toDouble()).toFloat()
            view.now = (System.nanoTime() - began) / 1e9
            if (view.now >= view.heldUntil && view.flingAt == 0f) view.heldFocus = -1
            val live = sounding(shown, view.position).map { it + lead }
            for (i in 0 until shown.size + lead) {
                val cur = view.acts[i] ?: 0f
                val goal = if (i in live) 1f else 0f
                view.acts[i] = if (Math.abs(cur - goal) > 0.004f)
                    cur + (goal - cur) * ease(0.2f) else goal
            }
            val lost = flow.troll.hunting(view, flow.scrolls || flow.hunts)
            // Aim the column so the focused line sits on the anchor. The
            // rectangles are in content space, so the offset wanted is simply
            // the focused line's top with the anchor taken back off.
            // Only a renderer that SCROLLS is aimed: `amll` and the pinned
            // ones carry their own lines and leave the scroll at 0, and
            // moving it under them would move the whole column twice.
            // An unsynced page is the column's to scroll whatever the renderer:
            // they all draw it as one page (the desktop's wheel goes to the
            // column there too).
            if (!flow.scrolls && view.synced) {
                view.scroll = 0f
                // A pinned renderer: the reader's drag moves the canvas, a
                // fling carries it, and once the hold is over it settles back
                // on the line being sung.
                if (view.now >= view.heldUntil && view.flingAt == 0f) view.holdRef = -1
                if (view.flingAt != 0f) {
                    holdPinned(view, flow, -view.flingAt / 60f * k)
                    view.flingAt *= decay(0.93f)
                    if (Math.abs(view.flingAt) < 24f) view.flingAt = 0f
                    view.heldUntil = view.now + view.holdSecs()
                } else if (view.now < view.heldUntil && view.holdRef >= 0) {
                    holdPinned(view, flow, 0f)
                } else if (view.now >= view.heldUntil && view.pinnedShift != 0f) {
                    view.holdRef = -1
                    view.pinnedShift *= decay(0.85f)
                    if (Math.abs(view.pinnedShift) < 0.5f) view.pinnedShift = 0f
                }
            } else if (view.flingAt != 0f) {
                // A fling carries and decays; a touch anywhere cancels it,
                // because the reader is asking for something else.
                view.scroll = scrollBounds(view, flow).let { (lo, hi) -> (view.scroll + view.flingAt / 60f * k).coerceIn(lo, hi) }
                view.flingAt *= decay(0.93f)
                if (Math.abs(view.flingAt) < 24f) view.flingAt = 0f
                view.heldUntil = view.now + view.holdSecs()
            } else if (view.snap) {
                // Straight onto the line being sung -- or, before the first
                // one, onto the first: a new song opens at its start, not
                // wherever the last one was, scrolling down to it.
                (flow.lineRects.getOrNull(view.focusIdx) ?: flow.lineRects.firstOrNull())?.let { r ->
                    view.scroll = r.top - view.anchor()
                    view.snap = false
                }
            } else if (lost) {
                // Lost scrolling: off to look somewhere else in the song.
                view.scroll += (flow.troll.search(view, view.scroll, flow.contentH) - view.scroll) * ease(0.55f)
            } else if (view.now >= view.heldUntil && view.synced) {
                // Not for an unsynced page: nothing is being sung, so it stays
                // where the reader left it rather than pulling back to the top.
                (flow.lineRects.getOrNull(flow.troll.aim(view, view.focusIdx)) ?: flow.lineRects.firstOrNull())?.let { r ->
                    val target = r.top - view.anchor()
                    view.scroll += (target - view.scroll) * ease(0.12f)
                }
            }
            // `browse` is what tells the renderers to dim less while the
            // reader is looking around rather than listening.
            val want = if (view.now < view.heldUntil || lost) 1f else 0f
            view.browse += (want - view.browse) * ease(0.18f)
            tick++
        }
    }

    // Everything a finger can do to the column. The renderer left its boxes
    // in content space for exactly this, which is why `lineAt` takes the
    // scroll and the anchor rather than reaching for them.
    // Keyed on the live column and renderer: the handler used to be installed
    // once and kept scrolling the FIRST column it saw, so after a pinch or a
    // size change -- both of which build a new one -- dragging did nothing.
    val seekNow = androidx.compose.runtime.rememberUpdatedState(onSeek)
    val longNow = androidx.compose.runtime.rememberUpdatedState(onLongPress)
    val toggleNow = androidx.compose.runtime.rememberUpdatedState(onToggle)
    val backNow = androidx.compose.runtime.rememberUpdatedState(onToggleBack)
    val wentTo = remember(view) { booleanArrayOf(false) }        // the last tap went to a line
    view.resumeOnly = set.resumeButton
    // A new song starts at its own first line, with nothing held over from the last.
    LaunchedEffect(trackId) {
        view.snap = true
        view.heldUntil = 0.0; view.flingAt = 0f; view.holdRef = -1; view.heldFocus = -1
        view.pinnedShift = 0f
    }
    // Waiting on Resume: shown over the lyrics while a hand scroll holds them.
    var waiting by remember(view) { mutableStateOf(false) }
    // A new song or a seek ends the hold, as Resume would.
    LaunchedEffect(trackId) { if (waiting) { view.heldUntil = 0.0; waiting = false } }
    val touch = modifier.lyricGestures(
        key = view to flow,
        onDown = {
            // A finger landing on a moving column stops it where it is, and
            // holds it there as a drag would.
            val moving = view.flingAt != 0f
            if (moving) {
                view.flingAt = 0f
                view.heldUntil = view.now + view.holdSecs()
            }
            moving
        },
        onScroll = { dy ->
            if (view.heldFocus < 0) view.heldFocus = view.focusIdx
            if (flow.scrolls || !view.synced) {
                // A finger on the column stops a fling still running.
                view.flingAt = 0f
                view.scroll = scrollBounds(view, flow).let { (lo, hi) -> (view.scroll - dy).coerceIn(lo, hi) }
            } else {
                holdPinned(view, flow, dy)
            }
            // The same hold the desktop's wheel sets: for four seconds the
            // column is the reader's and the song does not take it back.
            view.heldUntil = view.now + view.holdSecs()
            if (view.resumeOnly) waiting = true
        },
        onFling = { speed ->
            if (view.heldFocus < 0) view.heldFocus = view.focusIdx; view.flingAt = -speed
            if (view.resumeOnly) waiting = true
        },
        // The handler outlives the composition it was made in (it is keyed on
        // the column, not the words), so everything it acts on is read as it
        // is NOW: the lines the renderer drew -- a better source arriving or
        // a romanisation landing renumbers them -- and the current seek, which
        // carries the current offset. Captured, a tap found the right box and
        // looked it up in the old list, sending the song somewhere else.
        onTap = { x, y ->
            // A credited name with a page opens it, as a click does on the
            // desktop's `credit_at`. A fingertip is wider than a pointer, so
            // the box the ink took is met halfway.
            wentTo[0] = false
            val reach = 10f * view.density
            view.creditHot.firstOrNull { (box, _) ->
                x >= box.left - reach && x <= box.right + reach && y >= box.top - reach && y <= box.bottom + reach
            }?.let { (_, url) -> openPage(ctx, url); return@lyricGestures }
            val now = view.lines
            val i = flow.lineAt(x, y - view.pinnedShift, view.scroll, view.anchor()) { k ->
                now.getOrNull(k)?.start != null
            }
            now.getOrNull(i)?.start?.let {
                // A tap on a line is the reader asking to go there: the hold
                // ends, and the column follows the song to it straight away.
                view.heldUntil = 0.0; view.flingAt = 0f; view.heldFocus = -1
                waiting = false
                wentTo[0] = seekNow.value != null
                seekNow.value?.invoke(it)
            }
        },
        onLongPress = { x, y ->
            val now = view.lines
            val i = flow.lineAt(x, y - view.pinnedShift, view.scroll, view.anchor()) { true }
            now.getOrNull(i)?.let { longNow.value?.invoke(it.i, it.text) }
        },
        onDoubleTap = { (backNow.value?.takeIf { wentTo[0] } ?: toggleNow.value)?.invoke(); wentTo[0] = false },
        onPinch = { k ->
            // Held between a half and three times, which is the range the
            // desktop's own font steps cover. Kept in hand while the fingers
            // are down: writing the setting per frame writes the preferences
            // file per frame, and every write rebuilt every face in the
            // column because the faces are keyed on the size.
            pinched = (pinched * k).coerceIn(0.5f, 3.0f)
        },
        onPinchDone = { set.fontScale = pinched; view.snap = true },
    )

    // Clipped, which Compose does not do for you: a canvas may draw wherever
    // it likes, and a scrolling column of lyrics draws well past both ends of
    // its own box. Unclipped, the line above the top one was painted straight
    // over the title and the progress bar.
    // What TalkBack reads: the line being sung, announced politely as it
    // changes. The canvas is invisible to accessibility otherwise -- a lyrics
    // app that cannot be read aloud is a poor joke.
    val sayingNow = remember(shown, position.toInt()) {
        val at = focusIndex(shown, position, set.scrollLead.toDouble(), view.scrollAtStart)
        shown.getOrNull(at)?.text?.takeIf { it.isNotBlank() } ?: ""
    }
    // A seek from anywhere (more than 2 s away) ends a Resume hold too.
    val lastPos = remember(view) { doubleArrayOf(position) }
    if (waiting && Math.abs(position - lastPos[0]) > 2.0) { view.heldUntil = 0.0; waiting = false }
    lastPos[0] = position
    if (waiting && !set.resumeButton) { view.heldUntil = 0.0; waiting = false }
    val platePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(0x17, 255, 255, 255) } }
    androidx.compose.foundation.layout.Box(touch) {
    Canvas(modifier = Modifier.matchParentSize().clipToBounds().semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = sayingNow.ifEmpty { "Lyrics" }
        stateDescription = if (rows.isEmpty()) "no lyrics" else "double tap to play or pause, tap a line to jump to it"
    }) {
        // Read `tick` so the canvas is redrawn on the loop above, not only
        // when the position happens to recompose.
        @Suppress("UNUSED_EXPRESSION") tick
        val c = drawContext.canvas.nativeCanvas
        // A draw that throws mid-frame leaves its saves open; Compose's own
        // restores then underflow, and that error is all the crash says. So the
        // frame is dropped instead, the canvas put back, and the real fault logged.
        val keep = c.saveCount
        val paintBegan = System.nanoTime()
        try {
            // A frame's worth of ration for building blurred pictures. A switch
            // moves every line in the column to a new level at once, and building
            // them all on the frame it lands is the stutter this spreads out.
            view.pictures.newFrame()
            view.lines = lines
            // Whether the document has a clock: the renderers draw an unsynced
            // one as a still page from near the top, as the desktop does. A
            // document gaining or losing its clock opens at its start.
            val timed = lines.any { it.start != null }
            if (timed != view.synced) { view.synced = timed; view.snap = true }
            val inset = sideInset.toPx().coerceAtMost(size.width * 0.2f)
            view.lyricWidth = size.width - 2 * inset
            view.height = size.height.toInt()
            view.position = position
            view.palette = palette
            view.creditFaces = if (set.creditFaces) creditFaces else emptyList()
            view.creditLinks = creditLinks
            view.creditHot.clear()
            @Suppress("DEPRECATION") c.getMatrix(view.frameMatrix)
            // The column aims where the song is ABOUT to be, by the reader's own
            // lead -- `focus_index` has taken it since the desktop had it, and
            // nothing here was passing it.
            view.says = focusIndex(shown, position, set.scrollLead.toDouble(), view.scrollAtStart).let { if (it >= 0) it + lead else it }
            view.trackId = song
            // A dots line takes a slot in the column that the timeline does not
            // have, so the timeline's indices have to be carried across before
            // anything asks which line is lit.
            view.sounding = sounding(shown, position).map { it + lead }
            view.focusIdx = view.says
            val preview = pinched / set.fontScale.coerceAtLeast(0.01f)
            if (preview != 1f) {
                c.save()
                c.scale(preview, preview, 0f, view.anchor())
            }
            if (plate) flow.lineRects.firstOrNull { it.i == view.focusIdx }?.let { r ->
                val top = r.top - view.scroll + (if (!flow.scrolls) view.pinnedShift else 0f)
                val pad = r.h * 0.2f; val round = 14f * view.density
                c.drawRoundRect((r.lo - round).coerceAtLeast(0f), top - pad, r.hi + round, top + r.h + pad, round, round, platePaint)
            }
            if (!flow.scrolls && view.pinnedShift != 0f) {
                c.save()
                c.translate(0f, view.pinnedShift)
                flow.paint(c, inset, size.width - 2 * inset, size.height.toInt(), position)
                flow.troll.peppers(c, view, flow.lineRects, size.height.toInt())
                c.restore()
            } else {
                flow.paint(c, inset, size.width - 2 * inset, size.height.toInt(), position)
                flow.troll.peppers(c, view, flow.lineRects, size.height.toInt())
            }
            // The links were placed through whatever the frame had moved the
            // canvas by; a tap comes in the canvas's own terms.
            if (view.creditHot.isNotEmpty()) {
                val back = android.graphics.Matrix()
                if (view.frameMatrix.invert(back)) for ((box, _) in view.creditHot) back.mapRect(box)
            }
        } catch (t: Exception) {
            if (!paintFailed) android.util.Log.e("MildLyrics", "${flow.name} could not draw", t)
            paintFailed = true
        } finally {
            if (c.saveCount > keep) c.restoreToCount(keep)
            Frames.add(paintBegan, System.nanoTime())
        }
    }
    if (waiting) ResumePill(Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) {
        view.heldUntil = 0.0; view.flingAt = 0f; view.heldFocus = -1; waiting = false
    }
    }
}

/** The glass "Resume" pill the desktop shows after a scroll by hand, with the Resume button on. */
@Composable
private fun ResumePill(modifier: Modifier, onClick: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
    androidx.compose.foundation.layout.Box(modifier.padding(bottom = 18.dp).height(40.dp)
        .clip(shape).background(androidx.compose.ui.graphics.Color(0x33FFFFFF))
        .border(1.dp, androidx.compose.ui.graphics.Color(0x26FFFFFF), shape)
        .clickable(onClick = onClick).padding(horizontal = 18.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center) {
        androidx.compose.material3.Text("Resume", color = androidx.compose.ui.graphics.Color.White,
            fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    }
}

/** Logged once: a renderer failing every frame would flood the log. */
private var paintFailed = false

/** Whether to move less: Reduce motion as set, and on "auto" the phone's own setting, followed as it changes. */
@Composable
fun calm(set: Settings): Boolean {
    @Suppress("UNUSED_EXPRESSION") set.changed
    val ctx = LocalContext.current
    var asked by remember(ctx) { mutableStateOf(reducedMotion(ctx)) }
    DisposableEffect(ctx) {
        val eye = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { asked = reducedMotion(ctx) }
        }
        runCatching {
            ctx.contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor(
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE), false, eye)
        }
        onDispose { runCatching { ctx.contentResolver.unregisterContentObserver(eye) } }
    }
    return when (set.reduceMotion) { "on" -> true; "off" -> false; else -> asked }
}

/** Whether the reader has asked the phone for less motion (animator scale 0). */
fun reducedMotion(ctx: android.content.Context): Boolean = runCatching {
    android.provider.Settings.Global.getFloat(ctx.contentResolver,
        android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)


/**
 * Move a pinned renderer's page by [dy] and keep it there: the shift is
 * worked out from one line's place on the screen, so the song moving its lines
 * on does not carry the page with it. Bounded by the song itself -- the first
 * line down to the anchor, the last line up to it -- rather than by a fixed
 * number of screens.
 */
private fun holdPinned(view: ColumnView, flow: lyrics.render.Renderer, dy: Float) {
    val rects = flow.lineRects
    if (rects.isEmpty()) return
    var ref = rects.firstOrNull { it.i == view.holdRef }
    if (ref == null) {
        // The line nearest the anchor as the page stands now.
        val a = view.anchor() - view.pinnedShift
        ref = rects.minByOrNull { Math.abs(it.top + it.h / 2 - a) } ?: return
        view.holdRef = ref.i
        view.holdY = ref.top + view.pinnedShift
    }
    view.holdY += dy
    val a = view.anchor()
    val hi = maxOf(0f, a - rects.minOf { it.top })
    val lo = minOf(0f, a - rects.maxOf { it.top + it.h })
    val shift = (view.holdY - ref.top).coerceIn(lo, hi)
    view.holdY = ref.top + shift
    view.pinnedShift = shift
}

/**
 * How far the column may be scrolled by hand: from the first line sitting on
 * the focus line to the last one sitting there. It used to be 0 to the
 * content's height, which put the song's start at the very top of the screen
 * (so a drag there jumped, and a new song scrolled DOWN to its first line)
 * and let the last line be dragged away off the top.
 */
private fun scrollBounds(view: ColumnView, flow: lyrics.render.Renderer): Pair<Float, Float> {
    val rects = flow.lineRects
    if (rects.isEmpty()) return 0f to maxOf(0f, flow.contentH)
    val a = view.anchor()
    val lo = rects.minOf { it.top } - a
    val hi = rects.maxOf { it.top + it.h } - a
    return lo to maxOf(lo, hi)
}

/** A credit's page, in whatever opens web pages; nothing happens where nothing can. */
private fun openPage(ctx: android.content.Context, url: String) {
    if (!url.startsWith("https://") && !url.startsWith("http://")) return
    runCatching {
        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
