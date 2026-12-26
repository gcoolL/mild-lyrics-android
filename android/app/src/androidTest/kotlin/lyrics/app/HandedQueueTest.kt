package lyrics.app

import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** A queue handed over by a paired device (Mild Connect): what its autoplay had added is autoplay's here. */
@UnstableApi
class HandedQueueTest {
    @Test fun autoplaysSongsAreMarked() {
        val inst = InstrumentationRegistry.getInstrumentation()
        lateinit var q: Queue
        inst.runOnMainSync { q = Queue(inst.targetContext); q.connect() }
        var was = true
        try {
            inst.runOnMainSync {
                was = q.autoplay; q.autoplay = false
                val songs = listOf("Playing", "By Hand", "Found", "Found Too").map { q.trackForRow(it, "Nobody At All", "", 200.0, "", "", "") }
                q.playList(songs, 0, false, here = true, auto = songs.drop(2).map { it.id }.toSet())
            }
            Thread.sleep(1200)
            inst.runOnMainSync {
                assertEquals(listOf("By Hand" to false, "Found" to true, "Found Too" to true), q.upNext.map { it.title to q.isAuto(it.id) })
                q.setPlaying(false)
            }
        } finally { inst.runOnMainSync { q.autoplay = was; q.release() } }
    }
}
