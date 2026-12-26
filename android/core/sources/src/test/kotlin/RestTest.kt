package lyrics.sources

import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.test.*

/** What is asked again after a failure, and what is left alone. */
class RestTest {
    private class Net(val answer: (String) -> Reply?) : Http {
        val asked = mutableListOf<String>()
        val faults = mutableListOf<String>()
        override fun get(url: String, accept: String, headers: Map<String, String>) = fetch(url, headers)?.let {
            if (it.status == 200) it.body else { if (it.status != 404) blame("HTTP ${it.status}"); null }
        }
        override fun fetch(url: String, headers: Map<String, String>): Reply? = synchronized(asked) { asked.add(url); answer(url) }
        override fun post(url: String, body: ByteArray, type: String, headers: Map<String, String>): Reply? = fetch(url, headers)
        override fun blame(why: String) { faults.add(why) }
    }
    private fun ok(s: String) = Reply(200, s.toByteArray(), emptyMap())
    private fun held() = MemoryStore().also { it.write("apple-token.json", """{"token":"held","exp":99999999999}""") }

    @BeforeTest fun rested() { appleTokenRested(); amllRested(); qqRested() }

    @Test fun aFailedSearchKeepsTheKeyAndIsAFault() {
        for (status in listOf(429, 500)) {
            val net = Net { Reply(status, null, emptyMap()) }
            assertNull(appleRows(net, held(), "a b", ""))
            assertEquals(1, net.asked.size, "$status read a new key")
            assertEquals(listOf("HTTP $status"), net.faults)
        }
    }

    @Test fun aRefusedKeyIsReplacedOnce() {
        val key = "eyJa.eyJiOjF9.c"
        var fresh = false
        val net = Net { url -> when {
            "browse" in url -> ok("/assets/index1.js")
            ".js" in url -> ok("x \"$key\" y").also { fresh = true }
            fresh -> ok("""{"results":{"songs":{"data":[{"attributes":{"name":"N"}}]}}}""")
            else -> Reply(401, null, emptyMap())
        } }
        val store = held()
        assertEquals(1, appleRows(net, store, "a b", "")?.size)
        assertEquals(emptyList(), net.faults)
        assertEquals(key, appleToken(net, store))
    }

    @Test fun aFailedReadLeavesAGoodKeyInUse() {
        val net = Net { Reply(500, null, emptyMap()) }
        assertEquals("", appleToken(net, MemoryStore()))
        assertEquals("held", appleToken(net, held()))
        val n = net.asked.size
        assertEquals("", appleToken(net, MemoryStore()))
        assertEquals(n, net.asked.size, "a failed read rests")
        assertEquals("no key for Apple's catalogue", net.faults.last())
    }

    private val now = """{"code":0,"req":{"code":0,"data":{"body":{"song":{"list":[{"id":7,"name":"Clocks","singer":[{"name":"Coldplay"}],"interval":300}]}}}}}"""

    @Test fun qqsNewSearchStandsInAndTheOldRests() {
        val net = Net { if (it.startsWith(QQ_SEARCH_NOW)) ok(now) else Reply(500, null, emptyMap()) }
        repeat(2) { assertEquals(listOf(Triple(7L, "Clocks", "Coldplay")), qqHits("Clocks", "Coldplay", 300.0, net)) }
        assertEquals(1, net.asked.count { it.startsWith(QQ_SEARCH) })
        assertEquals(emptyList(), net.faults)
    }

    @Test fun qqIsBlamedWhileBothRestAndAskedAfterAReload() {
        val net = Net { Reply(500, null, emptyMap()) }
        repeat(2) { assertTrue(qqHits("Clocks", "Coldplay", 300.0, net).isEmpty()) }
        assertEquals(2, net.asked.size)
        assertEquals(listOf("HTTP 500", "HTTP 500"), net.faults)
        qqRested()
        qqHits("Clocks", "Coldplay", 300.0, net)
        assertEquals(4, net.asked.size)
    }

    @Test fun theIndexIsFetchedOnceAndRests() {
        val bad = Net { Reply(500, null, emptyMap()) }
        repeat(3) { amllIndex(bad, MemoryStore()) }
        assertEquals(1, bad.asked.size)
        assertEquals(3, bad.faults.size)
        amllRested()
        val store = MemoryStore()
        val good = Net { Thread.sleep(50); ok("""{"rawLyricFile":"a.ttml","metadata":[["musicName",["C"]],["artists",["D"]]]}""") }
        (1..4).map { Thread { amllIndex(good, store) }.apply { start() } }.forEach { it.join() }
        assertEquals(1, good.asked.size)
    }

    @Test fun anAnswerWithAFailedSourceAboveItIsAskedAgain() {
        val names = listOf("spicy", "apple", "qq", "lrclib")
        assertTrue(stands("line", "lrclib", names, emptyList()))
        assertFalse(stands("line", "lrclib", names, listOf("apple")))
        assertFalse(stands("syllable", "qq", names, listOf("apple")))
        assertTrue(stands("syllable", "apple", names, listOf("qq")))
        val dir = Files.createTempDirectory("kept").toFile()
        try {
            val doc = buildJsonObject { put("Type", "Line"); put("Content", JsonArray(listOf(JsonObject(emptyMap())))) }
            val cache = DocCache(dir)
            cache.write("t", Kept(doc, "lrclib", "LRCLIB", "line"), names, 0, missed = listOf("apple"))
            assertEquals(false, cache.read("t", names, 0)?.settled)
            cache.write("t", Kept(doc, "lrclib", "LRCLIB", "line"), names, 0)
            assertEquals(true, cache.read("t", names, 0)?.settled)
            assertEquals(listOf("t.json"), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }
}
