package lyrics.viewer

import org.json.JSONObject

/**
 * Named looks -- the desktop's `PRESETS` and `_PRESET_KEYS`, in this app's
 * own setting names.
 *
 * A preset is only the LOOK: how the words are drawn and what is behind them.
 * Nothing about sources, timing or tokens is in one, so applying a preset can
 * never change which lyrics arrive or when they are drawn.
 */
object Presets {
    /** The settings a preset carries -- `_PRESET_KEYS`, less what the phone has no knob for. */
    val KEYS = listOf(
        "align", "font_scale", "line_spacing", "focus", "duet_color", "fold_adlibs",
        "credits_top", "font", "pop", "rise", "line_drop", "pop_min", "edge", "glow",
        "word_glow", "blur", "scroll_lead", "focus_height", "hide_gaps", "bg",
        "mesh_style", "mesh_tint", "mesh_spread", "mesh_colors", "bg_dim", "bg_motion",
        "bg_fade", "motion_art", "interlude", "spin", "float_up", "sung_color", "renderer",
        "pop_linger", "pop_glow", "glow_tint",
        "kawarp_warp", "kawarp_blur", "kawarp_saturation", "kawarp_scale",
        "viz", "viz_mode", "viz_dim", "beat",
        "credits_pin", "zero_g", "clouds", "off_by_one", "searching", "peppers", "jelly", "periodic",
    )

    /**
     * The desktop's names for the same settings, where they differ: its
     * gui.json and its presets say `mesh_colours`, `glow_scale`, `bg_mode`.
     * Read through this, a desktop backup or preset sets every knob it
     * names here instead of quietly leaving half of them alone.
     */
    val DESKTOP_NAMES = mapOf(
        "glow_scale" to "glow", "blur_scale" to "blur", "bg_mode" to "bg", "mesh_colours" to "mesh_colors",
        "duet_colour" to "duet_color", "sung_colour" to "sung_color", "sung_mode" to "sung_color",
        "font_name" to "font", "home_autoplay" to "autoplay",
        "show_panel" to "panel", "show_volume" to "volume_bar",
        // lrc.red's model syncs: `lrcmodel` on the desktop.
        "src_lrcmodel" to "src_lrcred",
    )

    /** A desktop value in this app's terms: its "white" second voice is this app's "off". */
    fun fromDesktop(key: String, value: Any?): Pair<String, Any?> {
        val k = DESKTOP_NAMES[key] ?: key
        val v = when {
            k == "duet_color" && value == "white" -> "off"
            // The desktop says "album tint" for what this app calls "auto".
            k == "sung_color" && value == "album tint" -> "auto"
            k == "home_play_in" && value == "auto" -> "Auto"
            k == "align" && value == "centre" -> "center"
            k == "src_order" && value is String ->
                value.split(",").joinToString(",") { if (it.trim() == "lrcmodel") "lrcred" else it.trim() }
            (k == "renderer" || k == "review_renderer") && value == "Spicy Lyrics" -> "spicy"
            (k == "renderer" || k == "review_renderer") && value == "Braccato" -> "braccato"
            // Renderers and backgrounds the phone does not draw: the nearest it does.
            k == "renderer" && value is String && value !in lyrics.render.RENDER_MODES -> "flow"
            // clear and clear-framed are see-through windows, which a phone has no use for.
            k == "bg" && value is String && value !in Choices.bg -> "art"
            else -> value
        }
        return k to v
    }

    /** The desktop's names, for writing: the other way round from [DESKTOP_NAMES]. */
    private val TO_DESKTOP = mapOf(
        "glow" to "glow_scale", "blur" to "blur_scale", "bg" to "bg_mode", "mesh_colors" to "mesh_colours",
        "duet_color" to "duet_colour", "sung_color" to "sung_mode", "font" to "font_name", "autoplay" to "home_autoplay",
        "panel" to "show_panel", "volume_bar" to "show_volume", "src_lrcred" to "src_lrcmodel",
    )

    /** One of this app's settings as the desktop writes it: its name, and its spelling of the value. */
    fun toDesktop(key: String, value: Any?): Pair<String, Any?> {
        val k = TO_DESKTOP[key] ?: key
        val v = when {
            key == "duet_color" && value == "off" -> "white"
            key == "sung_color" && value == "auto" -> "album tint"
            key == "home_play_in" && value == "Auto" -> "auto"
            key == "align" && value == "center" -> "centre"
            (key == "renderer" || key == "review_renderer") && value == "spicy" -> "Spicy Lyrics"
            (key == "renderer" || key == "review_renderer") && value == "braccato" -> "Braccato"
            key == "src_order" && value is String ->
                value.split(",").joinToString(",") { if (it.trim() == "lrcred") "lrcmodel" else it.trim() }
            else -> value
        }
        return k to v
    }

    /** The reader's own presets in the desktop's shape: {name: {desktop key: value}}. */
    fun mineForDesktop(set: Settings): JSONObject {
        val out = JSONObject()
        for ((name, p) in mine(set)) out.put(name, JSONObject().apply {
            for ((k, v) in p) { val (dk, dv) = toDesktop(k, v); put(dk, dv ?: JSONObject.NULL) }
        })
        return out
    }

    private val DEFAULT: Map<String, Any> = mapOf(
        "align" to "left", "font_scale" to 1.0, "line_spacing" to 1.0, "focus" to 0,
        "duet_color" to "album tint", "fold_adlibs" to true, "credits_top" to false, "font" to "",
        "pop" to 0.0, "rise" to 1.0, "line_drop" to 1.0, "pop_min" to 0.4, "edge" to 1.0,
        "glow" to 1.0, "word_glow" to 0.4, "blur" to 1.0, "scroll_lead" to 0.1,
        "focus_height" to 0.40, "hide_gaps" to false, "bg" to "mesh", "mesh_style" to "veil",
        "mesh_tint" to 0.4, "mesh_spread" to 1.0, "mesh_colors" to 4, "bg_dim" to 0.4,
        "bg_motion" to 1.0, "bg_fade" to 0.6, "motion_art" to true, "interlude" to 4.0,
        "spin" to 0.0, "float_up" to 0.0, "sung_color" to "auto", "renderer" to "flow",
        "pop_linger" to 0.0, "pop_glow" to 0.0, "glow_tint" to "word",
        "credits_pin" to false, "zero_g" to 0.0, "clouds" to 0.0, "off_by_one" to 0.0, "searching" to 0.0,
        "peppers" to 0.0, "jelly" to 0.0, "periodic" to "off",
    )

    /**
     * What ships: the desktop's four (`PRESETS`), as the desktop sets them,
     * and two a phone makes obvious. The desktop draws every one with its
     * own renderer; here a preset named after a renderer the phone has --
     * amll, Spicy Lyrics, karaoke -- also picks that renderer, which is what
     * its name promises.
     */
    val BUILT_IN: Map<String, Map<String, Any>> = linkedMapOf(
        "default" to DEFAULT,
        "amll" to DEFAULT + mapOf(
            "align" to "left", "focus" to 0, "sung_color" to "white", "duet_color" to "off",
            "pop" to 1.0, "rise" to 1.0, "line_drop" to 0.0, "pop_min" to 0.0, "pop_linger" to 1.0,
            "edge" to 1.0, "glow" to 1.0, "word_glow" to 0.0, "blur" to 1.0, "scroll_lead" to 0.0,
            "bg" to "mesh", "mesh_style" to "blobs", "renderer" to "amll"),
        "Spicy Lyrics" to DEFAULT + mapOf(
            "align" to "left", "font_scale" to 1.0, "line_spacing" to 1.0, "focus" to 0,
            "sung_color" to "white", "duet_color" to "off", "font" to "",
            "pop" to 1.0, "rise" to 1.0, "line_drop" to 0.0, "pop_min" to 0.0,
            "edge" to 1.0, "glow" to 1.0, "word_glow" to 0.0, "pop_glow" to 0.0,
            "glow_tint" to "white", "blur" to 1.0, "pop_linger" to 0.0,
            "scroll_lead" to 0.0, "focus_height" to 0.46,
            "bg" to "mesh", "mesh_style" to "blobs",
            "interlude" to 3.0, "hide_gaps" to true, "renderer" to "spicy"),
        // Its own renderer. The desktop's warped-cover background is not on
        // the phone; the cover itself, blurred, is the nearest it has.
        "Braccato" to DEFAULT + mapOf(
            "align" to "left", "font_scale" to 1.0, "line_spacing" to 1.0, "focus" to 0,
            "sung_color" to "white", "duet_color" to "off", "font" to "",
            "pop" to 1.0, "rise" to 1.0, "edge" to 1.0, "glow" to 1.0,
            "glow_tint" to "white", "focus_height" to 0.37, "bg" to "kawarp", "renderer" to "braccato",
            // Better Lyrics' own scroll lead, and no depth blur, as the desktop's preset (2026-12-13).
            "scroll_lead" to 0.5, "blur" to 0.0),
        // Nothing moves that does not have to: for reading along, or a
        // phone on a stand across the room.
        "Calm" to DEFAULT + mapOf(
            "pop" to 0.0, "rise" to 0.0, "line_drop" to 0.0, "glow" to 0.5, "word_glow" to 0.0,
            "blur" to 0.0, "bg_motion" to 0.3, "mesh_style" to "wash", "focus" to 0,
            "align" to "center", "renderer" to "flow"),
        // Big type, one line at a time, the lead's backing voices faint:
        // for singing along rather than reading along.
        "Karaoke" to DEFAULT + mapOf(
            "font_scale" to 1.35, "focus" to 1, "align" to "center", "pop" to 1.0, "rise" to 0.0,
            "glow" to 1.2, "word_glow" to 0.0, "blur" to 1.5, "hide_gaps" to true,
            "renderer" to "karaoke", "focus_height" to 0.45),
    )

    /** Presets from a desktop gui.json's `presets`, added to the reader's own (same names replaced); how many. */
    fun merge(set: Settings, desktop: JSONObject): Int {
        val o = runCatching { JSONObject(set.presetsJson) }.getOrDefault(JSONObject())
        var n = 0
        for (name in desktop.keys()) {
            if (name in BUILT_IN) continue
            val p = desktop.optJSONObject(name) ?: continue
            o.put(name, p); n++
        }
        set.presetsJson = o.toString()
        return n
    }

    fun mine(set: Settings): Map<String, Map<String, Any?>> = runCatching {
        val o = JSONObject(set.presetsJson)
        o.keys().asSequence().associateWith { name ->
            val p = o.getJSONObject(name)
            p.keys().asSequence().map { k -> fromDesktop(k, p.get(k).takeIf { it != JSONObject.NULL }) }.toMap()
        }
    }.getOrDefault(emptyMap())

    fun all(set: Settings): Map<String, Map<String, Any?>> = BUILT_IN + mine(set)

    /** What the current look is, as a preset would hold it. */
    fun snapshot(set: Settings): Map<String, Any?> {
        val now = set.all()
        return KEYS.associateWith { k -> now[k] ?: DEFAULT[k] }
    }

    /** Apply [name]; returns the look it replaced, so the caller can offer undo. */
    fun apply(set: Settings, name: String): Map<String, Any?>? {
        val p = all(set)[name] ?: return null
        val before = snapshot(set)
        for ((k, v) in p) if (k in KEYS) set.put(k, v)
        set.preset = name
        return before
    }

    fun restore(set: Settings, look: Map<String, Any?>, name: String) {
        for ((k, v) in look) set.put(k, v)
        set.preset = name
    }

    /** Keep the current look under [name]. Built-in names cannot be overwritten. */
    fun save(set: Settings, name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty() || n in BUILT_IN) return false
        val o = runCatching { JSONObject(set.presetsJson) }.getOrDefault(JSONObject())
        o.put(n, JSONObject(snapshot(set)))
        set.presetsJson = o.toString()
        set.preset = n
        return true
    }

    /** Everything [remove] can take away, kept so it can be put back. */
    fun saved(set: Settings): Pair<String, String> = set.presetsJson to set.preset

    fun putBack(set: Settings, was: Pair<String, String>) { set.presetsJson = was.first; set.preset = was.second }

    fun remove(set: Settings, name: String) {
        val o = runCatching { JSONObject(set.presetsJson) }.getOrDefault(JSONObject())
        o.remove(name)
        set.presetsJson = o.toString()
        if (set.preset == name) set.preset = "default"
    }
}
