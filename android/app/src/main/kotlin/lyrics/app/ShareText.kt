package lyrics.app

import lyrics.viewer.Presets
import lyrics.viewer.Settings

/**
 * Settings as the desktop's Copy settings writes them -- "[Text] Renderer:
 * amll; Alignment: left; [Motion] Word pop: 1; ..." -- with the desktop's own
 * section names, labels and spellings, so what the phone copies pastes into
 * the desktop and what the desktop copies pastes here. Only what both apps
 * have is written; what the phone has no knob for is passed over on paste,
 * as the desktop passes over a label it does not know.
 *
 * The desktop's `share_copy` / `share_read`, over its SHARE_SECTIONS rows.
 */
object ShareText {
    private enum class Kind { BOOL, NUM, INT, CHOICE }

    /** (section, the desktop's label, this app's key, kind). */
    private data class Row(val section: String, val label: String, val key: String, val kind: Kind)

    private val ROWS = listOf(
        Row("Text", "Renderer", "renderer", Kind.CHOICE),
        Row("Text", "Alignment", "align", Kind.CHOICE),
        Row("Text", "Text size", "font_scale", Kind.NUM),
        Row("Text", "Line spacing", "line_spacing", Kind.NUM),
        Row("Text", "Nearby lines shown", "focus", Kind.INT),
        Row("Text", "Sung colour", "sung_color", Kind.CHOICE),
        Row("Text", "Duet colour", "duet_color", Kind.CHOICE),
        Row("Text", "Detect ad-libs", "fold_adlibs", Kind.BOOL),
        Row("Text", "Credits on top", "credits_top", Kind.BOOL),
        Row("Text", "Pin credits", "credits_pin", Kind.BOOL),
        Row("Text", "Sync makers' profile pictures", "credit_faces_on", Kind.BOOL),
        Row("Text", "Review marks", "review_marks", Kind.BOOL),
        Row("Text", "Review renderer", "review_renderer", Kind.CHOICE),
        Row("Text", "Ad-libs as written while reviewing", "review_adlibs_written", Kind.BOOL),
        Row("Text", "Ad-libs only with their line", "adlibs_with_line", Kind.BOOL),
        Row("Text", "Lone ad-libs as lines", "lone_adlibs", Kind.BOOL),
        Row("Text", "Early ad-libs above their line", "adlibs_reorder", Kind.BOOL),
        Row("Text", "Font applies to", "font_where", Kind.CHOICE),
        Row("Motion", "Reduce motion", "reduce_motion", Kind.CHOICE),
        Row("Motion", "Word pop", "pop", Kind.NUM),
        Row("Motion", "Word rise", "rise", Kind.NUM),
        Row("Motion", "Line drop", "line_drop", Kind.NUM),
        Row("Motion", "Pop words held over", "pop_min", Kind.NUM),
        Row("Motion", "Pop length", "pop_linger", Kind.NUM),
        Row("Motion", "Fill softness", "edge", Kind.NUM),
        Row("Motion", "Glow", "glow", Kind.NUM),
        Row("Motion", "Glow every word", "word_glow", Kind.NUM),
        Row("Motion", "Glow long words", "pop_glow", Kind.NUM),
        Row("Motion", "Glow colour", "glow_tint", Kind.CHOICE),
        Row("Motion", "Depth blur", "blur", Kind.NUM),
        Row("Motion", "Beat response", "beat", Kind.NUM),
        Row("Motion", "Scroll ahead", "scroll_lead", Kind.NUM),
        Row("Motion", "Overlapping lines scroll at", "scroll_when", Kind.CHOICE),
        // The desktop shows the line's place measured up from the bottom.
        Row("Motion", "Current line position", "focus_height", Kind.NUM),
        Row("Motion", "Hide idle gaps", "hide_gaps", Kind.BOOL),
        Row("Motion", "Resume button", "resume_button", Kind.BOOL),
        Row("Background", "Background", "bg", Kind.CHOICE),
        Row("Background", "Mesh style", "mesh_style", Kind.CHOICE),
        Row("Background", "Mesh strength", "mesh_tint", Kind.NUM),
        Row("Background", "Mesh spread", "mesh_spread", Kind.NUM),
        Row("Background", "Mesh colours", "mesh_colors", Kind.INT),
        Row("Background", "Kawarp warp", "kawarp_warp", Kind.NUM),
        Row("Background", "Kawarp blur", "kawarp_blur", Kind.INT),
        Row("Background", "Kawarp saturation", "kawarp_saturation", Kind.NUM),
        Row("Background", "Kawarp zoom", "kawarp_scale", Kind.NUM),
        Row("Background", "Visualiser", "viz", Kind.NUM),
        Row("Background", "Visualiser mode", "viz_mode", Kind.CHOICE),
        Row("Background", "Visualiser dim", "viz_dim", Kind.NUM),
        Row("Background", "Visualiser on cover", "art_halo", Kind.BOOL),
        Row("Background", "Cover visualiser", "art_viz", Kind.CHOICE),
        Row("Background", "Background dim", "bg_dim", Kind.NUM),
        Row("Background", "True black", "true_black", Kind.BOOL),
        Row("Background", "Vignette", "vignette", Kind.BOOL),
        Row("Background", "Background motion", "bg_motion", Kind.NUM),
        Row("Background", "Background fade", "bg_fade", Kind.NUM),
        Row("Background", "Animated cover", "motion_art", Kind.BOOL),
        Row("Background", "View mode", "view_mode", Kind.CHOICE),
        Row("Background", "Album art panel", "panel", Kind.BOOL),
        Row("Background", "Album art side", "art_side", Kind.CHOICE),
        Row("Background", "Volume slider", "volume_bar", Kind.BOOL),
        Row("Background", "Sound quality", "show_quality", Kind.BOOL),
        Row("Background", "Status notifications", "status_pills", Kind.BOOL),
        Row("Romanisation", "Romanisation", "roman", Kind.CHOICE),
        Row("Romanisation", "Readings above", "furigana", Kind.BOOL),
        Row("Romanisation", "Use Genius", "genius_auto", Kind.BOOL),
        Row("Timing", "Interlude gap", "interlude", Kind.NUM),
        Row("Timing", "Join evenly timed syllables", "merge_ms", Kind.NUM),
        Row("Timing", "Auto timing", "auto_time", Kind.BOOL),
        Row("Timing", "Unpause hold", "unpause_mode", Kind.CHOICE),
        Row("Timing", "Auto resync", "resync", Kind.BOOL),
        Row("Troll", "Word spin", "spin", Kind.NUM),
        Row("Troll", "No gravity", "zero_g", Kind.NUM),
        Row("Troll", "Clouds", "clouds", Kind.NUM),
        Row("Troll", "Float away", "float_up", Kind.NUM),
        Row("Troll", "Off by one", "off_by_one", Kind.NUM),
        Row("Troll", "Lost scrolling", "searching", Kind.NUM),
        Row("Troll", "Peppers", "peppers", Kind.NUM),
        Row("Troll", "Jelly lines", "jelly", Kind.NUM),
        Row("Troll", "Periodic table", "periodic", Kind.CHOICE),
    )

    /** The desktop's older labels, still read (`SHARE_OLD_LABELS`). */
    private val OLD_LABELS = mapOf("sync makers' faces" to "Sync makers' profile pictures")

    private fun num(v: Double): String {
        val r = Math.round(v * 10000) / 10000.0
        return if (r == Math.floor(r) && !r.isInfinite()) r.toLong().toString() else r.toString()
    }

    /** This phone's look as the desktop's settings text. */
    fun copy(set: Settings): String {
        val all = set.all()
        return ROWS.groupBy { it.section }.mapNotNull { (section, rows) ->
            val got = rows.mapNotNull { r ->
                var v = all[r.key] ?: return@mapNotNull null
                if (r.key == "focus_height") v = 1.0 - (v as Number).toDouble()
                val shown = when (r.kind) {
                    Kind.BOOL -> if (v == true) "on" else "off"
                    Kind.NUM, Kind.INT -> num((v as? Number)?.toDouble() ?: return@mapNotNull null)
                    Kind.CHOICE -> Presets.toDesktop(r.key, v).second.toString()
                }
                "${r.label}: $shown"
            }
            if (got.isEmpty()) null else "[$section] " + got.joinToString("; ")
        }.joinToString("; ")
    }

    /** Whether [text] looks like settings text rather than a JSON backup. */
    fun looksLike(text: String) = !text.trimStart().startsWith("{") && text.contains(':')

    /** Settings text (the desktop's, or this phone's) set here; how many settings it set. */
    fun paste(set: Settings, text: String): Int {
        val byLabel = ROWS.associateBy { it.label.lowercase() } +
            OLD_LABELS.mapNotNull { (old, now) -> ROWS.firstOrNull { it.label == now }?.let { old to it } }
        val clean = Regex("\\[[^\\]\\n]*\\]").replace(text.take(20000), ";")
        var n = 0
        for (piece in clean.split(';', '\n')) {
            val at = piece.indexOf(':')
            if (at < 0) continue
            val r = byLabel[piece.substring(0, at).trim().lowercase()] ?: continue
            val raw = piece.substring(at + 1).trim()
            val value: Any = when (r.kind) {
                Kind.BOOL -> when (raw.lowercase()) { "on" -> true; "off" -> false; else -> continue }
                Kind.NUM -> raw.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?.let { if (r.key == "focus_height") 1.0 - it else it } ?: continue
                Kind.INT -> raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { Math.round(it).toInt() } ?: continue
                Kind.CHOICE -> Presets.fromDesktop(desktopKey(r.key), raw).second as? String ?: continue
            }
            set.put(r.key, if (value is Double && set.all()[r.key] is Float) value.toFloat() else value)
            n++
        }
        return n
    }

    private fun desktopKey(key: String) = Presets.toDesktop(key, null).first
}
