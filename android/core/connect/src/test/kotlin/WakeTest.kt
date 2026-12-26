package lyrics.connect

import okhttp3.OkHttpClient
import java.io.DataInputStream
import java.net.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** A phone that slept while the PC played on: awake, it shows what plays there now, at once. */
class WakeTest {
    private fun waitFor(what: String, secs: Double = 8.0, why: () -> Any = { "" }, ok: () -> Boolean): Double {
        val from = mono()
        while (!ok()) { if (mono() > from + secs) fail("never: $what ${why()}"); Thread.sleep(10) }
        return mono() - from
    }

    private fun Any.field(n: String): Any? = javaClass.getDeclaredField(n).apply { isAccessible = true }.get(this)
    private fun Any.set(n: String, v: Any?) = javaClass.getDeclaredField(n).apply { isAccessible = true }.set(this, v)
    private fun Session.onLoop(f: () -> Unit) { (field("loop") as ScheduledExecutorService).submit(f).get() }

    /** This side lets go of [d]'s link without a word to it, as one does whose goodbye never reaches a sleeping phone. */
    private fun Session.lose(d: String) = onLoop {
        val p = (field("lan") as Lan).peers[d]!!
        p.sock = null; p.out = null; p.up = false
        p.dialled = -1e9        // called long ago, not a second before as here
        javaClass.getDeclaredMethod("peersChanged").apply { isAccessible = true }.invoke(this)
    }

    private inner class Two(port: Int, base: String? = null, lan: Boolean = true, low: Boolean = true) : AutoCloseable {
        private val lo = InetAddress.getLoopbackAddress()
        @Volatile var slept = 0.0
        val pc = SessionTest.Player("PC"); val phone = SessionTest.Player("Phone")
        val kPc = SessionTest.Mem((if (low) "aaaa" else "cccc") + "0000000000${port % 100}", "PC").apply { cloud = base != null }
        val kPhone = SessionTest.Mem("bbbb0000000000${port % 100}", "Phone").apply { cloud = base != null }
        private val http = OkHttpClient.Builder().readTimeout(0, java.util.concurrent.TimeUnit.SECONDS).build()
        val a = Session(kPc, pc, http, "pc", broadcasts = { emptyList() }, port = port, base = base ?: WORKER,
            hints = if (lan) listOf(InetSocketAddress(lo, port + 1)) else emptyList())
        val b = Session(kPhone, phone, http, "phone", broadcasts = { emptyList() }, port = port + 1, base = base ?: WORKER,
            hints = if (lan) listOf(InetSocketAddress(lo, port)) else emptyList(), asleep = { slept })
        val said = CopyOnWriteArrayList<String>()
        private val feed = Thread { while (!Thread.currentThread().isInterrupted) { a.update(pc.now()); b.update(phone.now()); runCatching { Thread.sleep(40) } } }
        init {
            a.log = { said += "PC: $it" }
            b.log = { said += it }
            assertTrue(b.useCode(a.newKey()))
            feed.isDaemon = true
            play("Before")
            feed.start()
            waitFor("the phone follows", 15.0, { "$said; PC plays ${a.active == kPc.me}, seen here ${b.playing()?.title}, words ${b.lyrics?.second}" }) { b.playing()?.title == "Before" && b.lyrics?.second == "<tt>Before</tt>" }
        }
        fun play(t: String) { pc.row = Row(t, "Someone", length = 200.0); pc.queue = listOf(Row("After $t", "Someone")); pc.playing = true; pc.pos = 5.0 }
        fun current(t: String) = b.playing()?.let { it.title == t && it.queue.firstOrNull()?.title == "After $t" } == true && b.lyrics?.second == "<tt>$t</tt>"
        override fun close() { feed.interrupt(); a.close(); b.close() }
    }

    /** Whichever of the two does the calling. */
    @Test fun sameNetwork() {
        for ((port, low) in listOf(45461 to true, 45463 to false)) Two(port, low = low).use { t ->
            t.a.lose(t.kPhone.me)
            t.play("Now")
            t.slept += 3600
            // What is shown while the link is made again: never the phone's own, idle, player.
            val gaps = AtomicInteger(); val watch = Thread { while (!Thread.currentThread().isInterrupted) { if (t.b.playing() == null) gaps.incrementAndGet() } }
            watch.isDaemon = true; watch.start()
            t.b.wake("test")
            val took = waitFor("the song that plays now") { t.current("Now") }
            watch.interrupt()
            println("same network, ${if (low) "the PC" else "the phone"} calls: ${"%.2f".format(took)} s")
            assertTrue(took < 2.0, "took $took s: ${t.said}")
            assertEquals(0, gaps.get(), "the followed song went away meanwhile")
        }
    }

    /** Not long asleep, but the link is dead all the same: asked, it does not answer. */
    @Test fun deadWithoutSleeping() = Two(45465).use { t ->
        t.a.lose(t.kPhone.me)
        t.play("Now")
        t.b.wake("test")
        val took = waitFor("the song that plays now") { t.current("Now") }
        println("no sleep, dead link: ${"%.2f".format(took)} s")
        assertTrue(took < 4.0, "took $took s: ${t.said}")
    }

    /** A link that is fine stays up, however often the app is opened. */
    @Test fun aGoodLinkStays() = Two(45467).use { t ->
        val before = t.said.size
        repeat(5) { t.b.wake("test"); Thread.sleep(150) }
        Thread.sleep(3000)
        assertEquals(emptyList<String>(), t.said.drop(before).filter { "link" in it })
        assertTrue(t.current("Before"))
    }

    /** The computer was turned off meanwhile: its song goes, and nothing starts by itself here. */
    @Test fun goneMeanwhile() = Two(45469).use { t ->
        t.phone.row = Row("Own", "Phone", length = 100.0); t.phone.playing = true
        waitFor("the phone plays") { t.b.active == t.kPhone.me }
        t.b.handTo(t.kPc.me)
        waitFor("the PC plays it") { t.b.playing()?.title == "Own" && t.b.playing()?.playing == true }
        t.a.lose(t.kPhone.me)
        (t.a.field("lan") as Lan).close()
        t.slept += 3600
        t.phone.did.clear()
        t.b.wake("test")
        waitFor("let go", 9.0) { t.b.playing() == null }
        Thread.sleep(6000)
        assertFalse(t.phone.playing, "started by itself: ${t.phone.did}")
        assertTrue(t.phone.did.none { it.startsWith("rows") || it.startsWith("play=true") }, "${t.phone.did}")
    }

    /** Over the internet alone: a link cut off in sleep, and one waiting out a long time between tries. */
    @Test fun overTheInternet() = Room().use { room ->
        Two(45471, room.base, lan = false).use { t ->
            room.cutOff(t.kPhone.me)
            t.play("Now")
            Thread.sleep(600)
            assertTrue(t.current("Before"))
            t.slept += 3600
            t.b.wake("test")
            val asleep = waitFor("the song that plays now") { t.current("Now") }

            // The network goes, and tries fail until they are a long wait apart; then it is back.
            room.open = false
            room.drop(t.kPhone.me)
            waitFor("tries", 12.0) { room.refused.get() >= 2 }
            t.play("Later")
            room.open = true
            t.b.wake("network", moved = true)
            val back = waitFor("the song after that") { t.current("Later") }
            println("internet: ${"%.2f".format(asleep)} s after sleep, ${"%.2f".format(back)} s once the network is back")
            assertTrue(asleep < 2.5 && back < 2.5, "$asleep $back")
        }
    }

    /** The Worker's Connect room, as far as two devices see it. */
    private class Room : AutoCloseable {
        private inner class One(val d: String, val s: Socket) {
            @Volatile var deaf = false
            fun send(op: Int, b: ByteArray) = synchronized(this) {
                if (deaf) return@synchronized
                runCatching {
                    val o = s.getOutputStream()
                    o.write(0x80 or op)
                    if (b.size < 126) o.write(b.size) else if (b.size < 65536) { o.write(126); o.write(b.size shr 8); o.write(b.size and 255) } else error("too big")
                    o.write(b); o.flush()
                }
            }
        }
        private val door = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val here = CopyOnWriteArrayList<One>()
        private val kept = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        @Volatile var open = true
        val refused = AtomicInteger()
        val base = "http://127.0.0.1:${door.localPort}"

        init { thread { while (true) { val s = runCatching { door.accept() }.getOrNull() ?: break; thread { runCatching { serve(s) }; runCatching { s.close() } } } } }
        private fun thread(f: () -> Unit) = Thread(f).apply { isDaemon = true; start() }

        /** Nothing reaches [d] on the link it has, and it is not told. */
        fun cutOff(d: String) { here.filter { it.d == d }.forEach { it.deaf = true; here.remove(it) } }
        fun drop(d: String) { here.filter { it.d == d }.forEach { it.s.close() } }

        private fun serve(s: Socket) {
            val i = DataInputStream(s.getInputStream())
            fun line(): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) return b.toString().trim(); b.append(c.toChar()) } }
            val head = generateSequence { line().ifEmpty { null } }.toList()
            if (!open) { refused.incrementAndGet(); return }
            val key = head.first { it.startsWith("Sec-WebSocket-Key", true) }.substringAfter(":").trim()
            val yes = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
            s.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $yes\r\n\r\n".toByteArray())
            val me = One(head[0].substringAfter("?d=").substringBefore(" "), s)
            here.filter { it.d == me.d }.forEach { here.remove(it) }
            here += me
            me.send(1, """{"t":"you","now":${System.currentTimeMillis()},"n":${here.size - 1},"clock":true}""".toByteArray())
            here.filter { it !== me }.forEach { o -> kept[o.d]?.let { me.send(2, it) } }
            try {
                while (true) {
                    val op = i.readUnsignedByte() and 15
                    var n = i.readUnsignedByte() and 127
                    if (n == 126) n = i.readUnsignedShort() else if (n == 127) n = i.readLong().toInt()
                    val mask = ByteArray(4).also(i::readFully)
                    val b = ByteArray(n).also(i::readFully)
                    for (k in b.indices) b[k] = (b[k].toInt() xor mask[k and 3].toInt()).toByte()
                    if (me.deaf) continue
                    when (op) {
                        1 -> if (String(b) == "t") me.send(1, """{"t":"now","now":${System.currentTimeMillis()}}""".toByteArray())
                        2 -> { if (b[0].toInt() == 1) kept[me.d] = b; here.filter { it.d != me.d }.forEach { it.send(2, b) } }
                        8 -> return
                        9 -> me.send(10, b)
                    }
                }
            } finally { here.remove(me) }
        }
        override fun close() { door.close(); here.forEach { runCatching { it.s.close() } } }
    }
}
