package de.woitzik.autobahnfrei

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Home screen tile with the same short text as the notification. */
class Widget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context, DriveService.status)

    companion object {
        fun draw(c: Context, status: String?) {
            val manager = AppWidgetManager.getInstance(c) ?: return
            val name = ComponentName(c, Widget::class.java)
            if (manager.getAppWidgetIds(name).isEmpty()) return
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            manager.updateAppWidget(name, RemoteViews(c.packageName, R.layout.widget).apply {
                setTextViewText(R.id.widget_text, status ?: c.getString(R.string.app_name))
                setOnClickPendingIntent(android.R.id.background, open)
            })
        }
    }
}
