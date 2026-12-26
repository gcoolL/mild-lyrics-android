package lyrics.viewer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import lyrics.render.Amll
import lyrics.render.Face
import lyrics.render.GlowCache
import lyrics.render.Line
import lyrics.render.LineCache
import lyrics.syllables.Piece
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The amll column through the app's OWN settings, as a phone that has touched
 * none of them has it: a held word bends whole, and a syllable never on its
 * own. Every other test hands the renderer a view of its own making, which is
 * how a setting that lit single syllables was on in the app and off in all of
 * them.
 */
class WordEmphasisTest {

    private class Prefs(val held: MutableMap<String, Any?>) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = held
        @Suppress("UNCHECKED_CAST") private fun <T> of(k: String?, d: T): T = if (k in held) held[k] as T else d
        override fun getString(k: String?, d: String?) = of(k, d)
        override fun getStringSet(k: String?, d: MutableSet<String>?) = of(k, d)
        override fun getInt(k: String?, d: Int) = of(k, d)
        override fun getLong(k: String?, d: Long) = of(k, d)
        override fun getFloat(k: String?, d: Float) = of(k, d)
        override fun getBoolean(k: String?, d: Boolean) = of(k, d)
        override fun contains(k: String?) = k in held
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit() = object : SharedPreferences.Editor {
            private fun put(k: String?, v: Any?) = apply { held[k!!] = v }
            override fun putString(k: String?, v: String?) = put(k, v)
            override fun putStringSet(k: String?, v: MutableSet<String>?) = put(k, v)
            override fun putInt(k: String?, v: Int) = put(k, v)
            override fun putLong(k: String?, v: Long) = put(k, v)
            override fun putFloat(k: String?, v: Float) = put(k, v)
            override fun putBoolean(k: String?, v: Boolean) = put(k, v)
            override fun remove(k: String?) = apply { held.remove(k) }
            override fun clear() = apply { held.clear() }
            override fun commit() = true
            override fun apply() {}
        }
    }

    private class Ruler : Paint() {
        override fun measureText(text: String): Float = 10f * text.length
        override fun getRunAdvance(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int,
                                   isRtl: Boolean, offset: Int): Float = 10f * (offset - start)
        override fun getTextSize() = 10f
        override fun getFontMetrics(): FontMetrics = FontMetrics().apply {
            ascent = -8f; descent = 2f; leading = 0f; top = -8f; bottom = 2f
        }
    }

    /** What is drawn, as text: a word that bends is drawn a letter at a time. */
    private class Seen : Canvas() {
        val texts = mutableListOf<String>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { texts.add(text) }
    }

    private fun settings(vararg kept: Pair<String, Any?>): Pair<Settings, Prefs> {
        val prefs = Prefs(mutableMapOf(*kept))
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            override fun getApplicationContext(): Context = this
        }
        return Settings(ctx) to prefs
    }

    private fun drawnAt(set: Settings, pos: Double, vararg syls: Triple<String, Double, Double>): List<String> {
        val f = Face(Ruler())
        val view = ColumnView(f, f, f, f, f, 1f, LineCache(1 shl 20), GlowCache(), 10f, mutableMapOf(), set)
        view.lines = listOf(Line(0, syls.joinToString("") { it.first }, background = false, opposite = false,
            start = syls.first().second, end = syls.last().third,
            syls = syls.map { (t, s, e) -> Piece(s, e, t.trimEnd(), part = !t.endsWith(" ")) }, roman = emptyList()))
        view.lyricWidth = 380f
        view.height = 800
        view.position = pos
        view.sounding = listOf(0)
        view.says = 0
        view.acts[0] = 1f
        val seen = Seen()
        val amll = Amll(view)
        // Twice: a new song flies in from below the window on its first frame.
        for (k in 0..400) { view.now = k * 0.05; seen.texts.clear(); amll.paint(seen, 0f, 380f, 800, pos) }
        return seen.texts
    }

    @Test
    fun aQuickWordWithOneLongerSyllableStaysWhole() {
        val (set, _) = settings("renderer" to "amll", "pop" to 1f)
        // "can" is past the 0.3s a syllable once needed; "candle" is not a held word.
        val got = drawnAt(set, 0.15, Triple("can", 0.0, 0.31), Triple("dle ", 0.31, 0.38), Triple("lit", 0.38, 0.6))
        assertTrue(got.isNotEmpty(), "nothing was drawn")
        assertFalse(got.any { it.length == 1 }, "a syllable bent on its own: $got")
    }

    @Test
    fun aHeldWordBendsWhole() {
        val (set, _) = settings("renderer" to "amll", "pop" to 1f)
        // Only the first syllable is being sung; the whole word is the note.
        val got = drawnAt(set, 0.5, Triple("gol", 0.0, 0.9), Triple("den ", 0.9, 1.8), Triple("day", 1.8, 2.0))
        assertTrue("goldn".all { it.toString() in got }, "only part of the word bent: $got")
        assertTrue("day" in got, "the next word bent too: $got")
    }

    @Test
    fun theOldSyllableSettingIsForgotten() {
        val (set, prefs) = settings("syll_hold" to 0.3f, "pop" to 1f)
        assertFalse("syll_hold" in prefs.held)
        assertEquals(1f, set.pop)
        assertFalse(knobsOf(set).any { it.key == "syll_hold" })
    }
}
