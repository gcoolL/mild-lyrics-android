package lyrics.render

import android.graphics.Paint

/**
 * What a renderer is allowed to ask the screen around it.
 *
 * On the desktop this is the window itself and a renderer keeps it as `self.v`
 * for the life of the window. Here it is an interface, for the reason the
 * AMLL note already gives about the clock: a renderer that reads wall time and
 * real widgets cannot be stepped, and a renderer that cannot be stepped cannot
 * be checked. Everything that changes between frames comes through here.
 */
/** How far down an unsynced page starts (the desktop's 0.13). */
const val STATIC_ANCHOR = 0.13f

interface View {
    /**
     * Where line 0 starts: the focus band, [focusHeight] of the way down. An
     * unsynced document never scrolls itself, so it starts near the top
     * instead of leaving half a screen empty above it (the desktop's anchor).
     */
    fun anchor(): Float = height * (if (synced) focusHeight else STATIC_ANCHOR)

    /** How far down the screen the sung line sits -- the desktop's "Line height". */
    val focusHeight: Float get() = 0.40f

    /**
     * Whether an interlude takes room only while it is playing, as Spicy
     * Lyrics collapses a musical line it is not on -- `hide_gaps`.
     */
    val hideGaps: Boolean get() = false

    /**
     * `adlibs_with_line`: an ad-lib folds away while neither it nor its own
     * line is sounding or focal, and opens again as it is about to start.
     */
    val adlibsWithLine: Boolean get() = false

    /**
     * How far the reader has dragged a renderer that pins its own lines. The
     * canvas is shifted by it; a renderer that skips off-screen lines has to
     * add it in, or the lines dragged INTO view are the ones it skips.
     */
    val pinnedShift: Float get() = 0f

    /** Each credited person's round picture, by the name it follows in the credits. */
    val creditFaces: List<Pair<String, android.graphics.Bitmap>> get() = emptyList()

    /** Each credit row's links as (text, page), by the credit it came from -- `credit_links`. */
    val creditLinks: List<List<Pair<String, String>>> get() = emptyList()

    /**
     * Where the credit links were drawn this frame, on the canvas as it stood
     * when the frame began, for a tap to find -- the desktop's `credit_hot`.
     * Null where nothing will ask.
     */
    val creditHot: MutableList<Pair<android.graphics.RectF, String>>? get() = null

    /** The lines to draw, from the timeline. */
    val lines: List<Line>

    /** The column's width in pixels, inside its margins. */
    val lyricWidth: Float

    /** The column's height in pixels. */
    val height: Int

    /** Where the song is, in seconds. */
    val position: Double

    /** How far the column has been scrolled from its anchor. */
    val scroll: Float

    /** Which lines are sounding at [position]. */
    val sounding: List<Int>

    /** The line the view is sitting on, or -1. */
    val focusIdx: Int

    /**
     * While the reader holds the column by hand: the line it was on when they
     * took it, which a renderer that places its own lines stays aimed at.
     * -1 when nothing is held.
     */
    val held: Int get() = -1

    /** 0..1 per line: how far it has ramped up since it started sounding. */
    fun activation(i: Int): Float

    /** "left", "center" or "right". */
    val align: String

    /** How far the reader has pushed the rise, pop, glow and blur. */
    val rise: Float
    val pop: Float
    val popMin: Float
    val glowScale: Float
    val blurScale: Float
    val edge: Float
    val lineDrop: Float
    val lineSpacing: Float

    /** 0..1: the reader is scrolling by hand, so everything dims less. */
    val browse: Float

    /**
     * How many lines either side of the sung one to keep, or 0 for all of them.
     *
     * The band has a hard edge: focus N keeps N lines either side, the ring at
     * N+1 is the hint of one more, and everything past that is not drawn.
     */
    val focus: Int get() = 0

    /**
     * How fast a word floats off the line once it has been sung, or 0 for not
     * at all. See [Flow.floatOf].
     */
    val floatUp: Float get() = 0f

    /** How many turns a word makes while it is being sung, or 0 for none. */
    val spin: Float get() = 0f

    /** The rest of the desktop's Troll page: see [Troll], [Periodic] and [emphOf]. All 0 and "off" for none. */
    val zeroG: Float get() = 0f
    val clouds: Float get() = 0f
    val offByOne: Float get() = 0f
    val searching: Float get() = 0f
    val peppers: Float get() = 0f
    val jelly: Float get() = 0f
    val periodic: String get() = "off"

    /** Reduce motion: lines move together and keep one size. What a word does is already 0 in the numbers here. */
    val calm: Boolean get() = false

    /** The credits held at the edge of the screen while their own place is past it, and which edge. */
    val creditsPin: Boolean get() = false
    val creditsTop: Boolean get() = false

    /**
     * How brightly every word the voice has ALREADY passed goes on glowing.
     *
     * The other thing a glow can be. The halo under the word being sung comes
     * up and goes out behind it, so exactly one word is lit at a time; this
     * one stays.
     */
    val wordGlow: Float get() = 0f

    /** How long a held word takes to settle after its note: 0 at rest as it ends, 1 AMLL's own length. */
    val popLinger: Float get() = 0f

    /** Light on the held notes only, on top of [glowScale]. */
    val popGlow: Float get() = 0f

    /** Whether the glow is white rather than the sung colour. */
    val glowWhite: Boolean get() = false

    /**
     * Scroll lead, in seconds: how far ahead of the song the column aims. Read
     * by Braccato for its own scroll (the desktop's knob("scroll_lead"),
     * 2026-12-13); the other columns get it through [focusLine].
     */
    val scrollLead: Float get() = 0.5f

    /** Overlapping lines scroll at the next one's start rather than their own end. */
    val scrollAtStart: Boolean get() = false

    /** Whether the document has a clock at all. */
    val synced: Boolean get() = true

    /** The lyric size everything else is a multiple of. */
    val lyricPx: Float

    /**
     * The lyric face at a size of this renderer's choosing.
     *
     * The pinned renderers set their own type -- one line very large, its
     * neighbours small -- so they cannot use the column's faces and ask for
     * their own. Cached by the implementation: a face per size per frame
     * would rebuild the advance memo every frame, which is the whole cost of
     * a cold layout.
     */
    fun faceAt(px: Float, bold: Boolean = true): Face

    /**
     * The line the view sits on, which is not the first thing sounding.
     *
     * The two differ exactly where a line has an ad-lib written into it: the
     * document stretches such a line's end over its backing vocal, so it is
     * still "sounding" through the whole of the line after it.
     */
    fun focusLine(pos: Double): Int

    /**
     * The track the lines belong to, or empty where there is none to ask.
     *
     * The AMLL column rebuilds its springs on this and on nothing else: a
     * document is replaced far more often than the SONG changes, and every
     * other key it was tried on -- the list, the words, the line count -- says
     * yes to a better source arriving mid-song.
     */
    val trackId: String get() = ""

    /** Whether the player says it is playing, as against paused. */
    val playing: Boolean get() = true

    /** The face a line is set in, and the ones its readings are set in. */
    fun face(background: Boolean): Face
    fun romanFace(background: Boolean): Face

    /**
     * The face furigana is set in, or null to set none over the words.
     *
     * Separate from the romanisation's face because they are different
     * answers to different questions: one goes UNDER the line in the reader's
     * own alphabet, the other goes OVER the kanji in the song's.
     */
    fun rubyFace(background: Boolean): Face? = null

    /** The face the credits footer is set in. */
    fun creditFace(): Face = romanFace(false)

    /** The colours. */
    fun baseColor(line: Line): Int
    fun sungColor(line: Line): Int

    /** Device pixels per logical pixel, for putting a rest position on grid. */
    val density: Float

    /**
     * Where the blurred line pictures are kept, or null to draw every line
     * live.
     *
     * Null in a test: a bitmap is not something a JVM unit test has, and the
     * arithmetic under it does not need one.
     */
    val pictures: LineCache? get() = null

    /** Where the word halos are kept, or null to draw none. */
    val halos: GlowCache? get() = null

    /**
     * Elapsed seconds off a monotonic clock, for anything that wobbles.
     *
     * Injectable and not read from the wall, for the reason the AMLL springs
     * already gave: a renderer painting as fast as it can and a renderer
     * stepped at a fixed rate must be able to agree, and one that reaches for
     * the clock itself cannot be stepped at all.
     */
    val now: Double get() = System.nanoTime() / 1e9
}

/** One line as a renderer reads it: the timeline row plus its wrapped rows. */
data class Line(
    val i: Int,
    val text: String,
    val background: Boolean,
    val opposite: Boolean,
    val start: Double?,
    val end: Double?,
    val syls: List<lyrics.syllables.Piece>,
    val roman: List<lyrics.syllables.Piece>,
    /** Readings set over the words, per syllable. */
    val ruby: List<List<lyrics.syllables.Ruby>> = emptyList(),
    /**
     * An instrumental break, drawn as three filling dots rather than as words.
     *
     * A forty-second solo is not dead air, and a line with nothing in it looks
     * exactly like the renderer having lost the song.
     */
    val dots: Boolean = false,
    /**
     * The footer under the last line: who wrote the song, where this copy
     * came from, and who timed it.
     *
     * It rides as one more line rather than as chrome painted over the bottom,
     * so it scrolls with the song and stops where the song stops. The text is
     * empty on purpose -- every place that walks the lines looking for
     * something to seek to already skips a line with no words in it.
     */
    val credits: List<String> = emptyList(),
    /**
     * The item this line was written in.
     *
     * A backing vocal and the line it belongs to still point at each other
     * through it, after the flattening has moved an ad-lib that opens early
     * ahead of its own lead.
     */
    val group: Int? = null,
)

/** A Paint set up for a lyric face. */
fun face(paint: Paint): Face = Face(paint)
