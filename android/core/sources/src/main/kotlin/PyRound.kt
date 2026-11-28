package lyrics.sources

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Python's `round`, which is not Kotlin's.
 *
 * Python rounds a half to the EVEN neighbour; `Math.round` rounds it up. That
 * is a difference of one wherever a value lands exactly on .5, and the values
 * here land there constantly, because a track length in seconds comes from
 * milliseconds: 264.5s is 264 to Python and 265 to `Math.round`, and the two
 * ask the servers different questions.
 *
 * It was not theory. Adding 米津玄師's 感電 (264.5s) to the live tape made the
 * port ask BiniLyrics `duration=265` and Musixmatch `f_subtitle_length=265`
 * where the desktop had asked 264 -- caught by the tape's own "did you ask a
 * URL the desktop did not" check, which is exactly what it is for.
 */
internal fun pyRound(x: Double): Long = Math.rint(x).toLong()

/**
 * The same, to [places] decimals.
 *
 * Through `BigDecimal(double)`, which takes the exact binary value the way
 * Python's own rounding does -- so `round(2.675, 2)` is 2.67 on both sides,
 * for the same reason.
 */
internal fun pyRound(x: Double, places: Int): Double =
    if (!x.isFinite()) x
    else BigDecimal(x).setScale(places, RoundingMode.HALF_EVEN).toDouble()
