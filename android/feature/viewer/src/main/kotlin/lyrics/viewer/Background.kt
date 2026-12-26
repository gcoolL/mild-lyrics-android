package lyrics.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/**
 * What is behind the words: the cover, a mesh, or nothing.
 *
 * Ported from the desktop's `BG_MODES`. The visualiser is a layer of its own
 * over this one ([VizLayer]), fed from the phone's own audio.
 *
 * The art wall is the cover at 40x40 blown back up -- see [Artwork.wall] for
 * why forty. It draws UNDER the cutout deliberately: that is the look, and the
 * words are the thing kept inside the safe area.
 */
@Composable
fun Background(
    mode: String,
    cover: Bitmap?,
    wall: Bitmap?,
    dim: Float,
    motion: Float,
    now: Double,
    mesh: MeshLook,
    modifier: Modifier = Modifier,
    /** Seconds for one song's background to become the next -- `bg_fade`. */
    fade: Float = 0.6f,
    /** `true_black`: the ground and the dim pure black, as on an OLED desktop. */
    trueBlack: Boolean = false,
    /** The four Kawarp settings, for `kawarp`. */
    kawarp: KawarpLook = KawarpLook(),
) {
    val ground = if (trueBlack) Color.Black else Color(0xFF09090C)
    val veil = if (trueBlack) Color.Black else Color(0xFF060609)
    // What was behind the words before, kept while the new one fades in over
    // it: a hard cut between two songs' colours is the one moment the screen
    // looks like a slideshow rather than a place.
    var shownWall by remember { mutableStateOf(wall) }
    var oldWall by remember { mutableStateOf<Bitmap?>(null) }
    var shownMesh by remember { mutableStateOf(mesh.colors) }
    var oldMesh by remember { mutableStateOf<List<Color>?>(null) }
    val progress = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(wall, mesh.colors) {
        if (wall === shownWall && mesh.colors == shownMesh) return@LaunchedEffect
        oldWall = shownWall
        oldMesh = shownMesh
        shownWall = wall
        shownMesh = mesh.colors
        if (fade <= 0.01f) { progress.snapTo(1f); oldWall = null; oldMesh = null; return@LaunchedEffect }
        progress.snapTo(0f)
        progress.animateTo(1f, androidx.compose.animation.core.tween((fade * 1000).toInt()))
        oldWall = null
        oldMesh = null
    }
    val k = progress.value
    // Wrapped once per wall, not once per frame.
    val shownImg = remember(shownWall) { shownWall?.asImageBitmap() }
    val oldImg = remember(oldWall) { oldWall?.asImageBitmap() }
    // How bright the cover is (the desktop's `luma_of`): the wash over the art
    // is scaled by it, so a dark cover is not lit up by its own colours.
    val luma = remember(cover) { cover?.let { lumaOf(it) } ?: 0.4f }
    var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val warped = if (mode == "kawarp") rememberKawarp(cover, kawarp, box, motion) else null
    Canvas(modifier = modifier.fillMaxSize().onSizeChanged { box = it }) {
        // The desktop's `scene_layer`: ink, the wall, the veil at bg_dim, and
        // (art only) the cover's colours washed over it.
        val t = now * 0.06 * motion
        when (mode) {
            "art", "kawarp" -> {
                drawRect(ground)
                val frame = warped?.now
                if (frame != null) {
                    val before = warped.before
                    if (before != null && warped.k < 1f) drawImage(before, dstSize = intSize())
                    drawImage(frame, dstSize = intSize(), alpha = if (before != null) warped.k else 1f)
                } else {
                    // Kawarp's first frame not built yet, or no Kawarp: the
                    // blurred cover at 0.55, cropped to the screen and
                    // drifting (`_art_src`).
                    if (oldImg != null && k < 1f) drawArt(oldImg, t, 0.55f)
                    if (shownImg != null) drawArt(shownImg, t, if (oldImg != null) 0.55f * k else 0.55f)
                }
                drawRect(veil.copy(alpha = dim.coerceIn(0f, 1f)))
                if (mode == "art" && (shownImg != null || oldImg != null)) drawGlow(shownMesh, luma, trueBlack)
            }
            "mesh" -> {
                drawRect(ground)
                val from = oldMesh
                val colors = if (from == null || k >= 1f) shownMesh
                    else shownMesh.mapIndexed { i, c ->
                        androidx.compose.ui.graphics.lerp(from.getOrElse(i) { c }, c, k) }
                // The same drift time as the art's: the desktop's `scene_layer`
                // hands both `now * 0.06 * motion` (it was 16 times faster here).
                drawMesh(mesh.copy(colors = colors), t)
                // The dim goes over the WHOLE scene on the desktop --
                // `scene_layer` fills (6,6,9) at bg_dim after the mesh, not
                // before -- so a mesh drawn without it is brighter here than
                // there by exactly that veil.
                drawRect(veil.copy(alpha = dim.coerceIn(0f, 1f)))
            }
            else -> {
                drawRect(ground)
                drawRect(veil.copy(alpha = dim.coerceIn(0f, 1f)))
            }
        }
    }
}

private fun DrawScope.intSize() = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt())

/** The blurred cover cropped to cover the screen, slowly zooming and panning (`_art_src`). */
private fun DrawScope.drawArt(img: androidx.compose.ui.graphics.ImageBitmap, t: Double, alpha: Float) {
    val w = size.width.coerceAtLeast(1f); val h = size.height.coerceAtLeast(1f)
    val aw = img.width.toFloat(); val ah = img.height.toFloat()
    val s = minOf(aw / w, ah / h)
    val z = (0.86 + 0.06 * sin(t * 0.7)).toFloat()
    val sw = w * s * z; val sh = h * s * z
    val cx = aw / 2 + (aw - sw) * 0.28f * sin(t * 0.53).toFloat()
    val cy = ah / 2 + (ah - sh) * 0.28f * cos(t * 0.41).toFloat()
    val x0 = (cx - sw / 2).coerceIn(0f, aw - 1f); val y0 = (cy - sh / 2).coerceIn(0f, ah - 1f)
    drawImage(img, srcOffset = androidx.compose.ui.unit.IntOffset(x0.toInt(), y0.toInt()),
              srcSize = androidx.compose.ui.unit.IntSize(sw.toInt().coerceIn(1, (aw - x0).toInt()), sh.toInt().coerceIn(1, (ah - y0).toInt())),
              dstSize = intSize(), alpha = alpha.coerceIn(0f, 1f),
              filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
}

/**
 * The desktop's `glow_layer`: three soft spots of the cover's colours over
 * the art, as strong as the cover is bright (GLOW_FULL 0.40, floor 0.20, no
 * floor on true black).
 */
private fun DrawScope.drawGlow(palette: List<Color>, luma: Float, trueBlack: Boolean) {
    if (palette.isEmpty()) return
    val floor = if (trueBlack) 0f else 0.20f
    val lift = (luma / 0.40f).coerceIn(floor, 1f)
    val w = size.width; val h = size.height
    val spots = listOf(floatArrayOf(0.72f, 0.30f, 0.85f, 100f), floatArrayOf(0.16f, 0.86f, 0.66f, 58f), floatArrayOf(0.86f, 0.80f, 0.55f, 44f))
    for ((i, sp) in spots.withIndex()) {
        val c = palette[i % palette.size]
        val a = (sp[3] * lift).roundToIntSafe() / 255f
        val r = maxOf(w, h) * sp[2]
        drawRect(Brush.radialGradient(0f to c.copy(alpha = a), 1f to c.copy(alpha = 0f), center = Offset(w * sp[0], h * sp[1]), radius = r.coerceAtLeast(1f)))
    }
}

private fun Float.roundToIntSafe() = Math.round(this).toFloat()

/** How bright a cover is, 0..1: the plain average of a 32x32 copy, black included. */
internal fun lumaOf(b: Bitmap): Float = runCatching {
    val soft = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
    val s = Bitmap.createScaledBitmap(soft, 32, 32, true)
    val px = IntArray(32 * 32); s.getPixels(px, 0, 32, 0, 0, 32, 32)
    px.sumOf { p -> (((p shr 16) and 255) * 0.299 + ((p shr 8) and 255) * 0.587 + (p and 255) * 0.114) / 255.0 }.toFloat() / px.size
}.getOrDefault(0.4f)

/** Kawarp's frames as they are built: the newest, and the last cover's while it fades out. */
class Warped(val now: androidx.compose.ui.graphics.ImageBitmap?, val before: androidx.compose.ui.graphics.ImageBitmap?, val k: Float)

/**
 * Kawarp's wall for [cover], rebuilt off the main thread about 30 times a
 * second while the background moves (the desktop's `Warper` and its 1/30 s
 * period), once when it does not.
 */
@Composable
private fun rememberKawarp(cover: Bitmap?, look: KawarpLook, box: androidx.compose.ui.unit.IntSize, motion: Float): Warped? {
    if (cover == null || box.width <= 0 || box.height <= 0) return null
    val (gw, gh) = remember(box) { Kawarp.grid(box.width, box.height) }
    val tex by produceState<Kawarp.Texture?>(null, cover, look.passes) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { Kawarp.prepare(cover, look.passes) }.getOrNull()
        }
    }
    var frame by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var before by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val fade = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(tex, look, gw, gh, motion) {
        val t0 = tex ?: return@LaunchedEffect
        val out = IntArray(gw * gh)
        // Two bitmaps in turn: the one on screen is never the one written.
        val pair = arrayOf(Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888), Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888))
        var flip = 0
        var first = true
        while (true) {
            val time = System.nanoTime() / 1e9 * motion
            val img = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                Kawarp.render(t0, gw, gh, time, look.warp, look.saturation, look.scale, out)
                pair[flip].setPixels(out, 0, gw, 0, 0, gw, gh)
                pair[flip].asImageBitmap()
            }
            flip = 1 - flip
            if (first && frame != null) {
                before = frame
                frame = img
                first = false
                launch { fade.snapTo(0f); fade.animateTo(1f, androidx.compose.animation.core.tween(600)); before = null }
            } else { frame = img; first = false }
            if (motion <= 0f) break
            kotlinx.coroutines.delay(33)
        }
    }
    return Warped(frame, before, fade.value)
}

/** How the mesh is drawn, and out of what colours. */
data class MeshLook(
    val style: String = "blobs",
    val tint: Float = 1f,
    val spread: Float = 1f,
    val colors: List<Color> = listOf(
        Color(0xFF2B4A7A), Color(0xFF6A3A72), Color(0xFF2E6B63), Color(0xFF7A4A2B)),
)

/**
 * An alpha from a 0..1 weight, scaled by the tint and clamped.
 *
 * Clamped because the tint runs past 1.0, and an alpha of 300 read as a byte
 * comes back 44 -- so the boldest wash in the window would be the faintest.
 */
private fun meshA(f: Float, tint: Float): Float =
    (f * tint).coerceIn(0f, 1f)

/**
 * Soft coloured shapes drifting behind the words.
 *
 * Three styles, as on the desktop. The mesh carries its own strength in
 * `mesh_tint`; `bg_dim` is laid over the finished scene by the caller, which
 * is where `scene_layer` puts it.
 */
private fun DrawScope.drawMesh(look: MeshLook, t: Double) {
    val pick = look.colors.ifEmpty { listOf(Color(0xFF5A5A64)) }
    when (look.style) {
        "wash" -> {
            // One colour down the window from the top, the next back up from
            // the bottom: a tinted room rather than lights moving in a dark
            // one. Nothing falls to nothing, because the window already wears
            // a vignette and a gradient that spends its colour at the edge
            // spends it exactly where it is about to be painted out.
            var m = (0.5f * look.spread).coerceAtMost(1f) *
                (1.0f + 0.05f * sin(t * 1.3).toFloat())
            m = m.coerceIn(0f, 1f)
            for ((i, c) in pick.take(2).withIndex()) {
                val top = i == 0
                val w = if (top) 0.60f else 0.34f
                val stops = arrayOf(
                    0f to c.copy(alpha = meshA(w, look.tint)),
                    0.5f to c.copy(alpha = meshA(w * m, look.tint)),
                    1f to c.copy(alpha = meshA(w * m * m, look.tint)))
                drawRect(Brush.verticalGradient(
                    colorStops = if (top) stops else stops.reversedArray().mapIndexed {
                        k, (_, col) -> (k / 2f) to col
                    }.toTypedArray()))
            }
        }
        "veil" -> {
            // The wash with no gradient in it: the whole window one tint.
            // Spread is not a distance here -- there is nothing to reach
            // across -- so it is spent on how much of the second colour is
            // mixed into the first.
            var c = pick[0]
            if (pick.size > 1) {
                val k = (0.20f * look.spread).coerceIn(0f, 0.5f)
                val o = pick[1]
                c = Color(c.red * (1 - k) + o.red * k,
                          c.green * (1 - k) + o.green * k,
                          c.blue * (1 - k) + o.blue * k)
            }
            drawRect(c.copy(alpha = meshA(0.42f, look.tint)))
        }
        else -> {
            // Blobs on out-of-phase Lissajous paths, so they never line up
            // into something that reads as a pattern.
            val span = maxOf(size.width, size.height) * look.spread
            for ((i, c) in pick.withIndex()) {
                val ph = i * 2.399
                val cx = size.width * (0.5f + 0.40f * sin(t * 1.9 + ph).toFloat())
                val cy = size.height * (0.5f + 0.40f * cos(t * 1.4 + ph * 1.7).toFloat())
                val rad = maxOf(1.0f, span * (0.46f + 0.15f * sin(t * 1.1 + ph).toFloat()))
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to c.copy(alpha = meshA(0.65f, look.tint)),
                        0.55f to c.copy(alpha = meshA(0.22f, look.tint)),
                        1.0f to c.copy(alpha = 0f),
                        center = Offset(cx, cy), radius = rad),
                    radius = rad, center = Offset(cx, cy))
            }
        }
    }
}

/**
 * The dark bands at the top and bottom of the wall, over it and the
 * visualiser and under the words (which fade at the edges by themselves here).
 */
@Composable
fun Vignette(trueBlack: Boolean) {
    val ink = if (trueBlack) Color.Black else Color(7, 7, 10)
    val none = ink.copy(alpha = 0f)
    Canvas(Modifier.fillMaxSize()) { drawRect(Brush.verticalGradient(0f to ink, 0.26f to none, 0.74f to none, 1f to ink)) }
}
