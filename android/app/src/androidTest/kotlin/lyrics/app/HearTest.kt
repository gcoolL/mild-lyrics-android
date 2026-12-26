package lyrics.app

import android.content.Intent
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * "What's playing around you?" from the button to the name, with sound of our own where the
 * microphone's comes in: `files/mic<n>.raw` (16 kHz, mono, 16 bit) for each n of `-e songs 0,1`.
 * Asks Shazam itself, so it is only run by hand. What it named is in the log under "HearTest".
 */
class HearTest {
    private class FileMic(f: File) : Recognise.Mic {
        private val all = f.readBytes(); private var at = 0; private val t0 = System.nanoTime()
        override fun read(buf: ShortArray, n: Int): Int {
            val m = minOf(n, (all.size - at * 2) / 2)
            for (i in 0 until m) buf[i] = ((all[(at + i) * 2].toInt() and 255) or (all[(at + i) * 2 + 1].toInt() shl 8)).toShort()
            at += m
            val due = at * 1000L / 16000 - (System.nanoTime() - t0) / 1_000_000
            if (due > 0) Thread.sleep(due)
            return m
        }
        override fun close() {}
    }

    @Test fun hears() {
        val songs = InstrumentationRegistry.getArguments().getString("songs").orEmpty().split(",").filter { it.isNotBlank() }
        assumeTrue("run by hand with -e songs", songs.isNotEmpty())
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(3000)
        for ((k, n) in songs.withIndex()) {
            if (k > 0) Thread.sleep(20_000)
            val f = File(ctx.filesDir, "mic$n.raw")
            Recognise.openMic = { FileMic(f) }
            Recognise.around = null
            val t = System.nanoTime()
            inst.runOnMainSync { Recognise.wanted++ }
            Thread.sleep(500)
            while (Recognise.busy) Thread.sleep(50)
            Thread.sleep(300)
            val secs = (System.nanoTime() - t) / 1e9
            val a = Recognise.around
            Log.i("HearTest", "$n after %.1f s: ".format(secs) + (a?.let { "${it.title} by ${it.artist}, now at %.2f, began at %.2f".format(it.at(), it.offset) } ?: "nothing (${Pills.now?.text})"))
            Thread.sleep(1500)
        }
    }
}
