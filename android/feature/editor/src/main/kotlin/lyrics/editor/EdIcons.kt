package lyrics.editor

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The editor's few glyphs, drawn as the app's are: Lucide-style strokes on a 24-unit grid. */
object EdIcons {
    private fun glyph(name: String, vararg paths: String, filled: Boolean = false): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for (d in paths) addPath(
                pathData = addPathNodes(d),
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = if (filled) null else SolidColor(Color.Black),
                strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }.build()

    val Back = glyph("back", "M15 5l-7 7 7 7")
    val Undo = glyph("undo", "M9 14L4 9l5-5", "M4 9h10a6 6 0 0 1 0 12h-3")
    val Redo = glyph("redo", "M15 14l5-5-5-5", "M20 9H10a6 6 0 0 0 0 12h3")
    val More = glyph("more", "M3 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0", "M10 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0",
        "M17 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0", filled = true)
    val Play = glyph("play", "M7 4l13 8-13 8z", filled = true)
    val Pause = glyph("pause", "M6 4h4v16H6z", "M14 4h4v16h-4z", filled = true)
    val Replay = glyph("replay", "M4 12a8 8 0 1 0 8-8H7", "M10 1L7 4l3 3")
    val Skip = glyph("skip", "M5 5l8 7-8 7", "M17 5v14")
    val Resume = glyph("resume", "M12 21s-7-6.2-7-11a7 7 0 0 1 14 0c0 4.8-7 11-7 11z", "M9.5 10a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0")
    val Close = glyph("close", "M6 6l12 12", "M18 6L6 18")
    val Up = glyph("up", "M12 19V5", "M5 12l7-7 7 7")
    val Expand = glyph("expand", "M4 9V4h5", "M20 9V4h-5", "M4 15v5h5", "M20 15v5h-5")
    val Down = glyph("down", "M12 5v14", "M19 12l-7 7-7-7")
}
