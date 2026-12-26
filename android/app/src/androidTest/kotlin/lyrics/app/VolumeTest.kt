package lyrics.app

import android.media.AudioManager
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The volume a paired device sets (Mild Connect) is the phone's, and stays. */
@UnstableApi
class VolumeTest {
    @Test fun setFromAfar() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val audio = inst.targetContext.getSystemService(AudioManager::class.java)
        val was = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        lateinit var q: Queue
        inst.runOnMainSync { q = Queue(inst.targetContext); q.connect() }
        try {
            Thread.sleep(1500)                          // the player is up, and its fades run
            for (v in listOf(0.2f, 1f, 0.6f, 0f)) {
                inst.runOnMainSync { q.volume = v }
                Thread.sleep(700)
                assertEquals(v, audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / most, 0.5f / most + 0.01f)
                inst.runOnMainSync { assertEquals(v, q.volume, 0.5f / most + 0.01f) }
            }
            inst.runOnMainSync { q.volume = 0.001f }
            assertTrue("quiet is not silent", audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 1)
        } finally { audio.setStreamVolume(AudioManager.STREAM_MUSIC, was, 0); inst.runOnMainSync { q.release() } }
    }
}
