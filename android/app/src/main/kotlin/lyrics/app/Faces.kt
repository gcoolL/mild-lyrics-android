package lyrics.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import lyrics.document.payload
import lyrics.sources.Net
import okhttp3.Request
import java.io.File

/** One credited person: the name the credits print, their picture's URL or "", and their page or "". */
data class Credited(val name: String, val avatar: String, val url: String = "")

/**
 * Who made this sync and who uploaded it -- the desktop's `credited`. Spicy
 * Lyrics files both under TTMLUploadMetadata with the picture on each person;
 * Unison's submitter is a bare `_maker` with `_maker_avatar` beside it.
 */
fun credited(doc: JsonObject): Pair<List<Credited>, List<Credited>> {
    val meta = doc["TTMLUploadMetadata"] as? JsonObject
    val makers = peopleOf(meta?.get("Maker")).ifEmpty {
        val name = (doc["_maker"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val face = (doc["_maker_avatar"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val page = (doc["_maker_url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (name.isNotEmpty()) listOf(Credited(name, face, webPage(page))) else peopleOf(doc["_maker"])
    }
    return makers to peopleOf(meta?.get("Uploader"))
}

/** Only a web page is a link: a credit must not open whatever a document says. */
private fun webPage(url: String): String = url.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()

/**
 * A credit slot as people, however many it holds -- `people_of`. An object, a
 * list of them and a bare name all read the same, and an empty object is how
 * "nobody is credited here" is spelled.
 */
private fun peopleOf(v: JsonElement?): List<Credited> {
    val rows = when (v) { null -> emptyList(); is JsonArray -> v; else -> listOf(v) }
    val out = mutableListOf<Credited>()
    for (one in rows) {
        val got = when (one) {
            is JsonObject -> Credited(
                ((one["username"] ?: one["name"]) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty(),
                listOf("avatar", "avatarUrl").firstNotNullOfOrNull { k ->
                    (one[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                }.orEmpty(),
                // Spicy's contributors carry their profile as `url`; an older
                // answer without it still has the id the page is made from.
                webPage((one["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()).ifEmpty {
                    (one["id"] as? JsonPrimitive)?.contentOrNull?.trim()
                        ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                        ?.let { "https://spicylyrics.org/uid/$it" }.orEmpty()
                })
            is JsonPrimitive -> Credited(one.contentOrNull?.trim().orEmpty(), "")
            else -> continue
        }
        if (got.name.isNotEmpty() && out.none { it.name == got.name }) out.add(got)
    }
    return out
}

/**
 * Credited people's pictures -- the desktop's `credit_face`. Fetched once, off
 * the main thread, cut round at 96 px; a picture that cannot be had is simply
 * not drawn, because the name is the credit and the face is extra.
 */
object Faces {
    private val cache = LruCache<String, Bitmap>(24)
    /** Pictures that are gone for good, by the link a lyric has: their names keep no room for one. */
    var gone by mutableStateOf<Set<String>>(emptySet())
        private set

    private val DISCORD = Regex("https://cdn\\.discordapp\\.com/(?:avatars|guilds/\\d+/users)/(\\d+)/")

    /** Discord serves animated avatars as gif/webp; the still png is the same face. */
    private fun still(url: String) = if ("cdn.discordapp.com/" in url) url.replace(Regex("\\.(?:gif|webp)(?=\\?|$)"), ".png") else url

    /**
     * Other pictures the lyrics [kept] here have for the person of a Discord link, newest first: Discord
     * drops a link once its picture is changed, and lyrics fetched today still carry such links.
     */
    fun others(url: String, kept: File): List<String> {
        val id = DISCORD.find(url)?.groupValues?.get(1) ?: return emptyList()
        val link = Regex("https://cdn\\.discordapp\\.com/(?:avatars/$id|guilds/\\d+/users/$id/avatars)/[^\"\\\\\\s]+")
        return kept.listFiles { f -> f.name.endsWith(".json") }.orEmpty().map { it.lastModified() to it }.sortedByDescending { it.first }
            .flatMap { (_, f) ->
                val text = runCatching { f.readText() }.getOrNull()?.takeIf { id in it } ?: return@flatMap emptyList<String>()
                link.findAll(text).map { still(it.value) }.toList()
            }.distinct() - still(url)
    }

    /** The bytes at [url], or null and whether they are gone for good rather than out of reach. */
    private fun ask(url: String): Pair<ByteArray?, Boolean> = runCatching {
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (r.isSuccessful) r.body?.bytes() to false else null to (r.code == 404 || r.code == 410)
        }
    }.getOrDefault(null to false)

    /** Everyone credited with a picture, maker first, as (name, URL). */
    fun of(body: JsonObject?): List<Pair<String, String>> {
        if (body == null) return emptyList()
        val (makers, uploaders) = credited(payload(body))
        return (makers + uploaders).filter { it.avatar.isNotEmpty() }.map { it.name to it.avatar }.distinct()
    }

    /** The picture at [url], round, or null: gone for good ([gone]), or worth another try later. Blocking. */
    fun load(url: String, kept: File): Bitmap? {
        if (url.isEmpty()) return null
        cache.get(url)?.let { return it }
        if (url in gone) return null
        var (raw, lost) = ask(still(url))
        if (lost) for (other in others(url, kept).take(3)) {
            val got = ask(other)
            raw = got.first
            if (raw != null) break
            if (!got.second) lost = false       // out of reach: that one may still be it
        }
        if (raw == null) {
            if (lost) synchronized(this) { gone = gone + url }
            return null
        }
        val img = BitmapFactory.decodeByteArray(raw, 0, raw.size)
        if (img == null) { synchronized(this) { gone = gone + url }; return null }
        val side = 96
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.clipPath(Path().apply { addOval(RectF(0f, 0f, side.toFloat(), side.toFloat()), Path.Direction.CW) })
        val scale = side / minOf(img.width, img.height).toFloat()
        val w = img.width * scale
        val h = img.height * scale
        c.drawBitmap(img, null, RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        cache.put(url, out)
        return out
    }
}

@Composable
fun rememberCreditFaces(body: JsonObject?, on: Boolean): List<Pair<String, Bitmap>> {
    val who = remember(body) { Faces.of(body) }
    var faces by remember(who) { mutableStateOf<List<Pair<String, Bitmap>>>(emptyList()) }
    val kept = File(androidx.compose.ui.platform.LocalContext.current.filesDir, "lyrics")
    LaunchedEffect(who, on) {
        if (!on || who.isEmpty()) return@LaunchedEffect
        var wait = 20_000L
        while (true) {
            faces = withContext(Dispatchers.IO) { who.mapNotNull { (name, url) -> Faces.load(url, kept)?.let { name to it } } }
            // The network's fault, not the picture's: again later.
            if (faces.size + who.count { it.second in Faces.gone } >= who.size) break
            kotlinx.coroutines.delay(wait)
            wait = minOf(wait * 2, 3_600_000L)
        }
    }
    return if (on) faces else emptyList()
}
