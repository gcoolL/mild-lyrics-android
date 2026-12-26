package lyrics.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The end of a song, told to the sound section again and again: a step before it in the chain (the
 * one that trims an MP3's padding) says so on every round, and each was taken for a new end, so the
 * last song never ended and one of another format never began.
 */
class FxEndTest {
    @After fun off() = FxSound.set(FxState(), "off")

    private fun framesOut(state: FxState): Int {
        FxSound.set(state, "off")
        val p = FxProcessor { null }
        p.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        p.flush()
        val n = 44100
        val song = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until n * 2) song.putShort((i % 2000).toShort())
        song.flip()
        var out = 0
        p.queueInput(song); out += p.output.remaining()
        var rounds = 0
        while (!p.isEnded && rounds < 50) {
            rounds++
            p.queueEndOfStream()
            p.queueInput(AudioProcessor.EMPTY_BUFFER)
            out += p.output.remaining()
        }
        assertTrue("never ended", p.isEnded)
        p.queueEndOfStream()
        assertTrue("ended, then not", p.isEnded)
        return out / 4
    }

    @Test fun endsOnce() {
        assertEquals("off", 44100, framesOut(FxState()))
        assertEquals("on", 44100, framesOut(FxState(on = true, bands = List(10) { 3.0 }, comp = 0.5)))
    }
}
