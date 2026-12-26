package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import android.view.TextureView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.sources.Net
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/**
 * Animated album covers -- the desktop's `motion_url` and `best_variant`.
 *
 * The animation belongs to the RECORD, so the album is looked up (the iTunes
 * search, then music.apple.com's own search where the index runs behind), its
 * page is read for the ambient video, and the smallest rendition that is at
 * least 480 px is picked. The desktop decodes it into 1.4 GB of frames; here
 * ExoPlayer plays the HLS stream straight into the cover, looping, with its
 * segments in a 256 MB cache so a song played again costs nothing.
 *
 * A record with no animation is remembered for 30 days, as on the desktop.
 */
object Motion {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val AMP_VIDEO = Regex("<amp-ambient-video[^>]+src=\"([^\"]+\\.m3u8)\"")
    private val HLS_VARIANT = Regex("^#EXT-X-STREAM-INF:.*?RESOLUTION=(\\d+)x(\\d+)")
    private val AM_ALBUM = Regex("music\\.apple\\.com/[a-z]{2}/album/[^/\"?]+/(\\d+)")
    private val EDITION = Regex("\\s*(?:[(\\[][^()\\[\\]]*(?:deluxe|edition|version|remaster|expanded|anniversary|special|bonus|explicit|reissue)[^()\\[\\]]*[)\\]]" +
        "|-\\s*(?:single|ep|deluxe\\b.*|.*\\bedition\\b.*|.*\\bversion\\b.*))\\s*$", RegexOption.IGNORE_CASE)
    private const val MISS_TTL = 30L * 86400 * 1000
    private const val WANT_PX = 480

    private fun get(url: String): String? = runCatching {
        Net.client.newCall(Request.Builder().url(url).header("User-Agent", UA)
            .header("Accept-Language", "en-US,en;q=0.9").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    private fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun loose(a: String, b: String): Boolean {
        val ka = key(a); val kb = key(b)
        if (ka.isEmpty() || kb.isEmpty()) return false
        return ka == kb || (ka.length >= 4 && ka in kb) || (kb.length >= 4 && kb in ka)
    }
    private fun plain(name: String): String {
        var out = name
        repeat(2) { out = EDITION.replace(out, "") }
        return out.trim().ifEmpty { name }
    }
    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun itunesAlbums(term: String): List<JSONObject> = runCatching {
        val o = JSONObject(get("https://itunes.apple.com/search?term=${q(term)}&entity=album&limit=10") ?: return emptyList())
        val arr = o.optJSONArray("results") ?: return emptyList()
        (0 until arr.length()).map { arr.getJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun webAlbums(term: String): List<JSONObject> = runCatching {
        val html = get("https://music.apple.com/us/search?term=${q(term)}") ?: return emptyList()
        val ids = AM_ALBUM.findAll(html).map { it.groupValues[1] }.distinct().take(12).toList()
        if (ids.isEmpty()) return emptyList()
        val o = JSONObject(get("https://itunes.apple.com/lookup?id=${ids.joinToString(",")}") ?: return emptyList())
        val arr = o.optJSONArray("results") ?: return emptyList()
        (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optString("wrapperType") == "collection" }
    }.getOrDefault(emptyList())

    /** The animated cover's master playlist for this record, or "". */
    fun motionUrl(artist: String, album: String, title: String): String {
        val single = album.isBlank() || loose(plain(album), plain(title))
        val name = album.ifBlank { title }
        if (name.isBlank() || artist.isBlank()) return ""
        val terms = listOf("$artist $name", "$artist ${plain(name)}", if (single && title.isNotBlank()) "$artist $title" else "")
            .map { it.split(Regex("\\s+")).filter { w -> w.isNotEmpty() }.joinToString(" ") }.filter { it.isNotEmpty() }.distinct()
        val keep = mutableListOf<Pair<Int, String>>()
        val seen = HashSet<String>()
        for (finder in listOf(::itunesAlbums, ::webAlbums)) {
            for (term in terms) for (hit in finder(term)) {
                val url = hit.optString("collectionViewUrl").substringBefore('?')
                val theirs = hit.optString("collectionName")
                val by = hit.optString("artistName")
                if (url.isEmpty() || url in seen || !(loose(name, theirs) && loose(artist, by))) continue
                seen.add(url)
                val rank = when {
                    key(theirs) == key(name) -> 0
                    key(plain(theirs)) == key(plain(name)) -> 1
                    else -> 2
                }
                keep.add(rank to url)
            }
            if (keep.isNotEmpty()) break
        }
        for ((_, url) in keep.sortedBy { it.first }) {
            val found = get(url)?.let { AMP_VIDEO.find(it) } ?: continue
            return found.groupValues[1]
        }
        return ""
    }

    /** The smallest rendition at least [WANT_PX] wide -- a cover is small, and the phone's data is not free. */
    fun variant(master: String): String {
        val text = get(master) ?: return master
        val lines = text.lines()
        var best: Pair<Int, String>? = null
        for ((i, line) in lines.withIndex()) {
            val m = HLS_VARIANT.find(line) ?: continue
            val w = m.groupValues[1].toInt()
            val next = lines.drop(i + 1).take(3).map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            val url = java.net.URI(master).resolve(next).toString()
            val score = if (w >= WANT_PX) w else 100_000 - w
            if (best == null || score < best.first) best = score to url
        }
        return best?.second ?: master
    }

    // ---- the memo ----------------------------------------------------------

    private var memo: JSONObject? = null
    private fun memoFile(ctx: Context) = File(ctx.filesDir, "motion/known.json").apply { parentFile?.mkdirs() }

    @Synchronized
    private fun memo(ctx: Context): JSONObject = memo ?: runCatching { JSONObject(memoFile(ctx).readText()) }
        .getOrDefault(JSONObject()).also { memo = it }

    /** The stream for a record, remembered; "" for none. Blocking. */
    /** The song a motion cover is for, as [rememberMotionCover] and the cover's colours both name it. */
    fun songKey(artist: String, album: String, title: String) = key(artist) + "|" + key(album.ifBlank { title })

    /** The colours of the motion cover showing, for the song it is for. */
    var palette by androidx.compose.runtime.mutableStateOf<Pair<String, List<androidx.compose.ui.graphics.Color>>?>(null)
        private set

    fun paletteFor(song: String, frame: android.graphics.Bitmap) {
        val p = runCatching { lyrics.viewer.paletteOf(frame) }.getOrNull() ?: return
        palette = song to p
    }

    fun find(ctx: Context, artist: String, album: String, title: String): String {
        val k = key(artist) + "|" + key(album.ifBlank { title })
        synchronized(this) {
            memo(ctx).optJSONObject(k)?.let { rec ->
                val url = rec.optString("url")
                if (url.isNotEmpty()) return url
                if (System.currentTimeMillis() - rec.optLong("at") < MISS_TTL) return ""
            }
        }
        val master = runCatching { motionUrl(artist, album, title) }.getOrDefault("")
        val url = if (master.isEmpty()) "" else variant(master)
        synchronized(this) {
            memo(ctx).put(k, JSONObject().put("url", url).put("at", System.currentTimeMillis()))
            runCatching { memoFile(ctx).writeWhole(memo(ctx).toString()) }
        }
        return url
    }

    @Volatile private var cache: SimpleCache? = null

    @UnstableApi
    fun cache(ctx: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(File(ctx.cacheDir, "motion"), LeastRecentlyUsedCacheEvictor(256L shl 20),
            StandaloneDatabaseProvider(ctx)).also { cache = it }
    }
}

/** The animated cover for a record, playing silently and looping; nothing while there is none. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun rememberMotionCover(on: Boolean, artist: String, album: String, title: String): (@Composable (Modifier) -> Unit)? {
    val ctx = LocalContext.current
    val songKey = Motion.songKey(artist, album, title)
    // Keyed on the title too: other players often send no album, and the
    // next song by the same artist kept the last one's video.
    val record = album.ifBlank { title }
    var url by remember(artist, record) { mutableStateOf("") }
    LaunchedEffect(on, artist, record) {
        url = ""
        if (on && artist.isNotBlank()) url = withContext(Dispatchers.IO) { Motion.find(ctx, artist, album, title) }
    }
    if (!on || url.isEmpty()) return null
    val player = remember(url) {
        val source = CacheDataSource.Factory().setCache(Motion.cache(ctx))
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(ctx))
        ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaSource(HlsMediaSource.Factory(source).createMediaSource(MediaItem.fromUri(url)))
            prepare()
            // Plays only while a view shows it: in the lyrics or the queue it
            // was decoding a video nobody could see.
            playWhenReady = false
        }
    }
    val shown = remember(player) { mutableListOf<TextureView>() }
    // The video's own shape, so it can be cropped to the box rather than
    // stretched into it: a 3:4 clip in a square came out squashed.
    var aspect by remember(player) { mutableFloatStateOf(0f) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                if (v.width > 0 && v.height > 0) aspect = v.width * v.pixelWidthHeightRatio / v.height
            }
            // The colours off the video itself once it shows: the still cover's are often another
            // picture's (another crop, another edition), and the background and visualiser kept them.
            override fun onRenderedFirstFrame() {
                val tv = shown.lastOrNull() ?: return
                tv.postDelayed({
                    val frame = runCatching { tv.getBitmap(96, 96) }.getOrNull() ?: return@postDelayed
                    Motion.paletteFor(songKey, frame)
                }, 250)
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    return { modifier ->
        AndroidView(factory = { c -> TextureView(c).also { tv ->
                // The newest view shows the video; the one before takes it
                // back when the newest goes.
                shown.add(tv)
                player.setVideoTextureView(tv)
                player.playWhenReady = true
                tv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> cropTo(tv) }
            } }, modifier = modifier,
            update = { tv -> tv.tag = aspect; cropTo(tv) },
            onRelease = { tv ->
                shown.remove(tv)
                player.clearVideoTextureView(tv)
                val back = shown.lastOrNull()
                if (back != null) player.setVideoTextureView(back) else player.playWhenReady = false
            })
    }
}

/** Fill the view with the video, cut at the long sides, centred; the aspect is kept in the view's tag. */
private fun cropTo(tv: TextureView) {
    val a = tv.tag as? Float ?: return
    val w = tv.width.toFloat(); val h = tv.height.toFloat()
    if (a <= 0f || w <= 0f || h <= 0f) return
    val box = w / h
    val m = android.graphics.Matrix()
    if (a > box) m.setScale(a / box, 1f, w / 2, h / 2) else m.setScale(1f, box / a, w / 2, h / 2)
    tv.setTransform(m)
}
