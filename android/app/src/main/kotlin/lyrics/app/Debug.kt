package lyrics.app

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import lyrics.viewer.Frames
import lyrics.viewer.Power
import lyrics.viewer.Settings
import java.util.Locale

/**
 * The debug overlay and the copyable report -- the desktop's `debug_hud.py`,
 * at its three levels past off:
 *
 *     minimal    the frame rate, what a frame costs, and how long this song's
 *                lyrics took and whose they are
 *     standard   every source the walk asked, what each said and how long it
 *                took; the player, its state and the offset
 *     full       the frame cap, power saving, the output delay, memory and
 *                threads
 *
 * Its rows are text, refreshed four times a second, so the overlay's own cost
 * stays out of the paint cost it reports (the column's frames are timed in
 * [Frames], inside the draw).
 */
object Debug {
    /** Tones, as the desktop's: good, warn, bad, dim, or plain. */
    data class Run(val text: String, val tone: String = "")

    private const val SLOW_LOAD = 4.0

    /** The whole report for what is on screen now, set by the lyrics screen; Settings copies it. */
    @Volatile var report: (() -> String)? = null
    /** What the visualiser hears, for the full overlay and the report. */
    @Volatile var viz: (() -> String)? = null

    /** The screen's refresh rate right now, Hz; 0 where it cannot be read. */
    @Suppress("DEPRECATION")
    private fun screenHz(context: Context): Float = runCatching {
        val d = if (android.os.Build.VERSION.SDK_INT >= 30) context.display
                else context.getSystemService(android.view.WindowManager::class.java)?.defaultDisplay
        d?.refreshRate ?: 0f
    }.getOrDefault(0f)

    fun rows(level: String, held: Lyrics.Held?, reading: lyrics.clock.Reading?, set: Settings,
             offset: Float, outDelay: Float, lines: Int, context: Context): List<List<Run>> {
        val out = mutableListOf<List<Run>>()
        // The most frames there can be: the cap, or the screen's own rate now where it is lower. Phones
        // drop the screen to 60 Hz and back by themselves; the cap alone said 120 over a 60 Hz screen.
        val hz = screenHz(context)
        val cap = if (hz > 1f) minOf(Power.fps(set), hz) else Power.fps(set)
        val st = Frames.stats()
        out += if (st == null) listOf(Run("fps …", "dim")) else {
            val playing = reading?.status == "Playing"
            listOf(Run("${st.fps.toInt()} fps", if (!playing) "dim" else if (st.fps < 0.9 * cap) "bad" else "good"),
                   Run(" / ${cap.toInt()}", "dim"),
                   Run("  paint ${fmt1(st.paintMs)}ms"),
                   Run("  worst ${st.worstMs.toInt()}ms", if (st.worstMs > 2500.0 / cap.coerceAtLeast(1f)) "warn" else "dim")) +
                (if (!playing) listOf(Run("  idle", "dim")) else emptyList())
        }
        out += loadRow(held)
        if (level == "minimal") return out
        for (a in held?.tried.orEmpty()) {
            val tone = when { a.quality == "syllable" -> "good"; a.quality == "none" && a.why.isNotEmpty() -> "bad"; a.quality == "none" -> "dim"; else -> "" }
            out += listOf(Run("  ${a.source.id}", if (held?.from?.contains(a.source.id, true) == true) "good" else ""),
                          Run("  ${a.quality}", tone)) +
                (if (a.secs >= 0) listOf(Run("  ${ms(a.secs)}", if (a.secs > SLOW_LOAD) "warn" else "dim")) else emptyList()) +
                (if (a.why.isNotEmpty()) listOf(Run("  ${a.why.take(60)}", "dim")) else emptyList())
        }
        out += listOf(Run("${reading?.who?.ifEmpty { "?" } ?: "no player"} · ${reading?.status ?: "?"}" +
                          " · offset ${String.format(Locale.ROOT, "%+.3f", offset)}s · $lines lines"))
        if (level != "full") return out
        out += listOf(Run("cap ${set.fpsCap.toInt()}", "dim"),
                      Run(if (Power.saving) "  saving power (${set.batteryFps.toInt()} fps)" else "  not saving", if (Power.saving) "warn" else "dim"),
                      Run("  out delay ${(outDelay * 1000).toInt()}ms (${lyrics.media.OutDelay.said()})", "dim"))
        out += listOf(Run("visualiser: ${viz?.invoke() ?: "off"}", "dim"))
        val rt = Runtime.getRuntime()
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        out += listOf(Run("heap ${(rt.totalMemory() - rt.freeMemory()) shr 20}/${rt.maxMemory() shr 20} MB", "dim"),
                      Run("  free ${mi.availMem shr 20} MB${if (mi.lowMemory) " low" else ""}", if (mi.lowMemory) "warn" else "dim"),
                      Run("  ${Thread.activeCount()} threads", "dim"))
        return out
    }

    private fun loadRow(held: Lyrics.Held?): List<Run> {
        if (held == null) return listOf(Run("lyrics: not loaded", "dim"))
        val came = when (held.came) { "file" -> "this phone"; "kept" -> "kept"; "walk" -> "asked"; else -> held.came }
        val time = if (held.took >= 0) "lyrics ${ms(held.took)}" else "lyrics"
        val tone = if (held.took > SLOW_LOAD) "warn" else ""
        return if (held.body == null) listOf(Run(time, tone), Run("  none found", "bad"))
        else listOf(Run(time, tone), Run("  ${held.from}"), Run("  ${held.quality}", if (held.quality == "syllable") "good" else ""),
                    Run("  $came", "dim"))
    }

    private fun ms(s: Double) = if (s < 1) "${(s * 1000).toInt()}ms" else String.format(Locale.ROOT, "%.1fs", s)
    private fun fmt1(v: Double) = String.format(Locale.ROOT, "%.1f", v)

    /** The app's own log, newest last: what logcat holds for this process. */
    fun ownLog(lines: Int = 150): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-t", lines.toString(), "--pid=${android.os.Process.myPid()}")
            .redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText().also { p.waitFor() }
    }.getOrDefault("(could not read the log)")
}

/** The overlay box, top left of the lyrics. */
@Composable
fun DebugHud(level: String, held: Lyrics.Held?, reading: lyrics.clock.Reading?, set: Settings,
             offset: Float, outDelay: Float, lines: Int, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val rows by produceState(emptyList<List<Debug.Run>>(), level, held, reading?.tid, reading?.status, offset, lines) {
        while (true) {
            value = Debug.rows(level, held, reading, set, offset, outDelay, lines, ctx)
            delay(250)
        }
    }
    Column(modifier.padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xB0000000))
        .padding(horizontal = 8.dp, vertical = 5.dp).widthIn(max = 420.dp)) {
        for (row in rows) Text(buildAnnotatedString {
            for (r in row) withStyle(SpanStyle(color = when (r.tone) {
                "good" -> Color(0xFF8BE28B); "warn" -> Color(0xFFFFD180); "bad" -> Color(0xFFFF8A80)
                "dim" -> Color(0x99FFFFFF); else -> Color.White
            })) { append(r.text) }
        }, fontSize = 10.sp, lineHeight = 13.sp, fontFamily = FontFamily.Monospace)
    }
}
