package lyrics.app

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Corrections that belong to WHERE the sound comes out, and to one song.
 *
 * The desktop keeps `offsets_device`: one correction per audio sink, so the
 * HDMI output can sit 0.45 s out while the headset sits at zero. A phone
 * needs it more -- Bluetooth adds 150-250 ms and every pair of earbuds a
 * different amount -- so here the route is named from `AudioManager` and the
 * correction follows it: put the earbuds in and the words move with them.
 *
 * A per-song offset sits on top, for the one file that is simply timed late.
 * Both add to the global offset in the settings; none replaces another.
 */
class Offsets(context: Context) {
    private val ctx = context.applicationContext
    private val prefs = context.getSharedPreferences("mild-offsets", Context.MODE_PRIVATE)
    private val audio = context.getSystemService(AudioManager::class.java)

    /** The output sound is going to now, as a stable key and a name to show. */
    var route by mutableStateOf(currentRoute())
        private set

    /** Bumped on every change, for Compose. */
    var version by mutableFloatStateOf(0f)
        private set

    private val watch = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) { route = currentRoute(); lyrics.media.OutDelay.invalidate() }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) { route = currentRoute(); lyrics.media.OutDelay.invalidate() }
    }

    fun start() = audio.registerAudioDeviceCallback(watch, null)
    fun stop() = audio.unregisterAudioDeviceCallback(watch)

    data class Route(val key: String, val name: String)

    private fun currentRoute(): Route {
        val outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        // The most specific output wins: the phone plays through Bluetooth or
        // a cable whenever one is attached, and through its speaker otherwise.
        val rank = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val best = outs.filter { it.type in rank }.minByOrNull { rank.indexOf(it.type) }
            ?: return Route("speaker", "Phone speaker")
        val name = best.productName?.toString()?.takeIf { it.isNotBlank() && best.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: when (best.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"
                AudioDeviceInfo.TYPE_HDMI -> "HDMI"
                else -> "Bluetooth"
            }
        return Route("${best.type}:${name.lowercase(Locale.ROOT)}", name)
    }

    companion object

    fun device(): Float = prefs.getFloat("dev:${route.key}", 0f)
    fun song(key: String): Float = prefs.getFloat("song:$key", 0f)

    fun setDevice(v: Float) { prefs.edit().putFloat("dev:${route.key}", v).apply(); version++ }
    /**
     * Set this song's correction here. Set back to what the PC keeps for it
     * (or to zero where it keeps none), it is dropped and the PC's applies again.
     */
    fun setSong(key: String, v: Float, held: Lyrics.Held? = null) {
        val pc = held?.let { pcFor(it) } ?: 0f
        prefs.edit().apply { if (Math.abs(v - pc) < 0.0005f) remove("song:$key") else putFloat("song:$key", v) }.apply()
        version++
    }

    /** This song's correction as it applies: the one set here, else the PC's, else none. */
    fun songNow(key: String, held: Lyrics.Held?): Float =
        if (prefs.contains("song:$key")) song(key) else held?.let { pcFor(it) } ?: 0f

    /** Whether this song's correction is the PC's (none set here). */
    fun songFromPc(key: String, held: Lyrics.Held?): Boolean =
        !prefs.contains("song:$key") && held != null && pcFor(held) != null

    /**
     * Everything that is not the global setting, for this song on this output:
     * the song's own correction set here, else the one a paired PC keeps for
     * this sync of it ([pcFor]).
     */
    fun extra(songKey: String, held: Lyrics.Held? = null): Float {
        @Suppress("UNUSED_EXPRESSION") pcVersion.intValue
        val own = if (prefs.contains("song:$songKey")) song(songKey) else held?.let { pcFor(it) } ?: 0f
        return device() + own
    }

    /** The PC's correction for [held]'s sync, or null (see [Offsets.pcFor]). */
    fun pcFor(held: Lyrics.Held): Float? {
        if (memoHeld === held && memoAt == pcVersion.intValue) return memo
        val got = runCatching { pcFor(ctx, spotifyIdOf(held) ?: return@runCatching null, syncOrigin(held)) }.getOrNull()
        memoHeld = held; memoAt = pcVersion.intValue; memo = got
        return got
    }
    private var memoHeld: Lyrics.Held? = null
    private var memoAt = -1
    private var memo: Float? = null

    /** The Spotify id the PC keys this song by: the player's own, Spicy's, or the one looked up for Spicy. */
    private fun spotifyIdOf(held: Lyrics.Held): String? {
        if (lyrics.sources.spicyAsks(held.tid)) return held.tid
        val doc = lyrics.document.payload(held.body)
        (doc["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?.takeIf { lyrics.sources.spicyAsks(it) }?.let { return it }
        return lyrics.sources.spotifyIdKnown(lyrics.sources.FileStore(java.io.File(ctx.cacheDir, "sources")), held.tid)
    }

    /** Every output that has a correction, for the settings screen. */
    fun devices(): Map<String, Float> =
        prefs.all.filterKeys { it.startsWith("dev:") }.mapKeys { it.key.removePrefix("dev:") }
            .mapValues { (it.value as? Float) ?: 0f }
}

/** A paired PC's track offsets, kept per PC (the desktop's `offsets`, sent over Mild Connect). */
private const val PC_PREFS = "mild-pc-offsets"

/** Bumped when a PC's offsets change, so the words move at once. */
val pcVersion = androidx.compose.runtime.mutableIntStateOf(0)

@Volatile private var pcAll: Map<String, Double>? = null

/** Keep what PC [d] sent, in place of what it sent before. */
fun Offsets.Companion.fromPc(context: Context, d: String, offs: Map<String, Double>) {
    val p = context.getSharedPreferences(PC_PREFS, Context.MODE_PRIVATE)
    val text = kotlinx.serialization.json.JsonObject(offs.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString()
    if (p.getString("o:$d", null) == text) return
    p.edit().putString("o:$d", text).putLong("at:$d", System.currentTimeMillis()).apply()
    pcAll = null
    android.os.Handler(android.os.Looper.getMainLooper()).post { pcVersion.intValue++ }
}

/** Every PC's offsets as one map, the latest sender's winning where two keep the same key. */
private fun pcOffsets(context: Context): Map<String, Double> {
    pcAll?.let { return it }
    val p = context.getSharedPreferences(PC_PREFS, Context.MODE_PRIVATE)
    val out = HashMap<String, Double>()
    for (k in p.all.keys.filter { it.startsWith("o:") }.sortedBy { p.getLong("at:" + it.removePrefix("o:"), 0L) }) {
        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(p.getString(k, "{}")!!) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: continue
        for ((key, v) in o) (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.let { out[key] = it }
    }
    return out.also { pcAll = it }
}

/**
 * The PC's hand correction for this sync of a track: the desktop's
 * `hand_key` -- `id@origin` where one is kept, else the bare id where the
 * track has no sync-specific one. An upload's own (`#...`) is not this.
 */
fun Offsets.Companion.pcFor(context: Context, spotifyId: String, origin: String): Float? {
    val all = pcOffsets(context)
    if (origin.isNotEmpty()) all["$spotifyId@$origin"]?.let { return it.toFloat() }
    val bare = all[spotifyId] ?: return null
    if (origin.isNotEmpty() && all.keys.any { it.startsWith("$spotifyId@") }) return null
    return bare.toFloat()
}

internal fun signed(v: Float) = String.format(Locale.ROOT, "%+.2f s", v)
