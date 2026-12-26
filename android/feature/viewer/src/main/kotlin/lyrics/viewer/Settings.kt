package lyrics.viewer

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import android.content.SharedPreferences

/** The settings whose knobs are decimals, filled as their delegates are made (Settings.number). */
private val FLOAT_KEYS: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

/**
 * Everything the reader can set, and what it is before they set anything.
 *
 * Ported from `DEFAULTS` and `settings_dict` in `aligner/lyrics_gui.py`. The
 * desktop keeps these in `~/.config/spicy-lyrics/gui.json`; here they are
 * app-private preferences, because a phone has nowhere sensible to put a dot
 * file and nothing else is going to read it.
 *
 * SharedPreferences rather than DataStore, which the plan named. DataStore is
 * a Flow, and the renderers read a dozen of these EVERY FRAME -- so it would
 * have to be collected into a cached snapshot anyway, and the cache would then
 * be the thing the renderer actually reads. This is that cache, without the
 * layer over it. What the plan was really asking for -- not `gui.json`, not a
 * file in the reader's home -- holds either way.
 *
 * **The defaults are the reader's own**, read off their live
 * `~/.config/mild-lyrics/gui.json` rather than taken from the desktop's
 * `DEFAULTS` table -- with `renderer` set to `flow`, which is what they asked
 * for on a phone. So the app opens looking like the thing they already use:
 * the veil mesh at a tint of 0.4, no depth blur and no pop, the rise and both
 * glows on, emphasis at the syllable with a 0.3s bar, the romanisation under
 * the line and furigana over it, and the sung colour lifted from the cover.
 *
 * What is deliberately NOT here, and why:
 *
 *  * `align_*` -- eight settings for the forced aligner. There is none on a
 *    phone and there is not going to be one.
 *  * `src_lyricsplus` -- the source is not in this build.
 *  * `zero_g`, `clouds`, `off_by_one`, `searching` -- trolls not ported.
 *  * `font` -- the desktop's font picker walks the system's families; the
 *    type here is bundled.
 *  * `backdrop`, `middle_scroll`, `open_spotify` -- a desktop window's
 *    glass, a mouse's middle button, a desktop app to launch.
 *  * `peppers` -- another troll.
 */
class Settings(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("mild-settings", Context.MODE_PRIVATE)

    init {
        // Spicy Lyrics is asked through its relay now, with no key of anyone's (as the desktop
        // since 2026-12-12): a key kept from an older version is forgotten, not left on the phone.
        if (prefs.contains("spicy_key")) prefs.edit().remove("spicy_key").apply()
        // NetEase's word timing on line-timed lyrics has no switch of its own any more (as the
        // desktop since 2026-12-18): it goes with the sources' NetEase word syncs.
        if (prefs.contains("ne_graft")) prefs.edit().remove("ne_graft").apply()
        // Emphasis goes by the word, held at least "Shortest pop" (as the desktop, which dropped
        // "Hold per syllable" long ago): left at its 0.3s, this one lit single syllables instead.
        if (prefs.contains("syll_hold")) prefs.edit().remove("syll_hold").apply()
        // "Save power below" used to default to 100%, the desktop's (a laptop's)
        // "always, off the charger" -- on a phone, always saving. A 100 left by
        // that default or by a restored desktop file goes back to the default once.
        if (!prefs.getBoolean("battery_below_v2", false)) {
            prefs.edit().apply {
                if (floatOf("battery_below", 0f) >= 100f) remove("battery_below")
                putBoolean("battery_below_v2", true)
            }.apply()
        }
    }

    // ---- how the words are drawn ----------------------------------------

    /** Which of the seven renderers is on. */
    var renderer by text("renderer", "flow")

    /** left, center or right. */
    var align by text("align", "left")

    /** How big the lyric type is, as a multiple. */
    var fontScale by number("font_scale", 1.0f)

    /** How far apart the lines sit, as a multiple. */
    var lineSpacing by number("line_spacing", 1.0f)

    /**
     * How much depth blur a line a long way from the singing gets.
     *
     * One, as the desktop ships and as gc runs it. It was zero here, which is
     * most of why the phone's column looked flat beside the desktop's: every
     * line was equally sharp and only the opacity said which one was being
     * sung.
     */
    var blur by number("blur", 1.0f)

    /** How bright the halo on the word being sung is. */
    var glow by number("glow", 1.0f)

    /** The other glow: every word the voice has already passed. */
    var wordGlow by number("word_glow", 0.4f)

    /** How much a word swells as it is sung. */
    var pop by number("pop", 0.0f)

    /** Under this many seconds a note is too short to be worth swelling. */
    var popMin by number("pop_min", 0.4f)

    /** How long a held word takes to settle: 0 at rest as its note ends, 1 AMLL's own length. The desktop's `pop_linger`. */
    var popLinger by number("pop_linger", 0.0f)

    /** Light on the held notes only, on top of the glow. The desktop's `pop_glow`. */
    var popGlow by number("pop_glow", 0.0f)

    /** Power saving: "auto" (on battery, or with the phone's saver on), "on" or "off". The desktop's `power_save`. */
    var powerSave by text("power_save", "auto")
    /** The frame cap while saving. */
    var batteryFps by number("battery_fps", 60f)
    /** "auto" saves at or below this charge, off the charger. Not the desktop's 100: a phone is nearly always off the charger. */
    var batteryBelow by number("battery_below", 30f)
    /** What stays on while saving. */
    var batteryBlur by flag("battery_blur", true)
    var batteryMotion by flag("battery_motion", false)
    var batteryMotionArt by flag("battery_motion_art", false)
    /** How many songs are fetched ahead while saving. */
    var batteryAhead by count("battery_ahead", 1)

    /** Pure black under and over the background, rather than the blue-black. The desktop's `true_black`. */
    var trueBlack by flag("true_black", false)

    /** What colour the glow is: "word" (the sung colour) or "white". The desktop's `glow_tint`. */
    var glowTint by text("glow_tint", "word")

    /** How far a word lifts as it is sung. */
    var rise by number("rise", 1.0f)

    /** How far a line drops when it is not the one being sung. */
    var lineDrop by number("line_drop", 1.0f)

    /** How soft the edge of the fill is. */
    var edge by number("edge", 1.0f)

    /** How many lines either side of the sung one to keep, or 0 for all. */
    var focus by count("focus", 0)

    /** How far a word floats off the line once sung, or 0 for not at all. */
    var floatUp by number("float_up", 0.0f)

    /** How many turns a word makes while it is sung, or 0 for none. */
    var spin by number("spin", 0.0f)

    /** The desktop's Troll page: every word loose, every line on a cloud, the column a line out,
     *  the column looking for the lyrics, peppers over the lines, every word bending. */
    var zeroG by number("zero_g", 0.0f)
    var clouds by number("clouds", 0.0f)
    var offByOne by number("off_by_one", 0.0f)
    var searching by number("searching", 0.0f)
    var peppers by number("peppers", 0.0f)
    var jelly by number("jelly", 0.0f)
    /** The words spelt in element symbols -- one of [lyrics.render.Periodic.MODES]. */
    var periodic by text("periodic", "off")

    /** Less movement: auto (the phone's own setting), on, off -- `reduce_motion`. */
    var reduceMotion by text("reduce_motion", "auto")

    /** The dark bands at the top and bottom of the wall -- `vignette`. */
    var vignette by flag("vignette", true)

    /** white, or the album's own tint. */
    var sungColor by text("sung_color", "auto")

    /** Whether the second voice of a duet takes the album tint. */
    var duetColor by text("duet_color", "album tint")

    /**
     * How far down the screen the sung line sits -- the desktop's "Line
     * height", `focus_height`.
     */
    var focusHeight by number("focus_height", 0.40f)

    /** Whether an interlude takes room only while it plays -- `hide_gaps`. */
    var hideGaps by flag("hide_gaps", false)

    /** Credits at the top of the column instead of under the last line. */
    var creditsTop by flag("credits_top", false)

    /** The credits held at the screen's edge while their own place is out of sight -- `credits_pin`. */
    var creditsPin by flag("credits_pin", false)

    /** Whether a sync's makers are shown with their faces. */
    var creditFaces by flag("credit_faces_on", true)

    /**
     * Which renderer draws while review marks are on, or "keep" for the one
     * that is drawing anyway -- `review_renderer`.
     */
    var reviewRenderer by text("review_renderer", "keep")

    /** The most frames a second to draw. */
    var fpsCap by number("fps_cap", 120.0f)

    // ---- what is behind them --------------------------------------------

    /** art, kawarp, mesh or solid. */
    var bg by text("bg", "mesh")

    /** The background before "Cover colours" was switched off, to come back to. */
    var bgWas by text("bg_was", "mesh")

    /** Switches the cover's colours behind the words off (solid) or back on (as they were). */
    fun coverColours(on: Boolean) {
        if (on) bg = bgWas.takeIf { it != "solid" && it in Choices.bg } ?: "mesh"
        else { if (bg != "solid") bgWas = bg; bg = "solid" }
    }

    /** How far down the background is turned. */
    var bgDim by number("bg_dim", 0.4f)

    /** How much the background moves. */
    var bgMotion by number("bg_motion", 1.0f)

    /** How long a background takes to cross-fade into the next one. */
    var bgFade by number("bg_fade", 0.6f)

    var meshStyle by text("mesh_style", "veil")
    var meshTint by number("mesh_tint", 0.4f)
    var meshSpread by number("mesh_spread", 1.0f)
    var meshColors by count("mesh_colors", 4)

    /** Kawarp: how far the cover is warped, its blur passes, saturation and zoom (the desktop's KAWARP_KEYS). */
    var kawarpWarp by number("kawarp_warp", 1.0f)
    var kawarpBlur by count("kawarp_blur", 8)
    var kawarpSaturation by number("kawarp_saturation", 1.5f)
    var kawarpScale by number("kawarp_scale", 1.0f)

    /** A soft glow around the cover, in the header and on Now Playing. */
    /** The song's sound quality under its artist: codec, and bit depth or bitrate. */
    var showQuality by flag("show_quality", true)
    /** The up-next card over the lyrics: on, seconds left when it shows, seconds it stays, its size. */
    var upnext by flag("upnext", true)
    var upnextAt by number("upnext_at", 15f)
    var upnextFor by number("upnext_for", 8f)
    /** Visualiser on cover, and which: `art_halo`, `art_viz`. */
    var artHalo by flag("art_halo", false)
    var artViz by text("art_viz", "halo")

    /** Whether to look for an album's motion artwork at all. */
    var motionArt by flag("motion_art", true)

    // ---- the layout around them -----------------------------------------

    /** Whether the cover panel is shown beside the words. */
    var panel by flag("panel", true)

    /** Which side it sits on. */
    var artSide by text("art_side", "left")

    /** regular or compact. */
    var viewMode by text("view_mode", "regular")

    /** Whether a volume bar is shown. */
    var volumeBar by flag("volume_bar", true)

    /** The player's browse screens: the now-playing card, and covers beside every row. */
    var browseNow by flag("browse_now", true)
    var browseArt by flag("browse_art", true)

    /**
     * dark, light or system -- the chrome around the words. Compose state, so
     * the whole app changes the moment it is picked.
     */
    // One state for the whole process, not one per Settings: the screen that
    // sets the theme and the activity that applies it hold different copies.
    private val themeNow = themeState ?: androidx.compose.runtime.mutableStateOf(
        prefs.getString("theme", "dark") ?: "dark").also { themeState = it }
    var theme: String
        get() = themeNow.value
        set(v) { prefs.edit().putString("theme", v).apply(); themeNow.value = v }

    /** Whether the chrome takes Material You's colours from the wallpaper (Android 12+). */
    var dynamicColor by flag("dynamic_color", false)

    /** Fullscreen: the status and navigation bars hidden while the words are up. */
    var fullscreen by flag("fullscreen", false)

    /** Keep the screen on while there are words to read. */
    var keepAwake by flag("keep_awake", true)

    /** The TV's layout and remote keys on this device too, while its screen is wide. A TV has them without it. */
    var tvMode by flag("tv_mode", false)

    /** Whether the first-launch walk-through has been seen. */
    var onboarded by flag("onboarded", false)

    /** Whether the gesture hint card has been dismissed. */
    var gestureHint by flag("gesture_hint", true)

    // ---- the words themselves -------------------------------------------

    /**
     * Which typeface draws the words.
     *
     * The desktop takes a family name and resolves it against the machine's
     * fonts; a phone has the bundled Outfit and whatever Android ships, so
     * this names one of those. Empty means the bundled face, which is what the
     * desktop resolves to on gc's machine.
     */
    var font by text("font", "")

    /** off, instead, or under -- where a romanisation goes. */
    var roman by text("roman", "under")

    /** Whether kana is set over the kanji. */
    var furigana by flag("furigana", true)

    /** Whether Genius is asked for a romanisation without being told to. */
    var geniusAuto by flag("genius_auto", true)

    /** A gap at least this long is drawn as three dots. 0 turns it off. */
    var interlude by number("interlude", 4.0f)

    /** How near two stamps have to be before a split word is rejoined. */
    var mergeMs by number("merge_ms", 0.0f)

    /** Whether an ad-lib filed as its own line is folded into its line. */
    var foldAdlibs by flag("fold_adlibs", true)

    /** Whether a masked word is shown as it was written. */
    var uncensor by flag("uncensor", true)
    /** A song file's own lyrics, whatever the sources have. */
    var fileFirst by flag("file_first", false)

    /** Whether the editor's review marks are drawn. */
    var reviewMarks by flag("review_marks", false)

    // ---- the clock -------------------------------------------------------

    /** Seconds to add to every stamp, for a player that runs early or late. */
    var offset by number("offset", 0.0f)

    /** How long before a line the column starts moving to it. */
    var scrollLead by number("scroll_lead", 0.1f)

    /** When the column leaves a line still sung as the next begins: "line end" or "next start". */
    var scrollWhen by text("scroll_when", "line end")

    /** Whether to seek to where we already are after a gapless hand-off. */
    var resync by flag("resync", false)

    /** measured, or fixed. */
    var unpauseMode by text("unpause_mode", "measured")

    /** The fixed one, in seconds. */
    var unpauseDelay by number("unpause_delay", 0.2f)

    /** The floating mini player: its ad-libs, its place. (Its auto pop-up, `float_auto`, is gone.) */
    var miniAdlibs by flag("home_mini_adlibs", true)
    var floatBox by text("float_box", "")

    /** Desktop lyrics: the sung line and the next over other apps, as captions -- the desktop's home_strip*. */
    var strip by flag("home_strip", false)
    var stripSize by text("home_strip_size", "medium")
    var stripAt by text("home_strip_at", "bottom")
    /** Where it was dragged to: its centre as shares of the screen, "0.5000,0.8800"; "" for its place. */
    var stripXy by text("home_strip_xy", "")
    var stripLock by flag("home_strip_lock", false)

    /** The visualiser over the wall: strength (0 off), style, dim -- the desktop's viz, viz_mode, viz_dim. */
    var viz by number("viz", 0.0f)
    var vizMode by text("viz_mode", "bloom")
    var vizDim by number("viz_dim", 0.0f)
    /** Beat response: how much the wall swells on each beat, and whether the palette turns at each section. */
    var beat by number("beat", 1.0f)
    /** Keep the visualiser while saving power. */
    var batteryViz by flag("battery_viz", false)

    /** The debug overlay: off, minimal, standard, full (the desktop's `debug`, debug_hud.LEVELS). */
    var debug by text("debug", "off")

    /** Updates, the desktop's: look for one when the app opens, install it without asking, show what changed after. */
    var updateCheck by flag("update_check", true)
    var autoUpdate by flag("auto_update", false)
    var showChangelog by flag("show_changelog", true)

    /** auto: take the output's measured delay off other players (lyrics.media.OutDelay); off. */
    var outDelay by text("out_delay", "auto")

    /** Whether to follow a player that is not a music app. */
    var anyPlayer by flag("any_player", false)

    /** Past this many minutes a thing playing is not a song. */
    var songMax by number("song_max", 15.0f)

    /** Whether a line is re-timed from the words when nothing timed it. */
    var autoTime by flag("auto_time", true)

    // ---- the sources -----------------------------------------------------

    /** The order the sources are asked in. */
    var srcOrder by text("src_order",
        "spicy,apple,amll,unison,netease,kugou,qq,kuwo,lrcred,lrclib,local,genius")

    /**
     * The desktop's Source list: "simple" (the sources, in order, each with
     * its switch) or "extended" (Syncs: each source's word, line and unsynced
     * answers, switched and ordered on their own). "" until picked: extended
     * for whoever already shaped the Syncs (as on the desktop).
     */
    var sourceList by text("source_list", "")

    /** The Syncs order, "source@w,..." ("" for the sources' own), as the desktop keeps it. */
    var syncOrder by text("sync_order", "")

    /** The Syncs switched off, "source@w,...". */
    var syncOff by text("sync_off", "")

    /** Every Syncs entry this phone has met, so one that starts off (LRCLIB's word syncs) is switched off once. */
    var syncKnown by text("sync_known", "")

    /** Tell the walk the sources changed without a source switch moving (Syncs). */
    fun sourcesChanged() { sourcesGen++ }

    fun sourceOn(id: String): Boolean = prefs.getBoolean("src_$id", true)
    fun setSourceOn(id: String, on: Boolean) {
        prefs.edit().putBoolean("src_$id", on).apply()
        sourcesGen++
    }

    /**
     * Bumped whenever a source is switched on or off.
     *
     * The toggles are stored one key each rather than as a list, so there is
     * nothing for a screen to observe; this is what a caller keys its
     * `remember` on so the walk is rebuilt when one moves.
     */
    var sourcesGen by mutableIntStateOf(0)
        private set

    fun blendOn(key: String): Boolean = prefs.getBoolean(key, true)
    fun setBlendOn(key: String, on: Boolean) =
        prefs.edit().putBoolean(key, on).apply()

    /** How many songs ahead to fetch. */
    var fetchAhead by count("fetch_ahead", 5)

    /**
     * Whose syncs to refuse, and whose to prefer. Both empty by default.
     *
     * The desktop's copies are full of names because they are gc's own, typed
     * in over time. Shipping them would hand every reader one person's opinion
     * of a handful of contributors, under their own name, with no idea it was
     * there -- so the app starts with no opinion at all.
     */
    var peopleSkip by text("people_skip", "")
    var peoplePick by text("people_pick", "")

    /**
     * The reader's own Genius API token, or empty.
     *
     * Empty by default and shipped empty, deliberately. Genius has no
     * anonymous door -- the search needs a token -- and a token baked into an
     * app is one key handed to everybody who installs it, rate-limited as one
     * client and revocable by one report. This one is the reader's, it is
     * typed in on their phone, and it never leaves it.
     *
     * Without it Genius is simply skipped: the walk asks the nine other
     * sources and the romanisation falls back to the bundled readers.
     */
    var geniusToken by text("genius_token", "")

    /** The web-player login's `sp_dc` cookie, from logging in on Spotify's own page. */
    var spotifyDc by text("spotify_dc", "")
    /** The web player's own access token, "token|expiry ms", kept like the desktop keeps its client's. */
    var spotifySession by text("spotify_session", "")

    /**
     * Whether the built-in radio may go past the end of the library.
     *
     * Nothing on the desktop corresponds to this -- there is no built-in
     * player there to have a radio. Off by default: with it on, running out of
     * library makes this app fetch pages from YouTube over the reader's own
     * connection, and that is a thing to be asked for rather than assumed. Off,
     * the radio simply stops when it has nowhere left on the phone to go.
     */
    var radioStream by flag("radio_stream", false)

    /** Keep playing similar songs when a list or the queue runs out. */
    var autoplay by flag("autoplay", true)

    /** The song page's Credits card -- the desktop's `home_credits`; off, nothing is asked. */
    var homeCredits by flag("home_credits", true)

    /**
     * Where a song picked in the app plays -- the desktop's `home_play_in`:
     * "Auto" (here when Mild Lyrics' own player is going, else Spotify where
     * it is installed, else here), "Spotify", or "Mild Lyrics".
     */
    var playIn by text("home_play_in", "Auto")

    // ---- the plumbing ----------------------------------------------------

    private fun text(key: String, fallback: String) =
        object : kotlin.properties.ReadWriteProperty<Any?, String> {
            override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) =
                prefs.getString(key, fallback) ?: fallback
            override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>,
                                  value: String) {
                // Said aloud only when it changed: a screen reading [changed]
                // redraws with it, and a write made while drawing must settle.
                if (prefs.getString(key, fallback) == value && prefs.contains(key)) return
                prefs.edit().putString(key, value).apply()
                changed++
            }
        }

    // Any number kept under a key, whatever type it was kept as: a preset kept as JSON gave
    // `1.0` back as the int 1, applying it stored an int, and getFloat threw (the app closed).
    private fun floatOf(key: String, fallback: Float): Float =
        (prefs.all[key] as? Number)?.toFloat() ?: (prefs.all[key] as? String)?.toFloatOrNull() ?: fallback
    private fun intOf(key: String, fallback: Int): Int =
        (prefs.all[key] as? Number)?.toInt() ?: (prefs.all[key] as? String)?.toIntOrNull() ?: fallback

    private fun number(key: String, fallback: Float): kotlin.properties.ReadWriteProperty<Any?, Float> {
        FLOAT_KEYS.add(key)
        return object : kotlin.properties.ReadWriteProperty<Any?, Float> {
            override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = floatOf(key, fallback)
            override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>,
                                  value: Float) {
                // Said aloud only when it changed: a screen reading [changed]
                // redraws with it, and a write made while drawing must settle.
                if (prefs.all[key] is Float && floatOf(key, fallback) == value) return
                prefs.edit().putFloat(key, value).apply()
                changed++
            }
        }
    }

    private fun count(key: String, fallback: Int) =
        object : kotlin.properties.ReadWriteProperty<Any?, Int> {
            override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = intOf(key, fallback)
            override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>,
                                  value: Int) {
                // Said aloud only when it changed: a screen reading [changed]
                // redraws with it, and a write made while drawing must settle.
                if (prefs.all[key] is Int && intOf(key, fallback) == value) return
                prefs.edit().putInt(key, value).apply()
                changed++
            }
        }

    private fun flag(key: String, fallback: Boolean) =
        object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
            override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) =
                prefs.getBoolean(key, fallback)
            override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>,
                                  value: Boolean) {
                // Said aloud only when it changed: a screen reading [changed]
                // redraws with it, and a write made while drawing must settle.
                if (prefs.getBoolean(key, fallback) == value && prefs.contains(key)) return
                prefs.edit().putBoolean(key, value).apply()
                changed++
            }
        }

    // ---- presets ---------------------------------------------------------

    /** The preset last applied, by name -- `preset`. */
    var preset by text("preset", "default")

    /** The reader's own presets, as JSON name -> {key: value} -- `presets`. */
    internal var presetsJson by text("presets", "{}")

    /** Every setting and its value, for a screen that lists them. */
    fun all(): Map<String, Any?> = prefs.all

    /** Put one setting back to what it ships as. */
    fun reset(key: String) {
        prefs.edit().remove(key).apply()
        changed++
    }

    /** Whether the reader has changed [key] from what it ships as. */
    fun isSet(key: String) = prefs.contains(key)

    /** Write one raw value, whatever its type -- for presets and imports. */
    fun put(key: String, value: Any?) {
        val e = prefs.edit()
        when (value) {
            is Boolean -> e.putBoolean(key, value)
            // A whole number for a decimal knob stays a decimal: JSON gives `1.0` back as 1.
            is Int -> if (prefs.all[key] is Float || key in FLOAT_KEYS) e.putFloat(key, value.toFloat()) else e.putInt(key, value)
            is Long -> if (prefs.all[key] is Float || key in FLOAT_KEYS) e.putFloat(key, value.toFloat()) else e.putInt(key, value.toInt())
            is Float -> e.putFloat(key, value)
            is Double -> {
                // An int-valued knob stays an int, or its getter throws.
                if (prefs.all[key] is Int) e.putInt(key, value.toInt()) else e.putFloat(key, value.toFloat())
            }
            is String -> e.putString(key, value)
            null -> e.remove(key)
            else -> e.putString(key, value.toString())
        }
        e.apply()
        changed++
    }

    /** Bumped by [put], so a screen showing a preset's effect can recompose. */
    // ---- ported from the desktop after 2026-10-25 ------------------------

    /** Ad-libs drawn only while their own line is (`adlibs_with_line`). */
    var adlibsWithLine by flag("adlibs_with_line", true)
    /** A run of ad-libs sung mostly alone drawn as a line of its own (`lone_adlibs`). */
    var loneAdlibs by flag("lone_adlibs", false)
    /** Ad-libs that start before their line drawn above it (`adlibs_reorder`); off keeps the file's order. */
    var adlibsReorder by flag("adlibs_reorder", true)
    /** While reviewing, ad-libs in the file's own order (`review_adlibs_written`). */
    var reviewAdlibsWritten by flag("review_adlibs_written", false)
    /** After a scroll by hand, the lyrics stay put until Resume is pressed (`resume_button`). */
    var resumeButton by flag("resume_button", false)
    /** Small notices over the lyrics: crossfade, sleep, loop, recognised (`status_pills`). */
    var statusPills by flag("status_pills", true)
    /** The typeface for the lyrics only, or everywhere (`font_where`). */
    var fontWhere by text("font_where", "everywhere")
    /** Name a song by its sound when nothing else can (`recognise`). */
    var recognise by flag("recognise", false)
    /** One song into the next: off, smart, or a fixed length (`home_fade`). */
    var fade by text("home_fade", "off")
    /** No gap between songs that run on (`home_gapless`). */
    var gapless by flag("home_gapless", false)
    /** Loud songs turned down to one level (`home_level`). */
    var level by flag("home_level", false)
    /** The seek bar as the song's waveform, for songs on the phone (`home_seek_wave`). */
    var seekWave by flag("home_seek_wave", true)
    var shelfSoon by flag("home_shelf_soon", true)
    var shelfThen by flag("home_shelf_then", true)
    var shelfFaded by flag("home_shelf_faded", true)
    /** auto (follows the connection), on, off (`home_offline`). */
    var offline by text("home_offline", "auto")
    /** Suggestions and autoplay: songs with word-by-word lyrics first (`home_prefer_wbw`), ones skipped twice left out (`home_drop_skips`). */
    var preferWbw by flag("home_prefer_wbw", true)
    var dropSkips by flag("home_drop_skips", true)
    /** In Offline on, lyrics are still looked up while there is a connection (`home_offline_words`). */
    var offlineWords by flag("home_offline_words", true)
    /** How much room songs heard from YouTube are kept in (`home_keep`). */
    var keepHeard by text("home_keep", "2 GB")
    /** Songs coming up fetched whole ahead (`home_ahead`); 0 is off. */
    var songsAhead by count("home_ahead", 2)
    /** Listen along: what becomes of a song a listener suggests (`home_guests`). */
    var guests by text("home_guests", "ask")
    /** Files matched to the song they are (`home_identify`). */
    var identify by flag("home_identify", false)

    /**
     * Bumped on every change, by ANY Settings: several screens hold their own
     * instance over the same preferences, and one that changed a setting has
     * to wake the others too (the typeface, read where the theme is built).
     */
    var changed: Int
        get() = changedAll.intValue
        private set(v) { changedAll.intValue = v }
}

private val changedAll = androidx.compose.runtime.mutableIntStateOf(0)

private var themeState: androidx.compose.runtime.MutableState<String>? = null

/** The choices each of the list-valued settings offers. */
object Choices {
    val guests = listOf("off", "ask", "add")
    val bg = listOf("art", "kawarp", "mesh", "solid")
    val meshStyle = listOf("blobs", "wash", "veil")
    val viewMode = listOf("regular", "compact")
    val unpauseMode = listOf("measured", "fixed")
    val debug = listOf("off", "minimal", "standard", "full")
    val align = listOf("left", "center", "right")
    val scrollWhen = listOf("line end", "next start")
    val artSide = listOf("left", "right")
    val roman = listOf("off", "instead", "under")
    val font = listOf("" to "Outfit (bundled)", "system" to "System sans",
                      "condensed" to "System condensed", "serif" to "Serif",
                      "mono" to "Monospace")
    val sungColor = listOf("white", "album tint")
    val duetColor = listOf("off", "album tint")
    val glowTint = listOf("word", "white")
    val reduceMotion = listOf("auto", "on", "off")
    val powerSave = listOf("auto", "on", "off")
    val theme = listOf("dark", "light", "system")
    val fade = listOf("off", "smart", "2 s", "4 s", "6 s", "8 s", "12 s")
    val offline = listOf("auto", "on", "off")
    val keepHeard = listOf("off", "1 GB", "2 GB", "5 GB", "10 GB")
    val fontWhere = listOf("lyrics", "everywhere")
}
