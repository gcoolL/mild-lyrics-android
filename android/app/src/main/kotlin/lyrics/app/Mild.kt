package lyrics.app

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.viewer.LocalInkLight

/**
 * The look of the v2 design, which is the desktop's own (home_page.py): INK on
 * a dark ground washed with the cover's colours, PINK for the one highlight,
 * everything else INK at an alpha. The light theme swaps the ink, nothing more.
 *
 * Read through [LocalInkLight], like [lyrics.viewer.Ink], so a theme change
 * redraws without a restart. The lyrics sheet provides `false` and is dark in
 * either theme, as the design has it.
 */
object Mild {
    val INK = Color(234, 234, 234)
    val DARK = Color(20, 20, 25)
    val PINK = Color(246, 179, 174)
    val RED = Color(180, 50, 45)
    val BASE = Color(27, 20, 32)
    val GREEN = Color(126, 211, 154)

    val light: Boolean @Composable @ReadOnlyComposable get() = LocalInkLight.current

    /** The theme's ink: INK on dark, near-black on light. */
    val t: Color @Composable @ReadOnlyComposable get() = if (light) Color(20, 20, 25) else INK
    fun Color.a(alpha: Float) = copy(alpha = alpha)
    @Composable @ReadOnlyComposable fun t(alpha: Float) = t.copy(alpha = alpha)

    /** What sits on a solid ink fill. */
    val on: Color @Composable @ReadOnlyComposable get() = if (light) Color(246, 244, 247) else DARK
    val knob: Color @Composable @ReadOnlyComposable get() = if (light) Color(246, 244, 247) else Color(22, 22, 27)
    val bar: Color @Composable @ReadOnlyComposable get() = if (light) Color(250, 248, 251).copy(alpha = 0.94f) else Color(16, 16, 21).copy(alpha = 0.92f)
    val card: Color @Composable @ReadOnlyComposable get() = if (light) Color.White.copy(alpha = 0.97f) else Color(24, 24, 29).copy(alpha = 0.97f)
    val sheet: Color @Composable @ReadOnlyComposable get() = if (light) Color(252, 251, 253) else Color(22, 22, 27).copy(alpha = 0.99f)
    val groundLight = Color(244, 241, 245)
}

// ---------------------------------------------------------------- the cover's colours

/** A hue for the song, from the cover's palette: what `Home.accent()` reads. */
fun hueOf(palette: List<Color>): Float {
    val c = palette.firstOrNull() ?: return 270f
    return hsl(c)[0]
}

/** The cover's button fill, and its light tint. */
fun accFill(h: Float) = Color.hsl(h, 0.45f, 0.42f)
fun accLight(h: Float) = Color.hsl(h, 0.55f, 0.83f)
/** The stand-in for a cover that has no picture: `Home.placeholder()`. */
fun placeholderOf(h: Float) = Color.hsl(h, 0.27f, 0.27f)

/** A stable hue for something with no cover to read: by its name. */
fun hueFor(name: String): Float = ((name.hashCode().toLong() and 0x7fffffff) % 360).toFloat()

internal fun hsl(c: Color): FloatArray {
    val r = c.red; val g = c.green; val b = c.blue
    val max = maxOf(r, g, b); val min = minOf(r, g, b)
    val l = (max + min) / 2f
    if (max == min) return floatArrayOf(0f, 0f, l)
    val d = max - min
    val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
    var h = when (max) {
        r -> (g - b) / d + (if (g < b) 6f else 0f)
        g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
    }
    h *= 60f
    return floatArrayOf(h, s, l)
}

/** One of the cover's colours, quietened to the wash's own strength. */
private fun spot(c: Color?, hue: Float, dh: Float, s: Float, l: Float): Color {
    if (c == null) return Color.hsl(((hue + dh) % 360 + 360) % 360, s, l)
    val x = hsl(c)
    return Color.hsl(x[0], minOf(x[1], s + 0.05f), l)
}

/**
 * `paint_ground`'s wash: BASE, the cover's colours as three soft spots, and a
 * dark veil over all of it. [veil] is 0.62 behind the tabs, 0.35 behind Now
 * Playing.
 */
fun Modifier.wash(palette: List<Color>, veil: Float = 0.62f): Modifier {
    val h = hueOf(palette)
    val a = spot(palette.getOrNull(0), h, 0f, 0.40f, 0.36f)
    val b = spot(palette.getOrNull(1), h, 30f, 0.35f, 0.30f)
    val c = spot(palette.getOrNull(2), h, -25f, 0.38f, 0.34f)
    val spots = listOf(Triple(a, Offset(0.18f, 0.28f), 0.55f), Triple(b, Offset(0.78f, 0.72f), 0.60f),
                       Triple(c, Offset(0.62f, 0.14f), 0.45f))
    val over = Color(8, 8, 11).copy(alpha = veil)
    return this.background(Mild.BASE).drawBehind {
        val w = size.width; val hgt = size.height
        for ((col, at, r) in spots) drawRect(Brush.radialGradient(listOf(col, col.copy(alpha = 0f)),
            center = Offset(at.x * w, at.y * hgt), radius = r * maxOf(w, hgt) * 0.75f))
        drawRect(over)
    }
}

/** The page behind the tabs: the wash in the dark theme, a plain light ground in the light one. */
@Composable
fun Modifier.ground(palette: List<Color>, washOn: Boolean): Modifier {
    val light = Mild.light
    // Remembered: a new draw block on every recomposition is a full-screen
    // redraw on every frame, and the screen around the tabs recomposes with
    // the song's clock.
    val paint = remember(palette, washOn, light) {
        if (light) Modifier.background(Mild.groundLight)
        else if (washOn) Modifier.wash(palette) else Modifier.background(Mild.BASE)
    }
    return this.then(paint)
}

// ---------------------------------------------------------------- icons (Lucide)

/**
 * The design's icons, which are Lucide's, from the same path data: a stroked
 * 24-unit glyph at width 2, round caps and joins. [filled] paints instead.
 */
private fun lucide(name: String, vararg paths: String, filled: Boolean = false, stroke: Float = 2f): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        for (d in paths) addPath(
            pathData = addPathNodes(d),
            fill = if (filled) SolidColor(Color.Black) else null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = stroke,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

private fun circle(cx: Float, cy: Float, r: Float) =
    "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0"

object Icons {
    val home = lucide("home", "M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8",
        "M3 10a2 2 0 0 1 .709-1.528l7-5.999a2 2 0 0 1 2.582 0l7 5.999A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z")
    val search = lucide("search", circle(11f, 11f, 8f), "m21 21-4.3-4.3")
    val library = lucide("library", "M9 18V5l12-2v13", circle(6f, 18f, 3f), circle(18f, 16f, 3f))
    val settings = lucide("settings", "M10 5H3", "M12 19H3", "M14 3v4", "M16 17v4", "M21 12h-9", "M21 19h-5",
        "M21 5h-7", "M8 10v4", "M8 12H3")
    val chevronRight = lucide("chevron-right", "m9 18 6-6-6-6")
    val chevronLeft = lucide("chevron-left", "m15 18-6-6 6-6")
    val chevronDown = lucide("chevron-down", "m6 9 6 6 6-6")
    val heart = lucide("heart", "M2 9.5a5.5 5.5 0 0 1 9.591-3.676.56.56 0 0 0 .818 0A5.5 5.5 0 0 1 22 9.5c0 2.29-1.5 4-3 5.5l-5.492 5.313a2 2 0 0 1-3 .019L5 15c-1.5-1.5-3-3.2-3-5.5")
    val heartFilled = lucide("heart-filled", "M2 9.5a5.5 5.5 0 0 1 9.591-3.676.56.56 0 0 0 .818 0A5.5 5.5 0 0 1 22 9.5c0 2.29-1.5 4-3 5.5l-5.492 5.313a2 2 0 0 1-3 .019L5 15c-1.5-1.5-3-3.2-3-5.5", filled = true)
    val close = lucide("x", "M18 6 6 18", "m6 6 12 12")
    val closeBold = lucide("x-bold", "M18 6 6 18", "m6 6 12 12", stroke = 2.6f)
    val pause = lucide("pause", "M15 4h2a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z",
        "M7 4h2a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z", filled = true, stroke = 0f)
    val play = lucide("play", "M7 4 20 12 7 20z", filled = true, stroke = 0f)
    val devices = lucide("monitor-smartphone", "M18 8V6a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v7a2 2 0 0 0 2 2h8", "M10 19v-3.96 3.15",
        "M7 19h5", "M18 12h2a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2h-2a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2z")
    val phone = lucide("smartphone", "M7 2h10a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2z", "M12 18h.01")
    val monitor = lucide("monitor", "M4 3h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M8 21h8", "M12 17v4")
    val scan = lucide("scan-line", "M3 7V5a2 2 0 0 1 2-2h2", "M17 3h2a2 2 0 0 1 2 2v2", "M21 17v2a2 2 0 0 1-2 2h-2",
        "M7 21H5a2 2 0 0 1-2-2v-2", "M7 12h10")
    val playSmall = lucide("play-small", "M6 3 20 12 6 21z", filled = true, stroke = 0f)
    val next = lucide("skip-forward", "M5 4 15 12 5 20z", "M19 5v14", filled = true)
    val prev = lucide("skip-back", "M19 20 9 12 19 4z", "M5 19V5", filled = true)
    // Apple Music's transport: filled, softly rounded, no bar on the skips --
    // SF Symbols' backward.fill / play.fill / pause.fill / forward.fill.
    // Centred by weight, not by bounds: the triangles' ink sits at their flat backs, so drawn
    // bound-centred they read as off-centre inside a round press highlight. A unit toward the tips.
    val forward = lucide("forward", "M3.5 6.2 12.2 12 3.5 17.8z", "M13.3 6.2 22 12 13.3 17.8z", filled = true, stroke = 1.6f)
    val backward = lucide("backward", "M20.5 6.2 11.8 12 20.5 17.8z", "M10.7 6.2 2 12 10.7 17.8z", filled = true, stroke = 1.6f)
    val playFill = lucide("play-fill", "M7 4.8 19.6 12 7 19.2z", filled = true, stroke = 2.2f)
    val pauseFill = lucide("pause-fill", "M6.8 4.6h2.6v14.8H6.8z", "M14.6 4.6h2.6v14.8h-2.6z", filled = true, stroke = 1.6f)
    val grip = lucide("grip", circle(9f, 6f, 1f), circle(9f, 12f, 1f), circle(9f, 18f, 1f),
        circle(15f, 6f, 1f), circle(15f, 12f, 1f), circle(15f, 18f, 1f))
    val clock = lucide("clock", circle(12f, 12f, 10f), "M12 6v6l4 2")
    val micPlain = lucide("mic", "M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z", "M19 10v2a7 7 0 0 1-14 0v-2", "M12 19v3")
    val minus = lucide("minus", "M5 12h14", stroke = 2.4f)
    val plus = lucide("plus", "M5 12h14", "M12 5v14", stroke = 2.4f)
    val shuffle = lucide("shuffle", "m18 14 4 4-4 4", "m18 2 4 4-4 4",
        "M2 18h1.973a4 4 0 0 0 3.3-1.7l5.454-7.6a4 4 0 0 1 3.3-1.7H22", "M2 6h1.972a4 4 0 0 1 3.28 1.7l.288.4",
        "M22 18h-6.041a4 4 0 0 1-3.3-1.8l-.359-.45")
    val repeat = lucide("repeat", "m17 2 4 4-4 4", "M3 11v-1a4 4 0 0 1 4-4h14", "m7 22-4-4 4-4", "M21 13v1a4 4 0 0 1-4 4H3")
    val repeat1 = lucide("repeat-1", "m17 2 4 4-4 4", "M3 11v-1a4 4 0 0 1 4-4h14", "m7 22-4-4 4-4",
        "M21 13v1a4 4 0 0 1-4 4H3", "M11 10h1v4")
    val expand = lucide("maximize", "M15 3h6v6", "m21 3-7 7", "m3 21 7-7", "M9 21H3v-6")
    val mini = lucide("picture-in-picture-2", "M21 9V6a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v10c0 1.1.9 2 2 2h4",
                      "M14 13h6a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-6a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2z")
    val mic = lucide("mic-vocal", "m11 7.601-5.994 8.19a1 1 0 0 0 .1 1.298l.817.818a1 1 0 0 0 1.314.087L15.09 12",
        "M16.5 21.174C15.5 20.5 14.372 20 13 20c-2.058 0-3.928 2.356-6 2-2.072-.356-2.775-3.369-1.5-4.5", circle(16f, 7f, 5f))
    val micSmall = lucide("mic-small", "m11 7.601-5.994 8.19a1 1 0 0 0 .1 1.298l.817.818a1 1 0 0 0 1.314.087L15.09 12",
        circle(16f, 7f, 5f), stroke = 2.4f)
    /** Apple Music's lyrics glyph: a speech bubble with a quote in it. */
    val lyricsBubble = lucide("message-square-quote", "M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z",
                              "M8 12a2 2 0 0 0 2-2V8H8", "M14 12a2 2 0 0 0 2-2V8h-2")
    val queue = lucide("list-music", "M21 15V6", "M18.5 18a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5Z", "M12 12H3",
        "M16 6H3", "M12 18H3")
    val more = lucide("more", circle(5f, 12f, 1f), circle(12f, 12f, 1f), circle(19f, 12f, 1f))
    val user = lucide("user", "M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2", circle(12f, 7f, 4f))
    val disc = lucide("disc", circle(12f, 12f, 10f), circle(12f, 12f, 2f))
    val music = lucide("music", "M9 18V5l12-2v13", circle(6f, 18f, 3f), circle(18f, 16f, 3f))
    /** Play next: a list with an arrow at its head. */
    val playNext = lucide("list-start", "M16 12H3", "M16 18H3", "M10 6H3", "M21 18V8a2 2 0 0 0-2-2h-5", "m16 8-2-2 2-2")
    /** Add to queue: a list with a plus at its end. */
    val addQueue = lucide("list-plus", "M11 12H3", "M16 6H3", "M16 18H3", "M18 9v6", "M21 12h-6")
    val share = lucide("share-2", circle(18f, 5f, 3f), circle(6f, 12f, 3f), circle(18f, 19f, 3f),
        "m8.59 13.51 6.83 3.98", "m15.41 6.51-6.82 3.98")
    val copy = lucide("copy", "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z",
        "M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2")
    val pencil = lucide("pencil", "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z",
        "m15 5 4 4")
    val refresh = lucide("refresh-cw", "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8", "M21 3v5h-5",
        "M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16", "M8 16H3v5")
    val download = lucide("download", "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4", "m7 10 5 5 5-5", "M12 15V3")
    val upload = lucide("file-up", "M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z",
        "M14 2v4a2 2 0 0 0 2 2h4", "M12 12v6", "m15 15-3-3-3 3")
    val languages = lucide("languages", "m5 8 6 6", "m4 14 6-6 2-3", "M2 5h12", "M7 2h1",
        "m22 22-5-10-5 10", "M14 18h6")
    val palette = lucide("palette", circle(13.5f, 6.5f, .5f), circle(17.5f, 10.5f, .5f), circle(8.5f, 7.5f, .5f),
        circle(6.5f, 12.5f, .5f),
        "M12 2C6.5 2 2 6.5 2 12s4.5 10 10 10c.926 0 1.648-.746 1.648-1.688 0-.437-.18-.835-.437-1.125-.29-.289-.438-.652-.438-1.125a1.64 1.64 0 0 1 1.668-1.668h1.996c3.051 0 5.555-2.503 5.555-5.554C21.965 6.012 17.461 2 12 2z")
    val sliders = lucide("sliders", "M21 4h-7", "M10 4H3", "M21 12h-9", "M8 12H3", "M21 20h-5", "M12 20H3",
        "M14 2v4", "M8 10v4", "M16 18v4")
    val hand = lucide("hand", "M18 11V6a2 2 0 0 0-2-2a2 2 0 0 0-2 2", "M14 10V4a2 2 0 0 0-2-2a2 2 0 0 0-2 2v2",
        "M10 10.5V6a2 2 0 0 0-2-2a2 2 0 0 0-2 2v8",
        "M18 8a2 2 0 1 1 4 0v6a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82L7 15")
    val speaker = lucide("speaker", "M6 2h12a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2z",
        circle(12f, 14f, 4f), "M12 6h.01")
    val bug = lucide("clipboard", "M9 2h6a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1z",
        "M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2", "M12 11h4", "M12 16h4", "M8 11h.01", "M8 16h.01")
    val info = lucide("info", circle(12f, 12f, 10f), "M12 16v-4", "M12 8h.01")
    val thumbUp = lucide("thumbs-up", "M7 10v12",
        "M15 5.88 14 10h5.83a2 2 0 0 1 1.92 2.56l-2.33 8A2 2 0 0 1 17.5 22H4a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2h2.76a2 2 0 0 0 1.79-1.11L12 2a3.13 3.13 0 0 1 3 3.88Z")
    val ban = lucide("ban", circle(12f, 12f, 10f), "m4.9 4.9 14.2 14.2")
    val flag = lucide("flag", "M4 15s1-1 4-1 5 2 8 2 4-1 4-1V3s-1 1-4 1-5-2-8-2-4 1-4 1z", "M4 22v-7")
    val cloudOff = lucide("cloudOff", "m2 2 20 20", "M5.78 5.78A7 7 0 0 0 9 19h8.5a4.5 4.5 0 0 0 1.31-.19",
                          "M21.53 16.5A4.5 4.5 0 0 0 17.5 10h-1.79A7.01 7.01 0 0 0 10 5.07")
    val check = lucide("check", "M20 6 9 17l-5-5")
}

@Composable
fun Glyph(icon: ImageVector, size: Dp, tint: Color, modifier: Modifier = Modifier) =
    Icon(icon, contentDescription = null, tint = tint, modifier = modifier.size(size))

// ---------------------------------------------------------------- pieces

/** The page's big title: 26 / 900. */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) =
    // On its side the rail beside the page already says which it is, and the row is worth a song.
    if (sideways()) Spacer(modifier.height(10.dp))
    else Text(text, color = Mild.t, fontSize = 26.sp, fontWeight = FontWeight.Black, lineHeight = 34.sp,
         modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp))

/** A shelf's title: 22 / 900. */
@Composable
fun ShelfTitle(text: String, modifier: Modifier = Modifier, color: Color = Mild.t) =
    Text(text, color = color, fontSize = 22.sp, fontWeight = FontWeight.Black, lineHeight = 30.sp, modifier = modifier)

/** The small caps over a group of settings. */
@Composable
fun SectionLabel(text: String) =
    Text(text.uppercase(), color = Mild.t(0.55f), fontSize = 13.sp, fontWeight = FontWeight.Bold,
         letterSpacing = 0.52.sp, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 22.dp, bottom = 8.dp))

/** The rounded panel the design groups rows in. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mild.t(0.04f))
        .border(1.dp, Mild.t(0.10f), RoundedCornerShape(12.dp)), content = content)

@Composable
fun PanelRule() = Box(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(1.dp).background(Mild.t(0.08f)))

/** `Home.switch()`: an ink track and a dark knob when on; a faint track and a pale knob when off. */
@Composable
fun MildSwitch(on: Boolean, label: String, dark: Boolean = false, onChange: (Boolean) -> Unit) {
    val ink = if (dark) Mild.INK else Mild.t
    val x by animateDpAsState(if (on) 20.dp else 2.dp, label = "knob")
    Box(Modifier.size(42.dp, 24.dp).clip(RoundedCornerShape(12.dp))
        .background(if (on) ink else ink.copy(alpha = 0.18f))
        .clickable { onChange(!on) }
        .semantics { role = Role.Switch; contentDescription = label; stateDescription = if (on) "On" else "Off" }) {
        Box(Modifier.offset(x = x, y = 2.dp).size(20.dp).clip(CircleShape)
            .background(if (on) (if (dark) Color(22, 22, 27) else Mild.knob) else ink.copy(alpha = 0.75f)))
    }
}

/** The segmented control: an ink pill under the chosen option. */
@Composable
fun <T> Seg(options: List<Pair<T, String>>, chosen: T, modifier: Modifier = Modifier, fill: Boolean = false,
            minWidth: Dp = 0.dp, padX: Dp = 12.dp, fontSize: TextUnit = 14.sp, onPick: (T) -> Unit) {
    Row(modifier.clip(RoundedCornerShape(10.dp)).background(Mild.t(0.08f)).padding(4.dp)) {
        for ((v, label) in options) {
            val on = v == chosen
            Box(Modifier.then(if (fill) Modifier.weight(label.length + 4f) else Modifier)
                .heightIn(min = 28.dp).widthIn(min = minWidth).clip(RoundedCornerShape(7.dp))
                .background(if (on) Mild.t else Color.Transparent)
                .clickable { onPick(v) }.padding(horizontal = padX)
                .semantics { role = Role.Tab; stateDescription = if (on) "Selected" else "" },
                contentAlignment = Alignment.Center) {
                // Two lines rather than clipped, when a large font or a narrow
                // screen leaves the option less room than its name.
                Text(label, color = if (on) Mild.on else Mild.t(0.75f), fontSize = fontSize,
                     fontWeight = FontWeight.SemiBold, maxLines = 2,
                     textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                     modifier = Modifier.padding(vertical = 3.dp))
            }
        }
    }
}

/** The small tag: "Word-by-word", "Line", "Amll". */
@Composable
fun Badge(text: String, dark: Boolean = false, modifier: Modifier = Modifier) {
    val ink = if (dark) Mild.INK else Mild.t
    Box(modifier.heightIn(min = 22.dp).clip(RoundedCornerShape(6.dp)).background(ink.copy(alpha = 0.10f))
        .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, color = ink.copy(alpha = 0.75f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** A 34-high button: solid ink when [primary], a faint fill otherwise. */
@Composable
fun SmallButton(text: String, primary: Boolean = false, enabled: Boolean = true, icon: ImageVector? = null,
                modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ink = (if (primary) Mild.on else Mild.t).copy(alpha = if (enabled) 1f else 0.45f)
    Row(modifier.heightIn(min = 34.dp).clip(RoundedCornerShape(9.dp))
        .background(if (primary) Mild.t else Mild.t(0.10f))
        .clickable(enabled = enabled, onClick = onClick).padding(start = if (icon != null) 12.dp else 14.dp, end = 14.dp)
        .semantics { role = Role.Button },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) Glyph(icon, 16.dp, ink, Modifier.padding(end = 7.dp))
        Text(text, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** A 40-high text button, for the onboarding's foot and the empty states. */
@Composable
fun BigButton(text: String, primary: Boolean = false, ink: Color = Mild.t, onInk: Color = Mild.on,
              modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
        .background(if (primary) ink else Color.Transparent)
        .clickable(onClick = onClick).padding(horizontal = if (primary) 16.dp else 14.dp)
        .semantics { role = Role.Button }, contentAlignment = Alignment.Center) {
        Text(text, color = if (primary) onInk else ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** A round icon button, 40 by default. */
@Composable
fun RoundIcon(icon: ImageVector, label: String, size: Dp = 40.dp, glyph: Dp = 20.dp, tint: Color = Mild.t,
              bg: Color = Color.Transparent, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(size).clip(CircleShape).background(bg)
        .clickable(null, if (isTv()) TvRingRound else androidx.compose.foundation.LocalIndication.current, enabled = enabled, onClick = onClick)
        .semantics { role = Role.Button; contentDescription = label },
        contentAlignment = Alignment.Center) {
        Glyph(icon, glyph, tint.copy(alpha = tint.alpha * if (enabled) 1f else 0.35f))
    }
}

/** Title over a quieter second line, both one line long. */
@Composable
fun TwoLines(title: String, sub: String, modifier: Modifier = Modifier, titleColor: Color = Mild.t,
             subColor: Color = Mild.t(0.55f), titleSize: TextUnit = 15.5.sp, subSize: TextUnit = 13.5.sp) {
    Column(modifier) {
        Text(title, color = titleColor, fontSize = titleSize, fontWeight = FontWeight.Bold, maxLines = 1,
             overflow = TextOverflow.Ellipsis)
        if (sub.isNotEmpty()) Text(sub, color = subColor, fontSize = subSize, fontWeight = FontWeight.Medium,
             maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A cover, or the design's stand-in for one: a quiet tile in the song's hue
 * with the album's name set large in its corner. [named] puts the name on
 * the real picture too, as the design's big tiles have it -- off by default,
 * because over real artwork it is noise.
 */
@Composable
fun Art(trackUri: String?, artUri: String?, px: Int, album: String, modifier: Modifier,
        radius: Dp = 8.dp, named: Boolean = false, initial: String = "", round: Boolean = false) {
    val shape = if (round) CircleShape else RoundedCornerShape(radius)
    val h = remember(album, initial) { hueFor(album.ifBlank { initial }) }
    // A plain box, not one that measures itself first: that was a second
    // composition per cover, for every row a list scrolled into view. Big
    // enough for the album's name is what was asked for: 300 px and up is a
    // tile or a page's head, never a row.
    val big = px >= 300
    Box(modifier.clip(shape).background(placeholderOf(h))) {
        if (initial.isNotEmpty())
            Text(initial.take(1).uppercase(), color = Mild.INK, fontSize = 18.sp, fontWeight = FontWeight.Black,
                 modifier = Modifier.align(Alignment.Center))
        else if (big && album.isNotBlank())
            Text(album, color = Mild.INK, fontWeight = FontWeight.Black, fontSize = 17.sp, lineHeight = 18.sp,
                 maxLines = 3, overflow = TextOverflow.Ellipsis,
                 modifier = Modifier.align(Alignment.BottomStart).padding(12.dp))
        if (trackUri != null && artUri != null) {
            CoverImage(trackUri, artUri, px, Modifier.matchParentSize())
            if (named && big && album.isNotBlank()) Box(Modifier.matchParentSize().background(
                Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.45f))))
        }
    }
}

/** Only the picture, nothing while it loads or when there is none. */
@Composable
fun CoverImage(trackUri: String, artUri: String, px: Int, modifier: Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val key = "$artUri@$px"
    var img by remember(key) { androidx.compose.runtime.mutableStateOf(Thumbs.peek(key)?.asImage()) }
    androidx.compose.runtime.LaunchedEffect(key) {
        if (img == null) img = kotlinx.coroutines.withContext(Thumbs.lane) {
            Thumbs.load(context, trackUri, artUri, px)?.asImage()
        }
    }
    img?.let { androidx.compose.foundation.Image(it, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = modifier) }
}

private fun android.graphics.Bitmap.asImage() = this.asImageBitmap()

/** A bitmap already in hand (the followed player's cover), over the same stand-in. */
@Composable
fun BitmapArt(bitmap: android.graphics.Bitmap?, album: String, modifier: Modifier, radius: Dp = 8.dp, hue: Float? = null) {
    val h = hue ?: hueFor(album)
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.clip(RoundedCornerShape(radius)).background(placeholderOf(h))) {
        val w = maxWidth
        if (bitmap == null && w >= 90.dp && album.isNotBlank())
            Text(album, color = Mild.INK, fontWeight = FontWeight.Black, fontSize = (w.value * 0.13f).sp,
                 lineHeight = (w.value * 0.137f).sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                 modifier = Modifier.align(Alignment.BottomStart).padding(w * 0.07f))
        val img = remember(bitmap) { bitmap?.asImage() }
        if (img != null) androidx.compose.foundation.Image(img, null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}

/** A thin progress line, as under the mini player. */
@Composable
fun Hairline(fraction: Float, modifier: Modifier, track: Color, fill: Color, height: Dp = 3.dp) {
    Canvas(modifier.fillMaxWidth().height(height)) {
        drawRect(track)
        drawRect(fill, size = size.copy(width = size.width * fraction.coerceIn(0f, 1f)))
    }
}

/**
 * A slim slider: the scrub bar's track with a round knob, instead of Material's thick one. [rest]: where
 * it does nothing, when that is not its left end; the track is filled from there.
 */
@Composable
fun MildSlider(value: Float, range: ClosedFloatingPointRange<Float>, label: String, onChange: (Float) -> Unit, onDone: () -> Unit,
               rest: Float = range.start) {
    var widthPx by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    val span = (range.endInclusive - range.start).takeIf { it > 0f } ?: 1f
    val frac = ((value - range.start) / span).coerceIn(0f, 1f)
    fun at(x: Float) = range.start + (x / widthPx).coerceIn(0f, 1f) * span
    val ink = Mild.t
    Box(Modifier.fillMaxWidth().height(36.dp)
        .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
        .pointerInput(range) { detectTapGestures { onChange(at(it.x)); onDone() } }
        .pointerInput(range) {
            detectHorizontalDragGestures(onDragEnd = onDone, onDragCancel = onDone) { ch, _ -> ch.consume(); onChange(at(ch.position.x)) }
        }
        // A twentieth of the way a press on a remote.
        .tvKeys { ev ->
            val by = when (ev.key) {
                androidx.compose.ui.input.key.Key.DirectionLeft -> -span / 20
                androidx.compose.ui.input.key.Key.DirectionRight -> span / 20
                else -> return@tvKeys false
            }
            onChange((value + by).coerceIn(range.start, range.endInclusive)); onDone()
            true
        }
        .semantics { contentDescription = label; stateDescription = "%.2f".format(value) }) {
        Canvas(Modifier.matchParentSize()) {
            val y = size.height / 2; val r = 10.dp.toPx(); val x = r + (size.width - 2 * r) * frac
            drawLine(ink.copy(alpha = 0.16f), Offset(r, y), Offset(size.width - r, y), 4.dp.toPx(), StrokeCap.Round)
            val x0 = r + (size.width - 2 * r) * ((rest - range.start) / span).coerceIn(0f, 1f)
            drawLine(ink, Offset(x0, y), Offset(x, y), 4.dp.toPx(), StrokeCap.Round)
            drawCircle(ink, r, Offset(x, y))
        }
    }
}

/**
 * Rows going off the top fade out over a short band instead of being cut
 * off flush under the chips above -- and only once the list has been
 * scrolled, so at rest the first row is drawn whole.
 */
fun Modifier.topFade(scrolled: () -> Boolean, band: Dp = 26.dp): Modifier =
    this.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (scrolled()) drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = band.toPx()),
                                     blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
        }

/** A LazyColumn under a row of chips, its top edge faded once scrolled. */
@Composable
fun FadingColumn(modifier: Modifier, contentPadding: PaddingValues,
                 st: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
                 content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    androidx.compose.foundation.lazy.LazyColumn(modifier.topFade({ st.canScrollBackward }), state = st,
                                                contentPadding = contentPadding, content = content)
}

/** The same, for a grid. */
@Composable
fun FadingGrid(columns: androidx.compose.foundation.lazy.grid.GridCells, modifier: Modifier, contentPadding: PaddingValues,
               horizontalArrangement: Arrangement.Horizontal, verticalArrangement: Arrangement.Vertical,
               content: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit) {
    val st = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(columns, modifier.topFade({ st.canScrollBackward }), st, contentPadding,
        verticalArrangement = verticalArrangement, horizontalArrangement = horizontalArrangement, content = content)
}

/**
 * The app's dialog: a card in the app's own colours, a title, what it asks,
 * and Cancel beside the one thing it does. In place of Material's
 * AlertDialog, whose grey card and purple buttons belonged to no screen here.
 */
@Composable
fun MildDialog(title: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, enabled: Boolean = true,
               note: String? = null, buttons: Boolean = true, cancel: String = "Cancel", foot: (@Composable () -> Unit)? = null,
               content: @Composable ColumnScope.() -> Unit = {}) {
    if (sideways()) return LowDialog(title, confirm, onConfirm, onDismiss, enabled, note, buttons, cancel, foot, content)
    // Clear of the screen's ends, however long the text in it.
    val tallest = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp - 72).coerceAtLeast(200).dp
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = tallest).clip(RoundedCornerShape(18.dp)).background(Mild.sheet)
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 16.dp)) {
            Text(title, color = Mild.t, fontSize = 20.sp, fontWeight = FontWeight.Black)
            if (note != null) Text(note, color = Mild.t(0.6f), fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 6.dp))
            // What doesn't fit scrolls, and the buttons stay.
            Column(Modifier.weight(1f, fill = false).padding(top = 14.dp).verticalScroll(rememberScrollState())) { content() }
            foot?.invoke()
            // A list to pick from (Devices) has nothing to confirm: a tap outside closes it.
            // Nothing to call off where there is only something to read or to set: one button ([cancel] empty).
            if (buttons) Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (cancel.isNotEmpty()) SmallButton(cancel, onClick = onDismiss)
                SmallButton(confirm, primary = true, enabled = enabled, onClick = onConfirm)
            }
        }
    }
}

/** The chosen one of a row of chips, kept in sight. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Modifier.inSight(on: Boolean): Modifier {
    val at = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    androidx.compose.runtime.LaunchedEffect(on) { if (on) at.bringIntoView() }
    return bringIntoViewRequester(at)
}

/**
 * The same dialog on a phone on its side, where the keyboard leaves some
 * 120 dp: it stands over the keyboard with its buttons beside the title, and
 * the rest scrolls to the field being typed in.
 */
@Composable
private fun LowDialog(title: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, enabled: Boolean,
                      note: String?, buttons: Boolean, cancel: String, foot: (@Composable () -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    val still = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val scroll = rememberScrollState()
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { TvWindow {
        Box(Modifier.fillMaxSize().noFocus().clickable(still, null, onClick = onDismiss).imePadding().padding(vertical = 4.dp),
            contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().tvScroll(scroll).clip(RoundedCornerShape(18.dp)).background(Mild.sheet)
                .noFocus().clickable(still, null) {}.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = Mild.t, fontSize = 18.sp, fontWeight = FontWeight.Black, maxLines = 1,
                         overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (buttons) {
                        if (cancel.isNotEmpty()) SmallButton(cancel, onClick = onDismiss)
                        SmallButton(confirm, primary = true, enabled = enabled, onClick = onConfirm)
                    }
                }
                Column(Modifier.weight(1f, fill = false).padding(top = 4.dp, end = 8.dp).verticalScroll(scroll)) {
                    if (note != null) Text(note, color = Mild.t(0.6f), fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(bottom = 10.dp))
                    content()
                }
                foot?.invoke()
            }
        }
    } }
}

/** The app's text box: the search field's look, with its label inside until something is typed. */
@Composable
fun MildField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
              onDone: (() -> Unit)? = null, autoFocus: Boolean = false) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    if (autoFocus) androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(modifier.fillMaxWidth().heightIn(min = 48.dp).tvRing(source).clip(RoundedCornerShape(11.dp)).background(Mild.t(0.08f))
        .border(1.dp, Mild.t(0.14f), RoundedCornerShape(11.dp)).padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart) {
        if (value.isEmpty()) Text(hint, color = Mild.t(0.42f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = true, interactionSource = source,
            cursorBrush = SolidColor(Mild.PINK),
            textStyle = androidx.compose.ui.text.TextStyle(color = Mild.t, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                imeAction = if (onDone != null) androidx.compose.ui.text.input.ImeAction.Done else androidx.compose.ui.text.input.ImeAction.Default),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone?.invoke() }),
            modifier = Modifier.fillMaxWidth().tvField().then(if (autoFocus) Modifier.focusRequester(focus) else Modifier))
    }
}

/** A small label over a field. */
@Composable
fun FieldLabel(text: String) = Text(text, color = Mild.t(0.55f), fontSize = 12.5.sp, fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(bottom = 6.dp, start = 2.dp))
