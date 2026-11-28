package lyrics.viewer

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertTrue

/** Kawarp's frames against the desktop's kawarp.py on the same texture (kawarp.json, dumped from it). */
class KawarpTest {
    private fun golden(): JsonObject? =
        javaClass.classLoader?.getResource("kawarp.json")?.readText()?.let { Json.parseToJsonElement(it).jsonObject }

    @Test
    fun warpsTheWayTheDesktopDoes() {
        val g = golden() ?: return
        for (e in g["noise"]!!.jsonArray) {
            val a = e.jsonArray.map { it.jsonPrimitive.double }
            val got = Kawarp.snoise(a[0], a[1])
            assertTrue(Math.abs(got - a[2]) < 1e-6, "noise at ${a[0]},${a[1]}: $got vs ${a[2]}")
        }
        val n = 128
        val px = FloatArray(n * n * 3) { ((it * 37) % 255) / 255f }
        val tex = Kawarp.Texture(px, n)
        for (fe in g["frames"]!!.jsonArray) {
            val o = fe.jsonObject
            fun d(k: String) = o[k]!!.jsonPrimitive.double
            val w = d("w").toInt(); val h = d("h").toInt()
            val out = IntArray(w * h)
            Kawarp.render(tex, w, h, d("t"), d("warp").toFloat(), d("sat").toFloat(), d("scale").toFloat(), out)
            val want = o["rgb"]!!.jsonArray.map { it.jsonPrimitive.int }
            var worst = 0
            for (i in 0 until w * h) for (c in 0..2) {
                val got = (out[i] shr (16 - 8 * c)) and 255
                worst = maxOf(worst, Math.abs(got - want[i * 3 + c]))
            }
            println("  kawarp ${w}x$h: worst difference $worst/255")
            assertTrue(worst <= 2, "kawarp ${w}x$h differs from the desktop by $worst/255")
        }
    }
}
