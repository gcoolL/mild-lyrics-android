package lyrics.sources

import kotlinx.serialization.json.*
import java.io.File
import java.net.URLDecoder
import kotlin.test.*

/** Pasted links against the desktop: what each form is, and what each service's recorded answer reads as. */
class LinksTest {
    private val gold: JsonObject? = File("src/test/resources/goldens/links.json").takeIf { it.isFile }
        ?.let { Json.parseToJsonElement(it.readText()).jsonObject }

    private fun have(): JsonObject? = gold.also { if (it == null) println("  -- no links.json; run `python3 android/tools/dump_links.py`") }

    @Test fun theFormsThatAreReallyCopied() {
        val id = "4cOdK2wGLETKBW3PvgPWqT"
        val want = Link("spotify", "track", id, "")
        for (s in listOf("https://open.spotify.com/track/$id?si=0123456789abcdef", "open.spotify.com/track/$id?si=x",
                "https://open.spotify.com/intl-nl/track/$id?si=1&utm_source=copy-link", "https://open.spotify.com/track/$id\\?si\\=x",
                "https%3A%2F%2Fopen.spotify.com%2Ftrack%2F$id%3Fsi%3D1", "spotify:track:$id", "Listen: https://open.spotify.com/track/$id?si=1.",
                "https://open.spotify.com/embed/track/$id", "\u200bhttps://open.spotify.com/track/$id\u200b"))
            assertEquals(want, findLink(s)?.copy(url = ""), s)
        for (s in listOf("Never Gonna Give You Up", "1999", "https://example.com/x", "spotify", "track/$id", "")) assertNull(findLink(s), s)
        assertTrue(isLink("https://open.spotify.com/episode/$id")); assertFalse(isLink("see https://x.com/y"))
    }

    @Test fun everyFormReadsAsOnTheDesktop() {
        val g = have() ?: return
        val off = g["found"]!!.jsonArray.mapNotNull { r ->
            val text = r.str("text")
            val want = (r.jsonObject["is"] as? JsonArray)?.map { it.jsonPrimitive.content }
            val got = findLink(text)?.let { listOf(it.service, it.kind, it.id, it.url, it.cc) }
            val url = r.jsonObject["url"]!!.jsonPrimitive.boolean
            if (got != want) "$text\n   wanted $want\n   got    $got" else if (isLink(text) != url) "isLink $text: wanted $url" else null
        }
        assertTrue(off.isEmpty(), off.joinToString("\n"))
        println("  ${g["found"]!!.jsonArray.size} forms")
    }

    /** The desktop's recorded pages, served as the services did. */
    private class Recorded(val rec: JsonObject) : LinkWeb {
        val pages = rec["page"]!!.jsonObject; val json = rec["json"]!!.jsonObject; val dz = rec["dzget"]!!.jsonObject
        val embed = rec["embed"]!!.jsonObject
        override fun page(url: String): Pair<String, String> {
            pages[url]?.let { p -> return p.jsonArray[0].jsonPrimitive.content to p.jsonArray[1].jsonPrimitive.content }
            Regex("open\\.spotify\\.com/embed/(.*)").find(url)?.let { m ->
                val e = embed[m.groupValues[1]] ?: throw LinkStatus(404)
                return url to "<script id=\"__NEXT_DATA__\" type=\"application/json\">" +
                    buildJsonObject { putJsonObject("props") { putJsonObject("pageProps") { putJsonObject("state") {
                        putJsonObject("data") { put("entity", e) } } } } } + "</script>"
            }
            // The two write the same query in their own order and escapes.
            fun plain(u: String) = URLDecoder.decode(u.substringBefore('?'), "UTF-8") to
                URLDecoder.decode(u.substringAfter('?', ""), "UTF-8").split('&').toSet()
            val got = (json + dz).entries.firstOrNull { plain(it.key) == plain(url) }?.value ?: throw LinkStatus(599)
            return url to got.toString()
        }
    }

    @Test fun everyServiceReadsAsOnTheDesktop() {
        val g = have() ?: return
        val reader = LinkReader(Recorded(g["rec"]!!.jsonObject))
        val off = g["read"]!!.jsonArray.mapNotNull { r ->
            val text = r.str("text"); val want = r.jsonObject
            val got = try { reader.read(findLink(text)!!) } catch (e: LinkError) {
                return@mapNotNull if (want["error"]?.jsonPrimitive?.content == e.message) null else "$text: ${e.message}, wanted $want"
            }
            if (want["error"] != null) return@mapNotNull "$text: wanted ${want["error"]}, got ${got.name}"
            if (want["choices"]!!.jsonPrimitive.boolean) return@mapNotNull if (got.choices.size > 1) null else "$text: no choices"
            val top = want["top"]!!.jsonArray.map { it.jsonPrimitive.content }
            val mine = listOf(got.kind, got.name, got.sub, got.art)
            val rows = want["tracks"]!!.jsonArray.map { t -> t.jsonArray.map { it.jsonPrimitive.content } }
            val own = got.songs.map { listOf(it.name, it.by, it.album, "${it.ms}", it.art,
                it.spotify.ifEmpty { if ("youtube.com" in it.stream) it.stream.substringAfter("v=") else it.stream }) }
            when {
                mine != top -> "$text\n   wanted $top\n   got    $mine"
                own != rows -> "$text: ${own.size} songs of ${rows.size}\n   wanted ${rows.zip(own).firstOrNull { it.first != it.second }}"
                else -> null
            }
        }
        assertTrue(off.isEmpty(), off.joinToString("\n"))
        println("  ${g["read"]!!.jsonArray.size} links read")
    }
}
