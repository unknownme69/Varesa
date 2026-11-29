package app.varesa

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Build
import android.os.Bundle

class VaresaWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { widgetId ->
            WidgetStateStore.markActive(context, widgetId)
            val settings = WidgetStateStore.settings(context, widgetId)
            WidgetRenderer.updateFromCache(context, widgetId)
            WidgetRefreshScheduler.applySettings(
                context,
                widgetId,
                settings,
                refreshNow = !settings.paused
            )
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        WidgetRenderer.updateFromCache(context, appWidgetId)
        val settings = WidgetStateStore.settings(context, appWidgetId)
        WidgetRefreshScheduler.applySettings(
            context,
            appWidgetId,
            settings,
            refreshNow = !settings.paused
        )
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        appWidgetIds.forEach { widgetId ->
            WidgetStateStore.retireAndClear(context, widgetId)
            WidgetRefreshScheduler.cancel(context, widgetId)
        }
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        super.onRestored(context, oldWidgetIds, newWidgetIds)
        val manager = AppWidgetManager.getInstance(context)
        val pairs = restoredWidgetPairs(oldWidgetIds, newWidgetIds)
        val unchangedIds = pairs.filter { (oldId, newId) -> oldId == newId }.map { it.second }.toSet()
        pairs.forEach { (oldId, newId) ->
            if (!shouldMigrateRestoredWidget(oldId, newId)) {
                // Android can restore an ID to itself. Its current data and work are
                // already authoritative; retiring it here would erase that state.
                WidgetStateStore.markActive(context, newId)
                return@forEach
            }
            WidgetStateStore.migrateWidget(context, oldId, newId)
            WidgetStateStore.retireAndClear(context, oldId)
            WidgetRefreshScheduler.cancel(context, oldId)
        }
        oldWidgetIds.drop(pairs.size).forEach { oldId ->
            if (oldId in newWidgetIds) return@forEach
            WidgetStateStore.retireAndClear(context, oldId)
            WidgetRefreshScheduler.cancel(context, oldId)
        }
        newWidgetIds.forEach { newId ->
            WidgetStateStore.markActive(context, newId)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.updateAppWidgetOptions(newId, Bundle().apply {
                    putBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED, true)
                })
            }
            if (newId !in unchangedIds) {
                val settings = WidgetStateStore.settings(context, newId)
                WidgetRefreshScheduler.applySettings(context, newId, settings, refreshNow = !settings.paused)
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_SAVED = "app.varesa.OPEN_SAVED"
    }
}

object WidgetUpdater {
    @Suppress("UNUSED_PARAMETER")
    fun update(context: Context, saved: List<Anime>, widgetIds: IntArray? = null) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = widgetIds ?: manager.getAppWidgetIds(
            android.content.ComponentName(context, VaresaWidgetProvider::class.java)
        )
        ids.forEach { widgetId ->
            val settings = WidgetStateStore.settings(context, widgetId)
            if (settings.mode != WidgetFeedMode.AUTOMATIC && !settings.paused) {
                WidgetRefreshScheduler.enqueueRefresh(context, widgetId, manual = false)
            }
        }
    }
}
