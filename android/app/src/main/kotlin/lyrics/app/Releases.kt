package lyrics.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Reading GitHub's releases: the desktop's `updater.py` (parse, newer, latest,
 * changes_between, release_markdown) without the network or Android, so it is
 * tested on the JVM. [Updater] does the fetching and installing.
 *
 * A release is a GitHub release on [REPO] whose assets include the APK.
 */
object Releases {
    const val REPO = "gcoolL/mild-lyrics-android"
    const val API = "https://api.github.com"

    class Release(val tag: String, val name: String, val notes: String,
                  /** The APK's download link, or "" when the release has none. */
                  val apk: String = "", val size: Long = 0L) {
        /** "v1.0.4" -> "1.0.4", as the desktop shows it. */
        val shown get() = tag.removePrefix("v").removePrefix("V")
    }

    /**
     * "v1.0.4" -> [1, 0, 4]. Anything unreadable sorts as oldest.
     *
     * A leading zero is a step of its own: "1.1.01" -> [1, 1, 0, 1], between
     * 1.1.0 and 1.1.1, so a small fix can come out before the next update
     * without taking its number. (The desktop's rule, kept identical.)
     */
    fun parse(tag: String): List<Int> {
        val out = mutableListOf<Int>()
        for (m in Regex("\\d+").findAll(tag).take(4)) {
            var x = m.value
            while (x.length > 1 && x[0] == '0') { out.add(0); x = x.substring(1) }
            out.add(x.toBigInteger().coerceAtMost(Int.MAX_VALUE.toBigInteger()).toInt())
        }
        return out.ifEmpty { listOf(0) }
    }

    /** Python's tuple order: element by element, a prefix before what it starts. */
    private fun cmp(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i].compareTo(b[i])
        return a.size.compareTo(b.size)
    }

    fun newer(tag: String, than: String) = cmp(parse(tag), parse(than)) > 0

    private val json = Json { ignoreUnknownKeys = true }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    /** One release object from the API, or null for a draft or one without a tag. */
    fun of(o: JsonObject): Release? {
        val tag = o.str("tag_name")
        if (tag.isEmpty() || (o["draft"] as? JsonPrimitive)?.booleanOrNull == true) return null
        val apk = (o["assets"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .firstOrNull { it.str("name").endsWith(".apk", ignoreCase = true) }
        return Release(tag, o.str("name").ifEmpty { tag }, o.str("body"),
                       apk?.str("browser_download_url").orEmpty(),
                       (apk?.get("size") as? JsonPrimitive)?.longOrNull ?: 0L)
    }

    /** `releases/latest`'s answer. */
    fun latest(body: String): Release? =
        (runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject)?.let(::of)

    /** Every release after [old] up to and including [new], newest first, from `releases?per_page=30`. */
    fun changesBetween(body: String, old: String, new: String): List<Release> =
        (runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>().mapNotNull(::of)
            .filter { newer(it.tag, old) && !newer(it.tag, new) }
            .sortedWith { a, b -> cmp(parse(b.tag), parse(a.tag)) }

    // Tags a release body may use, as markdown; the desktop's _AS_MD and _DROP.
    private val AS_MD = mapOf("br" to "\n", "b" to "**", "strong" to "**", "i" to "*", "em" to "*",
        "del" to "~~", "s" to "~~", "strike" to "~~", "code" to "`", "kbd" to "`",
        "hr" to "\n\n---\n\n", "p" to "\n\n", "summary" to "**")
    private val DROP = setOf("details", "div", "span", "sub", "sup", "ins", "u", "small", "big",
        "mark", "abbr", "center", "font", "picture", "source", "img")

    /** Release notes as plain markdown: common tags become markdown, comments go, any other "<...>" stays as written. */
    fun markdown(notes: String): String {
        val parts = Regex("(```.*?```|`[^`\\n]*`)", RegexOption.DOT_MATCHES_ALL).split2(notes)
        return parts.mapIndexed { i, p ->
            if (i % 2 == 1) p
            else Regex("</?([A-Za-z][A-Za-z0-9]*)\\b[^<>]*>").replace(
                Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(p, "")) { m ->
                val name = m.groupValues[1].lowercase()
                when {
                    name in AS_MD -> AS_MD.getValue(name)
                    name == "details" || name == "div" -> "\n\n"
                    name in DROP -> ""
                    else -> m.value
                }
            }
        }.joinToString("")
    }

    /** Python's re.split with one group: the text between, and each match, alternating. */
    private fun Regex.split2(s: String): List<String> {
        val out = mutableListOf<String>()
        var at = 0
        for (m in findAll(s)) { out.add(s.substring(at, m.range.first)); out.add(m.value); at = m.range.last + 1 }
        out.add(s.substring(at))
        return out
    }
}
