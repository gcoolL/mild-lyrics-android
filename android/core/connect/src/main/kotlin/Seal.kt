package lyrics.connect

import java.security.SecureRandom
import java.util.Base64

/**
 * BLAKE2b (RFC 7693) with a key and a personalisation, as Python's
 * `hashlib.blake2b(data, key=, digest_size=, person=)` -- the desktop seals
 * with that and nothing else (stdlib only), so the phone needs the same.
 */
class Blake2b(private val outLen: Int = 64, key: ByteArray = ByteArray(0), person: ByteArray = ByteArray(0)) {
    private val h = LongArray(8)
    private val buf = ByteArray(128)
    private var fill = 0
    private var t0 = 0L
    private var t1 = 0L

    init {
        require(outLen in 1..64 && key.size <= 64 && person.size <= 16)
        for (i in 0 until 8) h[i] = IV[i]
        h[0] = h[0] xor (0x01010000L or (key.size.toLong() shl 8) or outLen.toLong())
        val p = person.copyOf(16)
        h[6] = h[6] xor le(p, 0)
        h[7] = h[7] xor le(p, 8)
        if (key.isNotEmpty()) {
            update(key)
            fill = 128          // the key's block is a whole block, zero padded
        }
    }

    fun update(data: ByteArray): Blake2b {
        for (b in data) {
            if (fill == 128) {
                count(128)
                compress(false)
                fill = 0
                buf.fill(0)
            }
            buf[fill++] = b
        }
        return this
    }

    fun digest(): ByteArray {
        count(fill.toLong())
        for (i in fill until 128) buf[i] = 0
        compress(true)
        val out = ByteArray(64)
        for (i in 0 until 8) for (j in 0 until 8) out[i * 8 + j] = (h[i] ushr (8 * j)).toByte()
        return out.copyOf(outLen)
    }

    private fun count(n: Long) {
        val was = t0
        t0 += n
        if (java.lang.Long.compareUnsigned(t0, was) < 0) t1++
    }

    private fun compress(last: Boolean) {
        val m = LongArray(16) { le(buf, it * 8) }
        val v = LongArray(16)
        for (i in 0 until 8) { v[i] = h[i]; v[i + 8] = IV[i] }
        v[12] = v[12] xor t0
        v[13] = v[13] xor t1
        if (last) v[14] = v[14].inv()
        for (r in 0 until 12) {
            val s = SIGMA[r % 10]
            g(v, 0, 4, 8, 12, m[s[0]], m[s[1]])
            g(v, 1, 5, 9, 13, m[s[2]], m[s[3]])
            g(v, 2, 6, 10, 14, m[s[4]], m[s[5]])
            g(v, 3, 7, 11, 15, m[s[6]], m[s[7]])
            g(v, 0, 5, 10, 15, m[s[8]], m[s[9]])
            g(v, 1, 6, 11, 12, m[s[10]], m[s[11]])
            g(v, 2, 7, 8, 13, m[s[12]], m[s[13]])
            g(v, 3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for (i in 0 until 8) h[i] = h[i] xor v[i] xor v[i + 8]
    }

    private fun g(v: LongArray, a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
        v[a] += v[b] + x; v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
        v[c] += v[d];     v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
        v[a] += v[b] + y; v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
        v[c] += v[d];     v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
    }

    companion object {
        private val IV = longArrayOf(
            0x6a09e667f3bcc908L, -0x4498517a7b3558c5L, 0x3c6ef372fe94f82bL, -0x5ab00ac5a0e2c90fL,
            0x510e527fade682d1L, -0x64fa9773d4c193e1L, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L)
        private val SIGMA = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
            intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
            intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
            intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
            intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
            intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
            intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
            intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
            intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
            intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0))

        private fun le(b: ByteArray, at: Int): Long {
            var x = 0L
            for (j in 7 downTo 0) x = (x shl 8) or (b[at + j].toLong() and 0xff)
            return x
        }

        fun hash(data: ByteArray, n: Int = 64, key: ByteArray = ByteArray(0), person: ByteArray = ByteArray(0)) =
            Blake2b(n, key, person).update(data).digest()
    }
}

/**
 * The desktop's `listen_along.seal` with `kind=b"connect"`: nonce | data under
 * a BLAKE2b keystream | a keyed BLAKE2b tag (encrypt-then-MAC). Only a holder
 * of the paired key can read or make one.
 */
class Sealer(val key: ByteArray, kind: String = "connect") {
    private val pre = "ml-$kind-"
    private val enc = derive("enc", 32)
    private val mac = derive("mac", 32)

    fun derive(what: String, n: Int): ByteArray =
        Blake2b.hash(ByteArray(0), n, key, (pre + what).toByteArray())

    val room: String get() = hex(derive("room", 16))

    fun seal(data: ByteArray, nonce: ByteArray = random(16)): ByteArray {
        val body = xor(data, stream(nonce, data.size))
        val tag = Blake2b.hash(nonce + body, 16, mac)
        return nonce + body + tag
    }

    fun unseal(blob: ByteArray): ByteArray? {
        if (blob.size < 32) return null
        val nonce = blob.copyOfRange(0, 16)
        val body = blob.copyOfRange(16, blob.size - 16)
        val tag = blob.copyOfRange(blob.size - 16, blob.size)
        if (!java.security.MessageDigest.isEqual(tag, Blake2b.hash(nonce + body, 16, mac))) return null
        return xor(body, stream(nonce, body.size))
    }

    private fun stream(nonce: ByteArray, n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(n + 64)
        var i = 0L
        while (out.size() < n) {
            val ctr = ByteArray(8) { (i ushr (8 * (7 - it))).toByte() }
            out.write(Blake2b.hash(nonce + ctr, 64, enc))
            i++
        }
        return out.toByteArray().copyOf(n)
    }

    companion object {
        private val rng = SecureRandom()
        fun random(n: Int) = ByteArray(n).also { rng.nextBytes(it) }
        fun xor(a: ByteArray, b: ByteArray) = ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}

/** A paired key as people pass it around: `ml-connect:<43 characters>`. */
object Code {
    // The text, the app's own link, or the Worker's page (/c#<code>: the code never reaches the Worker).
    private val FIND = Regex("""(?:ml-connect:|mild-lyrics://connect/?|/c#)([A-Za-z0-9_-]{43})""")

    fun of(key: ByteArray): String = "ml-connect:" + Base64.getUrlEncoder().withoutPadding().encodeToString(key)

    fun read(text: String?): ByteArray? {
        val m = FIND.find(text ?: return null) ?: return null
        return runCatching { Base64.getUrlDecoder().decode(m.groupValues[1]) }.getOrNull()?.takeIf { it.size == 32 }
    }

    fun fresh(): ByteArray = Sealer.random(32)
}
