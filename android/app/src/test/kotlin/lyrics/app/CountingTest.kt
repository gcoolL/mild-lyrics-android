package lyrics.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Whose songs are counted while the app's screen is away. */
class CountingTest {
    private val me = "com.mildlyrics"; private val yt = "com.google.android.youtube"

    @Test fun ownSongsAlways() {
        assertTrue(Counting.worth(listOf(me), me, others = false))
        assertTrue(Counting.worth(listOf(yt, me), me, others = false))
    }

    @Test fun otherAppsOnlyWhereTurnedOn() {
        assertFalse(Counting.worth(listOf(yt), me, others = false))
        assertTrue(Counting.worth(listOf(yt), me, others = true))
        assertFalse(Counting.worth(emptyList(), me, others = true))
    }
}
