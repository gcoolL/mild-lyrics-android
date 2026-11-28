package lyrics.connect

import kotlinx.serialization.json.*
import kotlin.test.*

/** Vectors made by the desktop's own `listen_along` (tools: scratchpad gold_seal.py). */
class SealTest {
    private val gold = Json.parseToJsonElement(
        javaClass.getResource("/seal.json")!!.readText()).jsonObject

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun JsonElement.s(k: String) = jsonObject[k]!!.jsonPrimitive.content

    @Test fun blake2bMatchesPython() {
        for (c in gold["blake"]!!.jsonArray) {
            val got = Blake2b.hash(hex(c.s("data")), c.s("n").toInt(), hex(c.s("key")), hex(c.s("person")))
            assertEquals(c.s("out"), Sealer.hex(got))
        }
    }

    @Test fun sealMatchesPython() {
        for (c in gold["seal"]!!.jsonArray) {
            val s = Sealer(hex(c.s("key")), c.s("kind"))
            assertEquals(c.s("blob"), Sealer.hex(s.seal(hex(c.s("data")), hex(c.s("nonce")))))
            assertContentEquals(hex(c.s("data")), s.unseal(hex(c.s("blob"))))
            assertEquals(c.s("room"), s.room)
        }
    }

    @Test fun tamperedOrForeignIsRefused() {
        val a = Sealer(Code.fresh())
        val blob = a.seal("hello".toByteArray())
        blob[20] = (blob[20].toInt() xor 1).toByte()
        assertNull(a.unseal(blob))
        assertNull(Sealer(Code.fresh()).unseal(a.seal("x".toByteArray())))
        // the same key under the other kind is another key
        val k = Code.fresh()
        assertNull(Sealer(k, "listen").unseal(Sealer(k, "connect").seal("x".toByteArray())))
    }

    @Test fun codesRoundTrip() {
        val k = Code.fresh()
        assertContentEquals(k, Code.read("Pair with me: " + Code.of(k) + " ok"))
        assertNull(Code.read("ml-connect:short"))
    }
}
