package lyrics.viewer

import java.io.File
import kotlin.test.*

/** Fonts by name, as the desktop's Font setting takes them (local_fonts.split_font, font_key, face_of). */
class FontFindTest {
    @Test fun namesAndWeights() {
        assertEquals("Outfit" to 900, FontFind.split("Outfit:900"))
        assertEquals("Outfit" to 900, FontFind.split("Outfit Black"))
        assertEquals("Poppins" to 600, FontFind.split("Poppins:semibold"))
        assertEquals("Poppins" to null, FontFind.split("  Poppins "))
        assertEquals("SF Pro Rounded" to null, FontFind.split("SF Pro Rounded"))
        assertEquals("Outfit" to 100, FontFind.split("Outfit:50"))
        assertEquals("" to null, FontFind.split(""))
        assertEquals("satoshi", FontFind.key("Satoshi Variable"))
        assertEquals("commitmono", FontFind.key("Commit Mono"))
    }

    @Test fun readsAFontsOwnName() {
        val f = File("../../app/src/main/assets/fonts/Outfit.ttf").takeIf { it.isFile }
            ?: File("src/main/assets/fonts/Outfit.ttf").takeIf { it.isFile } ?: return
        val b = f.readBytes()
        assertTrue(FontFind.isFont(b))
        val face = FontFind.faceOf(b)
        assertNotNull(face)
        assertEquals("Outfit", face.family)
        assertTrue(face.variable)
        assertFalse(FontFind.isFont(ByteArray(5000)))
        assertNull(FontFind.faceOf(ByteArray(100)))
    }

    /** MILD_LIVE_FONTS=1: fetches as the desktop does (needs the network). */
    @Test fun fetchesByName() {
        if (System.getenv("MILD_LIVE_FONTS") != "1") return
        val dir = kotlin.io.path.createTempDirectory("fonts").toFile()
        for (name in listOf("Poppins", "Outfit", "Satoshi")) {
            val t = System.nanoTime()
            val got = FontFind.fetch(dir, name, null)
            println("LIVE: $name -> ${got?.name} ${got?.length()} bytes, ${(System.nanoTime() - t) / 1_000_000} ms, " +
                    "family ${got?.let { FontFind.faceOf(it.readBytes())?.family }}")
            assertNotNull(got, name)
        }
        assertNull(FontFind.fetch(dir, "Surely No Font Has This Name Qx", null))
    }
}
