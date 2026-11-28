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

    fun device(): Float = prefs.getFloat("dev:${route.key}", 0f)
    fun song(key: String): Float = prefs.getFloat("song:$key", 0f)

    fun setDevice(v: Float) { prefs.edit().putFloat("dev:${route.key}", v).apply(); version++ }
    fun setSong(key: String, v: Float) {
        prefs.edit().apply { if (v == 0f) remove("song:$key") else putFloat("song:$key", v) }.apply()
        version++
    }

    /** Everything that is not the global setting, for this song on this output. */
    fun extra(songKey: String): Float = device() + song(songKey)

    /** Every output that has a correction, for the settings screen. */
    fun devices(): Map<String, Float> =
        prefs.all.filterKeys { it.startsWith("dev:") }.mapKeys { it.key.removePrefix("dev:") }
            .mapValues { (it.value as? Float) ?: 0f }
}

internal fun signed(v: Float) = String.format(Locale.ROOT, "%+.2f s", v)
