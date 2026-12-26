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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A way back from anything removed: a bar that says what went, with Undo,
 * for [SECONDS] -- a line under it runs down the time left. One at a time; a
 * second removal takes the bar over (the first can no longer be undone).
 */
object Undo {
    const val SECONDS = 6
    class Offer(val text: String, val back: () -> Unit, val id: Long = System.nanoTime())
    var now by mutableStateOf<Offer?>(null)
        private set

    fun offer(text: String, back: () -> Unit) { now = Offer(text, back) }
    fun dismiss(o: Offer) { if (now === o) now = null }
}

@Composable
fun UndoHost(bottom: Dp, modifier: Modifier = Modifier) {
    val o = Undo.now
    // The last offer stays in hand while the bar slides away.
    var last by remember { mutableStateOf<Undo.Offer?>(null) }
    if (o != null) last = o
    // Run down by the frame, not by a timer: read only where the bar is
    // drawn, so the countdown moves smoothly and nothing else recomposes.
    val left = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(o?.id) {
        if (o == null) return@LaunchedEffect
        left.snapTo(1f)
        left.animateTo(0f, androidx.compose.animation.core.tween(Undo.SECONDS * 1000,
                                                                 easing = androidx.compose.animation.core.LinearEasing))
        Undo.dismiss(o)
    }
    AnimatedVisibility(o != null, modifier.padding(bottom = bottom),
                       enter = slideInVertically { it / 2 } + fadeIn(), exit = slideOutVertically { it / 2 } + fadeOut()) {
        val shown = last ?: return@AnimatedVisibility
        // On a TV the remote goes to Undo: it is there for seconds, and nothing leads to it.
        val tv = isTv()
        val undo = remember { FocusRequester() }
        LaunchedEffect(shown.id, tv) { if (tv) { withFrameNanos { }; runCatching { undo.requestFocus() } } }
        Box(Modifier.padding(horizontal = 14.dp).fillMaxWidth().shadow(10.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp)).background(Mild.card).border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp))) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(shown.text, color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                     overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("Undo", color = Mild.PINK, fontSize = 15.sp, fontWeight = FontWeight.Black,
                     modifier = Modifier.focusRequester(undo).clip(RoundedCornerShape(8.dp))
                         .clickable { shown.back(); Undo.dismiss(shown) }.padding(horizontal = 12.dp, vertical = 8.dp))
            }
            val bar = Mild.PINK.copy(alpha = 0.8f)
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).drawBehind {
                drawRect(bar, size = size.copy(width = size.width * left.value.coerceIn(0f, 1f)))
            })
        }
    }
}
