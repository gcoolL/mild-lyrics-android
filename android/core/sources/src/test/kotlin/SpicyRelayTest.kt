package lyrics.sources

import kotlinx.serialization.json.*
import kotlin.test.*

/**
 * The relay port (SpicyRelay.kt) against what the desktop does: scrypt checked
 * against Python's hashlib (RFC 7914's own vectors), a challenge the relay
 * really sent (2026-12-18, solved by the desktop's `_altcha_solve` at counter
 * 330), and the pass handling against a stand-in relay.
 */
class SpicyRelayTest {

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun scryptMatchesHashlib() {
        assertEquals("77d6576238657b203b19ca42c18a0497f16b4844e3074ae8dfdffa3fede21442" +
                     "fcd0069ded0948f8326a753a0fc81f17e8d3e0fb2e0d3628cf35e20c38d18906",
                     hex(Scrypt(16, 1).derive(ByteArray(0), ByteArray(0), 1, 64)))
        assertEquals("fdbabe1c9d3472007856e7190d01e9fe7c6ad7cbc8237830e77376634b373162" +
                     "2eaf30d92e22a3886ff109279d9830dac727afb94a83ee6d8360cbdfa2cc0640",
                     hex(Scrypt(1024, 8).derive("password".toByteArray(), "NaCl".toByteArray(), 16, 64)))
    }

    private val real = Json.parseToJsonElement("""{"parameters":{"algorithm":"SCRYPT","cost":4096,
        "expiresAt":1797615449,"keyLength":32,"keyPrefix":"e97745a0f4d38996578cb0a626451d39",
        "keySignature":"4093ba11dc3f1e7b50d221aea1859b4995bf07c5ceaa33c80c782ea25c4c1827","memoryCost":8,
        "nonce":"c2a6ca8bb4e10ead4da57ceab8496553","parallelism":1,"salt":"2e5cb5559bdd00be49c8c1c34f85649f"},
        "signature":"56bd846e97436176269da26722686fc87d6dcc672670361a1f085e4632bc1515"}""").jsonObject

    @Test fun solvesARealChallengeAsTheDesktopDid() {
        val key = Scrypt(4096, 8).derive(unhex("c2a6ca8bb4e10ead4da57ceab8496553") + byteArrayOf(0, 0, 1, 74),
                                         unhex("2e5cb5559bdd00be49c8c1c34f85649f"), 1, 32)
        assertEquals("e97745a0f4d38996578cb0a626451d390a10391b38bb16a9048cdf5fe6519670", hex(key))
        for (ways in listOf(1, 3)) {
            val t0 = System.nanoTime()
            val answer = Json.parseToJsonElement(String(java.util.Base64.getDecoder().decode(altchaSolve(real, ways)))).jsonObject
            println("altcha on $ways thread(s): ${(System.nanoTime() - t0) / 1_000_000} ms")
            assertEquals(real, answer["challenge"])
            assertEquals(330, answer["solution"]!!.jsonObject["counter"]!!.jsonPrimitive.int)
            assertEquals(hex(key), answer["solution"]!!.jsonObject["derivedKey"]!!.jsonPrimitive.content)
        }
    }

    @Test fun refusesTooMuchWork() {
        val big = JsonObject(real + ("parameters" to JsonObject(real["parameters"]!!.jsonObject + ("cost" to JsonPrimitive(1 shl 17)))))
        try { altchaSolve(big); fail("solved a challenge past the cap") } catch (e: SpicyRelayError) {
            assertEquals("relay_work", e.code)
        }
    }

    /** A cheap challenge a stand-in relay can ask: N=16, the counter 5's key. */
    private fun cheapWork(): JsonObject {
        val nonce = "00112233445566778899aabbccddeeff"
        val salt = "ffeeddccbbaa99887766554433221100"
        val key = hex(Scrypt(16, 1).derive(unhex(nonce) + byteArrayOf(0, 0, 0, 5), unhex(salt), 1, 32))
        return buildJsonObject {
            put("parameters", buildJsonObject {
                put("algorithm", "SCRYPT"); put("cost", 16); put("memoryCost", 1); put("parallelism", 1)
                put("keyLength", 32); put("keyPrefix", key.take(32)); put("nonce", nonce); put("salt", salt)
            })
            put("signature", "x")
        }
    }

    /** A stand-in for the decision and the relay host, counting what it is asked. */
    private class FakeRelay(val work: JsonObject, var redecides: Int = 0) : Http {
        val decisions = mutableListOf<JsonObject>()
        val asked = mutableListOf<Pair<String, Map<String, String>>>()
        var passes = 0
        override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? = null
        override fun post(url: String, body: ByteArray, type: String, headers: Map<String, String>): Reply? {
            if (url == SPICY_RELAY_DECISION) {
                val sent = Json.parseToJsonElement(body.decodeToString()).jsonObject
                decisions += sent
                val item = sent["work"]!!.jsonArray[0].jsonObject
                if ("altcha" !in item) return Reply(428, """{"decisions":[{"tag":"api.hostrelay","data":null,"work":$work}]}""".toByteArray(), emptyMap())
                val answer = Json.parseToJsonElement(String(java.util.Base64.getDecoder().decode(item["altcha"]!!.jsonPrimitive.content))).jsonObject
                assertEquals(5, answer["solution"]!!.jsonObject["counter"]!!.jsonPrimitive.int)
                passes++
                return Reply(200, """{"decisions":[{"tag":"api.hostrelay","data":{"host":"relay.test","pass":"p$passes"}}]}""".toByteArray(), emptyMap())
            }
            asked += url to headers
            if (redecides > 0) { redecides--; return Reply(409, """{"relays":"redecide"}""".toByteArray(), emptyMap()) }
            return Reply(200, """{"Body":{"ok":true}}""".toByteArray(), mapOf("RateLimit-Remaining" to "29"))
        }
    }

    @Test fun decidesOnceThenKeepsThePass() {
        spicyRelayReset()
        spicyAppVersion = "1.0.02"
        val relay = FakeRelay(cheapWork())
        assertEquals(200, spicyRelayed("/v1/lyrics/abc", relay).status)
        assertEquals(200, spicyRelayed("/v1/lyrics/def", relay).status)
        assertEquals(2, relay.decisions.size)                     // the bare ask, then the solved one
        assertEquals("mildlyrics", relay.decisions[0]["client"]!!.jsonPrimitive.content)
        assertEquals(listOf("https://relay.test/rl/pathfor/v1/lyrics/abc", "https://relay.test/rl/pathfor/v1/lyrics/def"),
                     relay.asked.map { it.first })
        assertTrue(relay.asked.all { it.second["relays-pass"] == "p1" && it.second["mildlyrics-version"] == "1.0.02" })
    }

    @Test fun aRefusedPassIsReplacedOnce() {
        spicyRelayReset()
        val relay = FakeRelay(cheapWork(), redecides = 1)
        assertEquals(200, spicyRelayed("/v1/lyrics/abc", relay).status)
        assertEquals(listOf("p1", "p2"), relay.asked.map { it.second["relays-pass"] })
    }

    @Test fun aNewPassRefusedTooHoldsOff() {
        spicyRelayReset()
        val relay = FakeRelay(cheapWork(), redecides = 2)
        try { spicyRelayed("/v1/lyrics/abc", relay); fail("went on past a refused new pass") } catch (e: SpicyRelayError) {
            assertEquals("relay_redecide", e.code)
        }
        val before = relay.decisions.size
        try { spicyRelayed("/v1/lyrics/abc", relay); fail("decided again while held off") } catch (e: SpicyRelayError) {
            assertTrue(e.after > 200)
        }
        assertEquals(before, relay.decisions.size)
    }
}
