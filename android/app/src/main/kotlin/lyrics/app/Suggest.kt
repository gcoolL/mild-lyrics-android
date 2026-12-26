package lyrics.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A listener's suggested song, asked about in a card over the screen; the rest wait for its answer. */
@Composable
fun SuggestHost(listen: ListenAlong, bottom: Dp, modifier: Modifier = Modifier) {
    val s = listen.asking
    var last by remember { mutableStateOf<ListenAlong.Guest?>(null) }
    if (s != null) last = s
    AnimatedVisibility(s != null && Undo.now == null, modifier.padding(bottom = bottom),
                       enter = slideInVertically { it / 2 } + fadeIn(), exit = slideOutVertically { it / 2 } + fadeOut()) {
        val g = last ?: return@AnimatedVisibility
        Column(Modifier.padding(horizontal = 14.dp).widthIn(max = 460.dp).fillMaxWidth().shadow(10.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
            .background(Mild.card).border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
            Text("A listener suggests a song", color = Mild.t(0.6f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(listOf(g.title, g.artist).filter { it.isNotEmpty() }.joinToString(" · "), color = Mild.t, fontSize = 15.5.sp, fontWeight = FontWeight.Bold,
                 maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Not now") { listen.answered(g, false) }
                SmallButton("Add to queue", primary = true) { listen.answered(g, true) }
            }
        }
    }
}
