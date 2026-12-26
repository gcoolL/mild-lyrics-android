package lyrics.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.io.IOException

/**
 * The store of songs kept once heard, on a real Android: media3's cache cannot run in a JVM test.
 *     ./gradlew :player:connectedDebugAndroidTest      (its own app: Mild Lyrics is not touched)
 */
@UnstableApi
class KeptSongsTest {
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = ctx.getSharedPreferences("mild-settings", Context.MODE_PRIVATE)
    private val sound = ByteArray(900_000) { (it * 31 + it / 251).toByte() }
    private var asked = 0
    /** YouTube, as far as the store sees it. */
    private val net = DataSource.Factory { asked++; ByteArrayDataSource(sound) }
    private val down = DataSource.Factory {
        object : androidx.media3.datasource.BaseDataSource(true) {
            override fun open(spec: DataSpec): Long = throw IOException("no connection")
            override fun read(b: ByteArray, off: Int, n: Int): Int = throw IOException("no connection")
            override fun getUri(): Uri? = null
            override fun close() {}
        }
    }
    private val page = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
    private val link = "https://rr1.googlevideo.com/videoplayback?itag=251&clen=900000&dur=212.4&mime=audio%2Fwebm&sig=secret"
    private val song = Track(-5, page, "Kept (feat. Guest)", "Keeper, Guest", "Album", -1, 212.0, 0, 0)

    private lateinit var store: HeardStore

    /** As the app starts: read from what is on the phone. media3 allows a folder one cache at a time. */
    private fun started() = HeardStore::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(ctx)
    private fun closed() { HeardStore::class.java.getDeclaredMethod("getCache").apply { isAccessible = true }.invoke(store).let { it as androidx.media3.datasource.cache.Cache }.release() }

    @BeforeTest
    fun empty() {
        prefs.edit().clear().commit()
        ctx.noBackupFilesDir.listFiles()?.forEach { it.deleteRecursively() }
        store = started()
    }

    @AfterTest
    fun close() = closed()

    private fun read(from: DataSource.Factory, uri: String, key: String?, most: Int = Int.MAX_VALUE): ByteArray {
        val src = from.createDataSource()
        val out = java.io.ByteArrayOutputStream()
        try {
            src.open(DataSpec.Builder().setUri(Uri.parse(uri)).setKey(key).build())
            val b = ByteArray(8192)
            while (out.size() < most) { val n = src.read(b, 0, b.size); if (n < 0) break; out.write(b, 0, n) }
        } finally { src.close() }
        return out.toByteArray()
    }

    @Test
    fun keepsWhatWasPlayed() {
        val key = assertNotNull(store.begin(song, page, link, "https://a/b.jpg"))
        assertContentEquals(sound, read(store.over(net), link, key))
        store.look(key)
        val s = assertNotNull(store.named("Kept", "Keeper", 212.0))
        assertEquals("dQw4w9WgXcQ", s.id)
        assertTrue("sig" !in s.link && "secret" !in s.link, "the link that opens it is not written down")
        assertContentEquals(sound, read(store.over(down), HeardStore.HERE + s.id, s.key))
        assertEquals(1, asked)
        assertNull(store.named("Kept - Live", "Keeper", 212.0))
        assertNull(store.named("Kept", "Keeper", 260.0))
        // And after the app was closed.
        closed(); store = started()
        assertEquals(listOf(s), store.all())
        assertContentEquals(sound, read(store.over(down), HeardStore.HERE + s.id, s.key))
    }

    @Test
    fun fetchesTheRestOfOneHeardInPart() {
        val key = assertNotNull(store.begin(song, page, link, ""))
        read(store.over(net), link, key, most = 300_000)
        store.look(key)
        assertEquals(emptyList(), store.all())                      // half a song is not one to play offline
        assertTrue(store.finish(key, link, net))
        assertEquals(1, store.all().size)
        assertContentEquals(sound, read(store.over(down), HeardStore.HERE, key))
    }

    @Test
    fun keepsNothingWhenOff() {
        val key = assertNotNull(store.begin(song, page, link, ""))
        assertTrue(store.finish(key, link, net))
        prefs.edit().putString("home_keep", "off").commit()
        store.trim()
        assertEquals(emptyList(), store.all())
        assertNull(store.begin(song, page, link, ""))
        assertContentEquals(sound, read(store.over(net), link, null))
    }

    @Test
    fun leavesTheHistoryAlone() {
        // The app's play history is files/heard.json: the store once wrote its own list over it.
        val history = java.io.File(ctx.filesDir, "heard.json").apply { writeText("[1]") }
        val before = ctx.filesDir.list().orEmpty().toSet()
        assertTrue(store.finish(assertNotNull(store.begin(song, page, link, "")), link, net))
        assertEquals("[1]", history.readText())
        assertEquals(before, ctx.filesDir.list().orEmpty().toSet())
    }
}
