package lyrics.connect

import kotlin.test.Test
import kotlin.test.assertEquals

/** Listen along's room and seal (`kind = listen`) against vectors from the desktop's listen_along.py. */
class ListenSealTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun roomAndSealMatchTheDesktop() {
        val secret = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        val s = Sealer(secret, "listen")
        assertEquals("d089bb4be539b88c656a711c3428d63c", s.room)
        val blob = hex("dd06faeba1cfab1dad3ee5bd30b0c32b8443138011ccf2372f658627dba2fedfefd90fde296a4bb3f8fd823ec378479cae412b4a757fe96d1d6a16806c88431be19d99ff5f0c1d")
        assertEquals("{\"v\":1,\"tid\":\"x\",\"title\":\"Blåhaj ♪\"}", s.unseal(blob)!!.decodeToString())
        // and ours opens there: the same nonce gives the same bytes
        assertEquals(blob.toList(), s.seal("{\"v\":1,\"tid\":\"x\",\"title\":\"Blåhaj ♪\"}".toByteArray(), blob.copyOf(16)).toList())
    }
}
