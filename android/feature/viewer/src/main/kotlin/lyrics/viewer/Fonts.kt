package lyrics.viewer

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Typeface
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/**
 * The app's face: Outfit, the same one the desktop draws with.
 *
 * `FONT_STACK` on the desktop is Outfit first and a list of fallbacks after
 * it, resolved against whatever the machine has installed. A phone has none of
 * them, so what a phone resolves to is Roboto -- and a lyrics app in Roboto
 * looks like a settings screen, which is most of why the port looked like an
 * app from a different decade next to the desktop it came from.
 *
 * Outfit ships as one variable file and the weight is an axis on it, so a
 * header at 800 and a romanisation at 500 are the same 110 KB.
 *
 * **Fallback is the whole difficulty.** A `Typeface` built from one asset has
 * a font collection of exactly one font, and Android does not go looking
 * outside it -- so every kanji on a Japanese line would come out a tofu box.
 * [Typeface.CustomFallbackBuilder] is what puts the system's own fonts behind
 * it, and it arrived in API 29. Below that the system face is used unchanged:
 * a phone on Oreo gets Roboto and a lyric it can read, which is the right way
 * round.
 */
object Fonts {

    private const val PATH = "fonts/Outfit.ttf"

    private var assets: AssetManager? = null
    private val faces = HashMap<Pair<String, Int>, Typeface>()

    /**
     * Which family to draw with, as the `font` setting names it.
     *
     * The desktop's `font` is a family name resolved against what the machine
     * has installed; a phone has one bundled face and whatever the system
     * ships, so the choice is between those rather than free text.
     */
    var family: String = ""

    /** Give it somewhere to read the file from. Cheap to call again. */
    fun prime(context: Context) {
        if (assets == null) assets = context.applicationContext.assets
    }

    /** Outfit at [weight], with the system's fonts behind it for the rest. */
    @Synchronized
    fun face(weight: Int): Typeface {
        val w = weight.coerceIn(100, 900)
        val key = family to w
        faces[key]?.let { return it }
        val made = when (family) {
            "system" -> system("sans-serif", w)
            "serif" -> system("serif", w)
            "mono" -> system("monospace", w)
            "condensed" -> system("sans-serif-condensed", w)
            else -> build(w) ?: fallback(w)
        }
        faces[key] = made
        return made
    }

    /** A system family at a weight, with the variable axis where there is one. */
    private fun system(name: String, weight: Int): Typeface {
        val base = Typeface.create(name, Typeface.NORMAL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            return Typeface.create(base, weight, false)
        return if (weight >= 600) Typeface.create(base, Typeface.BOLD) else base
    }

    private fun build(weight: Int): Typeface? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val am = assets ?: return null
        return runCatching {
            val font = android.graphics.fonts.Font.Builder(am, PATH)
                .setFontVariationSettings("'wght' $weight")
                .setWeight(weight)
                .build()
            val family = android.graphics.fonts.FontFamily.Builder(font).build()
            Typeface.CustomFallbackBuilder(family)
                // Without this the collection is one font wide and every
                // character Outfit does not have -- which is every kanji,
                // every hangul block, every emoji -- draws as a box.
                .setSystemFallback("sans-serif")
                .setStyle(android.graphics.fonts.FontStyle(
                    weight, android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT))
                .build()
        }.getOrNull()
    }

    /** What an old phone gets: the system face, bold where bold was asked. */
    private fun fallback(weight: Int): Typeface =
        if (weight >= 600) Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        else Typeface.DEFAULT
}

/**
 * The same face for Compose's own text.
 *
 * Every `Text` in this app -- the header, the settings list, the queue --
 * takes this, so the chrome and the words are one typeface rather than two.
 */
@Composable
@ReadOnlyComposable
fun displayFamily(font: String = "", everywhere: Boolean = false): FontFamily {
    // `font_where`: with "everywhere", the chrome takes the lyrics' typeface too.
    if (everywhere) when (font) {
        "system" -> return FontFamily.SansSerif
        "serif" -> return FontFamily.Serif
        "mono" -> return FontFamily.Monospace
        "condensed" -> return FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL))
    }
    val am = LocalContext.current.assets
    return remembered ?: FontFamily(
        weights.map { w ->
            Font(PATH_UI, am, FontWeight(w), variationSettings =
                FontVariation.Settings(FontVariation.weight(w)))
        }
    ).also { remembered = it }
}

private const val PATH_UI = "fonts/Outfit.ttf"
private val weights = listOf(300, 400, 500, 600, 700, 800)
private var remembered: FontFamily? = null
