package lyrics.connect

import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.*

/** Two sessions over loopback, each with a pretend player. */
class SessionTest {
    class Player(val name: String) : Hands {
        @Volatile var row: Row? = null
        @Volatile var playing = false
        @Volatile var pos = 0.0
        @Volatile var queue = listOf<Row>()
        val did = java.util.concurrent.CopyOnWriteArrayList<String>()
        fun now() = Now(row, row?.let { "${it.title}|${it.artist}" }.orEmpty(), playing, pos, 200.0, 0.5,
            queue, "q${queue.size}", if (row != null) "lk-${row!!.title}" else "",
            { "<tt>${row?.title}</tt>" }, "Test source")
        override fun toggle() { playing = !playing; did += "toggle" }
        override fun play(on: Boolean) { playing = on; did += "play=$on" }
        override fun next() { did += "next" }
        override fun previous() { did += "prev" }
        override fun seek(to: Double) { pos = to; did += "seek=${"%.1f".format(to)}" }
        override fun volume(v: Double) { did += "vol=$v" }
        override fun jump(i: Int) { did += "jump=$i" }
        /** A player that takes a song but can't start it. */
        @Volatile var dead = false
        override fun playRows(rows: List<Row>, pos: Double, playing: Boolean) {
            row = rows[0]; queue = rows.drop(1); this.pos = 0.0; this.playing = playing && !dead; did += "rows=${rows[0].title}"
        }
        /** A real player's pause lands a moment after it is asked for; this one, after [pauseLag] ms. */
        @Volatile var pauseLag = 0L
        /** A stalled player: the pause never lands. */
        @Volatile var stuck = false
        /** Paused under another app's sound (audio focus lost for a while): still meaning to play. */
        @Volatile var held = false
        /** The other app lets go of the sound: a held player starts again by itself. */
        fun focusBack() { if (held) { held = false; playing = true } }
        override fun pause() {
            did += "pause"
            held = false
            if (stuck) return
            if (pauseLag == 0L) playing = false
            else Thread { Thread.sleep(pauseLag); playing = false }.start()
        }
        override fun toast(text: String) { did += "toast:$text" }
    }

    class Mem(override val me: String, override var name: String) : Keep {
        override var key: ByteArray? = null
        override var on = false
        override var cloud = false
        override var known: Map<String, Pair<String, String>> = emptyMap()
        override var old: List<ByteArray> = emptyList()
    }

    private fun waitFor(what: String, secs: Double = 8.0, ok: () -> Boolean) {
        val end = mono() + secs
        while (mono() < end) { if (ok()) return; Thread.sleep(50) }
        fail("timed out: $what")
    }

    @Test fun pairPlayCommandAndHandOver() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val pa = Player("A"); val pb = Player("B")
        val ka = Mem("aaaa000000000001", "Phone A"); val kb = Mem("bbbb000000000002", "PC B")
        val a = Session(ka, pa, http, "phone", broadcasts = { emptyList() }, port = 45311,
            hints = listOf(InetSocketAddress(lo, 45312)))
        val b = Session(kb, pb, http, "pc", broadcasts = { emptyList() }, port = 45312,
            hints = listOf(InetSocketAddress(lo, 45311)))
        val code = a.newKey()
        assertTrue(b.useCode("scan: $code"))
        try {
            waitFor("linked") { a.deviceList().any { it.online && !it.here } && b.deviceList().any { it.online && !it.here } }
            assertEquals("PC B", a.deviceList()[1].name)

            // A plays: it becomes the playing device; B sees it, its lyrics and its queue.
            pa.row = Row("Song One", "Someone", "Album", 200.0, yt = "abc123def45")
            pa.queue = listOf(Row("Song Two", "Someone"), Row("Song Three", "Else"))
            pa.playing = true; pa.pos = 12.0
            val feed = Thread { while (!Thread.currentThread().isInterrupted) { a.update(pa.now()); b.update(pb.now()); runCatching { Thread.sleep(50) } } }
            feed.isDaemon = true; feed.start()
            waitFor("B hears A") { b.playing()?.title == "Song One" }
            waitFor("lyrics") { b.lyrics?.second == "<tt>Song One</tt>" }
            waitFor("queue") { b.playing()?.queue?.size == 2 }
            assertEquals(ka.me, b.active)
            assertTrue(kotlin.math.abs(b.playing()!!.position() - 12.0) < 1.0)

            // A song picked on B plays on A (Spotify Connect's way), with what follows it.
            b.playThere(listOf(Row("Picked On B", "Someone"), Row("Then This", "Someone")))
            waitFor("picked there") { "rows=Picked On B" in pa.did }
            assertEquals(listOf("Then This"), pa.queue.map { it.title })
            pa.playing = true

            // B steers A.
            b.command("toggle")
            waitFor("toggled") { "toggle" in pa.did }
            b.command("seek", 50.0)
            waitFor("seeked") { "seek=50.0" in pa.did }

            // B takes the playing over: A pauses, B plays A's song and queue from A's place. A's pause
            // lands late, as a real player's does: that must not read as A starting again.
            pa.playing = true
            // (once A knows it plays: taken in the same instant, the playing it had yet to see was a new start)
            waitFor("A plays again") { b.playing()?.playing == true }
            pa.pauseLag = 600
            b.takeHere()
            waitFor("handed") { pb.row?.title == "Picked On B" && "pause" in pa.did }
            assertEquals(listOf("Then This"), pb.queue.map { it.title })
            assertEquals(kb.me, b.active)
            waitFor("A follows B") { a.active == kb.me && a.playing()?.title == "Picked On B" }
            Thread.sleep(1500)
            assertEquals(kb.me, a.active, "A took the playing back from its own late pause")
            assertEquals(kb.me, b.active)
            waitFor("B seeked to A's place") { pb.did.any { it.startsWith("seek=") } }

            // Disconnect keeps the key; connecting again finds B.
            a.stop()
            assertTrue(a.paired)
            waitFor("B sees A gone") { b.deviceList().none { it.online && !it.here } }
            a.start()
            waitFor("relinked") { a.deviceList().any { it.online && !it.here } }
            feed.interrupt()
        } finally {
            a.close(); b.close()
        }
    }

    @Test fun followInsteadOfTakingOver() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val pa = Player("A"); val pb = Player("B")
        val ka = Mem("aaaa000000000011", "PC A"); val kb = Mem("bbbb000000000012", "Phone B")
        val a = Session(ka, pa, http, "pc", broadcasts = { emptyList() }, port = 45321,
            hints = listOf(InetSocketAddress(lo, 45322)))
        val b = Session(kb, pb, http, "phone", broadcasts = { emptyList() }, port = 45322,
            hints = listOf(InetSocketAddress(lo, 45321)))
        val code = a.newKey()
        assertTrue(b.useCode(code))
        val feed = Thread { while (!Thread.currentThread().isInterrupted) { a.update(pa.now()); b.update(pb.now()); runCatching { Thread.sleep(50) } } }
        feed.isDaemon = true
        try {
            waitFor("linked") { a.deviceList().any { it.online && !it.here } && b.deviceList().any { it.online && !it.here } }
            pa.row = Row("On The PC", "Someone", length = 200.0); pa.playing = true; pa.pos = 30.0
            feed.start()
            waitFor("B hears A") { b.playing()?.title == "On The PC" }

            // B stops following and plays its own song: A plays on, untouched.
            b.detach(true)
            waitFor("detached") { b.detached }
            pb.row = Row("On The Phone", "Else", length = 180.0); pb.playing = true
            Thread.sleep(1200)
            assertNull(b.playing())
            assertEquals(ka.me, b.active)
            assertTrue(pa.playing && "pause" !in pa.did, "B took A over while not following")

            // Follow: B shows A again and its own song pauses; A keeps its song.
            b.follow()
            waitFor("following") { !b.detached && b.playing()?.title == "On The PC" }
            waitFor("B paused") { !pb.playing }
            assertEquals("On The PC", pa.row?.title)
            assertTrue(pa.playing)
            // A paused longer than IDLE_TAKE: following must not turn into B claiming it.
            pa.playing = false
            Thread.sleep(5000)
            assertEquals(ka.me, b.active)
            assertEquals(ka.me, a.active)

            // Not following, a tap on A sends B's own song there (not a "take" of A's own).
            b.detach(true)
            pb.playing = true
            waitFor("detached again") { b.detached }
            Thread.sleep(400)
            b.handTo(ka.me)
            waitFor("B's song on A") { pa.row?.title == "On The Phone" }
            waitFor("A plays") { b.active == ka.me && b.playing()?.title == "On The Phone" }
            feed.interrupt()
        } finally {
            feed.interrupt(); a.close(); b.close()
        }
    }

    /**
     * The phone's own song was held quiet by another app (a video) when the PC
     * started playing; opened again, the other app let go of the sound and the
     * old song started by itself, and took the playing from the PC.
     */
    @Test fun heldSongDoesNotComeBackOverTheFollowedOne() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val pa = Player("A"); val pb = Player("B")
        val ka = Mem("aaaa000000000031", "PC A"); val kb = Mem("bbbb000000000032", "Phone B")
        val a = Session(ka, pa, http, "pc", broadcasts = { emptyList() }, port = 45331,
            hints = listOf(InetSocketAddress(lo, 45332)))
        val b = Session(kb, pb, http, "phone", broadcasts = { emptyList() }, port = 45332,
            hints = listOf(InetSocketAddress(lo, 45331)))
        val code = a.newKey()
        assertTrue(b.useCode(code))
        val feed = Thread { while (!Thread.currentThread().isInterrupted) { a.update(pa.now()); b.update(pb.now()); runCatching { Thread.sleep(50) } } }
        feed.isDaemon = true
        try {
            waitFor("linked") { a.deviceList().any { it.online && !it.here } && b.deviceList().any { it.online && !it.here } }
            pb.row = Row("Old Phone Song", "Else", length = 180.0); pb.playing = false; pb.held = true
            pa.row = Row("On The PC", "Someone", length = 200.0); pa.playing = true; pa.pos = 30.0
            feed.start()
            waitFor("B follows A") { b.playing()?.title == "On The PC" }
            waitFor("B's held song let go") { "pause" in pb.did }
            pb.focusBack()
            Thread.sleep(1500)
            assertFalse(pb.playing, "the held song started again")
            assertEquals(ka.me, b.active)
            assertEquals(ka.me, a.active)
            assertTrue(pa.playing && "pause" !in pa.did, "the PC was stood down")

            // The same, while the phone was the playing device when the PC started.
            b.takeHere()
            waitFor("B plays") { b.active == kb.me && a.active == kb.me && pb.playing }
            pb.playing = false; pb.held = true; pb.did.clear()
            pa.row = Row("PC Again", "Someone", length = 200.0); pa.playing = true
            a.update(pa.now())
            Thread.sleep(300)
            // A fresh start on A (as a press of play there does: no newer "since" otherwise).
            a.javaClass.getDeclaredMethod("claim").apply { isAccessible = true }.let { m ->
                val loop = a.javaClass.getDeclaredField("loop").apply { isAccessible = true }.get(a)
                    as java.util.concurrent.ScheduledExecutorService
                loop.submit { m.invoke(a) }.get()
            }
            waitFor("B stands down") { b.active == ka.me && "pause" in pb.did }
            pb.focusBack()
            Thread.sleep(1500)
            assertFalse(pb.playing, "the held song started again after a stand-down")
            assertEquals(ka.me, b.active)
            feed.interrupt()
        } finally {
            feed.interrupt(); a.close(); b.close()
        }
    }

    /** Two linked sessions, A playing [song] at 40 s, the feed running; [body] gets them. */
    private fun linkedPlaying(base: Int, song: String, body: (Session, Session, Player, Player, Mem, Mem) -> Unit) {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val pa = Player("A"); val pb = Player("B")
        val ka = Mem("aaaa0000000000${base}", "Phone A"); val kb = Mem("bbbb0000000000${base}", "PC B")
        val a = Session(ka, pa, http, "phone", broadcasts = { emptyList() }, port = 45300 + base,
            hints = listOf(InetSocketAddress(lo, 45301 + base)))
        val b = Session(kb, pb, http, "pc", broadcasts = { emptyList() }, port = 45301 + base,
            hints = listOf(InetSocketAddress(lo, 45300 + base)))
        assertTrue(b.useCode(a.newKey()))
        val feed = Thread { while (!Thread.currentThread().isInterrupted) { a.update(pa.now()); b.update(pb.now()); runCatching { Thread.sleep(50) } } }
        feed.isDaemon = true
        try {
            waitFor("linked") { a.deviceList().any { it.online && !it.here } && b.deviceList().any { it.online && !it.here } }
            pa.row = Row(song, "Someone", length = 200.0); pa.playing = true; pa.pos = 40.0
            feed.start()
            waitFor("B hears A") { b.playing()?.title == song }
            body(a, b, pa, pb, ka, kb)
        } finally {
            feed.interrupt(); a.close(); b.close()
        }
    }

    /** What autoplay queued goes over as autoplay's: it was taken for songs chosen by hand. */
    @Test fun autoplaysSongsStayAutoplays() = linkedPlaying(71, "Chosen") { a, b, pa, pb, _, kb ->
        pa.queue = listOf(Row("By Hand", "Someone"), Row("Found", "Someone", auto = true), Row("Found Too", "Else", auto = true))
        waitFor("B sees the queue") { b.playing()?.queue?.map { it.auto } == listOf(false, true, true) }
        a.handTo(kb.me)
        waitFor("B plays it") { pb.row?.title == "Chosen" && pb.playing }
        assertEquals(listOf("By Hand" to false, "Found" to true, "Found Too" to true), pb.queue.map { it.title to it.auto })
    }

    /** A pause and the play after it (a seek loading) are each said at once: the words elsewhere wait for them. */
    @Test fun playingAgainIsSaidAtOnce() = linkedPlaying(81, "Sought") { _, b, pa, _, _, _ ->
        Thread.sleep(600)
        for (n in 1..3) {
            pa.playing = false
            waitFor("B hears the pause") { b.playing()?.playing == false }
            val t = mono()
            pa.playing = true
            while (b.playing()?.playing != true && mono() - t < 2) Thread.sleep(5)
            assertTrue(mono() - t < 0.25, "after %.2f s".format(mono() - t))
            Thread.sleep(300)
        }
    }

    @Test fun aHandOffThatNeverPlaysComesBack() = linkedPlaying(41, "Handed Away") { a, _, pa, pb, ka, kb ->
        // B answers the hand-off but its player can't start the song: nothing plays anywhere.
        pb.dead = true
        a.handTo(kb.me)
        waitFor("B took it") { "rows=Handed Away" in pb.did && "pause" in pa.did }
        assertFalse(pa.playing)
        Thread.sleep(4000)
        assertFalse(pa.playing, "came back before B had its chance")
        // LAND_SURE after the hand-off with B never heard playing: A plays it on.
        waitFor("A plays again", 12.0) { pa.playing && a.active == ka.me }
        assertTrue(pa.did.any { it.startsWith("toast:Nothing played on") })
    }

    @Test fun aLostDeviceHandsTheSongBack() = linkedPlaying(51, "Carried On") { a, b, pa, pb, ka, kb ->
        a.handTo(kb.me)
        waitFor("B plays it") { pb.row?.title == "Carried On" && pb.playing && a.active == kb.me }
        waitFor("B at the handed place") { pb.did.any { it.startsWith("seek=") } }
        pb.pos = 70.0
        Thread.sleep(1500)
        // B goes (its app closed, the link dropped) while it plays: after LOST_GRACE the song plays here, near B's place.
        b.stop()
        waitFor("A plays it on", 12.0) { "rows=Carried On" in pa.did && a.active == ka.me }
        assertTrue(pa.did.any { it.startsWith("toast:Lost ") })
        waitFor("A seeked to B's place") { pa.did.any { it.startsWith("seek=") && it.removePrefix("seek=").toDouble() > 65 } }
    }

    @Test fun aPausedLostDeviceIsLeftAlone() = linkedPlaying(61, "Left Paused") { a, b, pa, pb, ka, kb ->
        a.handTo(kb.me)
        waitFor("B plays it") { pb.playing && a.playing()?.playing == true }
        pb.playing = false
        waitFor("A sees B paused") { a.playing()?.playing == false }
        b.stop()
        Thread.sleep(8000)
        assertFalse(pa.playing, "a song paused on purpose started again here")
        assertFalse("rows=Left Paused" in pa.did)
    }

    @Test fun shortPauseIsNotIdle() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val pa = Player("A"); val pb = Player("B")
        val ka = Mem("aaaa000000000031", "PC A"); val kb = Mem("bbbb000000000032", "Phone B")
        val a = Session(ka, pa, http, "pc", broadcasts = { emptyList() }, port = 45331,
            hints = listOf(InetSocketAddress(lo, 45332)))
        val b = Session(kb, pb, http, "phone", broadcasts = { emptyList() }, port = 45332,
            hints = listOf(InetSocketAddress(lo, 45331)))
        assertTrue(b.useCode(a.newKey()))
        val feed = Thread { while (!Thread.currentThread().isInterrupted) { a.update(pa.now()); b.update(pb.now()); runCatching { Thread.sleep(50) } } }
        feed.isDaemon = true
        try {
            waitFor("linked") { a.deviceList().any { it.online && !it.here } && b.deviceList().any { it.online && !it.here } }
            pb.row = Row("On The Phone", "Else", length = 180.0); pb.playing = true; pb.pos = 28.0
            pb.stuck = true
            feed.start()
            waitFor("A hears B") { a.playing()?.title == "On The Phone" }
            // A starts its own song: A plays; B stands down, but its stalled player still says it plays.
            pa.row = Row("On The PC", "Someone", length = 200.0); pa.playing = true; pa.pos = 10.0
            waitFor("B follows A") { b.playing()?.title == "On The PC" }
            assertTrue(pb.playing && "pause" in pb.did)
            Thread.sleep(4500)                       // past IDLE_TAKE since A became the playing device
            // A skips: paused a moment while the next song loads. B must not take the playing back.
            pa.playing = false
            Thread.sleep(1200)
            pa.playing = true
            Thread.sleep(1200)
            assertEquals(ka.me, a.active)
            assertEquals(ka.me, b.active)
        } finally {
            feed.interrupt(); a.close(); b.close()
        }
    }

    @Test fun forgetsOnlyADeviceNotSeen() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val ka = Mem("aaaa000000000021", "PC A"); val kb = Mem("bbbb000000000022", "Phone B")
        val a = Session(ka, Player("A"), http, "pc", broadcasts = { emptyList() }, port = 45321,
            hints = listOf(InetSocketAddress(lo, 45322)))
        val b = Session(kb, Player("B"), http, "phone", broadcasts = { emptyList() }, port = 45322,
            hints = listOf(InetSocketAddress(lo, 45321)))
        try {
            assertTrue(b.useCode(a.newKey()))
            waitFor("linked") { a.deviceList().any { it.online && !it.here } }
            // The same phone, before a reinstall gave it a new id.
            ka.known = ka.known + ("cccc000000000023" to ("Phone B" to "phone"))
            assertEquals(3, a.deviceList().size)
            a.forgetDevice("cccc000000000023")
            a.forgetDevice(kb.me)          // seen: stays
            a.forgetDevice(ka.me)          // this device: stays
            waitFor("old one gone") { "cccc000000000023" !in ka.known }
            assertEquals(listOf(ka.me, kb.me), a.deviceList().map { it.d })
        } finally {
            a.close(); b.close()
        }
    }

    @Test fun foreignKeyNeverLinks() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val a = Session(Mem("aaaa000000000003", "A"), Player("A"), http, broadcasts = { emptyList() }, port = 45321,
            hints = listOf(InetSocketAddress(lo, 45322)))
        val b = Session(Mem("bbbb000000000004", "B"), Player("B"), http, broadcasts = { emptyList() }, port = 45322,
            hints = listOf(InetSocketAddress(lo, 45321)))
        a.newKey(); b.newKey()
        try {
            Thread.sleep(4000)
            assertTrue(a.deviceList().size == 1 && b.deviceList().size == 1)
            // Each says why: a device here beacons under another code.
            assertEquals(1, a.otherDevices())
            assertEquals(1, b.otherDevices())
        } finally { a.close(); b.close() }
    }

    /**
     * 2026-12-18: the phone and the PC sat on two keys and never saw each other -- one had
     * joined another code while the other was off, and missed the `key` handover. The one
     * on the new key now hands it to a paired device it hears on its old one.
     */
    @Test fun aDeviceLeftOnAnOldKeyIsBroughtAlong() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val ka = Mem("aaaa000000000031", "A"); val kb = Mem("bbbb000000000032", "B")
        val a = Session(ka, Player("A"), http, broadcasts = { emptyList() }, port = 45331,
            hints = listOf(InetSocketAddress(lo, 45332)))
        val b = Session(kb, Player("B"), http, broadcasts = { emptyList() }, port = 45332,
            hints = listOf(InetSocketAddress(lo, 45331)))
        val first = a.newKey()
        assertTrue(b.useCode(first))
        try {
            waitFor("linked") { a.deviceList().any { it.online && !it.here } && b.deviceList().any { it.online && !it.here } }
            b.stop()                                             // B is off...
            assertTrue(a.useCode(Code.of(Code.fresh())))         // ...while A joins another group
            assertEquals(1, ka.old.size)
            assertNotEquals(a.code(), b.code())
            b.start()                                            // B is back, on the old key
            waitFor("B on A's new key", 15.0) { b.code() == a.code() }
            waitFor("linked again", 10.0) { a.deviceList().any { it.online && it.d == kb.me } && b.deviceList().any { it.online && it.d == ka.me } }
            assertEquals(0, a.otherDevices())
        } finally { a.close(); b.close() }
    }

    @Test fun aNewCodeLeavesTheOthersBehind() {
        val lo = InetAddress.getLoopbackAddress()
        val http = OkHttpClient()
        val ka = Mem("aaaa000000000041", "A"); val kb = Mem("bbbb000000000042", "B")
        val a = Session(ka, Player("A"), http, broadcasts = { emptyList() }, port = 45341 + 100,
            hints = listOf(InetSocketAddress(lo, 45442)))
        val b = Session(kb, Player("B"), http, broadcasts = { emptyList() }, port = 45442,
            hints = listOf(InetSocketAddress(lo, 45441)))
        assertTrue(b.useCode(a.newKey()))
        try {
            waitFor("linked") { a.deviceList().any { it.online && !it.here } }
            b.stop()
            a.newKey()                                           // on purpose: nobody comes along
            assertTrue(ka.old.isEmpty())
            b.start()
            Thread.sleep(5000)
            assertNotEquals(a.code(), b.code())
        } finally { a.close(); b.close() }
    }

    /** The PC's `offs`, as its own pack_text made it (a key with a non-number dropped). */
    @Test fun offsetsAsThePcSendsThem() {
        val got = Session.offsetsOf("eNqrVjIp9Qk1y/B1zvL1NDf1NXQ0KvEODXRWsjLQMzLVUTK3yKiorHCz8CjxcDU2jMzzCM43T092CC7ITK5U8KksykwuVji0XSE5Pze3NC+zpFKhRsE3MSVVIalSIT1ZyUrXQM9QR6lCyUopKTFFqRYAXuUifQ==")
        assertEquals(mapOf("4uLU6hMCjMI75M1A2tKUQC" to 0.25,
            "78hxyxF8HtHE31YnHSo7gc@Spicy Lyrics · community | Made by gc" to -0.1), got)
        assertNull(Session.offsetsOf("not packed"))
    }

    @Test fun packRoundTrip() {
        val t = "<tt>" + "lyric line ".repeat(500) + "ü</tt>"
        assertEquals(t, Session.unpack(Session.pack(t)))
    }
}
