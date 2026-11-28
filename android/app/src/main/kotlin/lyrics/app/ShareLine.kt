package lyrics.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import lyrics.viewer.Fonts
import java.io.File

/**
 * One line, as a picture to send: the words large in the lyric face, the
 * cover and the song under them, on the cover's own colours. People do this
 * by screenshot anyway, and a screenshot of this app is 40% status bar.
 */
object ShareLine {
    fun image(line: String, title: String, artist: String, cover: Bitmap?, colors: List<Int>): Bitmap {
        val w = 1080
        val h = 1350
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val a = colors.getOrElse(0) { 0xFF463C78.toInt() }
        val b = colors.getOrElse(1) { 0xFF07070A.toInt() }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), a, b, Shader.TileMode.CLAMP)
        })
        c.drawColor(0x66000000)
        val pad = 96f
        val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            typeface = Fonts.face(900)
            textSize = when {
                line.length < 40 -> 92f
                line.length < 90 -> 74f
                else -> 58f
            }
        }
        val layout = StaticLayout.Builder.obtain(line, 0, line.length, words, (w - pad * 2).toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.08f).setMaxLines(9).build()
        val textTop = (h - layout.height) / 2f - 80f
        c.save(); c.translate(pad, textTop); layout.draw(c); c.restore()

        val art = 150f
        val foot = h - pad - art
        if (cover != null) {
            val path = android.graphics.Path().apply { addRoundRect(RectF(pad, foot, pad + art, foot + art), 18f, 18f, android.graphics.Path.Direction.CW) }
            c.save(); c.clipPath(path)
            c.drawBitmap(cover, null, RectF(pad, foot, pad + art, foot + art), Paint(Paint.FILTER_BITMAP_FLAG))
            c.restore()
        }
        val tx = if (cover != null) pad + art + 36f else pad
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); typeface = Fonts.face(800); textSize = 46f }
        val ap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt(); typeface = Fonts.face(600); textSize = 38f }
        c.drawText(ellipsize(title, tp, w - tx - pad), tx, foot + 64f, tp)
        c.drawText(ellipsize(artist, ap, w - tx - pad), tx, foot + 118f, ap)
        return out
    }

    private fun ellipsize(s: String, p: Paint, room: Float): String {
        if (p.measureText(s) <= room) return s
        var t = s
        while (t.isNotEmpty() && p.measureText("$t…") > room) t = t.dropLast(1)
        return "$t…"
    }

    fun send(context: Context, bmp: Bitmap, line: String, title: String, artist: String) {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val f = File(dir, "line.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "“$line” — $artist, $title")
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share this line").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
