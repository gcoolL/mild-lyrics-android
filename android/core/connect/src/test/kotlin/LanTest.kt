package lyrics.connect

import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.*

class LanTest {
    @Test fun twoLink() {
        val lo = InetAddress.getLoopbackAddress()
        val key = Code.fresh()
        val la = Executors.newSingleThreadScheduledExecutor()
        val lb = Executors.newSingleThreadScheduledExecutor()
        val got = java.util.concurrent.CopyOnWriteArrayList<String>()
        val a = Lan(Sealer(key), "aaaa000000000001", "A", "phone", la, 45331, listOf(InetSocketAddress(lo, 45332)),
            got = { d, m -> got += "a<-$d:${m.str("t")}" }, changed = { println("a changed") }, broadcasts = { emptyList() })
        val b = Lan(Sealer(key), "bbbb000000000002", "B", "pc", lb, 45332, listOf(InetSocketAddress(lo, 45331)),
            got = { d, m -> got += "b<-$d:${m.str("t")}" }, changed = { println("b changed") }, broadcasts = { emptyList() })
        println("udp ${a.udpOk} ${b.udpOk}")
        Thread.sleep(2500)
        println("peers a=${a.peers.keys} up=${a.linked()} b=${b.peers.keys} up=${b.linked()}")
        a.close(); b.close()
    }

    /** Sent together, they arrive in order: one that comes after a later one is dropped. The last ones too, sent as the link closes. */
    @Test fun nothingIsOvertaken() {
        val lo = InetAddress.getLoopbackAddress()
        val key = Code.fresh()
        val la = Executors.newSingleThreadScheduledExecutor()
        val lb = Executors.newSingleThreadScheduledExecutor()
        val got = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val a = Lan(Sealer(key), "aaaa000000000001", "A", "phone", la, 45333, listOf(InetSocketAddress(lo, 45334)),
            got = { _, _ -> }, changed = {}, broadcasts = { emptyList() })
        val b = Lan(Sealer(key), "bbbb000000000002", "B", "pc", lb, 45334, listOf(InetSocketAddress(lo, 45333)),
            got = { _, m -> got += m.num("i")!!.toInt() }, changed = {}, broadcasts = { emptyList() })
        try {
            val end = mono() + 8
            while (a.linked().isEmpty() || b.linked().isEmpty()) { assertTrue(mono() < end, "linked"); Thread.sleep(20) }
            la.submit {
                repeat(500) { i -> a.send("bbbb000000000002", kotlinx.serialization.json.buildJsonObject {
                    put("t", kotlinx.serialization.json.JsonPrimitive("x")); put("i", kotlinx.serialization.json.JsonPrimitive(i)) }) }
                a.close()
            }.get()
            while (got.size < 500 && mono() < end) Thread.sleep(20)
            assertEquals((0 until 500).toList(), got.toList())
        } finally { b.close(); la.shutdownNow(); lb.shutdownNow() }
    }
}
