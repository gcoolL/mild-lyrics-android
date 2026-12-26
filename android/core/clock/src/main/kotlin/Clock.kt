package lyrics.clock

/**
 * Where the song is, carried forward between readings.
 *
 * Ported from `Clock` in `aligner/lyrics_gui.py`. Every constant here was
 * arrived at by measurement against real players, so this is a transcription
 * rather than a design: the arithmetic is reproduced line for line, and the
 * golden traces in `core/clock/src/test/resources/goldens` are the desktop's
 * own answers to the same readings.
 *
 * Nothing here talks to a player. A reading comes in, arithmetic happens.
 */

const val STALE_HOLD = 2.0
const val SLEW_MAX = 0.6
const val SLEW_TIME = 0.35
const val RESUME_SETTLE = 1.0

/** A resume this far from where the clock was is a seek landing, not an unpause -- the desktop's SEEK_JUMP. */
const val SEEK_JUMP = 2.0

/** How long after a seek by hand the player's coming back to "Playing" is the seek settling, not an unpause. */
const val SEEK_SETTLE = 3.0

/** After a seek by hand, a reading this far from it ([SEEK_FAR] s), this soon ([SEEK_GRACE] s), is the old place. */
const val SEEK_GRACE = 1.5
const val SEEK_FAR = 1.0
const val RESUME_STEP_FLOOR = 0.06
const val RESUME_MEASURE = 2.0
const val UNPAUSE_DELAY = 0.25
const val PIN_EDGE = 1.0

/** One reading off a player, in the shape every transport returns. */
data class Reading(
    val tid: String?,
    val status: String,
    val pos: Double,
    val at: Double,
    val volume: Double? = null,
    val who: String = "",
    /** The player's own clock resolution; 0 where it is not known. */
    val grain: Double = 0.0,
    val kind: String = "",
    /** "engine" where the position came from the audio engine itself; "local" for
     *  this app's own player, "connect" for a device followed over Mild Connect. */
    val source: String = "",
    val meta: Meta = Meta(),
    /** Another app's session whose sound comes out of THIS phone, where the
     *  output delay is taken off (lyrics.media.OutDelay). */
    val outHere: Boolean = false,
    /** Song seconds a second: the player's speed. */
    val rate: Double = 1.0,
)

data class Meta(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val art: String = "",
    val length: Double = 0.0,
    val url: String = "",
    /** The title and artist as the player gave them, before a video heading was unpacked. */
    val heading: String = "",
    val channel: String = "",
    /** The YouTube video id where the player names one. */
    val video: String = "",
)

/**
 * How large a step has to be, on THIS player, to mean anything.
 *
 * [RESUME_STEP_FLOOR] is the floor for a player that answers continuously.
 * A player that answers in steps needs a bigger one: a browser publishes a
 * position four times a second at best, and Firefox's own MPRIS once a second,
 * so the first reading after an unpause can be a whole update interval further
 * on while nothing has leapt.
 */
internal fun stepFloor(got: Reading): Double =
    maxOf(RESUME_STEP_FLOOR, kotlin.math.abs(got.grain))

/** [want], held inside ±|cap|. The ceiling is a SIZE; the correction has its own sign. */
internal fun within(want: Double, cap: Double): Double {
    val c = kotlin.math.abs(cap)
    return maxOf(-c, minOf(c, want))
}

/** How large a MEASURED resume correction is allowed to be. */
internal fun measuredCap(setting: Double): Double =
    if (setting > 0) setting else UNPAUSE_DELAY

/**
 * How far to move the words on top of whatever was measured.
 *
 * Only the negative half of `unpauseDelay`, and only because that half cannot
 * be measured at all. A player whose clock LEAPS on resume gives itself away;
 * one whose AUDIO leads its own reported clock does not, so it has to be told.
 */
internal fun statedPush(setting: Double): Double =
    if (setting < 0) setting else 0.0

/** What the clock can ask of a player. Optional: arithmetic needs none of it. */
interface Transport {
    fun seek(seconds: Double)
    fun drop() {}
}

class Clock(
    private val transport: Transport? = null,
    /**
     * This program's clock for how much time has passed.
     *
     * A high-resolution monotonic reading, and injectable so a test can drive
     * it. `System.nanoTime` is the one to use on Android; `uptimeMillis` is
     * coarse, and a coarse clock is visible on screen -- in the fill sweeping
     * through a word, and in how far a spring travels between frames.
     */
    private val now: () -> Double = { System.nanoTime() / 1e9 },
) {
    private val lock = Any()

    var tid: String? = null; private set
    var status: String = "Paused"; private set
    var meta: Meta = Meta(); private set
    var volume: Double? = null; private set

    var unpauseDelay: Double = UNPAUSE_DELAY
    var unpauseFixed: Boolean = false

    private var pos_ = 0.0
    private var raw_ = 0.0
    private var at_ = now()
    private var posTid: String? = null
    private var slew = 0.0
    private var slewAt = 0.0
    private var pinned: String? = null
    private var resumedAt_ = 0.0
    private var bias = 0.0
    private var resumePos = 0.0
    private var resumeLead = 0.0
    private var biasTid: String? = null
    /** The resume step is still being read (until a seek). */
    private var measuring = false
    /** Song seconds a second, as the player last said ([Reading.rate]). */
    private var rate = 1.0
    private var soughtAt = -1e9
    /** The last seek by hand, until a reading agrees with it: (where, when, which song). */
    private var sought: Triple<Double, Double, String?>? = null

    var lastError: String? = null; private set

    /** When playback last resumed, by this clock's reckoning. */
    val resumedAt: Double get() = resumedAt_

    /**
     * How far the words are being moved for the last unpause.
     *
     * POSITIVE HOLDS THE WORDS BACK, which is the common case -- the player
     * leaps forward on resume and the sound has not caught up. Negative pushes
     * them on, for the other one: the audio was already running by the time the
     * player admitted to playing.
     */
    val resumeHold: Double get() = bias

    fun wantsVolume(): Boolean = now() - volSetAt > 1.0
    private var volSetAt = 0.0

    /** Take a reading. Arithmetic only -- no player is spoken to here. */
    fun apply(got: Reading, wantVol: Boolean = true, pinPause: Boolean = true) {
        synchronized(lock) {
            try {
                step(got, wantVol, pinPause)
            } catch (e: Throwable) {
                transport?.drop()
                status = "Error"
                lastError = e.message ?: e::class.simpleName
            }
        }
    }

    private fun step(got: Reading, wantVol: Boolean, pinPause: Boolean) {
        val wasPlaying = status == "Playing"
        val held = raw_
        val wasRate = rate
        val tid = got.tid
        val status0 = got.status
        val pos = got.pos
        val at = got.at
        val engine = got.source == "engine"
        if (wantVol) volume = got.volume
        // A reading taken before the player had moved (a poll in flight, or a player slow to
        // say so) pulled the words back off the tapped line until the next one. Desktop 1.2.4.1.
        sought?.let { (to, wh, sTid) ->
            val want = if (status0 == "Playing") to + maxOf(0.0, at - wh) * got.rate else to
            if (tid != sTid || at - wh > SEEK_GRACE) sought = null
            else if (at < wh || kotlin.math.abs(pos - want) > SEEK_FAR) {
                this.tid = tid; this.status = status0; this.meta = got.meta
                return
            } else sought = null
        }
        this.tid = tid
        this.status = status0
        this.meta = got.meta

        // Python tests `self._at` for truthiness, so a stamp of exactly 0.0
        // disables these branches. That is not a quirk to tidy away: a clock
        // built and handed a reading stamped zero really has nothing to
        // measure against, and the cold-start trace goes through here.
        val haveAt = at_ != 0.0

        var resumed = status0 == "Playing" && !wasPlaying && tid == posTid
        // Not an unpause: the player buffering after a seek and coming back,
        // or landing far from where the clock was. Measured as an unpause,
        // the wait for the buffer read as a leap -- and moved the words by
        // however long that wait happened to be, a different amount each tap.
        val seeked = resumed && (kotlin.math.abs(pos - held) > SEEK_JUMP || at - soughtAt < SEEK_SETTLE)
        if (seeked) resumed = false
        val jumped = !resumed && status0 == "Playing" && wasPlaying &&
            tid == posTid && haveAt &&
            at - resumedAt_ > RESUME_SETTLE &&
            kotlin.math.abs(pos - (raw_ + (at - at_) * wasRate)) > SLEW_MAX

        if (!resumed && (status0 != "Playing" || tid != biasTid || jumped || seeked)) {
            bias = 0.0
            measuring = false
        } else if (!resumed && haveAt && !unpauseFixed && measuring &&
            at - resumedAt_ <= RESUME_MEASURE
        ) {
            val free = resumePos + (at - resumedAt_)
            val want = resumeLead + (pos - free)
            // Under the floor it is jitter: the hold stands.
            if (kotlin.math.abs(want) > stepFloor(got) && !engine)
                bias = within(want, measuredCap(unpauseDelay)) + statedPush(unpauseDelay)
        }

        if (resumed && unpauseFixed) {
            resumeLead = unpauseDelay
            resumePos = pos
            bias = unpauseDelay
            resumedAt_ = at
        } else if (resumed) {
            resumeLead = (pos - held) - maxOf(0.0, at - at_)
            resumePos = pos
            measuring = true
            val read = if (kotlin.math.abs(resumeLead) > stepFloor(got) && !engine)
                within(resumeLead, measuredCap(unpauseDelay)) else 0.0
            bias = read + statedPush(unpauseDelay)
            resumedAt_ = at
        }

        // Mild Lyrics' own player: its position is the decoder's, exact on
        // resume and after a seek. The resume hold is for players that lag
        // their own clock (Spotify); here it only measured noise, a new
        // offset each pause. A device followed over Mild Connect likewise:
        // its position is that device's own clock, its hold already in it,
        // and measured again here the hold was only where this phone's poll
        // fell -- up to a quarter second ahead for the rest of the song.
        if (got.source == "local" || got.source == "connect") bias = 0.0

        // An unchanged reading is carried rather than believed, but only for
        // so long: past STALE_HOLD the player has stopped answering.
        // Not after a seek's buffering, though: the player sat still there on
        // purpose, and carrying its position on from when it stopped put the
        // words ahead by however long the buffer took.
        val stale = !resumed && !seeked && status0 == "Playing" && tid == posTid &&
            pos == raw_ && at - at_ < STALE_HOLD

        if (!stale) {
            val heldBack = pos - bias
            // Rebased from the position on screen, whatever is left of the last correction
            // included: readings come faster than SLEW_TIME, and measured against the bare clock
            // the rest of each correction was dropped as a step (0.03-0.1 s, desktop 2026-10-26).
            // A pause, another song, a seek or a resume does not inherit one.
            val d = if (tid == posTid && status0 == "Playing" && wasPlaying && haveAt && at - resumedAt_ > RESUME_SETTLE)
                heldBack - carried(at) else 0.0
            slew = if (kotlin.math.abs(d) <= SLEW_MAX) -d else 0.0
            slewAt = at
            pos_ = heldBack
            at_ = at
            posTid = tid
            biasTid = tid
            raw_ = pos
            rate = got.rate
        }

        if (status0 == "Playing" || tid != pinned) pinned = null
        if (pinPause && pinned == null && status0 == "Paused" && !wasPlaying &&
            tid != null && pos == held
        ) {
            pinned = tid
            pin(pos)
        }
    }

    /**
     * Send the player somewhere, and move this clock with it.
     *
     * Ported from `Clock.seek` in `aligner/lyrics_gui.py`. The clock is moved
     * here rather than left to notice on its next reading, because a player is
     * asked a few times a second and a tap that took a quarter of a second to
     * show reads as the tap not having worked.
     *
     * [keepHold] leaves the carried unpause leap alone. A seek asked for BY
     * HAND drops it: tapping a line asks for that line's own timestamp, the
     * anchor is that timestamp exactly, and adjusting a seek target by a
     * correction was what put the song too far in. A resync is not that --
     * nothing stopped, nobody asked to go anywhere, and the sound carries
     * straight on -- so there the hold stays.
     */
    fun seek(seconds: Double, keepHold: Boolean = false) {
        slew = 0.0
        val began = now()
        val io = transport
        if (io != null) {
            val ok = runCatching { io.seek(seconds) }.isSuccess
            if (!ok) { runCatching { io.drop() }; return }
        }
        synchronized(lock) {
            pos_ = maxOf(0.0, seconds)
            raw_ = pos_
            // Stamped at the middle of the call, which is the best guess at
            // when it actually landed.
            at_ = began + (now() - began) / 2
            if (!keepHold) { bias = 0.0; soughtAt = at_ }
            sought = Triple(raw_, began, tid)
        }
    }

    /** Where the song is now, carried forward from the last reading. */
    fun position(): Double = synchronized(lock) { carried(now()) }

    private fun carried(t: Double): Double {
        if (status != "Playing") return pos_
        var p = pos_ + (t - at_) * rate
        if (slew != 0.0) {
            val k = 1.0 - (t - slewAt) / SLEW_TIME
            if (k > 0.0) p += slew * k
        }
        val length = meta.length
        return if (length != 0.0) minOf(p, length) else p
    }

    /** Silently put a paused player where it says it is. */
    private fun pin(pos: Double) {
        val io = transport ?: return
        val length = meta.length
        if (pos < PIN_EDGE || (length != 0.0 && pos > length - PIN_EDGE)) return
        runCatching { io.seek(pos) }
    }
}
