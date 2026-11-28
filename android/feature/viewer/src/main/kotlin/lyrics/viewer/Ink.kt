package lyrics.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Whether the chrome in THIS part of the tree is light. A composition value,
 * not a global: the lyrics screen provides `false` for everything drawn over
 * the cover -- the quick-controls chip, the hint, the empty-state buttons --
 * while the screens around it follow the reader's theme.
 */
val LocalInkLight = compositionLocalOf { false }

/**
 * The chrome's colours, dark or light.
 *
 * Everything around the words reads from here: the library, the player, the
 * queue, the settings, the sheets, the editor. The lyrics screen itself does
 * not -- its background is the cover's own colours, and words drawn in white
 * over a dimmed cover are the look in either theme, as in Apple Music.
 *
 * Read through [LocalInkLight], so flipping the theme redraws every screen
 * that read a colour, with nothing to restart.
 */
object Ink {
    val light: Boolean @Composable @ReadOnlyComposable get() = LocalInkLight.current

    /** The page. */
    val bg @Composable @ReadOnlyComposable get() = if (light) Color(0xFFF7F7FA) else Color(0xFF07070A)
    /** A raised surface: sheets, bars, cards. */
    val surface @Composable @ReadOnlyComposable get() = if (light) Color(0xFFFFFFFF) else Color(0xFF121216)
    /** One step up again: chips, tiles, selected rows. */
    val raised @Composable @ReadOnlyComposable get() = if (light) Color(0xFFECECF2) else Color(0xFF1C1C22)
    /** Two steps up: pressed or selected. */
    val high @Composable @ReadOnlyComposable get() = if (light) Color(0xFFDDE3EE) else Color(0xFF26324A)
    /** A line drawn around something. */
    val line @Composable @ReadOnlyComposable get() = if (light) Color(0xFFC9C9D4) else Color(0xFF3A3A44)
    /** Words. */
    val text @Composable @ReadOnlyComposable get() = if (light) Color(0xFF15151B) else Color.White
    /** Words that matter less. */
    val dim @Composable @ReadOnlyComposable get() = if (light) Color(0xFF6B6B78) else Color(0xFF8A8A96)
    /** Links and what is selected. */
    val accent @Composable @ReadOnlyComposable get() = if (light) Color(0xFF0A6EA8) else Color(0xFF7FD1FF)
    /** What sits ON the accent. */
    val onAccent @Composable @ReadOnlyComposable get() = if (light) Color.White else Color(0xFF0B1020)
    /** Warnings and the other voice. */
    val warm @Composable @ReadOnlyComposable get() = if (light) Color(0xFFB4532A) else Color(0xFFFFB199)
    /** Something that deletes. */
    val danger @Composable @ReadOnlyComposable get() = if (light) Color(0xFFFBE3E1) else Color(0xFF4A1E1E)
    /** A timed chip in the editor. */
    val timed @Composable @ReadOnlyComposable get() = if (light) Color(0xFFD7E7F5) else Color(0xFF223040)
}
