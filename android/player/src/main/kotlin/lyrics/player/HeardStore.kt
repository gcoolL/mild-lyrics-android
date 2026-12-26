package lyrics.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Another cut of a song, said in its title: the desktop's `downloads.CUT`. */
val CUT = Regex("\\b(live|remix|mix|acoustic|demo|version|edit|instrumental|session|unplugged|orchestral|reprise|radio|" +
    "extended|sped up|slowed|bbc|stripped|piano)\\b", RegexOption.IGNORE_CASE)

/** How far a kept song's length may be from the one asked for, seconds. */
const val SAME_CUT = 8.0

/** One song kept: its upload, what its bytes are stored under, and what it is called. */
data class HeardSong(
    val id: String,
    /** The cache's key: the upload, and which of its formats. */
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val art: String,
    val length: Double,
    /** When it was last played, ms: the oldest go first. */
    val at: Long,
    /** What its link said of the sound, without what signed it. */
    val link: String = "",
    val uri: String = "",
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("key", key).put("t", title).put("a", artist).put("l", album)
        .put("art", art).put("len", length).put("at", at).put("link", link).put("uri", uri)

    companion object {
        fun of(o: JSONObject) = HeardSong(o.optString("id"), o.optString("key"), o.optString("t"), o.optString("a"), o.optString("l"),
            o.optString("art"), o.optDouble("len", 0.0), o.optLong("at"), o.optString("link"), o.optString("uri"))
    }
}

/** The (title, artist) pairs a song can be found by: every artist it credits, as compared. */
fun namesOf(title: String, artist: String): Set<Pair<String, String>> {
    val n = Autoplay.titleOf(title).ifEmpty { return emptySet() }
    return (listOf(artist) + artist.split(Regex(",|&| x | feat\\.? "))).map { Autoplay.norm(it) }.filter { it.isNotEmpty() }.map { n to it }.toSet()
}

/** Whether both titles name another cut of a song, or neither does. */
fun sameCut(a: String, b: String) = CUT.containsMatchIn(a) == CUT.containsMatchIn(b)

/**
 * Songs heard from YouTube, kept on the phone so playing one again needs no connection -- the
 * desktop's `heard_store`. The bytes are the ones that were played: nothing is fetched twice.
 */
@UnstableApi
class HeardStore private constructor(private val context: Context) {

    private val prefs = context.getSharedPreferences("mild-settings", Context.MODE_PRIVATE)
    // Not `filesDir/heard.json`: that is the app's play history (lyrics.app.Heard).
    private val index = File(context.noBackupFilesDir, "kept-songs.json")
    private val folder = File(context.noBackupFilesDir, "heard")
    private val lock = Any()
    private val songs = LinkedHashMap<String, HeardSong>()          // by key

    /** Grows with each change to which songs are kept. */
    @Volatile var rev = 0
        private set
    /** Told, on any thread, when [rev] grew. */
    @Volatile var onChange: () -> Unit = {}

    init {
        runCatching {
            val a = JSONArray(index.readText())
            for (i in 0 until a.length()) HeardSong.of(a.getJSONObject(i)).let { songs[it.key] = it }
        }
    }

    /** Bytes the store may hold (`home_keep`), never so many that the phone runs full; 0 keeps nothing. */
    private fun cap(used: Long): Long {
        val want = capOf(prefs.getString("home_keep", DEFAULT) ?: DEFAULT)
        return minOf(want, used + folder.usableSpace - SPARE).coerceAtLeast(0)
    }
    val on: Boolean get() = capOf(prefs.getString("home_keep", DEFAULT) ?: DEFAULT) > 0

    private val cache: Cache by lazy {
        SimpleCache(folder, object : CacheEvictor {
            override fun requiresCacheSpanTouches() = false
            override fun onCacheInitialized() {}
            override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) =
                shed(cache, key, length.coerceAtLeast(0))
            override fun onSpanAdded(cache: Cache, span: CacheSpan) = shed(cache, span.key, 0)
            override fun onSpanRemoved(cache: Cache, span: CacheSpan) {}
            override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {}
        }, StandaloneDatabaseProvider(context))
    }

    /** Whole songs away, the one played longest ago first, until [more] bytes fit; never [spare]'s. */
    private fun shed(cache: Cache, spare: String, more: Long) {
        var over = cache.cacheSpace + more - cap(cache.cacheSpace)
        if (over <= 0) return
        val gone = synchronized(lock) { cache.keys.filter { it != spare }.sortedBy { songs[it]?.at ?: 0L } }
        for (k in gone) {
            if (over <= 0) break
            over -= cache.getCachedBytes(k, 0, C.LENGTH_UNSET.toLong()).coerceAtLeast(0)
            cache.removeResource(k)
            synchronized(lock) { songs.remove(k) }
            changed()
        }
    }

    /** After Keep heard songs was changed: what is over goes. Blocking. */
    fun trim() { runCatching { synchronized(cache) { shed(cache, "", 0) } }; save() }

    private fun changed() { rev++; onChange() }

    private fun save() = synchronized(lock) {
        runCatching {
            val a = JSONArray()
            songs.values.forEach { a.put(it.json()) }
            val tmp = File(index.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(index)
        }
        Unit
    }

    private fun whole(key: String): Boolean = runCatching {
        val n = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        n > 0 && cache.isCached(key, 0, n)
    }.getOrDefault(false)

    /** Whether all of [key] is here. */
    fun has(key: String): Boolean = whole(key)

    /** The bytes kept under [key], as one file. Blocking; throws where they are not all here. */
    fun copy(key: String, to: File) {
        if (!whole(key)) throw java.io.IOException("not all of it is here")
        val from = CacheDataSource(cache, null)
        try {
            from.open(DataSpec.Builder().setUri(HERE + key).setKey(key).build())
            to.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = from.read(buf, 0, buf.size); if (n < 0) break; out.write(buf, 0, n) }
            }
        } finally { runCatching { from.close() } }
    }

    @Volatile private var memo: Triple<Int, List<HeardSong>, Map<Pair<String, String>, List<HeardSong>>>? = null

    private fun read(): Triple<Int, List<HeardSong>, Map<Pair<String, String>, List<HeardSong>>> {
        val r = rev
        memo?.takeIf { it.first == r }?.let { return it }
        val got = synchronized(lock) { songs.values.toList() }.filter { whole(it.key) }.sortedByDescending { it.at }.distinctBy { it.id }
        val by = HashMap<Pair<String, String>, MutableList<HeardSong>>()
        for (s in got) for (n in namesOf(s.title, s.artist)) by.getOrPut(n) { mutableListOf() }.add(s)
        return Triple(r, got, by as Map<Pair<String, String>, List<HeardSong>>).also { memo = it }
    }

    /** Every song kept whole, the last played first. */
    fun all(): List<HeardSong> = read().second

    /** The kept copy of an upload, or null. */
    fun of(id: String): HeardSong? = if (id.isEmpty()) null else synchronized(lock) { songs.values.filter { it.id == id } }.firstOrNull { whole(it.key) }

    /** The kept copy of a song known by name, as long as [length] where one is given; or null. */
    fun named(title: String, artist: String, length: Double): HeardSong? {
        val by = read().third
        for (n in namesOf(title, artist)) by[n]?.firstOrNull { s ->
            sameCut(s.title, title) && (length <= 0 || s.length <= 0 || Math.abs(length - s.length) <= SAME_CUT)
        }?.let { return it }
        return null
    }

    /** A song about to be read from its link [url]: the key its bytes go under, or null where it is not kept. */
    fun begin(t: Track, uri: String, url: String, art: String): String? {
        if (!on) return null
        val id = idOf(uri).ifEmpty { return null }
        val u = Uri.parse(url)
        val long = u.getQueryParameter("dur")?.toDoubleOrNull() ?: t.length
        // A day-long mix would push every kept song out.
        if (long * BYTES_S > capOf(prefs.getString("home_keep", DEFAULT) ?: DEFAULT) / 4) return null
        val key = id + "/" + listOf("itag", "clen").mapNotNull { u.getQueryParameter(it) }.joinToString("-").ifEmpty { "0" }
        // What the link says of the sound, and nothing that opens it.
        val said = if (u.host?.endsWith("googlevideo.com") == true) "https://kept.googlevideo.com/?" +
            listOf("mime", "clen", "dur").mapNotNull { k -> u.getQueryParameter(k)?.let { "$k=" + Uri.encode(it) } }.joinToString("&") else ""
        put(HeardSong(id, key, t.title, t.artist, t.album, art, long, System.currentTimeMillis(), said, uri))
        return key
    }

    private fun put(s: HeardSong) { synchronized(lock) { songs[s.key] = s }; save() }

    /** [s] is played again. */
    fun touch(s: HeardSong) = put(s.copy(at = System.currentTimeMillis()))

    /** A copy that would not play, away. */
    fun drop(id: String) {
        val gone = synchronized(lock) { songs.values.filter { it.id == id }.map { it.key }.onEach { songs.remove(it) } }
        gone.forEach { k -> runCatching { cache.removeResource(k) } }
        if (gone.isNotEmpty()) { save(); changed() }
    }

    /** Whether something is being written to [key] now: the player, or a fetch. */
    private fun busy(key: String): Boolean = runCatching {
        val from = cache.getCachedLength(key, 0, Long.MAX_VALUE).coerceAtLeast(0)
        val span = cache.startReadWriteNonBlocking(key, from, C.LENGTH_UNSET.toLong()) ?: return true
        if (span.isHoleSpan) cache.releaseHoleSpan(span)
        false
    }.getOrDefault(true)

    /**
     * What is missing of [key], fetched from [url]. [more] says whether to go on. Blocking; true
     * once it is all here.
     */
    fun finish(key: String, url: String, upstream: DataSource.Factory, more: () -> Boolean = { true }): Boolean {
        if (!on) return false
        if (!whole(key)) {
            if (busy(key)) return false
            var writer: CacheWriter? = null
            val spec = DataSpec.Builder().setUri(url).setKey(key).build()
            writer = CacheWriter(source(upstream).createDataSource() as CacheDataSource, spec, null) { _, _, _ -> if (!more()) writer?.cancel() }
            runCatching { writer.cache() }.onFailure { android.util.Log.i("MildStream", "not kept: $it") }
        }
        return whole(key).also { if (it) changed() }
    }

    /** What has come of [key] by itself while it played. */
    fun look(key: String) { if (whole(key)) changed() }

    private fun source(upstream: DataSource.Factory, write: Boolean = true) = CacheDataSource.Factory()
        .setCache(cache).setUpstreamDataSourceFactory(upstream)
        .setCacheWriteDataSinkFactory(if (write && on) CacheDataSink.Factory().setCache(cache) else null)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** [upstream] with what is asked for under a key read from the store, and written into it as it plays. */
    fun over(upstream: DataSource.Factory, write: Boolean = true): DataSource.Factory = DataSource.Factory {
        object : DataSource {
            private val listeners = mutableListOf<TransferListener>()
            private var now: DataSource? = null
            override fun addTransferListener(l: TransferListener) { listeners.add(l) }
            override fun open(spec: DataSpec): Long {
                val src = if (spec.key == null) upstream.createDataSource() else source(upstream, write).createDataSource()
                listeners.forEach(src::addTransferListener)
                now = src
                return src.open(spec)
            }
            override fun read(b: ByteArray, off: Int, n: Int): Int = now!!.read(b, off, n)
            override fun getUri(): Uri? = now?.uri
            override fun getResponseHeaders(): Map<String, List<String>> = now?.responseHeaders ?: emptyMap()
            override fun close() { val was = now; now = null; was?.close() }
        }
    }

    companion object {
        val SIZES = listOf("off", "1 GB", "2 GB", "5 GB", "10 GB")
        const val DEFAULT = "2 GB"
        /** An upload's audio, about: 128 kbps. */
        private const val BYTES_S = 16_000
        /** Left free on the phone whatever the setting says. */
        private const val SPARE = 1L shl 29
        /** The scheme of a kept song's address: it is never opened, as all of it is here. */
        const val HERE = "heard:"

        fun capOf(choice: String): Long = Regex("(\\d+)\\s*GB").find(choice)?.let { it.groupValues[1].toLong() shl 30 } ?: 0L

        /** What an upload is kept as: YouTube's own id, else one made of its address; "" for none. */
        fun idOf(uri: String): String = AutoSources.vidOf(uri).ifEmpty {
            if (!uri.startsWith("https://")) "" else "u_" + java.security.MessageDigest.getInstance("SHA-1").digest(uri.toByteArray())
                .take(6).joinToString("") { "%02x".format(it) }
        }

        @Volatile private var one: HeardStore? = null
        fun get(context: Context): HeardStore =
            one ?: synchronized(this) { one ?: HeardStore(context.applicationContext).also { one = it } }
    }
}
