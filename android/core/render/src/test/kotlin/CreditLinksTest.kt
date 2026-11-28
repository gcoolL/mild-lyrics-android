package lyrics.render

import kotlin.test.Test
import kotlin.test.assertEquals

/** Where a credit's links land in its row: whole names only, a repeat taking the next one. */
class CreditLinksTest {
    @Test
    fun findsWholeNamesOnly() {
        val row = "Made by Garyson, Gary · Uploaded by Gary"
        val got = linkCuts(row, listOf("Gary" to "https://a", "Gary" to "https://b", "Nobody" to "https://c"))
        assertEquals(listOf(Triple("Gary", "https://a", 17), Triple("Gary", "https://b", 36)), got)
    }

    @Test
    fun skipsLinksWithoutAPage() {
        assertEquals(emptyList(), linkCuts("Made by gc", listOf("gc" to "")))
    }
}
