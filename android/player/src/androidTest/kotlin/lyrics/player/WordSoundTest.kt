package lyrics.player

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * One word cut out of a song in every kind of file, against the samples the file was made from.
 * The files are made by hand and pushed to /data/local/tmp/words (song.s16: mono at 48 kHz, and song.*);
 * without them there is nothing to check.
 */
class WordSoundTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun cutsTheWordItWasGiven() {
        val dir = File("/data/local/tmp/words")
        val raw = File(dir, "song.s16").takeIf { it.canRead() }?.readBytes() ?: return
        val song = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val said = StringBuilder()
        var wrong = false
        val keep = File(ctx.cacheDir, "song.pcm")
        for (f in dir.listFiles()!!.filter { it.name != "song.s16" }.sorted()) {
          val t0 = System.nanoTime()
          val heard = hear(ctx, Uri.fromFile(f), keep)
          said.append("\n${f.name}: heard in ${(System.nanoTime() - t0) / 1_000_000} ms")
          val sound = assertNotNull(heard.sound, f.name)
          for ((from, to) in listOf(0.1 to 0.4, 20.0 to 20.42, 41.3 to 41.5)) {
            val got = assertNotNull(WordSound.cut(sound, from, to), f.name)
            val n = got.size / 2
            // Where in the song these samples fit best, 60 ms either way.
            var best = -2.0; var at = 0
            for (d in -2880..2880) {
                var xy = 0.0; var xx = 0.0; var yy = 0.0
                val s = (from * 48000).toInt() + d
                for (i in 200 until n - 200 step 3) {
                    if (s + i !in 0 until song.limit()) continue
                    val x = got[2 * i].toDouble(); val y = song.get(s + i) / 32768.0
                    xy += x * y; xx += x * x; yy += y * y
                }
                val c = xy / Math.sqrt(xx * yy + 1e-12)
                if (c > best) { best = c; at = d }
            }
            val ok = sound.rate == 48000 && abs(n - (to - from) * 48000) <= 1 && abs(at) <= 2 && best > 0.8
            if (!ok) wrong = true
            said.append("\n${f.name} at $from: ${n / 48.0} ms at ${sound.rate}, ${at / 48.0} ms late, like it by ${"%.3f".format(best)}${if (ok) "" else "  <-- WRONG"}")
          }
        }
        keep.delete()
        android.util.Log.i("WordSoundTest", said.toString())
        assertTrue(!wrong, said.toString())
    }
}
