package lyrics.app

import android.content.Context
import lyrics.syllables.Row

/**
 * Romanisations fixed by hand, one line at a time -- the desktop's "Edit
 * romanisation" (Shift+R). Kept per song and per line TEXT, so a chorus fixed
 * once is fixed every time it comes round.
 */
class RomanFixes(context: Context) {
    private val prefs = context.getSharedPreferences("mild-roman", Context.MODE_PRIVATE)

    private fun key(song: String, text: String) = song + "\u0001" + text.trim()

    fun get(song: String, text: String): String? = prefs.getString(key(song, text), null)

    fun set(song: String, text: String, roman: String) {
        prefs.edit().apply { if (roman.isEmpty()) remove(key(song, text)) else putString(key(song, text), roman) }.apply()
    }

    fun apply(song: String, rows: List<Row>): List<Row> = rows.map { r ->
        get(song, r.text)?.let { r.copy(textRoman = it, sylsRoman = emptyList()) } ?: r
    }
}
