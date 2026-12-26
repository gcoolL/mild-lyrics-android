package lyrics.app

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi

/**
 * Mild Connect's devices: which one plays, and a tap moves the playing there
 * (or brings it here); the playing one's Follow button shows and steers it
 * here instead. Pairing lives in Settings ▸ Mild Connect.
 */
@UnstableApi
@Composable
fun DevicePicker(connect: ConnectHost, onSettings: () -> Unit, onClose: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") connect.version
    val s = connect.session
    val list = remember(connect.version) { s.deviceList() }
    val note = when {
        !connect.paired -> "Pair this phone with Mild Lyrics on your computer (or another phone) in Settings ▸ Mild Connect. " +
            "Then either one can play, and the other shows the song and its lyrics and steers it."
        !connect.on -> "Disconnected. Your devices are still paired: connect again to see them."
        else -> s.said().replaceFirstChar { it.uppercase() }
    }
    MildDialog("Devices", "Close", onConfirm = onClose, onDismiss = onClose, note = note, buttons = false) {
        Column {
            if (!connect.paired) {
                MenuItem(Icons.scan, "Pair a device", "Settings ▸ Mild Connect", Icons.chevronRight) { onClose(); onSettings() }
                return@Column
            }
            if (!connect.on) {
                MenuItem(Icons.devices, "Connect", null, null) { connect.start() }
                return@Column
            }
            for (d in list) {
                val icon = if (d.kind == "phone") Icons.phone else Icons.monitor
                val sub = when {
                    d.active && !d.here && s.detached -> "Playing · not followed"
                    d.active -> if (d.here) "Playing here" else "Playing"
                    d.here -> "This phone"
                    !d.online -> "Not seen right now"
                    d.via == "cloud" -> "Over the internet"
                    else -> "On this Wi-Fi"
                }
                val tap: (() -> Unit)? = when {
                    // Not followed: a tap sends this phone's own song there, as on any other device
                    // (the Follow button is the other way round); with no song here, it follows.
                    d.active && !d.here && s.detached ->
                        if (s.hasOwn) ({ s.handTo(d.d); onClose() }) else ({ s.follow(); onClose() })
                    d.active -> null
                    d.here -> if (s.active.isNotEmpty() && s.active != s.me) ({ s.takeHere(); onClose() }) else null
                    !d.online -> null
                    else -> ({ s.handTo(d.d); onClose() })
                }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .then(if (tap != null) Modifier.clickable(onClick = tap) else Modifier)
                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(icon, 22.dp, if (d.active) Mild.GREEN else Mild.t(if (d.online) 0.85f else 0.35f))
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(d.name, color = if (d.active) Mild.GREEN else Mild.t(if (d.online) 1f else 0.5f),
                             fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(sub, color = Mild.t(0.55f), fontSize = 13.sp, maxLines = 1)
                    }
                    // Another device that plays: show and steer what it plays here without taking it
                    // over (Follow), or stop that and keep to this phone's own player (Following).
                    if (d.active && !d.here) FollowButton(!s.detached) {
                        if (s.detached) s.follow() else s.detach(true)
                        onClose()
                    }
                    else if (d.active) Glyph(Icons.speaker, 18.dp, Mild.GREEN)
                    else if (!d.here && !d.online) Pill("Forget", false) { s.forgetDevice(d.d) }
                }
            }
            // Heard on this Wi-Fi, but under another code: a device paired elsewhere since, so
            // neither sees the other. Said, where it used to be silence.
            val others = s.otherDevices()
            if (others > 0) {
                Text(if (others == 1) "A device on this Wi-Fi uses another code. Pair it again to see it here."
                     else "$others devices on this Wi-Fi use another code. Pair them again to see them here.",
                     color = Mild.t(0.6f), fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

/** "Follow", or "Following" in green while followed (a tap stops it). */
@Composable
private fun FollowButton(following: Boolean, onClick: () -> Unit) =
    Pill(if (following) "Following" else "Follow", following, onClick)

@Composable
private fun Pill(text: String, green: Boolean, onClick: () -> Unit) =
    Box(Modifier.padding(start = 10.dp).heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp))
        .background(if (green) Mild.GREEN.copy(alpha = 0.16f) else Mild.t(0.10f))
        .clickable(onClick = onClick).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (green) Mild.GREEN else Mild.t(0.9f),
             fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
    }

/** The key as a QR code, for another phone to scan. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val m = remember(text) {
        runCatching {
            com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 1))
        }.getOrNull()
    }
    if (m == null) return
    Canvas(modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color.White)) {
        val cell = size.width / m.width
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y))
            drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
    }
}

/** Google's code scanner (no camera permission asked by this app): the scanned text, or null. */
fun scanCode(ctx: Context, got: (String?) -> Unit) {
    val opts = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
    runCatching {
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(ctx, opts).startScan()
            .addOnSuccessListener { got(it.rawValue) }
            .addOnCanceledListener { got(null) }
            .addOnFailureListener { e ->
                Toast.makeText(ctx, "Could not scan: ${e.message}", Toast.LENGTH_LONG).show(); got(null) }
    }.onFailure { Toast.makeText(ctx, "Scanning needs Google Play services", Toast.LENGTH_LONG).show(); got(null) }
}

/**
 * The level the volume keys just set on another device, at the top of the
 * screen for a moment -- the phone's own volume panel stays away, since its
 * level is not the one moving.
 */
@Composable
fun RemoteVolume(modifier: Modifier) {
    val host = ConnectHost.current ?: return
    val shown = host.volumeShown ?: return
    val seq = host.volumeSeq
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(seq) {
        visible = true
        kotlinx.coroutines.delay(1600)
        visible = false
    }
    androidx.compose.animation.AnimatedVisibility(visible, modifier,
        enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
        Row(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 10.dp)
                .clip(RoundedCornerShape(22.dp)).background(Color(0xE6202024))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(shown.first, color = Mild.INK, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                 maxLines = 1, modifier = Modifier.widthIn(max = 140.dp))
            Spacer(Modifier.width(12.dp))
            Canvas(Modifier.width(120.dp).height(4.dp)) {
                val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                drawRoundRect(Color(0x33FFFFFF), cornerRadius = r)
                drawRoundRect(Mild.INK, size = Size(size.width * shown.second.coerceIn(0f, 1f), size.height), cornerRadius = r)
            }
            Spacer(Modifier.width(10.dp))
            Text("${Math.round(shown.second * 100)}%", color = Mild.INK.copy(alpha = 0.7f), fontSize = 12.sp)
        }
    }
}
