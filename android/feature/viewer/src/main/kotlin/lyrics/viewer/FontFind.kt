package lyrics.viewer

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Fonts by NAME, as the desktop's Font setting takes them (`split_font`,
 * `fetch_font`, `face_of`): "Outfit:900" or "Poppins Bold" is a family and a
 * weight; the family is a font added to the app ("Add font file…"), one of
 * the phone's own, or fetched once from Google Fonts, Fontsource or Fontshare
 * and kept. Android apps cannot see fonts a user installs on the phone, so a
 * file of one's own is added to the app once and then chosen by name.
 *
 * Plain JVM: nothing here touches a View or a Typeface (Fonts does that), so
 * the name parsing and the name table reading are unit-tested.
 */
object FontFind {

    /** Weight names a family may end in (local_fonts.WEIGHTS). */
    val WEIGHTS = mapOf("thin" to 100, "extralight" to 200, "ultralight" to 200, "light" to 300,
        "regular" to 400, "normal" to 400, "medium" to 500, "semibold" to 600, "demibold" to 600,
        "bold" to 700, "extrabold" to 800, "ultrabold" to 800, "black" to 900, "heavy" to 900)

    /** "Outfit:900" or "Outfit Black" -> ("Outfit", 900); "Outfit" -> ("Outfit", null). */
    fun split(spec: String): Pair<String, Int?> {
        val s = spec.trim()
        if (s.isEmpty()) return "" to null
        if (':' in s) {
            val fam = s.substringBeforeLast(':').trim()
            val w = s.substringAfterLast(':').trim().lowercase()
            w.toIntOrNull()?.let { return fam to it.coerceIn(100, 900) }
            WEIGHTS[w]?.let { return fam to it }
            return s to null
        }
        val head = s.substringBeforeLast(' ', "")
        val tail = s.substringAfterLast(' ').lowercase()
        if (head.isNotBlank() && tail in WEIGHTS) return head.trim() to WEIGHTS[tail]
        return s to null
    }

    /** A family name for loose matching (`font_key`): "Satoshi Variable" and "CommitMono" as "satoshi", "commitmono". */
    fun key(family: String): String {
        val k = family.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
        return if (k.endsWith("variable") && k.length > 8) k.dropLast(8) else k
    }

    /** The family name a file is kept under, as the desktop's fetch_font names it. */
    fun safe(name: String): String = name.filter { it.isLetterOrDigit() || it in " _-" }.trim()

    /** Whether [b] starts as a TrueType or OpenType font (not a collection). */
    fun isFont(b: ByteArray): Boolean = b.size >= 4096 && (
        (b[0] == 0.toByte() && b[1] == 1.toByte() && b[2] == 0.toByte() && b[3] == 0.toByte()) ||
            String(b, 0, 4, Charsets.ISO_8859_1).let { it == "true" || it == "OTTO" })

    /** A font file's family (its typographic family, name 16, else 1) and whether it has a weight axis. */
    data class Face(val family: String, val variable: Boolean)

    /** What a font file says it is, or null (`face_of`, the parts the phone needs). */
    fun faceOf(b: ByteArray): Face? = runCatching {
        fun u16(at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
        fun u32(at: Int) = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
        val n = u16(4)
        val tables = HashMap<String, Pair<Int, Int>>()
        for (i in 0 until n) {
            val at = 12 + 16 * i
            tables[String(b, at, 4, Charsets.ISO_8859_1)] = u32(at + 8).toInt() to u32(at + 12).toInt()
        }
        val (off, _) = tables["name"] ?: return null
        val count = u16(off + 2)
        val strings = off + u16(off + 4)
        val found = HashMap<Pair<Int, Int>, String>()      // (nameID, rank) -> text
        for (i in 0 until count) {
            val r = off + 6 + 12 * i
            val plat = u16(r); val enc = u16(r + 2); val lang = u16(r + 4); val id = u16(r + 6)
            val len = u16(r + 8); val at = strings + u16(r + 10)
            if (id != 1 && id != 16) continue
            val text = when (plat) {
                3, 0 -> String(b, at, len, Charsets.UTF_16BE)
                1 -> if (enc == 0) String(b, at, len, Charsets.ISO_8859_1) else continue
                else -> continue
            }.trim()
            if (text.isEmpty()) continue
            // English (Windows en-US, or any Unicode/Mac one) first.
            val rank = when { plat == 3 && lang == 0x409 -> 0; plat == 3 -> 2; else -> 1 }
            val k = id to rank
            if (k !in found) found[k] = text
        }
        val family = (16..16).plus(1).asSequence().flatMap { id -> (0..2).asSequence().mapNotNull { found[id to it] } }
            .firstOrNull() ?: return null
        Face(family, "fvar" in tables)
    }.getOrNull()

    // ---- Fetching, as the desktop's fetch_font: Google's repo TrueType, Google's
    // CSS endpoint, then Fontsource and Fontshare for fonts Google lacks.

    private const val UA = "mild-lyrics/1.0 (+personal lyrics viewer)"
    private const val OLD_UA = "Mozilla/4.0"           // Google's CSS answers it with TrueType
    private const val GH_FONTS = "https://api.github.com/repos/google/fonts/contents"
    private const val FONT_CSS = "https://fonts.googleapis.com/css"
    private const val FONTSOURCE = "https://api.fontsource.org/v1/fonts"
    private const val FONTSHARE_CSS = "https://api.fontshare.com/v2/css"
    /** Bumped when what is kept changes: files of another revision are thrown away. */
    const val REV = 1

    private fun get(url: String, ua: String = UA, accept: String? = null, timeout: Int = 12000): ByteArray? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout * 2
        c.setRequestProperty("User-Agent", ua)
        accept?.let { c.setRequestProperty("Accept", it) }
        try {
            if (c.responseCode != 200) null
            else c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 48 * 1024 * 1024) return null
                }
                out.toByteArray()
            }
        } finally { c.disconnect() }
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** The best file of a family in Google's fonts repo: a variable one, else the asked weight by name. */
    private fun repoFile(family: String, weight: Int?): String? {
        val slug = family.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
        val want = mapOf(900 to "black", 800 to "extrabold", 700 to "bold", 600 to "semibold", 500 to "medium",
                         400 to "regular", 300 to "light", 200 to "extralight", 100 to "thin")[weight ?: 0] ?: ""
        for (lic in listOf("ofl", "apache", "ufl")) {
            val body = get("$GH_FONTS/$lic/$slug", accept = "application/vnd.github+json") ?: continue
            val items = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(String(body)) }.getOrNull()
                as? kotlinx.serialization.json.JsonArray ?: continue
            val files = items.mapNotNull { it as? kotlinx.serialization.json.JsonObject }.mapNotNull { o ->
                val n = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
                val u = (o["download_url"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
                if (n.lowercase().endsWith(".ttf")) n to u else null
            }
            if (files.isEmpty()) continue
            return files.minByOrNull { (n0, _) ->
                val n = n0.lowercase()
                val ital = if ("italic" in n) 10 else 0
                ital + when {
                    "wght" in n -> 0
                    want.isNotEmpty() && want in n.replace("-", "") -> 1
                    "regular" in n -> 2
                    else -> 3
                }
            }?.second
        }
        return null
    }

    private fun googleCss(family: String): String? {
        val css = get("$FONT_CSS?family=${enc(family)}", ua = OLD_UA)?.let { String(it) } ?: return null
        return Regex("url\\((https://[^)]+)\\)").findAll(css).lastOrNull()?.groupValues?.get(1)
    }

    private fun fontsource(family: String, weight: Int?): String? = runCatching {
        val slug = family.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        val body = get("$FONTSOURCE/$slug", timeout = 10000) ?: return null
        val d = kotlinx.serialization.json.Json.parseToJsonElement(String(body)) as kotlinx.serialization.json.JsonObject
        if ((d["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "google") return null
        val vars = d["variants"] as? kotlinx.serialization.json.JsonObject ?: return null
        val w = vars.keys.minByOrNull { kotlin.math.abs((it.toIntOrNull() ?: 400) - (weight ?: 400)) } ?: return null
        val styles = vars[w] as kotlinx.serialization.json.JsonObject
        val faces = (styles["normal"] ?: styles.values.first()) as kotlinx.serialization.json.JsonObject
        val def = (d["defSubset"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val sub = (faces[def] ?: faces.values.first()) as kotlinx.serialization.json.JsonObject
        ((sub["url"] as? kotlinx.serialization.json.JsonObject)?.get("ttf") as? kotlinx.serialization.json.JsonPrimitive)?.content
    }.getOrNull()

    private fun fontshare(family: String, weight: Int?): String? {
        val slug = family.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        for (w in listOf(1, weight ?: 400)) {
            val css = get("$FONTSHARE_CSS?${enc("f[]")}=${enc("$slug@$w")}", timeout = 10000)?.let { String(it) } ?: continue
            val m = Regex("url\\('?((?:https:)?//[^)']+\\.ttf)'?\\)").find(css) ?: continue
            val u = m.groupValues[1]
            return if (u.startsWith("https:")) u else "https:$u"
        }
        return null
    }

    /**
     * A family fetched once into [dir], or null: the file it is kept as when
     * it is there already. Blocking: call it off the main thread.
     */
    fun fetch(dir: File, name: String, weight: Int?): File? {
        val safe = safe(name)
        if (safe.isEmpty()) return null
        val out = File(dir, "${safe.replace(' ', '_')}.v$REV.ttf")
        if (out.isFile && out.length() > 4096) return out
        val tries: List<Pair<() -> String?, String>> = listOf(
            { repoFile(safe, weight) } to UA, { googleCss(safe) } to OLD_UA,
            { fontsource(safe, weight) } to UA, { fontshare(safe, weight) } to UA)
        for ((where, ua) in tries) {
            val url = runCatching { where() }.getOrNull() ?: continue
            val blob = get(url, ua = ua, timeout = 25000) ?: continue
            if (!isFont(blob)) continue
            return runCatching {
                dir.mkdirs()
                val part = File(dir, out.name + ".part")
                part.writeBytes(blob)
                if (!part.renameTo(out)) { part.delete(); return null }
                out
            }.getOrNull()
        }
        return null
    }
}
