package app.varesa

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews

class VaresaWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetUpdater.update(context, VaresaStore(context).savedAnime, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        WidgetUpdater.update(context, VaresaStore(context).savedAnime, intArrayOf(appWidgetId))
    }

    companion object {
        const val EXTRA_OPEN_SAVED = "app.varesa.OPEN_SAVED"
    }
}

object WidgetUpdater {
    fun update(context: Context, saved: List<Anime>, widgetIds: IntArray? = null) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = widgetIds ?: manager.getAppWidgetIds(ComponentName(context, VaresaWidgetProvider::class.java))
        ids.forEach { id ->
            val options = manager.getAppWidgetOptions(id)
            val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            val compact = width < 160 || height < 120
            val views = RemoteViews(context.packageName, R.layout.varesa_widget)
            views.setTextViewText(R.id.widget_count, "${saved.size} saved ${if (saved.size == 1) "title" else "titles"}")
            views.setTextViewText(R.id.widget_title, saved.firstOrNull()?.title ?: "Start your collection")
            views.setTextViewText(R.id.widget_subtitle, if (saved.isEmpty()) "Discover anime to save" else "Tap to open your saved collection")
            views.setViewVisibility(R.id.widget_header, if (compact) android.view.View.GONE else android.view.View.VISIBLE)
            views.setViewVisibility(R.id.widget_subtitle, if (compact) android.view.View.GONE else android.view.View.VISIBLE)
            views.setTextViewTextSize(R.id.widget_title, android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 15f else 19f)

            val launch = Intent(context, MainActivity::class.java)
                .putExtra(VaresaWidgetProvider.EXTRA_OPEN_SAVED, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
            manager.updateAppWidget(id, views)
        }
    }
}
