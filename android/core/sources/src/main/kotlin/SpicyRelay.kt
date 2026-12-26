package lyrics.sources

import kotlinx.serialization.json.*

/*
 * Spicy Lyrics through its relay -- `_spicy_relayed` and its neighbours in the
 * desktop's `lyric_sources.py` (2026-12-12).
 *
 * Only apps approved on Spicy's developer platform get keys now, and a copy of
 * a key is not allowed, so nothing here carries one. Every request goes through
 * the relay instead: the decision on api.spikerko.org answers 428 with an
 * ALTCHA scrypt challenge, the answer to it buys a relay host and a pass, and
 * the pass goes with each request to that host. The pass is bound to this
 * address, this HTTP stack and `mildlyrics-version`, and lasts an hour; it is
 * used for RELAY_KEEP (55 min) so it is never sent in its last minutes.
 *
 * - The pass is kept in the cache ([spicyRelayStore]), so a restart within the
 *   hour does not solve again; [spicyWarm] gets one at start, so the first song
 *   does not wait on the challenge.
 * - A valid pass is read without the lock; the lock is only held while a new
 *   one is decided, so a solve never stalls lookups that already have one.
 * - A 409 `redecide` (the address or network changed) replaces the pass once.
 *   The retry names the refused pass, so lookups that hit it together share one
 *   new decision instead of each making their own.
 * - A refused decision holds off deciding for its Retry-After (60 s when it gave
 *   none), and every lookup until then gets the same refusal without asking.
 *   A 429 on the solved resend is waited out (up to 30 s) and the same answer
 *   sent again: the limit answered before the server saw it.
 * - A new pass refused too means the decision and the relay disagree about this
 *   device; deciding again would loop, so deciding is held off RELAY_STUCK.
 *
 * The phone says what it is: this app's User-Agent and its own version, never
 * the desktop's.
 */

const val SPICY_RELAY_DECISION = "https://api.spikerko.org/relays/svc/decision"
private const val RELAY_KEEP = 3300.0
private const val RELAY_SOLVE_FOR = 120.0
private const val RELAY_STUCK = 300.0
private const val RELAY_PASS_KEY = "spicy-relay-pass.json"
private const val RELAY_TAG = "api.hostrelay"

/** This app's version, sent as `mildlyrics-version` (the app sets it at start). */
@Volatile var spicyAppVersion: String = "0"

/** Where the relay pass is kept between runs (the app's source cache). */
@Volatile var spicyRelayStore: Store = NoStore

/** Where relay events are told (the app's log, which the debug report reads). */
@Volatile var spicyRelayLog: (String) -> Unit = {}

/** Why Spicy could not be asked through the relay: [code] is the relay's or ours ("relay_work", "blocked"). */
class SpicyRelayError(why: String, val code: String = "", val status: Int = 0, var after: Double = 0.0) : Exception(why)

private class Held(val host: String, val pass: String, val until: Double)

private val relayLock = Any()
@Volatile private var held: Held? = null
@Volatile private var pauseUntil = 0L
@Volatile private var pauseError: SpicyRelayError? = null

private fun nowSecs() = System.currentTimeMillis() / 1000.0

/** What the relay checks on every call: this app's User-Agent and version. */
internal fun relayHeaders(): Map<String, String> =
    mapOf("User-Agent" to UA, "mildlyrics-version" to spicyAppVersion, "Accept" to "application/json")

private fun good(h: Held?, refused: String): Boolean =
    h != null && h.pass.isNotEmpty() && h.pass != refused && nowSecs() < h.until

private fun kept(): Held? = runCatching {
    val o = Json.parseToJsonElement(spicyRelayStore.read(RELAY_PASS_KEY) ?: return null).jsonObject
    Held(o["host"]!!.jsonPrimitive.content, o["pass"]!!.jsonPrimitive.content, o["until"]!!.jsonPrimitive.double)
}.getOrNull()

private fun keep(h: Held?) {
    runCatching {
        spicyRelayStore.write(RELAY_PASS_KEY, if (h == null) "{}" else buildJsonObject {
            put("host", h.host); put("pass", h.pass); put("until", h.until)
        }.toString())
    }
}

/** Hold off deciding for [wait] seconds: every ask until then gets [bad] again. */
private fun stop(bad: SpicyRelayError, wait: Double): SpicyRelayError {
    spicyRelayLog("relay held off ${wait.toInt()}s: ${bad.message} (${bad.code}, HTTP ${bad.status})")
    bad.after = wait
    pauseError = bad
    pauseUntil = System.currentTimeMillis() + (wait * 1000).toLong()
    return bad
}

/** Throw the last refusal again while deciding is held off. */
private fun paused() {
    val bad = pauseError ?: return
    val left = (pauseUntil - System.currentTimeMillis()) / 1000.0
    if (left > 0) throw SpicyRelayError(bad.message.orEmpty(), bad.code, bad.status, left)
}

private val CF_PAGE = Regex("just a moment|attention required|cf-chl|you have been blocked|error code: 10(?!15)\\d\\d",
                            RegexOption.IGNORE_CASE)

/** Whether Cloudflare stopped this request as a bot's, with a page of its own in place of the answer. */
internal fun cloudflareBlocked(r: Reply): Boolean {
    if (!r.header("cf-mitigated").isNullOrEmpty()) return true
    val text = r.body?.let { it.copyOf(minOf(it.size, 20000)).decodeToString() }.orEmpty().trimStart()
    return r.status in setOf(403, 429, 503) && !text.startsWith("{") && CF_PAGE.containsMatchIn(text)
}

private fun jsonOf(r: Reply): JsonObject =
    r.body?.let { runCatching { Json.parseToJsonElement(it.decodeToString()).jsonObject }.getOrNull() } ?: JsonObject(emptyMap())

/** One POST to the decision: its status, JSON and asked wait, whatever the status. */
private fun decide(item: JsonObject, http: Http): Triple<Int, JsonObject, Double> {
    val body = buildJsonObject {
        put("client", "mildlyrics")
        put("work", buildJsonArray { add(item) })
    }.toString().encodeToByteArray()
    val r = http.post(SPICY_RELAY_DECISION, body, "application/json", relayHeaders())
        ?: throw SpicyRelayError("could not reach the Spicy relay")
    val wait = if (r.status == 200) 0.0 else Hush.asked({ r.header(it) }, 0.0)
    if (cloudflareBlocked(r))
        return Triple(r.status, buildJsonObject { put("error", "blocked"); put("message", "blocked as a bot by Cloudflare") }, wait)
    return Triple(r.status, jsonOf(r), wait)
}

/** A new pass from the decision, solving the challenge it answers 428 with. */
private fun decided(http: Http): Held {
    var item = buildJsonObject { put("tag", RELAY_TAG) }
    repeat(4) {
        val (status, got, wait) = decide(item, http)
        val mine = (got["decisions"] as? JsonArray).orEmpty()
            .firstOrNull { (it as? JsonObject)?.get("tag")?.jsonPrimitive?.contentOrNull == RELAY_TAG } as? JsonObject
        val data = mine?.get("data") as? JsonObject
        val host = (data?.get("host") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val pass = (data?.get("pass") as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (status == 200 && host.isNotEmpty() && pass.isNotEmpty()) return Held(host, pass, nowSecs() + RELAY_KEEP)
        val work = mine?.get("work") as? JsonObject
        if (status == 428 && work != null) {
            val t0 = System.nanoTime()
            val answer = try { altchaSolve(work) } catch (bad: SpicyRelayError) { throw stop(bad, 60.0) }
            spicyRelayLog("relay challenge solved in ${(System.nanoTime() - t0) / 1_000_000} ms")
            item = buildJsonObject { put("tag", RELAY_TAG); put("altcha", answer) }
            return@repeat
        }
        val error = (got["error"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (status == 429 && "altcha" in item && wait <= 30 && error != "blocked") {
            Thread.sleep(((wait + 0.1) * 1000).toLong())
            return@repeat
        }
        val said = (got["message"] as? JsonPrimitive)?.contentOrNull.orEmpty().ifEmpty { "HTTP $status" }
        throw stop(SpicyRelayError(said, error.ifEmpty { "relay_refused" }, status), if (wait > 0) wait else 60.0)
    }
    throw stop(SpicyRelayError("the relay kept asking for work", "relay_work"), 60.0)
}

/**
 * A relay host and pass: the one in hand or on disk, or a new decision.
 * [refused] is a pass the relay turned down; whoever asks first replaces it,
 * and the rest take that replacement.
 */
private fun relayPass(http: Http, refused: String = ""): Held {
    held.let { if (good(it, refused)) return it!! }
    synchronized(relayLock) {
        if (held == null) held = kept()?.also {
            spicyRelayLog("relay pass from an earlier run, ${((it.until - nowSecs()) / 60).toInt()} min left")
        }
        held.let { if (good(it, refused)) return it!! }
        held = null
        keep(null)
        paused()
        val got = decided(http)
        spicyRelayLog("relay pass from ${got.host}")
        held = got
        keep(got)
        return got
    }
}

/** Get a relay pass now, so the first song does not wait on the challenge. False if the relay could not be asked. */
fun spicyWarm(http: Http): Boolean = try { relayPass(http); true } catch (_: SpicyRelayError) { false }

/** Let go of the pass in hand and on disk. */
fun spicyRelayDrop() = synchronized(relayLock) { held = null; keep(null) }

/** As at a fresh start: no pass, nothing held off (tests). */
internal fun spicyRelayReset() = synchronized(relayLock) { held = null; pauseError = null; pauseUntil = 0L }

/** What the relay says about a request it would not pass on, as "relay_<word>", or "". */
private fun relayCode(r: Reply): String =
    (jsonOf(r)["relays"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { "relay_$it" }.orEmpty()

/**
 * GET [path] (with its query) of the Spicy Lyrics API, through the relay. The
 * reply is the API's, whatever its status, for the caller to read as before;
 * the relay's own refusals throw [SpicyRelayError]. A pass the relay no longer
 * takes is replaced once; a new one it turns down too holds off deciding.
 */
fun spicyRelayed(path: String, http: Http): Reply {
    fun ask(h: Held): Reply {
        val r = http.post("https://${h.host}/rl/pathfor$path", ByteArray(0), "application/octet-stream",
                          relayHeaders() + ("relays-pass" to h.pass))
            ?: throw SpicyRelayError("could not reach the Spicy relay (${h.host})")
        if (cloudflareBlocked(r))
            throw SpicyRelayError("blocked as a bot by Cloudflare (HTTP ${r.status})", "blocked", r.status,
                                  Hush.asked({ r.header(it) }, 60.0))
        return r
    }
    val first = relayPass(http)
    val r = ask(first)
    if (relayCode(r) != "relay_redecide") return r
    val again = relayPass(http, refused = first.pass)
    val r2 = ask(again)
    if (relayCode(r2) != "relay_redecide") return r2
    synchronized(relayLock) {
        if (held?.pass == again.pass) { held = null; keep(null) }
    }
    throw stop(SpicyRelayError("the relay turned its own pass down (HTTP ${r2.status})", "relay_redecide", r2.status), RELAY_STUCK)
}

/**
 * The answer to the relay's ALTCHA challenge (v2, scrypt): base64 JSON of the
 * challenge and the counter whose key starts with keyPrefix -- `_altcha_solve`.
 *
 * Counters are tried on a few threads at once (the phone's cores are slow one
 * by one); each thread keeps its own scrypt buffer. A challenge asking for more
 * memory than the heap can spare is refused rather than run out of memory.
 */
fun altchaSolve(work: JsonObject, threads: Int = 0): String {
    val p = work["parameters"] as? JsonObject ?: JsonObject(emptyMap())
    fun s(k: String) = (p[k] as? JsonPrimitive)?.contentOrNull
    if (s("algorithm") != "SCRYPT") throw SpicyRelayError("the relay asked for ${s("algorithm")} work", "relay_work")
    val nonce: ByteArray; val salt: ByteArray; val n: Int; val r: Int; val par: Int; val size: Int; val prefix: String
    try {
        nonce = hex(s("nonce")!!); salt = hex(s("salt")!!)
        n = s("cost")!!.toInt(); r = s("memoryCost")?.toInt() ?: 8
        par = s("parallelism")?.toInt() ?: 1; size = s("keyLength")?.toInt() ?: 32
        prefix = s("keyPrefix")!!.lowercase()
    } catch (_: Exception) {
        throw SpicyRelayError("the relay's challenge is malformed", "relay_work")
    }
    if (!(n in 2..(1 shl 16) && n and (n - 1) == 0 && r in 1..32 && par in 1..4 && size in 16..64))
        throw SpicyRelayError("the relay asked for more work than it should", "relay_work")
    val each = 128L * n * r
    val spare = Runtime.getRuntime().maxMemory() / 4
    if (each > spare) throw SpicyRelayError("the relay's challenge needs more memory than this phone can spare", "relay_work")
    val ways = (if (threads > 0) threads else Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        .coerceAtMost(maxOf(1L, spare / each).toInt())
    val until = System.nanoTime() + (RELAY_SOLVE_FOR * 1e9).toLong()
    val found = java.util.concurrent.atomic.AtomicReference<Pair<Int, String>?>(null)
    val workers = (0 until ways).map { t ->
        Thread({
            val sc = Scrypt(n, r)
            var counter = t
            while (found.get() == null && System.nanoTime() < until) {
                val input = nonce + byteArrayOf((counter ushr 24).toByte(), (counter ushr 16).toByte(),
                                                (counter ushr 8).toByte(), counter.toByte())
                val key = sc.derive(input, salt, par, size).toHex()
                if (key.startsWith(prefix)) { found.compareAndSet(null, counter to key); break }
                counter += ways
            }
        }, "altcha-$t").apply { isDaemon = true; start() }
    }
    workers.forEach { it.join() }
    val (counter, key) = found.get() ?: throw SpicyRelayError("the relay's challenge took too long", "relay_work")
    val answer = buildJsonObject {
        put("challenge", work)
        put("solution", buildJsonObject { put("counter", counter); put("derivedKey", key) })
    }.toString()
    return java.util.Base64.getEncoder().encodeToString(answer.encodeToByteArray())
}

private fun hex(s: String): ByteArray {
    require(s.length % 2 == 0)
    return ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

/**
 * scrypt (RFC 7914), in plain Kotlin: PBKDF2-HMAC-SHA256 from the platform,
 * ROMix and Salsa20/8 here. One instance keeps its big buffer for every call,
 * so a solve of a few hundred counters does not churn 4 MiB a try.
 */
internal class Scrypt(private val n: Int, private val r: Int) {
    private val words = 32 * r                        // one block of 128*r bytes, as little-endian ints
    private val v = IntArray(words * n)
    private val x = IntArray(words)
    private val y = IntArray(words)
    private val t = IntArray(16)

    fun derive(password: ByteArray, salt: ByteArray, p: Int, size: Int): ByteArray {
        val b = pbkdf2(password, salt, p * 128 * r)
        for (i in 0 until p) roMix(b, i * 128 * r)
        return pbkdf2(password, b, size)
    }

    private fun roMix(b: ByteArray, off: Int) {
        for (i in 0 until words) {
            val k = off + i * 4
            x[i] = (b[k].toInt() and 0xff) or ((b[k + 1].toInt() and 0xff) shl 8) or
                ((b[k + 2].toInt() and 0xff) shl 16) or ((b[k + 3].toInt() and 0xff) shl 24)
        }
        for (i in 0 until n) {
            System.arraycopy(x, 0, v, i * words, words)
            blockMix()
        }
        for (i in 0 until n) {
            val j = x[(2 * r - 1) * 16] and (n - 1)
            val base = j * words
            for (k in 0 until words) x[k] = x[k] xor v[base + k]
            blockMix()
        }
        for (i in 0 until words) {
            val k = off + i * 4
            val w = x[i]
            b[k] = w.toByte(); b[k + 1] = (w ushr 8).toByte(); b[k + 2] = (w ushr 16).toByte(); b[k + 3] = (w ushr 24).toByte()
        }
    }

    /** BlockMix(Salsa20/8) of [x] in place, through [y]. */
    private fun blockMix() {
        System.arraycopy(x, (2 * r - 1) * 16, t, 0, 16)
        for (i in 0 until 2 * r) {
            for (k in 0 until 16) t[k] = t[k] xor x[i * 16 + k]
            salsa8(t)
            // Even blocks to the first half, odd ones to the second.
            System.arraycopy(t, 0, y, ((i shr 1) + (i and 1) * r) * 16, 16)
        }
        System.arraycopy(y, 0, x, 0, words)
    }

    private val s = IntArray(16)

    private fun salsa8(b: IntArray) {
        System.arraycopy(b, 0, s, 0, 16)
        var x0 = s[0]; var x1 = s[1]; var x2 = s[2]; var x3 = s[3]; var x4 = s[4]; var x5 = s[5]
        var x6 = s[6]; var x7 = s[7]; var x8 = s[8]; var x9 = s[9]; var x10 = s[10]; var x11 = s[11]
        var x12 = s[12]; var x13 = s[13]; var x14 = s[14]; var x15 = s[15]
        repeat(4) {
            x4 = x4 xor Integer.rotateLeft(x0 + x12, 7); x8 = x8 xor Integer.rotateLeft(x4 + x0, 9)
            x12 = x12 xor Integer.rotateLeft(x8 + x4, 13); x0 = x0 xor Integer.rotateLeft(x12 + x8, 18)
            x9 = x9 xor Integer.rotateLeft(x5 + x1, 7); x13 = x13 xor Integer.rotateLeft(x9 + x5, 9)
            x1 = x1 xor Integer.rotateLeft(x13 + x9, 13); x5 = x5 xor Integer.rotateLeft(x1 + x13, 18)
            x14 = x14 xor Integer.rotateLeft(x10 + x6, 7); x2 = x2 xor Integer.rotateLeft(x14 + x10, 9)
            x6 = x6 xor Integer.rotateLeft(x2 + x14, 13); x10 = x10 xor Integer.rotateLeft(x6 + x2, 18)
            x3 = x3 xor Integer.rotateLeft(x15 + x11, 7); x7 = x7 xor Integer.rotateLeft(x3 + x15, 9)
            x11 = x11 xor Integer.rotateLeft(x7 + x3, 13); x15 = x15 xor Integer.rotateLeft(x11 + x7, 18)
            x1 = x1 xor Integer.rotateLeft(x0 + x3, 7); x2 = x2 xor Integer.rotateLeft(x1 + x0, 9)
            x3 = x3 xor Integer.rotateLeft(x2 + x1, 13); x0 = x0 xor Integer.rotateLeft(x3 + x2, 18)
            x6 = x6 xor Integer.rotateLeft(x5 + x4, 7); x7 = x7 xor Integer.rotateLeft(x6 + x5, 9)
            x4 = x4 xor Integer.rotateLeft(x7 + x6, 13); x5 = x5 xor Integer.rotateLeft(x4 + x7, 18)
            x11 = x11 xor Integer.rotateLeft(x10 + x9, 7); x8 = x8 xor Integer.rotateLeft(x11 + x10, 9)
            x9 = x9 xor Integer.rotateLeft(x8 + x11, 13); x10 = x10 xor Integer.rotateLeft(x9 + x8, 18)
            x12 = x12 xor Integer.rotateLeft(x15 + x14, 7); x13 = x13 xor Integer.rotateLeft(x12 + x15, 9)
            x14 = x14 xor Integer.rotateLeft(x13 + x12, 13); x15 = x15 xor Integer.rotateLeft(x14 + x13, 18)
        }
        b[0] += x0; b[1] += x1; b[2] += x2; b[3] += x3; b[4] += x4; b[5] += x5; b[6] += x6; b[7] += x7
        b[8] += x8; b[9] += x9; b[10] += x10; b[11] += x11; b[12] += x12; b[13] += x13; b[14] += x14; b[15] += x15
    }

    private fun pbkdf2(password: ByteArray, salt: ByteArray, size: Int): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        // An empty password is a valid scrypt input; SecretKeySpec refuses an empty key, so it gets a stand-in
        // HMAC treats the same (a key shorter than the block is zero-padded: "" and "\0" are one key).
        mac.init(javax.crypto.spec.SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA256"))
        val out = ByteArray(size)
        var block = 1
        var at = 0
        while (at < size) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            val u = mac.doFinal()                      // c = 1: scrypt's PBKDF2 runs one iteration
            val take = minOf(u.size, size - at)
            System.arraycopy(u, 0, out, at, take)
            at += take
            block++
        }
        return out
    }
}
