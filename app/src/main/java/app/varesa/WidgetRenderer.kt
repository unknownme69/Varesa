package app.varesa

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import coil.Coil
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException

internal object WidgetRenderer {
    private val tileIds = listOf(
        R.id.widget_image_1,
        R.id.widget_image_2,
        R.id.widget_image_3,
        R.id.widget_image_4
    )

    fun updateFromCache(context: Context, widgetId: Int) {
        val manager = AppWidgetManager.getInstance(context)
        val activeIds = manager.getAppWidgetIds(android.content.ComponentName(context, VaresaWidgetProvider::class.java))
        if (!WidgetStateStore.isActiveWidget(context, widgetId, activeIds)) return
        val options = manager.getAppWidgetOptions(widgetId)
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, WidgetSizePolicy.MIN_WIDTH_DP)
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, WidgetSizePolicy.MIN_HEIGHT_DP)
        val layout = widgetLayoutForSize(width, height)
        val settings = WidgetStateStore.settings(context, widgetId)
        val media = WidgetStateStore.media(context, widgetId)
        val views = RemoteViews(context.packageName, layout.resourceId)

        views.setImageViewResource(R.id.widget_pause, if (settings.paused) R.drawable.widget_play else R.drawable.widget_pause)
        views.setContentDescription(R.id.widget_refresh, context.getString(R.string.widget_refresh))
        views.setContentDescription(
            R.id.widget_pause,
            context.getString(if (settings.paused) R.string.widget_resume else R.string.widget_pause_description)
        )
        views.setContentDescription(R.id.widget_settings, context.getString(R.string.widget_settings))
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshIntent(context, widgetId))
        views.setOnClickPendingIntent(R.id.widget_pause, pauseIntent(context, widgetId))
        views.setOnClickPendingIntent(R.id.widget_settings, configureIntent(context, widgetId))

        val ids = tileIds.take(layout.tileCount)
        val maxPixels = tileSizePixels(context, width, height, layout)
        ids.forEachIndexed { slot, viewId ->
            val item = media.getOrNull(slot)
            val bitmap = item?.let { WidgetStateStore.readBitmap(context, widgetId, it, slot, maxPixels) }
            if (item == null || bitmap == null) {
                views.setViewVisibility(viewId, View.GONE)
            } else {
                views.setViewVisibility(viewId, View.VISIBLE)
                views.setImageViewBitmap(viewId, bitmap)
                views.setContentDescription(
                    viewId,
                    context.getString(if (item.kind == WidgetMediaKind.VIDEO) R.string.widget_video_source else R.string.widget_artwork_source)
                )
                views.setOnClickPendingIntent(viewId, openSourceIntent(context, widgetId, slot, item.sourceUrl))
            }
        }
        val latestIds = manager.getAppWidgetIds(android.content.ComponentName(context, VaresaWidgetProvider::class.java))
        WidgetStateStore.withActiveWidget(context, widgetId, latestIds) {
            manager.updateAppWidget(widgetId, views)
        }
    }

    suspend fun updateWithCandidates(context: Context, widgetId: Int, candidates: List<WidgetMedia>) {
        val manager = AppWidgetManager.getInstance(context)
        val provider = android.content.ComponentName(context, VaresaWidgetProvider::class.java)
        val activeIds = manager.getAppWidgetIds(provider)
        if (!WidgetStateStore.isActiveWidget(context, widgetId, activeIds)) return
        WidgetStateStore.cleanupOrphanedArtwork(context, widgetId, activeIds)
        val options = manager.getAppWidgetOptions(widgetId)
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, WidgetSizePolicy.MIN_WIDTH_DP)
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, WidgetSizePolicy.MIN_HEIGHT_DP)
        val layout = widgetLayoutForSize(width, height)
        val targetPixels = tileSizePixels(context, width, height, layout)
        val loaded = mutableListOf<WidgetMedia>()
        val cacheToken = WidgetStateStore.newCacheToken()

        for (candidate in candidates.asSequence().take(layout.tileCount * 2)) {
            if (loaded.size >= layout.tileCount) break
            if (WidgetDevicePolicy.shouldDefer(context)) break
            val request = ImageRequest.Builder(context)
                .data(candidate.imageUrl)
                .size(targetPixels, targetPixels)
                .allowHardware(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .networkCachePolicy(CachePolicy.ENABLED)
                .build()
            val result = try {
                Coil.imageLoader(context).execute(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val drawable = (result as? SuccessResult)?.drawable ?: continue
            val bitmap = drawable.toWidgetBitmap(targetPixels) ?: continue
            val slot = loaded.size
            val currentIds = manager.getAppWidgetIds(provider)
            if (WidgetStateStore.saveBitmapIfActive(context, widgetId, currentIds, slot, cacheToken, bitmap)) {
                loaded += candidate.copy(cacheToken = cacheToken)
            }
            bitmap.recycle()
        }

        if (loaded.isNotEmpty() || candidates.isEmpty()) {
            val currentIds = manager.getAppWidgetIds(provider)
            WidgetStateStore.saveMediaIfActive(context, widgetId, currentIds, loaded)
        }
        updateFromCache(context, widgetId)
    }

    private fun tileSizePixels(context: Context, widthDp: Int, heightDp: Int, layout: WidgetLayoutKind): Int {
        val tileWidth = if (layout == WidgetLayoutKind.TWO_HORIZONTAL || layout == WidgetLayoutKind.GRID) widthDp / 2 else widthDp
        val tileHeight = if (layout == WidgetLayoutKind.TWO_VERTICAL || layout == WidgetLayoutKind.GRID) heightDp / 2 else heightDp
        val tileDp = minOf(tileWidth, tileHeight).coerceAtLeast(64)
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            tileDp.toFloat(),
            context.resources.displayMetrics
        ).toInt().coerceIn(96, 768)
    }

    private fun Drawable.toWidgetBitmap(maxPixels: Int): Bitmap? {
        val sourceWidth = intrinsicWidth.takeIf { it > 0 } ?: maxPixels
        val sourceHeight = intrinsicHeight.takeIf { it > 0 } ?: maxPixels
        val scale = minOf(1f, maxPixels.toFloat() / sourceWidth, maxPixels.toFloat() / sourceHeight)
        val width = (sourceWidth * scale).toInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).toInt().coerceAtLeast(1)
        return runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                Canvas(bitmap).also { canvas ->
                    setBounds(0, 0, width, height)
                    draw(canvas)
                }
            }
        }.getOrNull()
    }

    private fun refreshIntent(context: Context, widgetId: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        widgetId * 10 + 1,
        Intent(context, WidgetControlReceiver::class.java)
            .setAction(WidgetControlReceiver.ACTION_REFRESH)
            .setData(Uri.parse("varesa-widget://$widgetId/refresh"))
            .putExtra(WidgetControlReceiver.EXTRA_WIDGET_ID, widgetId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun pauseIntent(context: Context, widgetId: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        widgetId * 10 + 2,
        Intent(context, WidgetControlReceiver::class.java)
            .setAction(WidgetControlReceiver.ACTION_TOGGLE_PAUSE)
            .setData(Uri.parse("varesa-widget://$widgetId/pause"))
            .putExtra(WidgetControlReceiver.EXTRA_WIDGET_ID, widgetId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun configureIntent(context: Context, widgetId: Int): PendingIntent = PendingIntent.getActivity(
        context,
        widgetId * 10 + 3,
        Intent(context, WidgetSettingsActivity::class.java)
            .setAction(WidgetConfigureActivity.ACTION_RECONFIGURE)
            .setData(Uri.parse("varesa-widget://$widgetId/settings"))
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun openSourceIntent(context: Context, widgetId: Int, slot: Int, url: String): PendingIntent = PendingIntent.getActivity(
        context,
        widgetId * 10 + 4 + slot,
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

private val WidgetLayoutKind.resourceId: Int
    get() = when (this) {
        WidgetLayoutKind.SINGLE -> R.layout.varesa_widget
        WidgetLayoutKind.TWO_HORIZONTAL -> R.layout.varesa_widget_two_horizontal
        WidgetLayoutKind.TWO_VERTICAL -> R.layout.varesa_widget_two_vertical
        WidgetLayoutKind.GRID -> R.layout.varesa_widget_grid
    }
