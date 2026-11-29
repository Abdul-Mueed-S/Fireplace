package com.evu.fireplace

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

/**
 * Home-screen widget: shows the fire's state and lets you light it, put it out, or change the
 * heat level without opening the app. Lighting uses the last level and timer you chose.
 */
class FireWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_CYCLE_LEVEL = "com.evu.fireplace.WIDGET_CYCLE_LEVEL"

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, FireWidget::class.java))
            if (ids.isEmpty()) return
            manager.updateAppWidget(ids, build(context))
        }

        private fun build(context: Context): RemoteViews {
            val s = HeatState.ui.value
            val running = s.running
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val views = RemoteViews(context.packageName, R.layout.widget_fire)

            if (running) {
                val temp = s.reading?.batteryC
                val stress = s.reading?.headroom
                views.setTextViewText(
                    R.id.widgetTitle,
                    "%s · %d:%02d left".format(s.level.label, s.remainingSec / 60, s.remainingSec % 60),
                )
                views.setTextViewText(R.id.widgetTemp, if (temp != null) "%.1f°C".format(temp) else "--")
                val stressText = if (stress != null && !stress.isNaN()) "Chip stress ${(stress * 100).toInt()}% · " else ""
                views.setTextViewText(R.id.widgetSub, stressText + "power ${(s.duty * 100).toInt()}%")
                views.setTextViewText(R.id.widgetToggle, "Put out")
                views.setViewVisibility(R.id.widgetLevel, View.GONE)
            } else {
                val level = Prefs.level(context)
                views.setTextViewText(R.id.widgetTitle, "Fireplace")
                views.setTextViewText(R.id.widgetTemp, "Ready")
                views.setTextViewText(
                    R.id.widgetSub,
                    s.stopReason ?: "${level.tagline} · ${Prefs.minutes(context)} min",
                )
                views.setTextViewText(R.id.widgetToggle, "Light")
                views.setTextViewText(R.id.widgetLevel, level.label + " ▸")
                views.setViewVisibility(R.id.widgetLevel, View.VISIBLE)
            }

            val toggle = if (running) {
                PendingIntent.getService(context, 11, HeatService.stopIntent(context), flags)
            } else {
                // Lighting goes through the app (like the Quick Settings tile) so Android always
                // allows the heating service to start, and the notification permission can be asked.
                PendingIntent.getActivity(
                    context, 11,
                    Intent(context, MainActivity::class.java)
                        .setAction(MainActivity.ACTION_AUTOSTART)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    flags,
                )
            }
            views.setOnClickPendingIntent(R.id.widgetToggle, toggle)

            val cycle = PendingIntent.getBroadcast(
                context, 12,
                Intent(context, FireWidget::class.java).setAction(ACTION_CYCLE_LEVEL),
                flags,
            )
            views.setOnClickPendingIntent(R.id.widgetLevel, cycle)

            val open = PendingIntent.getActivity(context, 10, Intent(context, MainActivity::class.java), flags)
            views.setOnClickPendingIntent(R.id.widgetRoot, open)
            return views
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, build(context))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_CYCLE_LEVEL && !HeatState.ui.value.running) {
            val all = HeatLevel.values()
            Prefs.setLevel(context, all[(Prefs.level(context).ordinal + 1) % all.size])
            refreshAll(context)
        }
    }
}