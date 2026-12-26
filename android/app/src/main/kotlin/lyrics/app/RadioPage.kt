package lyrics.app

import lyrics.document.writeWhole
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Internet radio through Radio Browser -- the desktop's `radio.py`: popular
 * stations, your country's, a search, and favourites kept on the phone. What
 * a station is playing comes from its stream's own titles ("Artist - Title"),
 * and the lyrics for it are drawn untimed: nothing says where in the song the
 * station is.
 */
object RadioBrowser {
    private val HOSTS = listOf("all.api.radio-browser.info", "de1.api.radio-browser.info", "nl1.api.radio-browser.info")
    private const val LIMIT = 48
    private const val TITLE_MOST = 200
    private val NOT_A_SONG = Regex("^(https?://|www\\.)|\\b(advert|commercial|werbung|jingle|news|nieuws|station id)\\b",
                                   RegexOption.IGNORE_CASE)

    data class Station(val name: String, val sub: String, val art: String, val url: String, val uuid: String, val hls: Boolean)

    private fun get(path: String): Any? {
        var last: Exception? = null
        for (h in HOSTS) {
            try {
                val c = java.net.URL("https://$h/json/$path").openConnection() as java.net.HttpURLConnection
                c.setRequestProperty("User-Agent", "MildLyrics/1.2")
                c.connectTimeout = 8000; c.readTimeout = 8000
                val text = c.inputStream.use { it.readBytes().decodeToString() }
                return if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
            } catch (e: Exception) { last = e }
        }
        throw last ?: java.io.IOException("no Radio Browser server")
    }

    fun stationOf(s: JSONObject): Station? {
        val url = s.optString("url_resolved").ifEmpty { s.optString("url") }
        val name = s.optString("name").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (name.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://")) || s.optString("stationuuid").isEmpty()) return null
        val tags = s.optString("tags").split(",").map { it.trim() }.filter { it.isNotEmpty() }.take(2)
        val bits = listOf(s.optString("country").trim(), tags.joinToString(", "),
                          if (s.optInt("bitrate") > 0) "${s.optString("codec")} ${s.optInt("bitrate")}".trim() else "")
        val art = s.optString("favicon")
        return Station(name.take(120), bits.filter { it.isNotEmpty() }.joinToString(" · ").take(160),
                       if (art.startsWith("https://")) art else "", url, s.optString("stationuuid"), s.optInt("hls") == 1)
    }

    private fun rows(got: Any?): List<Station> {
        val a = got as? JSONArray ?: return emptyList()
        val seen = HashSet<String>()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::stationOf) }
            .filter { seen.add(it.url) and seen.add(it.name.lowercase()) }
    }

    fun search(q: String) = rows(get("stations/search?name=" + java.net.URLEncoder.encode(q.trim().take(80), "UTF-8") +
                                     "&hidebroken=true&order=clickcount&reverse=true&limit=$LIMIT"))

    fun popular(country: String = "") = rows(get("stations/search?" +
        (if (country.isNotEmpty()) "countrycode=${country.take(2).uppercase()}&" else "") +
        "hidebroken=true&order=clickcount&reverse=true&limit=$LIMIT"))

    /** Tell Radio Browser the station was played: its popularity order is made of these. */
    fun clicked(uuid: String) { if (Regex("[0-9a-fA-F-]{8,64}").matches(uuid)) runCatching { get("url/$uuid") } }

    /** Two letters: where Deezer places the connection, then the phone's own region. */
    fun country(): String = runCatching {
        JSONObject(java.net.URL("https://api.deezer.com/infos").openStream().use { it.readBytes().decodeToString() })
            .optString("country_iso").uppercase().take(2)
    }.getOrNull()?.takeIf { it.length == 2 } ?: java.util.Locale.getDefault().country.uppercase()

    /** (title, artist) from a stream's "Artist - Title", or null for anything that is not a song. */
    fun songOf(title: String, station: String = ""): Pair<String, String>? {
        val t = title.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(TITLE_MOST)
        if (t.isEmpty() || NOT_A_SONG.containsMatchIn(t) || t.equals(station, true) || " - " !in t) return null
        val (artist, song) = t.split(" - ", limit = 2).map { it.trim() }
        if (artist.isEmpty() || song.isEmpty() || (station.isNotEmpty() && (station.equals(artist, true) || station.equals(song, true)))) return null
        return song to artist
    }

    /** Kept stations, in a file of their own. */
    class Favourites(ctx: Context) {
        private val file = File(ctx.filesDir, "radio-favourites.json")
        var rows by mutableStateOf(load())
            private set
        private fun load(): List<Station> = runCatching {
            val a = JSONArray(file.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                Station(it.optString("name"), it.optString("sub"), it.optString("art"), it.optString("url"),
                        it.optString("uuid"), it.optBoolean("hls"))
            }.filter { it.url.isNotEmpty() && it.name.isNotEmpty() }
        }.getOrDefault(emptyList())
        fun has(s: Station) = rows.any { it.url == s.url }
        fun toggle(s: Station): Boolean {
            val kept = !has(s)
            rows = if (kept) listOf(s) + rows else rows.filter { it.url != s.url }
            runCatching {
                val a = JSONArray()
                for (r in rows) a.put(JSONObject().put("name", r.name).put("sub", r.sub).put("art", r.art).put("url", r.url)
                    .put("uuid", r.uuid).put("hls", r.hls))
                file.writeWhole(a.toString())
            }
            return kept
        }
    }
}

/** Library ▸ Radio: favourites, popular, your country's, a search. */
@Composable
fun RadioPage(queue: Queue, bottom: Dp) {
    val ctx = LocalContext.current
    val favs = remember { RadioBrowser.Favourites(ctx) }
    var tab by remember { mutableStateOf(if (favs.rows.isEmpty()) "Popular" else "Favourites") }
    var query by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf("") }
    val got by produceState<Result<List<RadioBrowser.Station>>?>(null, tab, asked) {
        value = null
        if (tab == "Favourites") { value = Result.success(favs.rows); return@produceState }
        value = withContext(Dispatchers.IO) {
            runCatching {
                when (tab) {
                    "Popular" -> RadioBrowser.popular()
                    "Your country" -> RadioBrowser.popular(RadioBrowser.country())
                    else -> if (asked.isBlank()) emptyList() else RadioBrowser.search(asked)
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Text("Radio", color = Mild.t, fontSize = 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(start = 20.dp, top = 6.dp))
        LazyRow(Modifier.padding(vertical = 10.dp), contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("Favourites", "Popular", "Your country", "Search")) { t ->
                val on = t == tab
                Box(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).background(if (on) Mild.t else Mild.t(0.10f))
                    .clickable { tab = t }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text(t, color = if (on) Mild.on else Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (tab == "Search") Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            MildField(query, { query = it }, "A station's name", onDone = { asked = query })
        }
        val list = if (tab == "Favourites") favs.rows else got?.getOrNull()
        FadingColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp), contentPadding = PaddingValues(top = 4.dp, bottom = bottom)) {
            when {
                list == null && got?.isFailure == true -> item { Quiet("Radio Browser could not be reached.") }
                list == null -> item { Quiet("Tuning in…") }
                list.isEmpty() -> item { Quiet(if (tab == "Favourites") "Stations you keep are listed here." else if (tab == "Search") "Search for a station by name." else "No stations.") }
                else -> items(list.size) { i ->
                    val s = list[i]
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { queue.playRadio(s) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Art(s.art, s.art, 96, s.name, Modifier.size(48.dp), radius = 8.dp)
                        TwoLines(s.name, s.sub, Modifier.weight(1f).padding(start = 12.dp))
                        val kept = favs.has(s)
                        RoundIcon(if (kept) Icons.heartFilled else Icons.heart, if (kept) "Remove from favourites" else "Keep",
                                  glyph = 20.dp, tint = Mild.t(if (kept) 1f else 0.6f)) { favs.toggle(s) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Quiet(text: String) =
    Text(text, color = Mild.t(0.55f), fontSize = 14.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp))
