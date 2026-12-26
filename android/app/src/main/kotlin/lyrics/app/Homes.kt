package lyrics.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import lyrics.document.writeWhole
import lyrics.player.Autoplay
import lyrics.player.Station
import lyrics.player.Track
import lyrics.sources.SongHome
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Streamed songs that came under a various-artists compilation, put back on their own album and cover.
 * Apple's search says which: asked once a song, for the one playing and the next, and remembered.
 */
object Homes {
    private const val MOST = 500
    private const val AGAIN_MS = 600_000L
    private val known = LinkedHashMap<String, SongHome>()
    private val asked = ConcurrentHashMap<String, Long>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "homes").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var file: File? = null

    fun start(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "homes.json").also { file = it }
        runCatching {
            val o = JSONObject(f.readText())
            synchronized(known) {
                for (k in o.keys()) o.getJSONObject(k).let { h ->
                    val sets = h.getJSONArray("sets")
                    known[k] = SongHome(h.getString("album"), h.getString("art"), List(sets.length()) { sets.getString(it) })
                }
            }
        }
    }

    /** The song's own album and cover where [album] is known to be such a compilation, or null. */
    fun of(title: String, artist: String, album: String): Pair<String, String>? {
        if (album.isBlank()) return null
        val h = synchronized(known) { known[Autoplay.songKey(title, artist)] } ?: return null
        return if (h.album.isNotEmpty() && h.art.isNotEmpty() && h.isSet(album)) h.album to h.art else null
    }

    /** Look up [t] if it is a streamed song nobody has asked about, and put its queue rows right. */
    fun look(t: Track?, station: Station) {
        if (t == null || t.id >= 0 || t.album.isBlank() || t.title.isBlank() || file == null || station.offline) return
        of(t.title, t.artist, t.album)?.let { (album, art) -> main.post { station.rehome(t.id, album, art) }; return }
        val key = Autoplay.songKey(t.title, t.artist)
        val now = System.currentTimeMillis()
        val ask = key + "|" + t.album
        if (now - (asked[ask] ?: 0L) < AGAIN_MS) return
        asked[ask] = now
        worker.execute {
            val had = synchronized(known) { known[key] }
            var h = had ?: Catalogue.home(t.title, t.artist, t.length) ?: return@execute
            // On neither its own album nor a set Apple's rows had: Deezer says what that one is.
            if (h.album.isNotEmpty() && !h.isSet(t.album) && lyrics.sources.albumKey(h.album) != lyrics.sources.albumKey(t.album) &&
                Catalogue.isSet(t.album)) h = SongHome(h.album, h.art, h.sets + t.album)
            if (h === had) return@execute
            synchronized(known) {
                known[key] = h
                while (known.size > MOST) known.remove(known.keys.first())
                runCatching {
                    val o = JSONObject()
                    for ((k, v) in known) o.put(k, JSONObject().put("album", v.album).put("art", v.art).put("sets", JSONArray(v.sets)))
                    file?.writeWhole(o.toString())
                }
            }
            of(t.title, t.artist, t.album)?.let { (album, art) -> main.post { station.rehome(t.id, album, art) } }
        }
    }
}
