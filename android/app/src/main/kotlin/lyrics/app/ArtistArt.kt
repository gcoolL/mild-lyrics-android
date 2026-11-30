package lyrics.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Artists' pictures, from the catalogue (Deezer), kept on the phone so the
 * Artists list does not ask again each time it opens: a month for a
 * picture, three days for an artist the catalogue had none of. One lookup
 * at a time, so a long list does not ask for all of its faces at once.
 */
object ArtistArt {
    private const val KEEP_MS = 30 * 86_400_000L
    private const val KEEP_MISS_MS = 3 * 86_400_000L
    private const val FILE = "artist-art.json"

    private class Got(val url: String, val at: Long)

    private var held: HashMap<String, Got>? = null
    private val lane = Mutex()

    private fun all(ctx: Context): HashMap<String, Got> = held ?: synchronized(this) {
        held ?: HashMap<String, Got>().also { map ->
            runCatching {
                val o = JSONObject(File(ctx.filesDir, FILE).readText())
                for (k in o.keys()) o.optJSONObject(k)?.let { map[k] = Got(it.optString("u"), it.optLong("t")) }
            }
            held = map
        }
    }

    private fun save(ctx: Context, map: Map<String, Got>) = runCatching {
        val o = JSONObject()
        for ((k, g) in map) o.put(k, JSONObject().put("u", g.url).put("t", g.at))
        val f = File(ctx.filesDir, FILE)
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(f)
    }

    private fun fresh(g: Got?): Boolean {
        if (g == null) return false
        val age = System.currentTimeMillis() - g.at
        return age < if (g.url.isEmpty()) KEEP_MISS_MS else KEEP_MS
    }

    /** The picture already kept for [name]: its URL, "" when the catalogue has none, null when not asked yet. */
    fun peek(ctx: Context, name: String): String? {
        val g = synchronized(this) { all(ctx)[name.trim().lowercase()] }
        return if (fresh(g)) g!!.url else g?.url?.takeIf { it.isNotEmpty() }
    }

    /** [name]'s picture, asking the catalogue when it is not kept or has gone stale; "" for none. */
    suspend fun of(ctx: Context, name: String): String {
        val key = name.trim().lowercase()
        if (key.isEmpty() || key == "unknown artist" || key == "various artists") return ""
        synchronized(this) { all(ctx)[key] }?.takeIf { fresh(it) }?.let { return it.url }
        return lane.withLock {
            synchronized(this) { all(ctx)[key] }?.takeIf { fresh(it) }?.let { return@withLock it.url }
            val found = withContext(Dispatchers.IO) {
                runCatching { Catalogue.findArtist(name) }.getOrElse { return@withContext null }
            }
            // Offline or no answer: keep what there was, and ask another time.
            if (found == null && !online(ctx)) return@withLock peek(ctx, name).orEmpty()
            val url = found?.takeIf { lyrics.player.Autoplay.norm(it.name) == lyrics.player.Autoplay.norm(name) }?.art.orEmpty()
            val snapshot = synchronized(this) { all(ctx).also { it[key] = Got(url, System.currentTimeMillis()) }.toMap() }
            withContext(Dispatchers.IO) { save(ctx, snapshot) }
            url
        }
    }

    private fun online(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(true)
}

/** [name]'s picture for a row or a page head: what is kept at once, the catalogue's once it answers; "" until then. */
@Composable
fun rememberArtistArt(name: String): String {
    val ctx = LocalContext.current.applicationContext
    val got by produceState(ArtistArt.peek(ctx, name).orEmpty(), name) { value = ArtistArt.of(ctx, name) }
    return got
}
