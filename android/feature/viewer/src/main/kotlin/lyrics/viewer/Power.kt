package lyrics.viewer

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Power saving, as the desktop has it (`saving`, `kept`, the `battery_*`
 * settings): "auto" saves on battery at or below `battery_below` percent, or
 * whenever the phone's own battery saver is on; "on" always; "off" never.
 * While saving, the frame cap drops to `battery_fps` and each costly extra
 * (depth blur, background motion, the animated cover) stays only where its
 * Keep setting says so, and fewer songs are fetched ahead.
 */
object Power {
    /** Whether power is being saved right now. Read by what it slows down. */
    var saving by mutableStateOf(false)
        private set

    /** Look again: called on the battery's own broadcasts and the saver's. */
    fun check(ctx: Context, set: Settings) {
        saving = when (set.powerSave) {
            "on" -> true
            "off" -> false
            else -> {
                val pm = ctx.getSystemService(PowerManager::class.java)
                val st = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val plugged = (st?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                val level = st?.let {
                    val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (l < 0 || s <= 0) 100f else l * 100f / s
                } ?: 100f
                pm?.isPowerSaveMode == true || (!plugged && level <= set.batteryBelow)
            }
        }
    }

    /** Whether a costly extra stays on: always, unless saving with its Keep setting off. */
    fun kept(keep: Boolean) = !saving || keep

    /** The frame cap in force. */
    fun fps(set: Settings): Float = if (saving) minOf(set.fpsCap, set.batteryFps) else set.fpsCap
}
