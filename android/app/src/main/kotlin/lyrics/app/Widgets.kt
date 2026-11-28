package lyrics.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.widget.RemoteViews

/**
 * The line being sung, on the home screen.
 *
 * Pushed by the app whenever the line changes rather than pulled on a timer:
 * Android will not wake a widget more than every half hour, and a lyric from
 * half an hour ago is not a lyric. With the app closed it keeps the last song
 * and a tap opens the words.
 */
class LineWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        push(context, last.first, last.second)
    }

    companion object {
        private var last = "Nothing playing" to "Mild Lyrics"
        private var lastAt = 0L

        /** Show [line] from [song]; a no-op when nothing changed. */
        fun push(context: Context, line: String, song: String) {
            if (line to song == last && System.currentTimeMillis() - lastAt < 60_000) return
            last = line to song
            lastAt = System.currentTimeMillis()
            val manager = AppWidgetManager.getInstance(context)
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(context, LineWidget::class.java)) }
                .getOrNull() ?: return
            if (ids.isEmpty()) return
            val views = RemoteViews(context.packageName, R.layout.widget_line).apply {
                setTextViewText(R.id.widget_line, line.ifBlank { "♪" })
                setTextViewText(R.id.widget_song, song)
                setOnClickPendingIntent(R.id.widget_root, open(context))
            }
            manager.updateAppWidget(ids, views)
        }

        fun open(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/**
 * A Quick Settings tile: the words, one swipe down from anywhere -- over a
 * game, over another app, over the lock screen's music card.
 */
class LyricsTile : TileService() {
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(LineWidget.open(this))
        else @Suppress("DEPRECATION") startActivityAndCollapse(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
