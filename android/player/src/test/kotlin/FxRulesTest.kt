package lyrics.player

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which preset a song gets by itself, as the desktop's fx_control picks it. */
class FxRulesTest {
    private val rules = listOf(FxRule("artist", "Björk", "Vocal"), FxRule("genre", "Rock", "Rock"), FxRule("genre", "k-pop", "Pop"), FxRule("artist", "Gone", "Deleted"))
    private val songs = mapOf(fxSongKey("Hyperballad", "Björk") to "Late night")
    private fun pick(t: String, a: String, g: String = "") = fxPicked(t, a, g, songs, rules) { it in FX_PRESETS }

    @Test
    fun aSongThenItsGenreThenItsArtist() {
        assertEquals("Late night", pick(" hyperballad ", "BJÖRK", "Rock"))
        assertEquals("Rock", pick("Army of Me", "Björk", "rock"))
        assertEquals("Vocal", pick("Army of Me", "Someone, Björk"))
        assertEquals("Pop", pick("x", "y", "Dance/K-Pop"))
        assertEquals("", pick("x", "y", "Indie Rock"))
        assertEquals("", pick("x", "Gone"), "a preset that is no longer there")
    }
}
