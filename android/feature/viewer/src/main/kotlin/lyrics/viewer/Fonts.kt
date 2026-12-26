package lyrics.viewer

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Typeface
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/**
 * The app's face: Outfit, the same one the desktop draws with.
 *
 * `FONT_STACK` on the desktop is Outfit first and a list of fallbacks after
 * it, resolved against whatever the machine has installed. A phone has none of
 * them, so what a phone resolves to is Roboto -- and a lyrics app in Roboto
 * looks like a settings screen, which is most of why the port looked like an
 * app from a different decade next to the desktop it came from.
 *
 * Outfit ships as one variable file and the weight is an axis on it, so a
 * header at 800 and a romanisation at 500 are the same 110 KB.
 *
 * **Fallback is the whole difficulty.** A `Typeface` built from one asset has
 * a font collection of exactly one font, and Android does not go looking
 * outside it -- so every kanji on a Japanese line would come out a tofu box.
 * [Typeface.CustomFallbackBuilder] is what puts the system's own fonts behind
 * it, and it arrived in API 29. Below that the system face is used unchanged:
 * a phone on Oreo gets Roboto and a lyric it can read, which is the right way
 * round.
 */
object Fonts {

    private const val PATH = "fonts/Outfit.ttf"

    private var assets: AssetManager? = null
    private var dir: java.io.File? = null
    private val faces = HashMap<Pair<String, Int>, Typeface>()

    /**
     * Which family to draw with, as the `font` setting names it: "" (Outfit),
     * one of the phone's keywords ("system", "condensed", "serif", "mono"), or
     * a family name as the desktop's Font setting takes it -- "Poppins",
     * "Outfit:900", "Satoshi Bold" -- found among the fonts added to the app,
     * then the phone's own, then fetched once in the background ([FontFind]).
     */
    var family: String = ""

    /** Bumped when a font named by [family] has arrived, so what was drawn in the stand-in is drawn again. */
    val arrived = androidx.compose.runtime.mutableIntStateOf(0)

    /** Families being fetched or found missing this run, so each is asked for once. */
    private val asked = HashSet<String>()

    /** What became of the last named family: null while fine, else why it is drawn in Outfit. */
    @Volatile var missing: String? = null
        private set

    /** Give it somewhere to read the file from. Cheap to call again. */
    fun prime(context: Context) {
        if (assets == null) assets = context.applicationContext.assets
        if (dir == null) dir = java.io.File(context.applicationContext.filesDir, "fonts")
    }

    /** The phone's keywords, which are not family names. */
    val KEYWORDS = setOf("", "system", "condensed", "serif", "mono")

    /** Fonts added with "Add font file…": kept here, chosen by their family name. */
    fun addedDir(): java.io.File? = dir?.let { java.io.File(it, "added") }

    /**
     * A font file of one's own, added to the app: checked, kept under its
     * family's name, and that name returned (or null, with why in [missing]).
     */
    @Synchronized
    fun add(bytes: ByteArray): String? {
        if (!FontFind.isFont(bytes)) { missing = "not a TrueType or OpenType font"; return null }
        val face = FontFind.faceOf(bytes) ?: run { missing = "the font has no name in it"; return null }
        val to = addedDir() ?: return null
        val ext = if (String(bytes, 0, 4, Charsets.ISO_8859_1) == "OTTO") "otf" else "ttf"
        return runCatching {
            to.mkdirs()
            val safe = FontFind.safe(face.family).replace(' ', '_').ifEmpty { "font" }
            to.listFiles()?.filter { it.nameWithoutExtension == safe }?.forEach { it.delete() }
            java.io.File(to, "$safe.$ext").writeBytes(bytes)
            files = null
            faces.clear()
            missing = null
            face.family
        }.getOrNull()
    }

    /** family key -> (file, variable), over the added and the fetched fonts. */
    private var files: Map<String, Pair<java.io.File, Boolean>>? = null
    /** family key -> files, over the phone's own fonts (API 29+). */
    private var system: Map<String, List<android.graphics.fonts.Font>>? = null

    private fun ownFiles(): Map<String, Pair<java.io.File, Boolean>> {
        files?.let { return it }
        val out = HashMap<String, Pair<java.io.File, Boolean>>()
        val d = dir
        val all: List<java.io.File> = d?.listFiles().orEmpty().toList() + addedDir()?.listFiles().orEmpty().toList()
        if (d != null) for (f in all) {
            if (!f.isFile || f.extension.lowercase() !in setOf("ttf", "otf")) continue
            if (f.parentFile == d && !f.name.contains(".v${FontFind.REV}.")) { f.delete(); continue }
            val head = runCatching { f.readBytes() }.getOrNull() ?: continue
            val face = FontFind.faceOf(head) ?: continue
            out[FontFind.key(face.family)] = f to face.variable
            // A fetched file also answers to the name it was asked by.
            if (f.parentFile == d) out.putIfAbsent(FontFind.key(f.name.substringBefore(".v").replace('_', ' ')), f to face.variable)
        }
        return out.also { files = it }
    }

    private fun systemFonts(): Map<String, List<android.graphics.fonts.Font>> {
        system?.let { return it }
        val out = HashMap<String, MutableList<android.graphics.fonts.Font>>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) runCatching {
            for (f in android.graphics.fonts.SystemFonts.getAvailableFonts()) {
                val file = f.file ?: continue
                if (file.extension.lowercase() == "ttc") continue
                val head = runCatching { file.readBytes() }.getOrNull() ?: continue
                val face = FontFind.faceOf(head) ?: continue
                out.getOrPut(FontFind.key(face.family)) { ArrayList() }.add(f)
            }
        }
        return out.also { system = it }
    }

    /** A named family at [weight], or null while it is not here (a fetch then starts). */
    private fun named(spec: String, weight: Int): Typeface? {
        val (fam, pinned) = FontFind.split(spec)
        if (fam.isEmpty()) return null
        val w = pinned ?: weight
        val k = FontFind.key(fam)
        ownFiles()[k]?.let { (f, variable) -> fromFile(f, w, variable)?.let { missing = null; return it } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) systemFonts()[k]?.let { list ->
            val best = list.filter { it.style.slant == android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT }
                .ifEmpty { list }.minByOrNull { kotlin.math.abs(it.style.weight - w) }
            best?.file?.let { f -> fromFile(f, w, f.name.contains("VF", true) || list.size == 1)?.let { missing = null; return it } }
        }
        // The phone's own names for its families: "casual", "cursive", "sans-serif-light"...
        val alias = Typeface.create(fam.lowercase(), Typeface.NORMAL)
        if (alias !== Typeface.DEFAULT || fam.lowercase() == "sans-serif") {
            missing = null
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Typeface.create(alias, w, false) else alias
        }
        fetchLater(fam, pinned)
        return null
    }

    private fun fromFile(f: java.io.File, weight: Int, variable: Boolean): Typeface? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return runCatching { Typeface.createFromFile(f) }.getOrNull()
        return runCatching {
            // A variable file is set to the weight; a single-weight one keeps the weight it
            // says it is, so where a heavier one is asked the phone thickens it, as the
            // desktop's Qt does for a family with one weight.
            val b = android.graphics.fonts.Font.Builder(f)
            if (variable) b.setWeight(weight).setFontVariationSettings("'wght' $weight")
            val font = b.build()
            val family = android.graphics.fonts.FontFamily.Builder(font).build()
            val tf = Typeface.CustomFallbackBuilder(family)
                .setSystemFallback("sans-serif")
                .setStyle(font.style)
                .build()
            if (variable) tf else Typeface.create(tf, weight, false)
        }.getOrNull()
    }

    /** The file a named family draws from, for Compose's own text ([displayFamily]), or null. */
    fun fileOf(spec: String): java.io.File? {
        val (fam, _) = FontFind.split(spec)
        if (fam.isEmpty()) return null
        val k = FontFind.key(fam)
        ownFiles()[k]?.let { return it.first }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            systemFonts()[k]?.firstOrNull { it.style.slant == android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT }?.file?.let { return it }
        return null
    }

    private fun fetchLater(fam: String, weight: Int?) {
        val d = dir ?: return
        synchronized(asked) { if (!asked.add(FontFind.key(fam))) return }
        missing = "looking for $fam…"
        Thread({
            val got = FontFind.fetch(d, fam, weight)
            synchronized(this) {
                files = null
                faces.clear()
                missing = if (got == null) "no font called $fam" else null
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { arrived.intValue++ }
        }, "font-fetch").apply { isDaemon = true }.start()
    }

    /** Outfit at [weight], with the system's fonts behind it for the rest. */
    @Synchronized
    fun face(weight: Int): Typeface {
        val w = weight.coerceIn(100, 900)
        val key = family to w
        faces[key]?.let { return it }
        var stand = false
        val made = when (family) {
            "system" -> system("sans-serif", w)
            "serif" -> system("serif", w)
            "mono" -> system("monospace", w)
            "condensed" -> system("sans-serif-condensed", w)
            "" -> build(w) ?: fallback(w)
            else -> named(family, w) ?: run { stand = true; build(w) ?: fallback(w) }
        }
        // A stand-in is not kept: the family may arrive.
        if (!stand) faces[key] = made
        return made
    }

    /** A system family at a weight, with the variable axis where there is one. */
    private fun system(name: String, weight: Int): Typeface {
        val base = Typeface.create(name, Typeface.NORMAL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            return Typeface.create(base, weight, false)
        return if (weight >= 600) Typeface.create(base, Typeface.BOLD) else base
    }

    private fun build(weight: Int): Typeface? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val am = assets ?: return null
        return runCatching {
            val font = android.graphics.fonts.Font.Builder(am, PATH)
                .setFontVariationSettings("'wght' $weight")
                .setWeight(weight)
                .build()
            val family = android.graphics.fonts.FontFamily.Builder(font).build()
            Typeface.CustomFallbackBuilder(family)
                // Without this the collection is one font wide and every
                // character Outfit does not have -- which is every kanji,
                // every hangul block, every emoji -- draws as a box.
                .setSystemFallback("sans-serif")
                .setStyle(android.graphics.fonts.FontStyle(
                    weight, android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT))
                .build()
        }.getOrNull()
    }

    /** What an old phone gets: the system face, bold where bold was asked. */
    private fun fallback(weight: Int): Typeface =
        if (weight >= 600) Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        else Typeface.DEFAULT
}

/**
 * The same face for Compose's own text.
 *
 * Every `Text` in this app -- the header, the settings list, the queue --
 * takes this, so the chrome and the words are one typeface rather than two.
 */
@Composable
@ReadOnlyComposable
fun displayFamily(font: String = "", everywhere: Boolean = false): FontFamily {
    // `font_where`: with "everywhere", the chrome takes the lyrics' typeface too.
    if (everywhere) when (font) {
        "system" -> return FontFamily.SansSerif
        "serif" -> return FontFamily.Serif
        "mono" -> return FontFamily.Monospace
        "condensed" -> return FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL))
        in Fonts.KEYWORDS -> {}
        else -> {
            @Suppress("UNUSED_EXPRESSION") Fonts.arrived.intValue
            val (_, pinned) = FontFind.split(font)
            Fonts.fileOf(font)?.let { f ->
                return FontFamily(weights.map { w ->
                    val at = pinned ?: w
                    Font(f, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(at)))
                })
            }
        }
    }
    val am = LocalContext.current.assets
    return remembered ?: FontFamily(
        weights.map { w ->
            Font(PATH_UI, am, FontWeight(w), variationSettings =
                FontVariation.Settings(FontVariation.weight(w)))
        }
    ).also { remembered = it }
}

private const val PATH_UI = "fonts/Outfit.ttf"
private val weights = listOf(300, 400, 500, 600, 700, 800)
private var remembered: FontFamily? = null
