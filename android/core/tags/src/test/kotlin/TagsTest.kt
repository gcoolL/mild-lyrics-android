package lyrics.tags

import kotlinx.serialization.json.*
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a song's file says, and a file changed, against the desktop's (`tools/dump_tags.py`, which also checks the writing). */
class TagsTest {
    private val dir = File("src/test/resources/goldens/tags")
    private val json = File(dir, "tags.json").takeIf { it.isFile }?.let { Json.parseToJsonElement(it.readText()).jsonObject }

    private fun <T> open(f: File, mode: String = "r", use: (java.nio.channels.FileChannel) -> T): T =
        RandomAccessFile(f, mode).use { use(it.channel) }

    @Test
    fun readsWhatTheDesktopReads() {
        val files = json?.get("files")?.jsonObject ?: return println("  -- no tags.json; run python3 tools/dump_tags.py")
        val faults = mutableListOf<String>()
        for ((name, row) in files) {
            val want = row.jsonObject
            val got = open(File(dir, name)) { readSong(it) }
            if (got == null) { faults.add("$name: not read"); continue }
            fun same(what: String, a: Any?, b: Any?) { if (a != b) faults.add("$name $what: wanted $a, got $b") }
            (want["names"] as? JsonObject)?.let { n -> same("names", n.mapValues { it.value.jsonPrimitive.content }, got.names) }
            same("words", want["words"]!!.jsonPrimitive.content, got.words)
            val s = want["sound"]!!.jsonObject
            fun num(k: String) = s[k]?.jsonPrimitive?.int ?: 0
            if (name != "raw.aac") {
                same("sound", Sound(s["codec"]!!.jsonPrimitive.content, num("kbps"), num("rate"), num("bits")), got.sound)
                same("said", want["said"]!!.jsonPrimitive.content, got.sound.said())
                same("full", want["full"]!!.jsonPrimitive.content, got.sound.said(full = true))
                val long = want["length"]!!.jsonPrimitive.double
                if (Math.abs(long - got.length) > 0.11) faults.add("$name length: wanted $long, got ${got.length}")
            } else same("codec", "AAC", got.sound?.codec)
        }
        println("  tags: ${files.size} file(s), ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size)
    }

    @Test
    fun changesOnlyWhatIsAsked() {
        val j = json ?: return
        val new = j["new"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        val cover = File(dir, "cover.jpg").readBytes()
        val out = File("build/written").apply { deleteRecursively(); mkdirs() }
        for (name in j["files"]!!.jsonObject.keys) {
            if (name == "raw.aac") continue
            val from = File(dir, name)
            for ((how, names, pic) in listOf(Triple("names", new, null), Triple("cover", emptyMap(), cover), Triple("bare", emptyMap(), ByteArray(0)))) {
                val f = File(out, "$how-$name")
                open(from) { a -> open(f, "rw") { b -> writeSong(a, b, names, pic) } }
                val was = open(from) { readSong(it) }!!
                val got = open(f) { readSong(it) }!!
                assertEquals(was.names + names, got.names, "$how $name")
                assertEquals(was.words, got.words, "$how $name")
                if (pic != null) assertEquals(pic.takeIf { it.isNotEmpty() }?.toList(), got.cover?.takeIf { how == "cover" }?.toList(), "$how $name")
                assertEquals(was.length, got.length, 0.03, "$how $name")
            }
        }
    }

    /** What a download is made of: `tools/dump_tags.py --check` holds these against the desktop's own. */
    @Test
    fun makesADownloadsFile() {
        val j = json ?: return
        val song = j["song"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: return println("  -- old tags.json; run python3 tools/dump_tags.py")
        val cover = File(dir, "cover.jpg").readBytes()
        val out = File("build/written/fresh").apply { deleteRecursively(); mkdirs() }
        for (from in File(dir, "fresh").listFiles()!!.sorted()) {
            val head = from.inputStream().use { it.readNBytes(16) }
            assertEquals("." + from.extension, endingOf(head))
            var raw = from
            if (from.extension == "webm") {
                raw = File("build/${from.nameWithoutExtension}.opus")
                open(from) { a -> open(raw, "rw") { b -> webmToOpus(a, b) } }
                assertEquals(".opus", endingOf(raw.inputStream().use { it.readNBytes(16) }))
            }
            val made = File(out, raw.name)
            open(raw) { a -> open(made, "rw") { b -> writeSong(a, b, song, cover) } }
            val got = open(made) { readSong(it) }!!
            assertEquals(song.filterKeys { it in FIELDS }, got.names, from.name)
            assertEquals(song["lyrics"], got.words, from.name)
            assertEquals(cover.toList(), got.cover?.toList(), from.name)
            if (got.length > 0) assertEquals(7.31, got.length, 0.08, from.name)
        }
    }

    @Test
    fun saysWhatALinkSays() {
        assertEquals(Sound("AAC", 129), soundOfLink("https://rr1.googlevideo.com/videoplayback?mime=audio%2Fmp4&clen=3429000&dur=212.5"))
        assertEquals("MP3 128 kbps", soundOfLink("https://t4.bcbits.com/stream/x/mp3-128/12?p=0").said())
        assertEquals(null, soundOfLink("https://example.com/a.mp3"))
        assertEquals("FLAC 24-bit / 88.2 kHz 2,900 kbps", Sound("FLAC", 2900, 88200, 24).said(full = true))
    }
}
