package lyrics.viewer

import kotlinx.serialization.json.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The whole-song analysis against the desktop's `audio_analysis.analyse` on
 * the same samples: MILD_VIZ_SONG (mono f32le at 22050 Hz) and MILD_VIZ_DESK
 * (what the desktop made of it). Skipped where they are not given.
 */
class VizTest {
    @Test
    fun analysesTheWayTheDesktopDoes() {
        val song = System.getenv("MILD_VIZ_SONG")?.let(::File)?.takeIf { it.isFile } ?: return
        val desk = Json.parseToJsonElement(File(System.getenv("MILD_VIZ_DESK")!!).readText()).jsonObject
        val bytes = song.readBytes()
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val x = FloatArray(fb.remaining()).also { fb.get(it) }
        val t0 = System.nanoTime()
        val got = analyseSong(x)!!
        val ms = (System.nanoTime() - t0) / 1_000_000
        val dTempo = desk["tempo"]!!.jsonPrimitive.double
        val dBeats = desk["beats"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.double }
        val dSections = desk["sections"]!!.jsonArray.map { it.jsonPrimitive.double }
        val dLoud = desk["loud"]!!.jsonArray.map { it.jsonPrimitive.double }
        val dPitch = desk["pitch"]!!.jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.double } }
        println("kotlin: ${ms} ms, tempo ${got.tempo}, ${got.beats.size} beats, sections ${got.sections}")
        println("desktop: tempo $dTempo, ${dBeats.size} beats, sections $dSections")
        assertTrue(got.segs.size == dLoud.size, "rows ${got.segs.size} vs ${dLoud.size}")
        val loudErr = got.segs.indices.maxOf { Math.abs(got.segs[it][1] - dLoud[it]) }
        val pitchErr = got.pitch.indices.maxOf { i -> (0 until 12).maxOf { Math.abs(got.pitch[i][it] - dPitch[i][it]) } }
        println("worst loudness ${"%.4f".format(loudErr)} dB, worst chroma ${"%.4f".format(pitchErr)}")
        assertTrue(loudErr < 0.02, "loudness off by $loudErr dB")
        assertTrue(pitchErr < 0.005, "chroma off by $pitchErr")
        assertTrue(Math.abs(got.tempo - dTempo) < 0.15, "tempo ${got.tempo} vs $dTempo")
        val mine = got.beats.map { it.first }
        val matched = dBeats.count { d -> mine.any { Math.abs(it - d) < 0.002 } }
        println("beats matched $matched / ${dBeats.size}")
        assertTrue(matched >= dBeats.size * 0.98 && Math.abs(mine.size - dBeats.size) <= dBeats.size * 0.02)
        assertTrue(got.sections.size == dSections.size && got.sections.zip(dSections).all { (a, b) -> Math.abs(a - b) < 0.02 },
                   "sections ${got.sections} vs $dSections")
    }
}
