package lyrics.player

import androidx.media3.common.C
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A finished song whose next one never loaded is gone past; anything still sounding is not. */
class RanOutTest {
    @Test fun over() {
        assertTrue(Station.ranOut(43_000, 40_000, 0))
        assertFalse("still sounding", Station.ranOut(39_000, 40_000, 1_000))
        assertFalse("only just over: the next one starts by itself", Station.ranOut(40_300, 40_000, 0))
        assertFalse("longer than its file says", Station.ranOut(43_000, 40_000, 9_000))
        assertFalse("a radio station", Station.ranOut(43_000, C.TIME_UNSET, 0))
    }
}
