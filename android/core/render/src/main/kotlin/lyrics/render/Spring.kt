package lyrics.render

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One number on its way to another, and how it is travelling.
 *
 * Ported from `Spring` and `_solve_spring` in `aligner/renderers.py`. A target
 * can be set for LATER -- that is the whole of the stagger in the AMLL column,
 * where every line is given the same new place and a later moment to set off
 * for it.
 */

/**
 * Position at t, for a spring let go at [from] moving at [vel].
 *
 * The two branches are the two ways a spring can be: damped hard enough that
 * it crawls in to the target, and damped less than that, so it arrives early
 * and rings. Both are the standard solution; what matters here is that the
 * VELOCITY is an argument, because a spring re-aimed halfway through has to
 * leave at the speed it was already going or the line visibly stops dead and
 * sets off again.
 */
internal fun solveSpring(from: Double, vel: Double, to: Double, mass: Double,
                         damping: Double, stiffness: Double): (Double) -> Double {
    val delta = to - from
    if (stiffness <= 0 || mass <= 0) return { to }
    if (damping >= 2.0 * sqrt(stiffness * mass)) {
        val w = -sqrt(stiffness / mass)
        val left = -w * delta - vel
        return { t -> if (t < 0) to else to - (delta + t * left) * exp(t * w) }
    }
    val wd = sqrt(4.0 * mass * stiffness - damping * damping)
    val left = (damping * delta - 2.0 * mass * vel) / wd
    val dfm = 0.5 * wd / mass
    val dm = -0.5 * damping / mass
    return { t ->
        if (t < 0) to
        else to - (cos(t * dfm) * delta + sin(t * dfm) * left) * exp(t * dm)
    }
}

class Spring(position: Double = 0.0) {

    /** The window either side used to read speed off the solved curve. */
    private val h = 1e-3

    var value: Double = position
        private set
    var target: Double = position
        private set

    private var t = 0.0
    private var mass = 1.0
    private var damping = 10.0
    private var stiffness = 100.0
    private var f: ((Double) -> Double)? = null
    private var queued: Pair<Double, Double>? = null

    /**
     * How fast it is travelling at t, off the solved curve.
     *
     * The window either side is CLAMPED to the moment the spring was let go,
     * and that is not a rounding detail. [solveSpring] answers the TARGET for
     * any t below zero -- it is a curve from 0 forwards and a flat line before
     * it -- so a centred difference reaching back past zero reads the whole
     * remaining distance as though it had been covered in a millisecond. On a
     * frame shorter than h, which is the first frame after every re-aim if the
     * caller is stepping fast enough, that is a velocity a thousand times too
     * big, handed straight back by the next `target`. Measured, with a target
     * that moves every frame: at a 1ms step the value tracks 50 behind, and at
     * 0.9ms it is -infinity inside 3000 frames.
     *
     * Clamped here rather than by putting a floor under the step: a floor
     * makes the clock run fast, which is a spring that settles sooner than the
     * caller asked for.
     */
    private fun speed(at: Double): Double {
        val fn = f ?: return 0.0
        val tt = max(0.0, at)
        val lo = max(0.0, tt - h)
        val hi = tt + h
        return (fn(hi) - fn(lo)) / (hi - lo)
    }

    private fun accel(at: Double): Double {
        if (f == null) return 0.0
        return (speed(at + h) - speed(at - h)) / (2 * h)
    }

    private fun reaim() {
        val v = speed(t)
        t = 0.0
        f = solveSpring(value, v, target, mass, damping, stiffness)
    }

    /**
     * Near enough to the target, and slow enough, to stop drawing frames.
     *
     * The acceleration is in the test as well as the speed because a spring at
     * the top of its swing has neither position nor velocity left but is about
     * to have both.
     */
    fun arrived(): Boolean {
        if (f == null && queued == null) return true
        return queued == null && abs(target - value) < 0.01 &&
            abs(speed(t)) < 0.01 && abs(accel(t)) < 0.01
    }

    /** Put it there, with no travel. For a document that has been replaced. */
    fun setPosition(v: Double) {
        value = v
        target = v
        t = 0.0
        f = null
        queued = null
    }

    fun setParams(stiff: Double, damp: Double, m: Double = 1.0) {
        if (stiff == stiffness && damp == damping && m == mass) return
        stiffness = stiff
        damping = damp
        mass = m
        if (f != null) reaim()
    }

    fun setTarget(to: Double, delay: Double = 0.0) {
        if (delay > 0) {
            val q = queued
            if (q != null) { if (abs(q.second - to) < 0.001) return }
            else if (abs(target - to) < 0.001) return
            queued = delay to to
            return
        }
        queued = null
        if (abs(target - to) < 0.001) return
        target = to
        reaim()
    }

    fun update(step: Double) {
        if (f == null && queued == null) return
        t += step
        f?.let { value = it(t) }
        queued?.let { (left, where) ->
            val now = left - step
            if (now <= 0) { queued = null; setTarget(where) }
            else queued = now to where
        }
        if (arrived()) setPosition(target)
    }
}

/** The pair a spring is given while the reader is dragging the song about. */
private val SLOW = 90.0 to 15.0
private const val MIN_GAP = 0.100
private const val MAX_GAP = 0.800
private const val MIN_STIFF = 170.0
private const val MAX_STIFF = 220.0
private const val DAMP_MUL = 2.2
private const val GAP_EXP = 0.2

/**
 * How stiff the springs should be, given how fast the lines are arriving.
 *
 * A song that changes line every tenth of a second wants a spring that has
 * finished by the time the next one lands; a slow ballad wants one that takes
 * its time. Seeking gets the slow pair outright -- nothing about the gap
 * between two lines says anything while the reader is dragging the bar.
 */
fun springPolicy(seeking: Boolean, gap: Double?): Pair<Double, Double> {
    if (seeking || gap == null) return SLOW
    val g = min(max(gap, MIN_GAP), MAX_GAP)
    val ratio = (1.0 - (g - MIN_GAP) / (MAX_GAP - MIN_GAP)).pow(GAP_EXP)
    val stiff = MIN_STIFF + ratio * (MAX_STIFF - MIN_STIFF)
    return stiff to sqrt(stiff) * DAMP_MUL
}
