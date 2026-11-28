package lyrics.app

import kotlinx.serialization.json.*
import lyrics.viewer.Settings

/**
 * Every setting except the Genius token, as one JSON object -- written as the
 * desktop's gui.json writes it (its names, its spellings, its presets as an
 * object), so the file opens in either app.
 */
fun backup(set: Settings): String {
    val out = buildJsonObject {
        for ((k0, v0) in set.all().toSortedMap()) {
            if (k0 == "genius_token" || k0 == "presets") continue
            val (k, v) = lyrics.viewer.Presets.toDesktop(k0, v0)
            when (v) {
                is Boolean -> put(k, v)
                is Number -> put(k, v)
                is String -> put(k, v)
                else -> {}
            }
        }
        val mine = lyrics.viewer.Presets.mineForDesktop(set)
        if (mine.length() > 0) put("presets", Json.parseToJsonElement(mine.toString()))
    }
    return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), out)
}

/** Read a backup (or the desktop's gui.json) back in; how many settings it set. */
fun restore(set: Settings, text: String): Int {
    val o = Json.parseToJsonElement(text).jsonObject
    var n = 0
    for ((k, v) in o) {
        // The desktop's own presets come as an object; the phone's own backup
        // carries them as one string, which the line below takes as it is.
        if (k == "presets" && v is JsonObject) {
            n += lyrics.viewer.Presets.merge(set, org.json.JSONObject(v.toString()))
            continue
        }
        // Whose syncs to prefer or refuse: a list on the desktop, kept here as
        // that same list's text. Skipped as "not a plain value", they were lost.
        if ((k == "people_skip" || k == "people_pick") && v is kotlinx.serialization.json.JsonArray) {
            set.put(k, v.toString()); n++; continue
        }
        if (k == "genius_token" || v !is JsonPrimitive) continue
        // A laptop's "save power below 100%" (always, off the charger) would
        // keep a phone saving all day: the phone keeps its own.
        if (k == "battery_below" && (v.doubleOrNull ?: 0.0) >= 100.0) continue
        val value: Any? = when {
            v.booleanOrNull != null && !v.isString -> v.boolean
            v.intOrNull != null && !v.isString && !v.content.contains('.') -> v.int
            v.doubleOrNull != null && !v.isString -> v.double
            else -> v.content
        }
        // The desktop's own names for a few of them, and its "white" for off.
        val (key, v2) = lyrics.viewer.Presets.fromDesktop(k, value)
        // A number for a whole-number knob stays whole, or its getter throws.
        set.put(key, if (v2 is Int && set.all()[key] is Float) v2.toFloat() else v2)
        n++
    }
    return n
}

