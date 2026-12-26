package lyrics.player

import android.util.Log
import kotlin.test.Test

/** Not a check of its own: a stand-in speaker on this network for [SECS] seconds, to cast to from the app by hand. Its log says what it was asked. */
class StandInSpeaker {
    @Test fun stands() {
        val secs = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("secs")?.toInt() ?: return
        val ip = java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.first { it is java.net.Inet4Address && it.isSiteLocalAddress }.hostAddress!!
        val f = FakeSpeaker(ip, "Living Room", announce = true)
        val end = System.nanoTime() + secs * 1_000_000_000L
        var n = 0; var size = -1
        while (System.nanoTime() < end) {
            while (n < f.did.size) Log.i("StandIn", "asked ${f.did[n++]}")
            if (f.fetched.size != size) { size = f.fetched.size; Log.i("StandIn", "fetched $size bytes of ${f.type}, md5 ${java.security.MessageDigest.getInstance("MD5").digest(f.fetched).joinToString("") { "%02x".format(it) }}, ${f.meta.replace("\n", "").take(700)}") }
            Thread.sleep(100)
        }
        f.close()
    }
}
