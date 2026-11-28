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
    private val missing = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Everyone credited with a picture, maker first, as (name, URL). */
    fun of(body: JsonObject?): List<Pair<String, String>> {
        if (body == null) return emptyList()
        val (makers, uploaders) = credited(payload(body))
        return (makers + uploaders).filter { it.avatar.isNotEmpty() }.map { it.name to it.avatar }.distinct()
    }

    fun load(url: String): Bitmap? {
        if (url.isEmpty()) return null
        cache.get(url)?.let { return it }
        if (url in missing) return null
        // Discord serves animated avatars as gif/webp; the still png is the same face.
        val ask = if ("cdn.discordapp.com/" in url) url.replace(Regex("\\.(?:gif|webp)(?=\\?|$)"), ".png") else url
        val raw = runCatching {
            Net.client.newCall(Request.Builder().url(ask).build()).execute().use { r ->
                if (r.isSuccessful) r.body?.bytes() else null
            }
        }.getOrNull()
        val img = raw?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (img == null) { missing.add(url); return null }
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
    LaunchedEffect(who, on) {
        if (on && who.isNotEmpty()) faces = withContext(Dispatchers.IO) {
            who.mapNotNull { (name, url) -> Faces.load(url)?.let { name to it } }
        }
    }
    return if (on) faces else emptyList()
}
