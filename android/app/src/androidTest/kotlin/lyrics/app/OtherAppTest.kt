package lyrics.app

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Collections

/** Another app's song, with this app away: scrobbled only where that is turned on, and never in the history. */
@UnstableApi
class OtherAppTest {
    @Test fun onlyWhereTurnedOn() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(c)).use { it.readBytes() }
        val prefs = ctx.getSharedPreferences("mild-lastfm", Context.MODE_PRIVATE); val was = prefs.all
        val said = Collections.synchronizedList(mutableListOf<Map<String, String>>())
        val other = ComponentName(inst.context.packageName, OtherPlayer::class.java.name).flattenToString()
        fun wait(what: String, secs: Int, ok: () -> Boolean) {
            val end = System.nanoTime() + secs * 1_000_000_000L
            while (System.nanoTime() < end) { if (ok()) return; Thread.sleep(100) }
            throw AssertionError("timed out: $what; said $said")
        }
        fun scrobbles() = said.count { it["method"] == "track.scrobble" }
        try {
            LastFm.stand = { said.add(it); "{}" }
            for (on in listOf(false, true)) {
                shell("am start -n ${ctx.packageName}/${MainActivity::class.java.name}")
                wait("the app in front", 20) { Follow.get(ctx).driven() }
                Thread.sleep(1500)
                assumeTrue("lookups are agreed to here", !Sends.held)
                prefs.edit().clear().putString("user", "nobody").putString("key", "test").putBoolean("others", on).putBoolean("names", false).commit()
                val title = "Other-$on-${System.currentTimeMillis() % 100000}"
                shell("am start -n $other --es title $title")
                wait("away", 5) { !Follow.get(ctx).visible }
                // Really there and playing, or the "off" half would prove nothing.
                wait("the other app plays", 8) { Follow.get(ctx).nowPlaying.read()?.let { it.meta.title == title && it.status == "Playing" } == true }
                if (on) wait("scrobbled", 35) { scrobbles() == 1 } else { Thread.sleep(27_000); check(said.isEmpty()) { said } }
                check(Heard.get(ctx).log().none { it.title == title })
                shell("am start -n $other")
            }
            check(said.last()["artist[0]"] == "Somebody") { said }
        } finally {
            shell("am start -n $other")
            LastFm.get(ctx).signOut(); Thread.sleep(500); LastFm.stand = null
            prefs.edit().clear().apply { for ((k, v) in was) if (v is String) putString(k, v) else if (v is Boolean) putBoolean(k, v) }.commit()
        }
    }
}
