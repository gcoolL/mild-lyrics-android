package lyrics.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lyrics.render.RENDER_MODES

/**
 * Every knob the desktop has, on a phone -- arranged for a phone.
 *
 * The desktop grew one control at a time into one long menu. Here the knobs
 * are on six pages by what they are FOR, every one can be found by searching
 * its name or what it does, the rarely-touched ones wait behind "More" on
 * each page, and anything the reader has changed can be put back with one tap.
 * The Look page opens on presets, and above every page that changes how the
 * words are drawn sits the current song, drawn live by the real renderer, so
 * a slider is judged by what it does rather than by its number.
 */

private val ACCENT @androidx.compose.runtime.Composable get() = Ink.accent
private val DIM @androidx.compose.runtime.Composable get() = Ink.text.copy(alpha = 0.45f)

/** One setting: its name, its page, and what kind of control it is. */
sealed interface Knob {
    val label: String
    val note: String
    /** The preference it writes, for reset and search; empty for none. */
    val key: String
    val page: Page
    /** Behind "More" until asked for. */
    val advanced: Boolean

    data class Choice(override val label: String, val of: List<String>,
                      val get: () -> String, val set: (String) -> Unit,
                      override val note: String = "", override val key: String = "",
                      override val page: Page = Page.LOOK, override val advanced: Boolean = false,
                      val shown: (String) -> String = { it }) : Knob

    data class Toggle(override val label: String, val get: () -> Boolean,
                      val set: (Boolean) -> Unit, override val note: String = "",
                      override val key: String = "", override val page: Page = Page.LOOK,
                      override val advanced: Boolean = false) : Knob

    data class Number(override val label: String, val from: Float, val to: Float,
                      val get: () -> Float, val set: (Float) -> Unit,
                      override val note: String = "", override val key: String = "",
                      override val page: Page = Page.LOOK, override val advanced: Boolean = false,
                      val shown: (Float) -> String = { "%.2f".format(it) }) : Knob

    data class Words(override val label: String, val get: () -> String,
                     val set: (String) -> Unit, override val note: String = "",
                     override val key: String = "", override val page: Page = Page.SOURCES,
                     override val advanced: Boolean = false, val secret: Boolean = false) : Knob

    data class Heading(override val label: String, override val page: Page,
                       override val advanced: Boolean = false) : Knob {
        override val note get() = ""
        override val key get() = ""
    }
}

enum class Page(val label: String, val preview: Boolean) {
    LOOK("Look", true), WORDS("Words", true), TIMING("Timing", false),
    SOURCES("Sources", false), PLAYER("Player", false), ABOUT("About", false)
}

private fun seconds(v: Float) = "%+.2f s".format(v)
private fun percent(v: Float) = "%.0f%%".format(v * 100)
private fun amount(v: Float) = if (v <= 0f) "off" else "%.2f".format(v)

/** The whole table. */
fun knobsOf(set: Settings): List<Knob> {
    val L = Page.LOOK
    val W = Page.WORDS
    val T = Page.TIMING
    val S = Page.SOURCES
    val P = Page.PLAYER
    return listOf(
        Knob.Heading("How the words are drawn", L),
        Knob.Choice("Renderer", RENDER_MODES, { set.renderer }, { set.renderer = it },
                    "how the column moves and lights", "renderer", L),
        Knob.Choice("Reduce motion", Choices.reduceMotion, { set.reduceMotion }, { set.reduceMotion = it },
                    "calm less animation accessibility bounce springs dizzy sickness; auto follows the phone's own setting",
                    "reduce_motion", L),
        Knob.Choice("Alignment", Choices.align, { set.align }, { set.align = it }, key = "align", page = L),
        Knob.Number("Size", 0.5f, 3f, { set.fontScale }, { set.fontScale = it },
                    "pinch the lyrics to change this too", "font_scale", L, shown = { "%.2f×".format(it) }),
        Knob.Number("Line spacing", 0.5f, 2.5f, { set.lineSpacing }, { set.lineSpacing = it }, key = "line_spacing", page = L),
        Knob.Number("Line height", 0.15f, 0.75f, { set.focusHeight }, { set.focusHeight = it },
                    "how far down the screen the sung line sits", "focus_height", L, shown = ::percent),
        Knob.Number("Depth blur", 0f, 2f, { set.blur }, { set.blur = it },
                    "how far a line fades back from the one being sung", "blur", L),
        Knob.Number("Glow", 0f, 2f, { set.glow }, { set.glow = it }, "the halo on the word being sung", "glow", L),
        Knob.Number("Word glow", 0f, 2f, { set.wordGlow }, { set.wordGlow = it },
                    "every word the voice has already passed", "word_glow", L, advanced = true),
        Knob.Number("Pop", 0f, 2f, { set.pop }, { set.pop = it }, "how much a word swells as it is held", "pop", L),
        Knob.Number("Shortest pop", 0f, 1.5f, { set.popMin }, { set.popMin = it },
                    "under this many seconds a note is too short to swell", "pop_min", L, advanced = true),
        Knob.Number("Pop linger", 0f, 1f, { set.popLinger }, { set.popLinger = it },
                    "how long a held word takes to settle after its note", "pop_linger", L, advanced = true),
        Knob.Number("Pop glow", 0f, 2f, { set.popGlow }, { set.popGlow = it },
                    "light on the held notes only", "pop_glow", L, advanced = true),
        Knob.Choice("Glow colour", Choices.glowTint, { set.glowTint }, { set.glowTint = it },
                    "the sung word's colour, or white", "glow_tint", L),
        Knob.Number("Rise", 0f, 2f, { set.rise }, { set.rise = it }, "how far a word lifts as it is sung", "rise", L),
        Knob.Number("Line drop", 0f, 2f, { set.lineDrop }, { set.lineDrop = it }, key = "line_drop", page = L, advanced = true),
        Knob.Number("Fill edge", 0f, 3f, { set.edge }, { set.edge = it }, "how soft the edge of the fill is", "edge", L, advanced = true),
        Knob.Number("Focus", 0f, 10f, { set.focus.toFloat() }, { set.focus = it.toInt() },
                    "keep this many lines either side, or 0 for all of them", "focus", L,
                    shown = { if (it < 0.5f) "all" else it.toInt().toString() }),
        Knob.Choice("Sung colour", listOf("auto", "white"), { set.sungColor }, { set.sungColor = it },
                    "white, or lifted from the cover", "sung_color", L),
        Knob.Choice("Second voice", Choices.duetColor, { set.duetColor }, { set.duetColor = it },
                    "a duet's other side, in its own colour", "duet_color", L),
        Knob.Number("Frame cap", 15f, 120f, { set.fpsCap }, { set.fpsCap = it }, key = "fps_cap", page = L,
                    advanced = true, shown = { "%.0f fps".format(it) }),

        Knob.Heading("Power saving", L),
        Knob.Choice("Power saving", Choices.powerSave, { set.powerSave }, { set.powerSave = it },
                    "auto: on battery, or with the phone's battery saver on", "power_save", L),
        Knob.Number("Battery frame cap", 15f, 120f, { set.batteryFps }, { set.batteryFps = it }, key = "battery_fps", page = L,
                    shown = { "%.0f fps".format(it) }),
        Knob.Number("Save power below", 10f, 100f, { set.batteryBelow }, { set.batteryBelow = it }, "battery charge, off the charger",
                    "battery_below", L, shown = { "%.0f%%".format(it) }),
        Knob.Toggle("Keep depth blur", { set.batteryBlur }, { set.batteryBlur = it }, key = "battery_blur", page = L),
        Knob.Toggle("Keep background motion", { set.batteryMotion }, { set.batteryMotion = it }, key = "battery_motion", page = L),
        Knob.Toggle("Keep visualiser", { set.batteryViz }, { set.batteryViz = it }, key = "battery_viz", page = L),
        Knob.Toggle("Keep animated cover", { set.batteryMotionArt }, { set.batteryMotionArt = it }, key = "battery_motion_art", page = L),
        Knob.Number("Fetch ahead while saving", 0f, 7f, { set.batteryAhead.toFloat() }, { set.batteryAhead = it.toInt() },
                    key = "battery_ahead", page = L, shown = { "%.0f".format(it) }),

        Knob.Heading("Behind them", L),
        Knob.Choice("Background", Choices.bg, { set.bg }, { set.bg = it }, key = "bg", page = L),
        Knob.Number("Background dim", 0f, 1f, { set.bgDim }, { set.bgDim = it }, key = "bg_dim", page = L, shown = ::percent),
        Knob.Toggle("True black", { set.trueBlack }, { set.trueBlack = it }, "pure black under the colours, for an OLED screen",
                    "true_black", L),
        Knob.Toggle("Vignette", { set.vignette }, { set.vignette = it }, "dark top and bottom edges", "vignette", L),
        Knob.Number("Background motion", 0f, 2f, { set.bgMotion }, { set.bgMotion = it }, key = "bg_motion", page = L),
        Knob.Number("Fade", 0f, 3f, { set.bgFade }, { set.bgFade = it },
                    "seconds for one song's background to become the next", "bg_fade", L, advanced = true),
        Knob.Choice("Mesh style", Choices.meshStyle, { set.meshStyle }, { set.meshStyle = it }, key = "mesh_style", page = L),
        Knob.Number("Mesh tint", 0f, 2f, { set.meshTint }, { set.meshTint = it }, key = "mesh_tint", page = L, advanced = true),
        Knob.Number("Mesh spread", 0f, 2f, { set.meshSpread }, { set.meshSpread = it }, key = "mesh_spread", page = L, advanced = true),
        Knob.Number("Mesh colours", 1f, 6f, { set.meshColors.toFloat() }, { set.meshColors = it.toInt() },
                    key = "mesh_colors", page = L, advanced = true, shown = { it.toInt().toString() }),
        Knob.Number("Kawarp warp", 0f, 1f, { set.kawarpWarp }, { set.kawarpWarp = it }, "how far the cover flows",
                    "kawarp_warp", L, shown = { "%.2f".format(it) }),
        Knob.Number("Kawarp blur", 0f, 40f, { set.kawarpBlur.toFloat() }, { set.kawarpBlur = it.toInt() },
                    key = "kawarp_blur", page = L, shown = { "%.0f passes".format(it) }),
        Knob.Number("Kawarp saturation", 0f, 3f, { set.kawarpSaturation }, { set.kawarpSaturation = it },
                    key = "kawarp_saturation", page = L, shown = { "%.1f".format(it) }),
        Knob.Number("Kawarp zoom", 0.5f, 4f, { set.kawarpScale }, { set.kawarpScale = it },
                    key = "kawarp_scale", page = L, shown = { "%.1f×".format(it) }),
        Knob.Toggle("Animated cover", { set.motionArt }, { set.motionArt = it },
                    "Apple Music's motion artwork, where the album has one", "motion_art", L),

        Knob.Heading("Visualiser", L),
        Knob.Number("Visualiser", 0f, 3f, { set.viz }, { set.viz = it },
                    "light behind the words that moves with the music; songs in other apps need the microphone permission",
                    "viz", L, shown = { if (it <= 0f) "off" else "%.2f".format(it) }),
        Knob.Choice("Visualiser mode", VIZ_MODES, { set.vizMode }, { set.vizMode = it }, key = "viz_mode", page = L),
        Knob.Number("Visualiser dim", 0f, 1f, { set.vizDim }, { set.vizDim = it }, key = "viz_dim", page = L, shown = { "%.2f".format(it) }),
        Knob.Toggle("Visualiser on cover", { set.artHalo }, { set.artHalo = it }, key = "art_halo", page = L),
        Knob.Choice("Cover visualiser", ART_VIZ_MODES, { set.artViz }, { set.artViz = it }, key = "art_viz", page = L),
        Knob.Number("Beat response", 0f, 3f, { set.beat }, { set.beat = it },
                    "the background swells on the beat and turns its colours at each new section", "beat", L,
                    advanced = true, shown = { "%.2f".format(it) }),
        Knob.Heading("The layout", L),
        Knob.Toggle("Sound quality", { set.showQuality }, { set.showQuality = it },
                    "audio format, bitrate or bit depth, under the artist's name", "show_quality", L),
        Knob.Toggle("Status notifications", { set.statusPills }, { set.statusPills = it },
                    "small notices over the lyrics: crossfade, sleep timer, loop, recognised", "status_pills", L),
        Knob.Toggle("Cover panel", { set.panel }, { set.panel = it }, "on a wide screen, beside the words", "panel", L),
        Knob.Choice("View", Choices.viewMode, { set.viewMode }, { set.viewMode = it },
                    "compact: a small cover and no progress bar, more room for words", "view_mode", L),
        Knob.Toggle("Volume bar", { set.volumeBar }, { set.volumeBar = it },
                    "a slim media-volume slider under the song", "volume_bar", L),
        Knob.Choice("Panel side", Choices.artSide, { set.artSide }, { set.artSide = it }, key = "art_side", page = L),
        Knob.Choice("Theme", Choices.theme, { set.theme }, { set.theme = it },
                    "the screens around the words; the lyrics stay on the cover's own colours", "theme", L),
        Knob.Toggle("Wallpaper colours", { set.dynamicColor }, { set.dynamicColor = it },
                    "buttons and sheets take Material You's colours (Android 12+)", "dynamic_color", L),

        Knob.Heading("Troll", L),
        Knob.Number("Word spin", 0f, 2f, { set.spin }, { set.spin = it }, key = "spin", page = L, advanced = true, shown = ::amount),
        Knob.Number("No gravity", 0f, 3f, { set.zeroG }, { set.zeroG = it }, "every word floats loose", "zero_g", L,
                    advanced = true, shown = ::amount),
        Knob.Number("Clouds", 0f, 3f, { set.clouds }, { set.clouds = it }, "lines drift in on clouds", "clouds", L,
                    advanced = true, shown = ::amount),
        Knob.Number("Float away", 0f, 3f, { set.floatUp }, { set.floatUp = it },
                    "how fast a word leaves once it has been sung", "float_up", L, advanced = true, shown = ::amount),
        Knob.Number("Off by one", 0f, 1f, { set.offByOne }, { set.offByOne = it }, "the column sits on the wrong line", "off_by_one", L,
                    advanced = true, shown = ::percent),
        Knob.Number("Lost scrolling", 0f, 3f, { set.searching }, { set.searching = it }, "the column goes looking for the lyrics",
                    "searching", L, advanced = true, shown = ::amount),
        Knob.Number("Peppers", 0f, 3f, { set.peppers }, { set.peppers = it }, key = "peppers", page = L, advanced = true, shown = ::amount),
        Knob.Number("Jelly lines", 0f, 3f, { set.jelly }, { set.jelly = it }, "every word bends as it is sung (amll)", "jelly", L,
                    advanced = true, shown = ::amount),
        Knob.Choice("Periodic table", lyrics.render.Periodic.MODES, { set.periodic }, { set.periodic = it },
                    "the words spelt in chemical elements", "periodic", L, advanced = true),

        Knob.Heading("Reading", W),
        Knob.Choice("Typeface", Choices.font.map { it.first }, { set.font }, { set.font = it },
                    "the words and everything around them", "font", W,
                    shown = { k -> Choices.font.firstOrNull { it.first == k }?.second ?: k }),
        Knob.Choice("Font applies to", Choices.fontWhere, { set.fontWhere }, { set.fontWhere = it },
                    "the lyrics only, or every screen", "font_where", W, advanced = true),
        Knob.Choice("Romanisation", Choices.roman, { set.roman }, { set.roman = it },
                    "under the line, or instead of it", "roman", W),
        Knob.Toggle("Furigana", { set.furigana }, { set.furigana = it }, "kana set over the kanji", "furigana", W),
        Knob.Toggle("Ask Genius for a romanisation", { set.geniusAuto }, { set.geniusAuto = it },
                    "needs a Genius token (Sources)", "genius_auto", W, advanced = true),
        Knob.Heading("Gaps and ad-libs", W),
        Knob.Number("Interlude", 0f, 20f, { set.interlude }, { set.interlude = it },
                    "a gap this long is drawn as three dots; 0 turns it off", "interlude", W,
                    shown = { if (it < 0.05f) "off" else "%.1f s".format(it) }),
        Knob.Toggle("Hide idle gaps", { set.hideGaps }, { set.hideGaps = it },
                    "an interlude takes room only while it plays", "hide_gaps", W),
        Knob.Toggle("Fold ad-libs", { set.foldAdlibs }, { set.foldAdlibs = it },
                    "shouts filed as lines, and (brackets) in the lyric, drawn as backing vocals", "fold_adlibs", W),
        Knob.Toggle("Ad-libs only with their line", { set.adlibsWithLine }, { set.adlibsWithLine = it },
                    "an ad-lib shows while its own line does", "adlibs_with_line", W, advanced = true),
        Knob.Toggle("Lone ad-libs as lines", { set.loneAdlibs }, { set.loneAdlibs = it },
                    "ad-libs sung mostly on their own become lines", "lone_adlibs", W),
        Knob.Toggle("Early ad-libs above their line", { set.adlibsReorder }, { set.adlibsReorder = it },
                    "off: in the order the file has them", "adlibs_reorder", W, advanced = true),
        Knob.Number("Merge flat splits", 0f, 120f, { set.mergeMs }, { set.mergeMs = it },
                    "join syllables whose fill would sweep the same anyway", "merge_ms", W, advanced = true,
                    shown = { if (it < 1f) "off" else "%.0f ms".format(it) }),
        Knob.Heading("Checking a lyric", W, advanced = true),
        Knob.Toggle("Review marks", { set.reviewMarks }, { set.reviewMarks = it },
                    "list what is wrong with the file: invisible characters, overlaps, hyphens…", "review_marks", W, advanced = true),
        Knob.Toggle("Ad-libs as written while reviewing", { set.reviewAdlibsWritten }, { set.reviewAdlibsWritten = it },
                    key = "review_adlibs_written", page = W, advanced = true),
        Knob.Choice("Review renderer", listOf("keep") + RENDER_MODES, { set.reviewRenderer }, { set.reviewRenderer = it },
                    "draw with this one while reviewing", "review_renderer", W, advanced = true,
                    shown = { when (it) { "spicy" -> "Spicy Lyrics"; "braccato" -> "Braccato"; else -> it } }),
        Knob.Heading("Credits", W),
        Knob.Toggle("Credits on top", { set.creditsTop }, { set.creditsTop = it },
                    "writers and sync makers before the first line", "credits_top", W),
        Knob.Toggle("Pin credits", { set.creditsPin }, { set.creditsPin = it },
                    "held at the edge of the screen while the song plays", "credits_pin", W),
        Knob.Toggle("Sync makers' faces", { set.creditFaces }, { set.creditFaces = it }, key = "credit_faces_on", page = W, advanced = true),

        Knob.Heading("The clock", T),
        Knob.Number("Offset", -3f, 3f, { set.offset }, { set.offset = it },
                    "every song, every output; the quick sheet on the lyrics screen sets one per song or per headphones",
                    "offset", T, shown = ::seconds),
        Knob.Number("Scroll lead", 0f, 2f, { set.scrollLead }, { set.scrollLead = it },
                    "how long before a line the column starts moving to it", "scroll_lead", T, shown = { "%.2f s".format(it) }),
        Knob.Choice("Overlapping lines scroll at", Choices.scrollWhen, { set.scrollWhen }, { set.scrollWhen = it },
                    key = "scroll_when", page = T),
        Knob.Toggle("Resume button", { set.resumeButton }, { set.resumeButton = it },
                    "after scrolling by hand, stay there until Resume is tapped", "resume_button", T),
        Knob.Choice("Unpause", Choices.unpauseMode, { set.unpauseMode }, { set.unpauseMode = it },
                    "measure the leap, or use a fixed one", "unpause_mode", T, advanced = true),
        Knob.Number("Unpause delay", 0f, 1f, { set.unpauseDelay }, { set.unpauseDelay = it },
                    key = "unpause_delay", page = T, advanced = true, shown = { "%.2f s".format(it) }),
        Knob.Choice("Output delay", lyrics.media.OutDelay.MODES, { set.outDelay }, { set.outDelay = it },
                    "take the speaker or Bluetooth delay off other players; this app's own player counts it already",
                    "out_delay", T, advanced = true,
                    shown = { if (it == "auto") lyrics.media.OutDelay.said() else it }),
        Knob.Toggle("Auto resync", { set.resync }, { set.resync = it },
                    "after a song change, ask the player once more where it really is", "resync", T, advanced = true),
        Knob.Toggle("Follow any player", { set.anyPlayer }, { set.anyPlayer = it },
                    "including a browser tab that may not be music", "any_player", T),
        Knob.Number("Longest song", 1f, 60f, { set.songMax }, { set.songMax = it },
                    "past this many minutes it is not a song", "song_max", T, advanced = true,
                    shown = { "%.0f min".format(it) }),

        Knob.Heading("Who to ask", S),
        Knob.Words("Genius token", { set.geniusToken }, { set.geniusToken = it },
                   "Genius has no anonymous door. Make a client at genius.com/api-clients and paste its " +
                       "access token here; without one, Genius is skipped.", "genius_token", S, secret = true),
        Knob.Words("Prefer these people", { set.peoplePick }, { set.peoplePick = it },
                   "comma separated; their syncs win a tie", "people_pick", S),
        Knob.Words("Refuse these people", { set.peopleSkip }, { set.peopleSkip = it },
                   "comma separated; their syncs are never shown", "people_skip", S),
        Knob.Toggle("Always use a file's own lyrics", { set.fileFirst }, { set.fileFirst = it },
                    "the lyrics beside a song's file or in its tags, whatever the sources have", "file_first", S),
        Knob.Toggle("Uncensor words", { set.uncensor }, { set.uncensor = it },
                    "fill in masked words (f**k) from LRCLIB or Genius -- never on a clean edit or a community sync",
                    "uncensor", S),
        Knob.Number("Fetch ahead", 0f, 7f, { set.fetchAhead.toFloat() }, { set.fetchAhead = it.toInt() },
                    "the next songs' lyrics, fetched before they play", "fetch_ahead", S, shown = { "%.0f tracks".format(it) }),
        Knob.Toggle("Recognise by sound", { set.recognise }, { set.recognise = it },
                    "listen with the microphone when a song cannot be named or found (radio, a browser tab)", "recognise", S),
    ) + listOf<Knob>(Knob.Heading("Sources, in order", S)) + SOURCE_IDS.map { (id, name) ->
        Knob.Toggle(name, { set.sourceOn(id) }, { set.setSourceOn(id, it) }, key = "src_$id", page = S)
    } + listOf<Knob>(Knob.Heading("Blends", S, advanced = true)) + BLEND_KEYS.map { (key, name) ->
        Knob.Toggle(name, { set.blendOn(key) }, { set.setBlendOn(key, it) }, key = key, page = S, advanced = true)
    } + BASE_KEYS.map { (key, name) ->
        Knob.Toggle(name, { set.blendOn(key) }, { set.setBlendOn(key, it) },
                    "whose lines a blend may lay another clock under", key, S, advanced = true)
    } + listOf(
        Knob.Heading("The built-in player", P),
        Knob.Choice("Crossfade", Choices.fade, { set.fade }, { set.fade = it },
                    "smart: as long as the songs' own ends and starts allow", "home_fade", P),
        Knob.Toggle("Even out volume", { set.level }, { set.level = it }, "loud songs turned down to one level", "home_level", P),
        Knob.Toggle("Waveform seek bar", { set.seekWave }, { set.seekWave = it }, "for songs on the phone", "home_seek_wave", P),
        Knob.Number("Fetch songs ahead", 0f, 5f, { set.songsAhead.toFloat() }, { set.songsAhead = it.toInt() },
                    "the coming songs saved whole while on Wi-Fi, so they start at once", "home_ahead", P,
                    shown = { if (it < 0.5f) "off" else "%.0f".format(it) }),
        Knob.Choice("Offline", Choices.offline, { set.offline }, { set.offline = it },
                    "on: only what is on the phone, and no autoplay from the network; auto follows the connection", "home_offline", P),
        Knob.Toggle("Lyrics while offline", { set.offlineWords }, { set.offlineWords = it },
                    "with Offline on, lyrics are still looked up", "home_offline_words", P),
        Knob.Choice("Keep heard songs", Choices.keepHeard, { set.keepHeard }, { set.keepHeard = it },
                    "songs played from YouTube stay on the phone, to play again without a connection", "home_keep", P),
        Knob.Toggle("Prefer word-by-word lyrics", { set.preferWbw }, { set.preferWbw = it }, "in suggestions and autoplay", "home_prefer_wbw", P),
        Knob.Toggle("Leave out songs I skip", { set.dropSkips }, { set.dropSkips = it },
                    "skipped twice: no longer suggested or put on by autoplay", "home_drop_skips", P),
        Knob.Toggle("Identify songs", { set.identify }, { set.identify = it },
                    "match files to the song they are, by tags or file name", "home_identify", P, advanced = true),
        Knob.Toggle("Coming soon", { set.shelfSoon }, { set.shelfSoon = it }, "a Home shelf of upcoming releases", "home_shelf_soon", P),
        Knob.Toggle("On this day", { set.shelfThen }, { set.shelfThen = it }, "a Home shelf of what you played on this date", "home_shelf_then", P),
        Knob.Toggle("Rediscover", { set.shelfFaded }, { set.shelfFaded = it }, "a Home shelf of old favourites", "home_shelf_faded", P),
        Knob.Toggle("Radio past the library", { set.radioStream }, { set.radioStream = it },
                    "when the phone runs out of songs, keep going with ones fetched from YouTube Music",
                    "radio_stream", P),
        Knob.Toggle("Album art in the library", { set.browseArt }, { set.browseArt = it }, key = "browse_art", page = P),
        Knob.Toggle("Now-playing bar", { set.browseNow }, { set.browseNow = it },
                    "under the library, while something plays", "browse_now", P),
        Knob.Heading("Mini player", P),
        Knob.Toggle("Ad-libs in the mini player", { set.miniAdlibs }, { set.miniAdlibs = it }, key = "home_mini_adlibs", page = P),
        Knob.Heading("Up next", P),
        Knob.Toggle("Up next pop-up", { set.upnext }, { set.upnext = it },
                    "a status popup over the lyrics naming the next song", "upnext", P),
        Knob.Number("Up next: shows with", 5f, 120f, { set.upnextAt }, { set.upnextAt = Math.round(it / 5f) * 5f },
                    key = "upnext_at", page = P, shown = { "%.0fs left".format(Math.round(it / 5f) * 5f) }),
        Knob.Number("Up next: stays for", 2f, 30f, { set.upnextFor }, { set.upnextFor = Math.round(it).toFloat() },
                    key = "upnext_for", page = P, shown = { "%.0fs".format(it) }),
        Knob.Heading("Desktop lyrics", P),
        Knob.Toggle("Desktop lyrics", { set.strip }, { set.strip = it },
                    "the sung line and the next over other apps, like captions over a video; needs permission to appear on top", "home_strip", P),
        Knob.Choice("Desktop lyrics size", listOf("small", "medium", "large"), { set.stripSize }, { set.stripSize = it },
                    key = "home_strip_size", page = P, shown = { it.replaceFirstChar(Char::uppercase) }),
        Knob.Choice("Desktop lyrics at", listOf("bottom", "top"), { set.stripAt }, { set.stripXy = ""; set.stripAt = it },
                    key = "home_strip_at", page = P, shown = { it.replaceFirstChar(Char::uppercase) }),
        Knob.Toggle("Desktop lyrics: click through", { set.stripLock }, { set.stripLock = it },
                    "touches pass through the words too; it can't be dragged then", "home_strip_lock", P),
        Knob.Heading("Updates", Page.ABOUT),
        Knob.Toggle("Check for updates", { set.updateCheck }, { set.updateCheck = it; if (!it) set.autoUpdate = false },
                    key = "update_check", page = Page.ABOUT),
        Knob.Toggle("Update by itself", { set.autoUpdate }, { set.autoUpdate = it; if (it) set.updateCheck = true },
                    key = "auto_update", page = Page.ABOUT),
        Knob.Toggle("Changes after update", { set.showChangelog }, { set.showChangelog = it },
                    key = "show_changelog", page = Page.ABOUT),
        Knob.Heading("Debug", Page.ABOUT),
        Knob.Choice("Debug overlay", Choices.debug, { set.debug }, { set.debug = it },
                    "frame rate, what each source said and how long it took, memory", "debug", Page.ABOUT),
    )
}

private val SOURCE_IDS = listOf(
    "spicy" to "Spicy Lyrics", "apple" to "Apple Music", "amll" to "amll-ttml-db", "unison" to "Unison",
    "netease" to "NetEase", "kugou" to "Kugou", "qq" to "QQ Music", "kuwo" to "Kuwo",
    "lrcred" to "lrc.red model syncs", "lrclib" to "LRCLIB",
    "genius" to "Genius")

private val BLEND_KEYS = listOf(
    "blend_qq" to "Apple + QQ", "blend_kugou" to "Apple + Kugou",
    "blend_netease" to "Apple + NetEase",
    "blend_ne_qq" to "Apple + NetEase + QQ",
    "blend_ne_kugou" to "Apple + NetEase + Kugou",
    "blend_kuwo" to "Apple + Kuwo", "blend_ne_kuwo" to "Apple + NetEase + Kuwo")

/** `LS.BASE_KEY` -- which sources' lines a blend may use as its base. */
private val BASE_KEYS = listOf(
    "blend_base_apple" to "Lines from Apple", "blend_base_lrclib" to "Lines from LRCLIB",
    "blend_base_genius" to "Lines from Genius")

/**
 * Whether a knob means anything with the other settings as they are: the
 * Kawarp rows only with a Kawarp background and the mesh rows only with a
 * mesh, as the desktop's drawer shows them (`ROW_ONLY_IF`).
 */
fun Knob.applies(set: Settings): Boolean = when {
    key.startsWith("kawarp_") -> set.bg == "kawarp"
    key.startsWith("mesh_") -> set.bg == "mesh"
    key == "bg_motion" -> set.bg != "solid"
    key == "viz_mode" || key == "viz_dim" -> set.viz > 0f
    key == "art_viz" -> set.artHalo
    key.startsWith("upnext_") -> set.upnext
    else -> true
}

/** Listen along's own row, drawn in its section. */
fun guestsKnob(set: Settings): Knob =
    Knob.Choice("Listeners can add songs", Choices.guests, { set.guests }, { set.guests = it }, key = "home_guests", page = Page.PLAYER)
