package app.varesa

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.Executor

internal object WidgetRefreshScheduler {
    const val KEY_WIDGET_ID = "widget_id"
    const val KEY_MANUAL = "manual_refresh"

    private fun constraints(requiresNetwork: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (requiresNetwork) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
        .setRequiresBatteryNotLow(true)
        .setRequiresStorageNotLow(true)
        .build()

    fun schedulePeriodic(context: Context, widgetId: Int, intervalMinutes: Int, requiresNetwork: Boolean = true) {
        val interval = WidgetRefreshPolicy.intervalOrDefault(intervalMinutes)
        val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(interval.toLong(), TimeUnit.MINUTES)
            .setInputData(workDataOf(KEY_WIDGET_ID to widgetId, KEY_MANUAL to false))
            .setConstraints(constraints(requiresNetwork))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WidgetRefreshPolicy.periodicWorkName(widgetId),
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
        WidgetDiagnostics.update(
            context, widgetId, status = "Scheduled", stage = "periodic refresh every $interval minutes"
        )
    }

    fun cancelPeriodic(context: Context, widgetId: Int) {
        WorkManager.getInstance(context).cancelUniqueWork(WidgetRefreshPolicy.periodicWorkName(widgetId))
    }

    fun cancel(context: Context, widgetId: Int) {
        cancelPeriodic(context, widgetId)
        WorkManager.getInstance(context).cancelUniqueWork(WidgetRefreshPolicy.refreshWorkName(widgetId))
    }

    fun enqueueRefresh(context: Context, widgetId: Int, manual: Boolean = true) {
        WidgetOneTimeScheduleLocks.withWidgetLock(widgetId) {
            val manager = AppWidgetManager.getInstance(context)
            val provider = ComponentName(context, VaresaWidgetProvider::class.java)
            val activeIds = manager.getAppWidgetIds(provider)
            WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }) {
                if (!WidgetStateStore.isActiveWidget(context, widgetId, activeIds)) return@withActive
                val requiresNetwork = WidgetRefreshPolicy.requiresNetwork(WidgetStateStore.settings(context, widgetId).mode)
                val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
                    .setInputData(workDataOf(KEY_WIDGET_ID to widgetId, KEY_MANUAL to manual))
                    .setConstraints(constraints(requiresNetwork))
                    .build()
                WidgetDiagnostics.setCurrentOneTimeWorkId(context, widgetId, request.id.toString())
                val operation = WorkManager.getInstance(context).enqueueUniqueWork(
                    WidgetRefreshPolicy.refreshWorkName(widgetId),
                    ExistingWorkPolicy.REPLACE,
                    request
                )
                operation.result.addListener({
                    val failure = runCatching { operation.result.get() }.exceptionOrNull()
                    if (failure != null) {
                        WidgetDiagnostics.failOneTimeWorkEnqueue(context, widgetId, request.id.toString(), failure)
                    }
                }, Executor { command -> command.run() })
            }
        }
    }

    fun applySettings(context: Context, widgetId: Int, settings: WidgetSettings, refreshNow: Boolean) {
        val oldSignature = WidgetStateStore.scheduledSignature(context, widgetId)
        val plan = widgetSchedulePlan(oldSignature, settings, refreshNow)
        if (plan.cancelAll) {
            cancel(context, widgetId)
        } else if (plan.updatePeriodic) {
            schedulePeriodic(
                context,
                widgetId,
                settings.intervalMinutes,
                requiresNetwork = WidgetRefreshPolicy.requiresNetwork(settings.mode)
            )
        }
        if (plan.enqueueRefresh) {
            enqueueRefresh(context, widgetId, manual = false)
        }
        WidgetStateStore.saveScheduledSignature(context, widgetId, plan.signature)
    }
}

internal class WidgetRefreshWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val widgetId = inputData.getInt(WidgetRefreshScheduler.KEY_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return Result.failure()
        return WidgetRefreshLocks.withWidgetLock(widgetId) { doWorkLocked(widgetId) }
    }

    private suspend fun doWorkLocked(widgetId: Int): Result {
        val manager = AppWidgetManager.getInstance(applicationContext)
        val provider = ComponentName(applicationContext, VaresaWidgetProvider::class.java)
        if (!WidgetStateStore.isActiveWidget(applicationContext, widgetId, manager.getAppWidgetIds(provider))) {
            return Result.success()
        }
        WidgetDiagnostics.log(applicationContext, widgetId, "workmanager_started", "attempt=${runAttemptCount + 1}")
        WidgetDiagnostics.record(
            applicationContext,
            widgetId,
            WidgetRefreshDiagnostic(
                lastRefreshAtMillis = System.currentTimeMillis(),
                updatedAtMillis = System.currentTimeMillis(),
                workStatus = "Running",
                thermalMonitoringSupported = widgetThermalMonitoringSupported(Build.VERSION.SDK_INT)
            )
        )

        val settings = WidgetStateStore.settings(applicationContext, widgetId)
        val manual = inputData.getBoolean(WidgetRefreshScheduler.KEY_MANUAL, false)
        if (!WidgetRefreshPolicy.shouldRun(settings, manual)) {
            WidgetDiagnostics.update(applicationContext, widgetId, status = "Paused", stage = "automatic refresh disabled")
            return Result.success()
        }
        WidgetDevicePolicy.deferReason(applicationContext)?.let { reason ->
            WidgetDiagnostics.update(applicationContext, widgetId, status = "Deferred", stage = reason)
            return Result.success()
        }

        return try {
            var catalogueItemCount = 0
            WidgetDevicePolicy.monitor(applicationContext) {
                val store = VaresaStore(applicationContext)
                // One shared, persistent rights source for the app and the worker.
                // Decisions survive process death and WorkManager recreation, so the
                // worker sees the same persisted approvals the app recorded.
                val rightsService = MediaRightsService(
                    review = MediaRightsReview(applicationContext),
                    cache = NormalizedCache(SharedPreferencesCacheStorage(applicationContext))
                )
                val discoveryRepository = DiscoveryRepository().apply {
                    registerProvider(KitsuContentProvider())
                    registerProvider(WikimediaCommonsContentProvider())
                }
                val now = System.currentTimeMillis()
                val automatic = if (settings.mode == WidgetFeedMode.SAVED) {
                    emptyList()
                } else {
                    WidgetDiagnostics.log(applicationContext, widgetId, "discovery_request", "providers=kitsu+commons")
                    WidgetDiagnostics.update(applicationContext, widgetId, status = "Running", stage = "discovery_request")
                    val request = DiscoveryRequest(
                        operation = DiscoveryOperation.DISCOVER,
                        query = "anime",
                        cursor = null,
                        pageSizeHint = 20,
                        filters = mapOf("sort" to store.catalogSort)
                    )
                    val result = discoveryRepository.fetch(request)
                    catalogueItemCount = result.entities.size
                    WidgetDiagnostics.update(
                        applicationContext,
                        widgetId,
                        status = if (result.errors.isNotEmpty()) "Running with provider errors" else "Running",
                        stage = "discovery_loaded",
                        catalogueCount = result.entities.size,
                        failureStage = if (result.errors.isNotEmpty()) "discovery" else null,
                        error = result.errors.values.firstOrNull()?.message
                    )
                    val deferReason = WidgetDevicePolicy.deferReason(applicationContext)
                    if (deferReason != null) {
                        WidgetDiagnostics.update(applicationContext, widgetId, status = "Deferred", stage = deferReason)
                        return@monitor
                    }
                    // Review Commons assets from verifiable source metadata (licence,
                    // attribution, canonical source page). This is the real approval
                    // pathway: assets are approved only when their actual reuse rights
                    // can be verified. Kitsu and other assets remain default-denied
                    // until individually reviewed.
                    result.assets
                        .filter { it.id.providerId == ProviderId("commons") }
                        .forEach { asset ->
                            rightsService.reviewFromSourceMetadata(asset, now)
                        }
                    // Only assets explicitly permitted for both remote display and
                    // widget persistence become candidates. Unreviewed/denied assets
                    // are excluded; the pipeline reports an honest shortfall instead.
                    val permittedAutomatic = rightsService.assetsPermittedForWidget(result.assets, now)
                    widgetMediaFromAssets(permittedAutomatic)
                }
                val savedItems = savedItemsForWidget(settings, store.savedAnime, store.collections)
                val savedAssets = savedItems.flatMap { it.toNormalizedRecord().assets }
                val permittedSaved = rightsService.assetsPermittedForWidget(savedAssets, now)
                val saved = widgetMediaFromAssets(permittedSaved)
                val candidates = selectWidgetMedia(settings.mode, automatic, saved)
                // Rotate eligible images so a different window is shown on each refresh,
                // then persist the advanced offset for the next cycle.
                val rotated = rotateWidgetMedia(candidates, settings.rotationOffset)
                WidgetStateStore.saveSettings(
                    applicationContext,
                    widgetId,
                    settings.copy(rotationOffset = (settings.rotationOffset + 1).coerceAtLeast(0))
                )
                WidgetImageLoadLimiter.semaphore.withPermit {
                    WidgetRenderer.updateWithCandidates(
                        applicationContext,
                        widgetId,
                        rotated,
                        catalogueItemCount = catalogueItemCount,
                        emptyCandidateFailureStage = when {
                            settings.mode == WidgetFeedMode.SAVED -> "saved_collection"
                            catalogueItemCount == 0 -> "catalogue"
                            else -> "candidate_generation"
                        },
                        clearMediaOnEmpty = settings.mode == WidgetFeedMode.SAVED
                    )
                }
            }
            // The renderer owns the final success/partial/failure status. A normal
            // worker return must not erase its more precise result.
            Result.success()
        } catch (deferred: DeviceConditionChangedException) {
            WidgetDiagnostics.update(applicationContext, widgetId, status = "Deferred", stage = deferred.message ?: "device condition")
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val disposition = widgetFailureDisposition(error, runAttemptCount)
            val previousDiagnostic = WidgetDiagnostics.get(applicationContext, widgetId)
            val failedStage = previousDiagnostic.failureStage ?: if (
                previousDiagnostic.workStatus.contains("kitsu_catalogue_request")
            ) "kitsu_catalogue" else "refresh"
            WidgetDiagnostics.update(
                applicationContext,
                widgetId,
                status = when (disposition) {
                    WidgetFailureDisposition.RETRY -> "Retrying"
                    WidgetFailureDisposition.PERIODIC_NEXT -> "Failed; next periodic attempt"
                    WidgetFailureDisposition.STOP -> "Failed"
                },
                stage = failedStage,
                failureStage = failedStage,
                error = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            )
            when (disposition) {
                WidgetFailureDisposition.RETRY -> Result.retry()
                WidgetFailureDisposition.STOP -> Result.failure()
                WidgetFailureDisposition.PERIODIC_NEXT -> Result.success()
            }
        }
    }

}

internal object WidgetDevicePolicy {
    fun deferReason(context: Context): String? {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "power state unavailable"
        if (!power.isInteractive) return "screen off"
        if (power.isPowerSaveMode) return "Battery Saver"
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            power.currentThermalStatus
        } else {
            0
        }
        val severeStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager.THERMAL_STATUS_SEVERE
        } else {
            Int.MAX_VALUE
        }
        if (thermalStatus >= severeStatus) return "severe thermal stress"
        return null
    }

    suspend fun monitor(context: Context, block: suspend () -> Unit) = coroutineScope {
        val job = currentCoroutineContext().job
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                val reason = if (intent?.action == Intent.ACTION_BATTERY_LOW) "low battery" else deferReason(context)
                if (reason != null) {
                    job.cancel(DeviceConditionChangedException(reason))
                }
            }
        }
        val registered = try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
            true
        } catch (_: Exception) {
            false
        }
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        var removeThermalListener: (() -> Unit)? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power != null) {
            removeThermalListener = runCatching {
                val listener = PowerManager.OnThermalStatusChangedListener { status ->
                    if (status >= PowerManager.THERMAL_STATUS_SEVERE) {
                        job.cancel(DeviceConditionChangedException("severe thermal stress"))
                    }
                }
                power.addThermalStatusListener(Executor { it.run() }, listener)
                val remove: () -> Unit = { power.removeThermalStatusListener(listener) }
                remove
            }.getOrNull()
        }
        try {
            if (!registered) throw DeviceConditionChangedException("device condition monitor unavailable")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power != null && removeThermalListener == null) {
                throw DeviceConditionChangedException("thermal monitor unavailable")
            }
            deferReason(context)?.let { throw DeviceConditionChangedException(it) }
            block()
        } finally {
            runCatching { removeThermalListener?.invoke() }
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
}

internal class DeviceConditionChangedException(reason: String) : CancellationException("Widget work deferred: $reason.")

private object WidgetImageLoadLimiter {
    val semaphore = Semaphore(2)
}
