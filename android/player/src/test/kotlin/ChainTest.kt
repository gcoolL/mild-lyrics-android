package lyrics.player

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The sound chain against the desktop's `enhancer.py` and its ffmpeg filters (tools/dump_fx.py). */
class ChainTest {
    private val golden: JSONObject? by lazy {
        val f = File("src/test/resources/goldens/fx.json")
        if (f.isFile) JSONObject(f.readText()) else { println("  -- no fx.json; run tools/dump_fx.py"); null }
    }
    private val hrir by lazy { Hrir.of(File("src/main/res/raw/kemar_crossfeed_48k.wav").readBytes()) }

    private fun floats(s: String): FloatArray {
        val b = ByteBuffer.wrap(Base64.getDecoder().decode(s)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    private fun state(o: JSONObject) = FxState.of(o).copy(on = true)

    /** [x] through a chain of its own, its first frame out at LOOK; [change] comes at block 12. */
    private fun run(rate: Int, x: FloatArray, s: FxState, change: FxState?, space: String, room: Pair<DoubleArray, DoubleArray>?): Pair<DoubleArray, DoubleArray> {
        val c = Chain(rate, hrir) { k, r -> if (k == "off") null else room ?: roomIr(k, r) }
        c.set(s, space, now = true)
        val n = x.size / 2
        val l = DoubleArray(n); val r = DoubleArray(n)
        for (b in 0 until n / BLOCK) {
            if (change != null && b == 12) c.set(change)
            val a = DoubleArray(BLOCK) { x[2 * (b * BLOCK + it)].toDouble() }
            val d = DoubleArray(BLOCK) { x[2 * (b * BLOCK + it) + 1].toDouble() }
            c.block(a, d)
            a.copyInto(l, b * BLOCK); d.copyInto(r, b * BLOCK)
        }
        return l to r
    }

    @Test
    fun soundsAsTheDesktopDoes() {
        val g = golden ?: return
        val rate = g.getInt("rate")
        val x = floats(g.getString("x"))
        val room = g.getJSONArray("room").let { a -> floats(a.getString(0)).map { it.toDouble() }.toDoubleArray() to
            floats(a.getString(1)).map { it.toDouble() }.toDoubleArray() }
        val faults = ArrayList<String>()
        for (c in g.getJSONArray("cases").let { a -> List(a.length()) { a.getJSONObject(it) } }) {
            val space = c.optString("space", "off")
            var inp = x
            if (c.optBoolean("mono")) inp = FloatArray(x.size) { x[it - it % 2] }
            if (c.optBoolean("quiet")) inp = FloatArray(x.size) { (x[it].toDouble() * 0.3).toFloat() }
            val (l, r) = run(rate, inp, state(c.getJSONObject("state")), c.optJSONObject("change")?.let(::state), space, room)
            val want = floats(c.getString("out"))
            // The desktop's chain holds a block more than this one; ffmpeg's filters hold nothing back.
            val late = if (space == "off") BLOCK else -LOOK
            var worst = 0.0
            for (i in l.indices) {
                val k = i + late
                if (k !in l.indices || space != "off" && i < LOOK) continue
                worst = maxOf(worst, abs(l[i] - want[2 * k]), abs(r[i] - want[2 * k + 1]))
            }
            println("  ${c.getString("name")}: off by ${"%.1e".format(worst)} at most")
            if (worst > 2e-6) faults.add("${c.getString("name")}: $worst")
        }
        assertEquals(emptyList(), faults)
    }

    @Test
    fun readsTheDesktopsPresetsAndCurve() {
        val g = golden ?: return
        fun list(a: JSONArray) = List(a.length()) { a.getDouble(it) }
        assertEquals(list(g.getJSONArray("to15")), resampled(listOf(6.0, 5.0, 4.0, 2.0, 0.0, 0.0, 1.0, -2.0, 3.0, 1.0), 15))
        val want = g.getJSONObject("presets")
        assertEquals(want.keys().asSequence().toSet(), FX_PRESETS.keys)
        for ((name, s) in FX_PRESETS) assertEquals(FxState.of(want.getJSONObject(name)), s, name)
        assertEquals(FX_PRESETS["Classical"], FxState.of(FX_PRESETS["Classical"]!!.json()), "there and back")
        val curve = responseOf(FxState(bands = List(5) { listOf(1.0, -2.0, 3.0) }.flatten(), bass = 5.0, clarity = 4.0), 64)
        list(g.getJSONArray("response")).forEachIndexed { i, v -> assertTrue(abs(v - curve[i]) < 1e-3, "$i: ${curve[i]}, wanted $v") }
    }

    // ---- the stream around it: every frame out in its place --------------------

    private val rate = 44100
    private fun song(n: Int) = DoubleArray(n) { 0.3 * sin(2 * PI * 70 * it / rate) + 0.1 * sin(2 * PI * 1900 * it / rate) }
    private val boost = FxSound.Want(FxState(on = true, bass = 9.0, width = 1.4), "off")
    private val none = FxSound.Want(null, "off")

    private fun FxStream.all(x: DoubleArray, from: Int, to: Int, want: FxSound.Want, into: ArrayList<Double>) {
        for (i in from until to) feed(x[i], x[i] * 0.7, want)
        for (i in 0 until outN) into.add(outL[i])
        take()
    }

    private fun FxStream.last(into: ArrayList<Double>) { end(); for (i in 0 until outN) into.add(outL[i]); take() }

    private fun whole(x: DoubleArray, want: FxSound.Want): List<Double> {
        val s = FxStream(rate) { hrir }.also { it.flush(false, want) }
        return ArrayList<Double>().also { s.all(x, 0, x.size, want, it); s.last(it) }
    }

    @Test
    fun givesBackEveryFrame() {
        val x = song(30_011)
        assertEquals(x.toList(), whole(x, none), "off is exactly the song")
        val flat = whole(x, FxSound.Want(FxState(on = true), "off"))
        assertEquals(x.size, flat.size)
        assertTrue(x.indices.all { abs(flat[it] - x[it]) < 1e-12 }, "flat is the song too, in its place")
        assertEquals(x.size, whole(x, boost).size)
        assertEquals(x.size, whole(x, FxSound.Want(null, "spatial")).size)
        assertEquals(400, whole(song(400), boost).size, "a song shorter than a block")
    }

    @Test
    fun goesOverAGaplessJoinWithoutAStep() {
        val x = song(60_000)
        val one = whole(x, boost)
        val cut = 33_333
        val s = FxStream(rate) { hrir }.also { it.flush(false, boost) }
        val two = ArrayList<Double>()
        s.all(x, 0, cut, boost, two); s.last(two)
        assertEquals(cut, two.size)
        s.flush(true, boost)
        s.all(x, cut, x.size, boost, two); s.last(two)
        assertEquals(x.size, two.size)
        val worst = x.indices.maxOf { abs(one[it] - two[it]) }
        println("  a join: off by ${"%.1e".format(worst)} from the same song in one piece")
        assertTrue(worst < 1e-3)
    }

    @Test
    fun turnsOnAndOffWithoutAStep() {
        val x = song(80_000)
        val s = FxStream(rate) { hrir }.also { it.flush(false, none) }
        val got = ArrayList<Double>()
        s.all(x, 0, 20_000, none, got)
        s.all(x, 20_000, 40_000, boost, got)
        s.all(x, 40_000, 50_000, FxSound.Want(boost.state, "spatial"), got)
        s.all(x, 50_000, 65_000, none, got)
        assertTrue(s.idle(none), "off again: the song passes untouched")
        s.all(x, 65_000, 80_000, none, got); s.last(got)
        assertEquals(x.size, got.size)
        assertEquals(x.toList().take(20_000), got.take(20_000))
        assertEquals(x.toList().drop(60_000), got.drop(60_000))
        val most = (1 until x.size).maxOf { abs(got[it] - got[it - 1]) }
        val plain = whole(x, boost).zipWithNext { a, b -> abs(b - a) }.max()
        println("  steps: ${"%.4f".format(most)} at most, ${"%.4f".format(plain)} in the boosted song itself")
        assertTrue(most < plain * 1.15, "a click")
    }

    @Test
    fun runsFarFasterThanTheSong() {
        val s = FxStream(48000) { hrir }
        val all = FxSound.Want(FxState(on = true, bands = List(15) { 1.0 }, bass = 2.0, bassHarm = .5, clarity = 1.0, excite = .5, comp = .5, width = 1.3,
                                       widthTop = 1.2, monoWiden = .5, speakers = .5, room = "hall"), "spatial")
        s.flush(false, all)
        val t0 = System.nanoTime()
        for (i in 0 until 480_000) { s.feed(0.2 * sin(i * 0.05), 0.2 * sin(i * 0.051), all); if (s.outN > 4000) s.take() }
        println("  everything on: ${"%.0f".format(10e9 / (System.nanoTime() - t0))}x real time here")
    }

    // ---- and as media3 drives it ------------------------------------------------

    /** 16-bit [x] through media3's own pipeline, a buffer at a time, its empty ones and the end included. */
    private fun piped(p: androidx.media3.common.audio.AudioProcessingPipeline, x: ShortArray, piece: Int, channels: Int): ShortArray {
        val out = ArrayList<Short>()
        fun drain() { while (true) { val b = p.output; if (!b.hasRemaining()) break; while (b.hasRemaining()) out.add(b.short) } }
        var i = 0
        while (i < x.size) {
            val n = minOf(piece * channels, x.size - i)
            val b = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
            for (k in 0 until n) b.putShort(x[i + k])
            b.flip()
            drain()
            while (b.hasRemaining()) { p.queueInput(b); drain() }
            i += n
        }
        p.queueEndOfStream(); drain()
        var tries = 0
        while (!p.isEnded && tries++ < 8) drain()
        assertTrue(p.isEnded, "it ends")
        return out.toShortArray()
    }

    private fun pipeline(channels: Int) = androidx.media3.common.audio.AudioProcessingPipeline(
        com.google.common.collect.ImmutableList.of<androidx.media3.common.audio.AudioProcessor>(FxProcessor { hrir })).also {
        it.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(rate, channels, androidx.media3.common.C.ENCODING_PCM_16BIT)); it.flush()
    }

    @Test
    fun playsThroughMedia3() {
        val n = 40_000
        val stereo = ShortArray(2 * n) { (9000 * sin(it / 2 * 0.02 + it % 2)).toInt().toShort() }
        val mono = ShortArray(n) { (9000 * sin(it * 0.02)).toInt().toShort() }
        try {
            FxSound.set(FxState(), "off")
            assertTrue(stereo.contentEquals(piped(pipeline(2), stereo, 1024, 2)), "off: bit for bit")
            assertTrue(ShortArray(2 * n) { mono[it / 2] }.contentEquals(piped(pipeline(1), mono, 777, 1)), "a mono song, on both sides")
            FxSound.set(FxState(on = true), "off")
            assertTrue(stereo.contentEquals(piped(pipeline(2), stereo, 1000, 2)), "flat: bit for bit too")
            FxSound.set(FxState(on = true, bass = 6.0), "spatial")
            val p = pipeline(2)
            assertEquals(stereo.size, piped(p, stereo, 1152, 2).size)
            p.flush()
            assertEquals(stereo.size, piped(p, stereo, 333, 2).size, "and the next song after it")
        } finally { FxSound.set(FxState(), "off") }
    }
}
