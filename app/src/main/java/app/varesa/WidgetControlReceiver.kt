package app.varesa

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class WidgetControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val activeIds = AppWidgetManager.getInstance(context).getAppWidgetIds(
            android.content.ComponentName(context, VaresaWidgetProvider::class.java)
        )
        if (!WidgetStateStore.isActiveWidget(context, widgetId, activeIds)) return
        when (intent.action) {
            ACTION_REFRESH -> WidgetRefreshScheduler.enqueueRefresh(
                context,
                widgetId,
                manual = true,
                replaceExisting = true
            )
            ACTION_TOGGLE_PAUSE -> {
                val settings = WidgetStateStore.settings(context, widgetId).let { it.copy(paused = !it.paused) }
                if (!WidgetStateStore.saveSettingsIfActive(context, widgetId, activeIds, settings)) return
                WidgetRefreshScheduler.applySettings(context, widgetId, settings, refreshNow = !settings.paused)
                WidgetRenderer.updateFromCache(context, widgetId)
            }
        }
    }

    companion object {
        const val EXTRA_WIDGET_ID = "app.varesa.WIDGET_ID"
        const val ACTION_REFRESH = "app.varesa.widget.REFRESH"
        const val ACTION_TOGGLE_PAUSE = "app.varesa.widget.TOGGLE_PAUSE"
    }
}
