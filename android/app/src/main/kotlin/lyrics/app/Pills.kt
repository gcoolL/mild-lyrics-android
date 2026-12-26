package lyrics.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * The desktop's status pills (`status_pills`): a short notice over the
 * lyrics -- "Crossfade 6.4 s", "Looping this line", "Sleeping in
 * 30 min", "Recognised: …" -- for a couple of seconds, one at a time.
 */
object Pills {
    /** [next]: Up next. It stays longest, so it leaves the buttons at both ends of the top row free, and a tap puts it away. */
    class Said(val text: String, val secs: Double, val next: Boolean = false, val id: Long = System.nanoTime())
    var now by mutableStateOf<Said?>(null)
        private set

    /** Off with Status notifications off; the caller need not ask. */
    var on = true

    fun say(text: String, secs: Double = 2.4) { if (on) now = Said(text, secs) }

    /** Up next, which has a switch of its own; [drop] takes it down early. */
    fun next(text: String, secs: Double) = Said(text, secs, next = true).also { now = it }
    fun drop(said: Said) { if (now === said) now = null }
}

@Composable
fun PillHost(modifier: Modifier = Modifier) {
    val said = Pills.now
    var shown by remember { mutableStateOf<Pills.Said?>(null) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(said?.id) {
        if (said == null) { visible = false; return@LaunchedEffect }
        shown = said; visible = true
        delay((said.secs * 1000).toLong())
        visible = false
        // Done with: left standing, it was shown again by the next screen built (after the sources question, or a restart of this one).
        Pills.drop(said)
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn() + slideInVertically { -it / 2 },
                       exit = fadeOut() + slideOutVertically { -it / 2 }) {
        val s = shown ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(18.dp)
        // Solid: it lies over Now Playing's buttons, which showed through the words.
        Box(Modifier.padding(start = if (s.next) 52.dp else 16.dp, end = if (s.next) 52.dp else 16.dp, top = 8.dp)
            .heightIn(min = 36.dp).clip(shape).background(Color(0xFF18181D))
            .then(if (s.next) Modifier.clickable(onClickLabel = "Close") { Pills.drop(s) } else Modifier)
            .border(1.dp, Color(0x26FFFFFF), shape).padding(horizontal = 16.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text(s.text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                 overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/**
 * Line loop and A-B repeat -- the desktop's `line_loop.py`. A span of the
 * song (lyric time) played over and over: seek back to its start when the
 * clock passes its end, at most once per [SETTLE] seconds so a player's late
 * seek is not seeked again; a jump of more than [OUTSIDE] seconds out of the
 * span is the reader going elsewhere, and ends it.
 */
class LineLoop {
    companion object {
        /** Before the line's first word. */
        const val BEFORE = 0.3
        /** After its last. */
        const val AFTER = 0.15
        const val SETTLE = 0.7
        const val OUTSIDE = 2.0
    }

    var span by mutableStateOf<Pair<Double, Double>?>(null)
        private set
    /** A-B: the A mark, waiting for B. */
    var markA by mutableStateOf<Double?>(null)
        private set
    private var seekedAt = 0L

    /** The span for a line from [start] to [end], kept short of the next line's first word at [next]. */
    fun loopLine(start: Double, end: Double, next: Double?) {
        val b = (end + AFTER).let { if (next != null && next > end) minOf(it, next) else it }
        span = (start - BEFORE).coerceAtLeast(0.0) to b
        markA = null
    }

    /** A first, then B; a third press ends the loop. */
    fun markAB(pos: Double): String {
        val a = markA
        return when {
            span != null -> { stop(); "Loop off" }
            a == null -> { markA = pos; "A set, tap again at B" }
            pos > a + 0.3 -> { span = a to pos; markA = null; "Looping A–B" }
            else -> { markA = null; "Loop off" }
        }
    }

    fun stop() { span = null; markA = null }

    /** Fed the clock (lyric time); returns where to seek, or null. */
    fun step(pos: Double): Double? {
        val (a, b) = span ?: return null
        if (pos < a - OUTSIDE || pos > b + OUTSIDE) { stop(); Pills.say("Loop off"); return null }
        if (pos < b) return null
        val now = System.nanoTime()
        if ((now - seekedAt) / 1e9 < SETTLE) return null
        seekedAt = now
        return a
    }
}
