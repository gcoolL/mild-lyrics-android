package lyrics.sources

import kotlin.test.Test
import kotlin.test.assertEquals

/** QQ's cipher against one real block the desktop already answered for. */
class QrcDesTest {
    @Test fun matchesTheDesktopOnARealBlock() {
        val input = hex("96e2f060ad2172fe")
        // Taken from the desktop, pass by pass, on the first block of a real
        // QRC payload. The platform's own DES gives 86e8b12dac89abe7 here,
        // which is how it was established that QQ's is a different cipher.
        assertEquals("09992990799bed15",
            qrcDes(input, "!@#)(NHL".toByteArray(Charsets.ISO_8859_1), true).hex())
        assertEquals("44106358cbaed0b7",
            qrcDes(hex("09992990799bed15"), "123ZXC!@".toByteArray(Charsets.ISO_8859_1), false).hex())
        // The third pass leaves a zlib header, which is the point of all this.
        assertEquals("789c55565b6b1b57",
            qrcDes(hex("44106358cbaed0b7"), "!@#)(*\$%".toByteArray(Charsets.ISO_8859_1), true).hex())
    }

    private fun hex(s: String) = ByteArray(s.length / 2) {
        ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte()
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
