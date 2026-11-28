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
}
