package lyrics.app

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.content.ComponentName
import android.content.Context
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import lyrics.media.MildNotificationListener
import org.junit.Test
import org.junit.runner.RunWith

/** Not an assertion -- a measurement of what the framework actually reports. */
@RunWith(AndroidJUnit4::class)
class ProbeTest {

    @Test fun whatDoesPlaybackStateSayOverTime() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val session = MediaSession(ctx, "probe")
        session.isActive = true
        val set = SystemClock.elapsedRealtime()
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Probe")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000).build())
        session.setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 65_000, 1.0f, set).build())

        val mgr = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val who = ComponentName(ctx, MildNotificationListener::class.java)

        repeat(4) { n ->
            Thread.sleep(400)
            val c: MediaController? = mgr.getActiveSessions(who)
                .firstOrNull { it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) == "Probe" }
            val ps = c?.playbackState
            Log.i("PROBE", "n=$n set=$set now=${SystemClock.elapsedRealtime()} " +
                "pos=${ps?.position} updateTime=${ps?.lastPositionUpdateTime} " +
                "speed=${ps?.playbackSpeed} state=${ps?.state}")
        }
        session.isActive = false
        session.release()
    }
}
