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
import coil.decode.DataSource
import coil.request.CachePolicy
import coil.request.ErrorResult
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
        if (!WidgetStateStore.isActiveWidget(context, widgetId, activeIds)) {
            WidgetDiagnostics.log(context, widgetId, "remote_views_skipped_widget_not_active")
            return
        }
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
        var decodedCount = 0
        ids.forEachIndexed { slot, viewId ->
            val item = media.getOrNull(slot)
            val bitmap = item?.let {
                try {
                    WidgetStateStore.readBitmap(context, widgetId, it, slot, maxPixels)
                } catch (error: Exception) {
                    WidgetDiagnostics.update(
                        context,
                        widgetId,
                        status = "Artwork unavailable",
                        stage = "cached_bitmap_decode",
                        failureStage = "cached_bitmap_decode",
                        error = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
                    )
                    null
                }
            }
            if (item == null || bitmap == null) {
                if (item != null) {
                    val error = if (!WidgetStateStore.bitmapFileExists(context, widgetId, item, slot)) {
                        "Cached image file is missing."
                    } else {
                        "Cached image file exists but could not be decoded."
                    }
                    WidgetDiagnostics.update(
                        context,
                        widgetId,
                        status = "Artwork unavailable",
                        stage = "cached_bitmap_decode",
                        failureStage = "cached_bitmap_decode",
                        error = error
                    )
                }
                views.setViewVisibility(viewId, View.GONE)
            } else {
                decodedCount++
                views.setViewVisibility(viewId, View.VISIBLE)
                views.setImageViewBitmap(viewId, bitmap)
                views.setContentDescription(
                    viewId,
                    context.getString(if (item.kind == WidgetMediaKind.VIDEO) R.string.widget_video_source else R.string.widget_artwork_source)
                )
                views.setOnClickPendingIntent(viewId, openSourceIntent(context, widgetId, slot, item.sourceUrl))
            }
        }
        // Show a polished empty state when no artwork could be decoded, instead of
        // leaving the widget surface invisible. Hide it when at least one tile renders.
        val emptyVisibility = if (decodedCount == 0) View.VISIBLE else View.GONE
        views.setViewVisibility(R.id.widget_empty_state, emptyVisibility)
        views.setViewVisibility(R.id.widget_empty_state_subtitle, emptyVisibility)

        val latestIds = manager.getAppWidgetIds(android.content.ComponentName(context, VaresaWidgetProvider::class.java))
        val updated = try {
            WidgetStateStore.withActiveWidget(context, widgetId, latestIds) {
                manager.updateAppWidget(widgetId, views)
                true
            }
        } catch (error: Exception) {
            WidgetDiagnostics.update(
                context,
                widgetId,
                status = "Failed",
                stage = "remote_views_update",
                failureStage = "remote_views_update",
                error = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            )
            throw error
        }
        val currentDiagnostic = WidgetDiagnostics.get(context, widgetId)
        WidgetDiagnostics.record(
            context,
            widgetId,
            updateWidgetDiagnostic(
                current = currentDiagnostic,
                now = System.currentTimeMillis(),
                decodedImages = decodedCount
            )
        )
        WidgetDiagnostics.log(context, widgetId, if (updated == true) "remote_views_updated" else "remote_views_skipped_widget_not_active", "cached_media=${media.size}")
    }

    suspend fun updateWithCandidates(
        context: Context,
        widgetId: Int,
        candidates: List<WidgetMedia>,
        catalogueItemCount: Int = candidates.size,
        emptyCandidateFailureStage: String = "catalogue",
        clearMediaOnEmpty: Boolean = false
    ) {
        val manager = AppWidgetManager.getInstance(context)
        val provider = android.content.ComponentName(context, VaresaWidgetProvider::class.java)
        val activeIds = manager.getAppWidgetIds(provider)
        if (!WidgetStateStore.isActiveWidget(context, widgetId, activeIds)) {
            WidgetDiagnostics.log(context, widgetId, "image_pipeline_skipped_widget_not_active")
            return
        }
        WidgetStateStore.cleanupOrphanedArtwork(context, widgetId, activeIds)
        val options = manager.getAppWidgetOptions(widgetId)
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, WidgetSizePolicy.MIN_WIDTH_DP)
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, WidgetSizePolicy.MIN_HEIGHT_DP)
        val layout = widgetLayoutForSize(width, height)
        val targetPixels = tileSizePixels(context, width, height, layout)
        val cacheToken = WidgetStateStore.newCacheToken()
        val imageLoader = object : WidgetImageLoader<Bitmap> {
            override suspend fun load(url: String): WidgetImageLoad<Bitmap> {
                WidgetDevicePolicy.deferReason(context)?.let { throw DeviceConditionChangedException(it) }
                val domain = widgetImageDomain(url)
                WidgetDiagnostics.log(context, widgetId, "coil_request_started", "domain=$domain")
                val request = ImageRequest.Builder(context)
                    .data(url)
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
                } catch (error: Exception) {
                    val message = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
                    WidgetDiagnostics.log(context, widgetId, "coil_request_exception", "domain=$domain ${redactWidgetDiagnostic(message)}")
                    return WidgetImageLoad.Failure("$domain: ${redactWidgetDiagnostic(message)}")
                }
                var downloadedFromNetwork = false
                val drawable = when (result) {
                    is SuccessResult -> {
                        downloadedFromNetwork = result.dataSource == DataSource.NETWORK
                        WidgetDiagnostics.log(
                            context,
                            widgetId,
                            "coil_request_succeeded",
                            "domain=$domain source=${result.dataSource}"
                        )
                        if (result.dataSource == DataSource.NETWORK) {
                            WidgetDiagnostics.log(context, widgetId, "coil_network_download_succeeded", "domain=$domain")
                        }
                        result.drawable
                    }
                    is ErrorResult -> {
                        val cause = result.throwable
                        val message = "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}"
                        WidgetDiagnostics.log(context, widgetId, "coil_error_result", "domain=$domain ${redactWidgetDiagnostic(message)}")
                        return WidgetImageLoad.Failure("$domain: ${redactWidgetDiagnostic(message)}")
                    }
                    else -> return WidgetImageLoad.Failure("Image loader returned no drawable.")
                }
                val bitmap = drawable.toWidgetBitmap(targetPixels)
                    ?: return WidgetImageLoad.Failure("Loaded drawable could not be converted to a bitmap.")
                return WidgetImageLoad.Success(bitmap, downloadedFromNetwork = downloadedFromNetwork)
            }
        }
        val persistence = object : WidgetImagePersistence<Bitmap> {
            override fun saveBitmap(widgetId: Int, slot: Int, token: String, image: Bitmap): Boolean = try {
                val currentIds = manager.getAppWidgetIds(provider)
                val saved = WidgetStateStore.saveBitmapIfActive(context, widgetId, currentIds, slot, token, image)
                val fileExists = saved && WidgetStateStore.bitmapFileExists(context, widgetId, slot, token)
                WidgetDiagnostics.log(
                    context,
                    widgetId,
                    if (fileExists) "bitmap_file_saved_and_exists" else "bitmap_file_save_failed",
                    "slot=$slot"
                )
                fileExists
            } catch (error: Exception) {
                WidgetDiagnostics.log(context, widgetId, "bitmap_file_save_exception", "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                false
            } finally {
                if (!image.isRecycled) image.recycle()
            }

            override fun saveMedia(widgetId: Int, media: List<WidgetMedia>): Boolean {
                return try {
                    val currentIds = manager.getAppWidgetIds(provider)
                    val saved = WidgetStateStore.saveMediaIfActive(context, widgetId, currentIds, media)
                    WidgetDiagnostics.log(context, widgetId, if (saved) "media_metadata_persisted" else "media_metadata_persist_failed", "items=${media.size}")
                    saved
                } catch (error: Exception) {
                    WidgetDiagnostics.log(context, widgetId, "media_metadata_persist_exception", "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                    false
                }
            }

            override fun canDecode(widgetId: Int, slot: Int, media: WidgetMedia): Boolean {
                return try {
                    val decoded = WidgetStateStore.readBitmap(context, widgetId, media, slot, targetPixels)
                    decoded?.recycle()
                    WidgetDiagnostics.log(context, widgetId, if (decoded != null) "cached_bitmap_decoded" else "cached_bitmap_decode_failed", "slot=$slot")
                    decoded != null
                } catch (error: Exception) {
                    WidgetDiagnostics.log(context, widgetId, "cached_bitmap_decode_exception", "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                    false
                }
            }

            override fun cacheDecodeFailure(widgetId: Int, slot: Int, media: WidgetMedia): String =
                if (!WidgetStateStore.bitmapFileExists(context, widgetId, media, slot)) {
                    "Saved image file is missing when read back."
                } else {
                    "Saved image file exists but its bitmap cannot be decoded."
                }
        }
        val result = runWidgetImagePipeline(
            widgetId = widgetId,
            candidates = candidates,
            tileCount = layout.tileCount,
            cacheToken = cacheToken,
            loader = imageLoader,
            persistence = persistence,
            emptyCandidateFailureStage = emptyCandidateFailureStage,
            clearMediaOnEmpty = clearMediaOnEmpty
        ) { progress ->
            WidgetDiagnostics.update(
                context,
                widgetId,
                status = "Running",
                stage = progress.stage,
                catalogueCount = catalogueItemCount,
                progress = progress
            )
        }
        WidgetDiagnostics.update(
            context,
            widgetId,
            status = "Running",
            stage = result.failureStage ?: "rendering_cached_artwork",
            catalogueCount = catalogueItemCount,
            progress = WidgetImagePipelineProgress(
                stage = result.failureStage ?: "rendering_cached_artwork",
                validUrlCandidates = result.validUrlCandidates,
                successfulDownloads = result.successfulDownloads,
                savedFiles = result.savedFiles,
                metadataPersisted = result.metadataPersisted,
                decodedImages = result.decodedImages,
                failureStage = result.failureStage,
                errorMessage = result.errorMessage
            ),
            failureStage = result.failureStage,
            error = result.errorMessage
        )
        if (result.failureStage != null) {
            WidgetDiagnostics.log(context, widgetId, result.failureStage, result.errorMessage)
        }
        updateFromCache(context, widgetId)
        val persisted = WidgetDiagnostics.get(context, widgetId)
        val finalFailureStage = result.failureStage ?: persisted.failureStage
        WidgetDiagnostics.update(
            context,
            widgetId,
            status = widgetRefreshOutcomeLabel(finalFailureStage, persisted.decodedImages),
            stage = finalFailureStage ?: "complete",
            catalogueCount = catalogueItemCount,
            failureStage = finalFailureStage,
            error = result.errorMessage ?: persisted.errorMessage
        )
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
