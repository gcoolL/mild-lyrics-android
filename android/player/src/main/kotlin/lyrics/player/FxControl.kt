package lyrics.player

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import org.json.JSONArray
import org.json.JSONObject

/** A preset for a genre or an artist -- one of `fx_rules`. */
data class FxRule(val by: String, val value: String, val preset: String)

/** A song, as the presets picked by song know it: the desktop's key, so its file is read here. */
fun fxSongKey(title: String, artist: String): String = title.trim().lowercase() + "\u001f" + artist.trim().lowercase()

/**
 * The preset the rules give a song: its own first, then its genre's, then its
 * artist's; "" for none. [known] says whether there is a preset of that name.
 */
fun fxPicked(title: String, artist: String, genre: String, songs: Map<String, String>, rules: List<FxRule>, known: (String) -> Boolean): String {
    songs[fxSongKey(title, artist)]?.takeIf(known)?.let { return it }
    val g = genre.lowercase()
    val artists = artist.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    for (by in listOf("genre", "artist")) for (r in rules) {
        if (r.by != by || !known(r.preset)) continue
        val want = r.value.lowercase()
        if (by == "genre" && g.isNotEmpty() && (want == g || want in g.split('/')) || by == "artist" && want in artists) return r.preset
    }
    return ""
}

/**
 * The Stereo Enhancer's controls -- the desktop's `fx_control.Fx`: the user's
 * settings, their presets, the rules that pick one by genre, artist or song,
 * and handing it to the player. Kept under the desktop's names in the app's
 * settings, so a backup carries them, and heard as soon as they change.
 */
class Fx private constructor(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("mild-settings", Context.MODE_PRIVATE)
    /** Told on the main thread of every change. */
    private val watchers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    /** The preset a rule or the song picked, "" when none. */
    var picked = ""; private set
    private var song = Triple("", "", "")
    private var writing = false

    private val onPrefs = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!writing && (key == null || key == "home_space" || key.startsWith("fx_"))) { look(); push() }
    }
    private val outputs = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = output()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = output()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(onPrefs)
        runCatching { ctx.getSystemService(AudioManager::class.java).registerAudioDeviceCallback(outputs, null) }
        output(); push()
    }

    fun watch(f: () -> Unit): () -> Unit { watchers.add(f); return { watchers.remove(f) } }

    private fun output() {
        val out = runCatching { ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        FxSound.onHeadphones = out.any { it.type in EARS }
        watchers.forEach { it() }
    }

    val onHeadphones get() = FxSound.onHeadphones

    // ---- what is set

    var on: Boolean
        get() = prefs.getBoolean("fx_on", false)
        set(v) = write { putBoolean("fx_on", v) }

    var space: String
        get() = prefs.getString("home_space", "off").takeIf { it in SPACES } ?: "off"
        set(v) = write { putString("home_space", v) }

    /** Whether the rules and songs' own presets are followed. */
    var auto: Boolean
        get() = prefs.getBoolean("fx_auto", true)
        set(v) { write { putBoolean("fx_auto", v) }; look(); push() }

    val base: FxState get() = FxState.of(prefs.getString("fx_state", "").orEmpty()).copy(on = on)

    /** What is heard: the user's settings, or the preset picked for this song. */
    val state: FxState get() = base.let { b -> if (picked.isEmpty()) b else preset(picked)?.let(b::with) ?: b }

    /** The preset heard; "Custom" once changed by hand. */
    val name: String get() = picked.ifEmpty { prefs.getString("fx_preset", "Flat")!!.ifEmpty { CUSTOM } }

    /** The user's own presets. */
    var mine: Map<String, FxState>
        get() = runCatching { JSONObject(prefs.getString("fx_presets", "{}")!!).let { o -> o.keys().asSequence().associateWith { FxState.of(o.optJSONObject(it)) } } }
            .getOrDefault(emptyMap())
        private set(v) = write { putString("fx_presets", pack(v)) }

    private fun pack(v: Map<String, FxState>) = JSONObject().also { o -> v.forEach { (k, s) -> o.put(k, s.json()) } }.toString()

    var rules: List<FxRule>
        get() = runCatching { JSONArray(prefs.getString("fx_rules", "[]")!!).let { a -> List(a.length()) { a.getJSONObject(it) } }
            .map { FxRule(it.optString("by"), it.optString("is"), it.optString("preset")) } }.getOrDefault(emptyList())
        private set(v) = write { putString("fx_rules", JSONArray(v.map { JSONObject().put("by", it.by).put("is", it.value).put("preset", it.preset) }).toString()) }

    var songs: Map<String, String>
        get() = runCatching { JSONObject(prefs.getString("fx_songs", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.optString(it) } } }
            .getOrDefault(emptyMap())
        private set(v) = write { putString("fx_songs", JSONObject(v).toString()) }

    /** Every preset's name, the built-in ones first. */
    val names: List<String> get() = FX_PRESETS.keys.toList() + (mine.keys - FX_PRESETS.keys).sortedBy { it.lowercase() }

    fun preset(name: String): FxState? = mine[name] ?: FX_PRESETS[name]

    // ---- changes

    private fun write(f: SharedPreferences.Editor.() -> Unit) {
        // Called on the main thread, where the listener is told at once: once is enough.
        writing = true
        prefs.edit().apply(f).apply()
        writing = false
        push()
    }

    /** New settings of the user's own, heard at once; [from] is the preset they came from, "" for a change by hand. */
    fun set(s: FxState, from: String = "") {
        picked = ""                     // a change by hand wins over a rule, for this song
        write { putString("fx_state", s.json().toString()); putBoolean("fx_on", s.on); putString("fx_preset", from) }
    }

    /** Changed by hand, from what is heard: a rule's preset becomes the start. */
    fun change(f: (FxState) -> FxState) = set(f(state))

    fun use(name: String) { preset(name)?.let { set(base.with(it).copy(on = true), name) } }

    fun bandCount(n: Int) { val s = state; if (s.bands.size != n) set(s.copy(bands = resampled(s.bands, n)), prefs.getString("fx_preset", "Flat")!!) }

    /** False where the name is a built-in preset's, or empty. */
    fun saveAs(name: String): Boolean {
        val n = name.trim().replace(Regex("\\s+"), " ").take(40)
        if (n.isEmpty() || n in FX_PRESETS || n == CUSTOM) return false
        mine = mine + (n to FxState().with(state))
        write { putString("fx_preset", n) }
        return true
    }

    fun rename(old: String, new: String): Boolean {
        val n = new.trim().replace(Regex("\\s+"), " ").take(40)
        val all = mine
        if (old !in all || n.isEmpty() || n in FX_PRESETS || n in all || n == CUSTOM) return false
        mine = all.entries.associate { (k, v) -> (if (k == old) n else k) to v }
        if (prefs.getString("fx_preset", "") == old) write { putString("fx_preset", n) }
        rules = rules.map { if (it.preset == old) it.copy(preset = n) else it }
        songs = songs.mapValues { if (it.value == old) n else it.value }
        look(); push()
        return true
    }

    /** A preset just deleted, back again. */
    fun putBack(name: String, s: FxState) { mine = mine + (name to s) }

    fun delete(name: String) {
        mine = mine - name
        if (prefs.getString("fx_preset", "") == name) write { putString("fx_preset", "") }
        rules = rules.filter { it.preset != name }
        songs = songs.filterValues { it != name }
        look(); push()
    }

    /** Presets from a file [exported] (here or on the PC): how many were taken. */
    fun import(text: String): Int {
        val o = JSONObject(text)
        val got = o.keys().asSequence().filter { o.optJSONObject(it) != null && it !in FX_PRESETS }.associateWith { FxState.of(o.optJSONObject(it)) }
        if (got.isNotEmpty()) mine = mine + got
        return got.size
    }

    fun exported(): String = JSONObject(pack(mine)).toString(1)

    fun addRule(by: String, value: String, preset: String) {
        val v = value.trim().replace(Regex("\\s+"), " ")
        if (v.isEmpty() || preset(preset) == null) return
        rules = rules.filterNot { it.by == by && it.value.equals(v, ignoreCase = true) } + FxRule(by, v, preset)
        look(); push()
    }

    fun dropRule(r: FxRule) { rules = rules - r; look(); push() }

    /** The song playing gets a preset of its own; null takes it away. */
    fun songPreset(preset: String?) {
        if (song.first.isEmpty()) return
        val k = fxSongKey(song.first, song.second)
        songs = if (preset == null) songs - k else songs + (k to preset)
        look(); push()
    }

    /** The song playing here: title, artist and genre, empty when none. */
    val now get() = song

    /** The playing song's own preset, or "". */
    val songsOwn: String get() = songs[fxSongKey(song.first, song.second)].orEmpty()

    /** The song now playing in the app's own player; its genre may come a moment later. */
    fun playing(title: String, artist: String, genre: String) {
        if (song == Triple(title, artist, genre)) return
        song = Triple(title, artist, genre)
        look(); push()
    }

    private fun look() {
        picked = if (!auto) "" else fxPicked(song.first, song.second, song.third, songs, rules) { preset(it) != null }
    }

    private fun push() {
        FxSound.set(state, space)
        watchers.forEach { it() }
    }

    companion object {
        const val CUSTOM = "Custom"
        private val EARS = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                                 AudioDeviceInfo.TYPE_USB_HEADSET, 26 /* TYPE_BLE_HEADSET, API 31 */, AudioDeviceInfo.TYPE_HEARING_AID)
        @Volatile private var one: Fx? = null
        fun get(ctx: Context): Fx = one ?: synchronized(this) { one ?: Fx(ctx.applicationContext).also { one = it } }
    }
}
