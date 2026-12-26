package lyrics.connect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** A device's id stays its own when its settings are carried to another device. */
class OwnIdTest {
    @Test fun keptOnItsOwnDevice() {
        assertEquals("aa", ownId("aa", "phone", "phone"))
        assertEquals("aa", ownId("aa", "", "phone"))       // from before the mark
        assertEquals("aa", ownId("aa", "phone", ""))       // the phone does not say
    }

    @Test fun newOnAnother() {
        val id = ownId("aa", "phone", "new phone")
        assertNotEquals("aa", id); assertEquals(16, id.length)
        assertEquals(16, ownId(null, "", "phone").length)
    }
}
