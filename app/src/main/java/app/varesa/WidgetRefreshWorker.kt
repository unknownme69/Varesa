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
    }

    fun cancelPeriodic(context: Context, widgetId: Int) {
        WorkManager.getInstance(context).cancelUniqueWork(WidgetRefreshPolicy.periodicWorkName(widgetId))
    }

    fun cancel(context: Context, widgetId: Int) {
        cancelPeriodic(context, widgetId)
        WorkManager.getInstance(context).cancelUniqueWork(WidgetRefreshPolicy.refreshWorkName(widgetId))
    }

    fun enqueueRefresh(
        context: Context,
        widgetId: Int,
        manual: Boolean = true,
        replaceExisting: Boolean = false
    ) {
        val requiresNetwork = WidgetRefreshPolicy.requiresNetwork(WidgetStateStore.settings(context, widgetId).mode)
        val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setInputData(workDataOf(KEY_WIDGET_ID to widgetId, KEY_MANUAL to manual))
            .setConstraints(constraints(requiresNetwork))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WidgetRefreshPolicy.refreshWorkName(widgetId),
            if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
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
            enqueueRefresh(context, widgetId, manual = false, replaceExisting = plan.replaceRefresh)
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
        if (!WidgetStateStore.isActiveWidget(applicationContext, widgetId, manager.getAppWidgetIds(provider))) return Result.success()

        val settings = WidgetStateStore.settings(applicationContext, widgetId)
        val manual = inputData.getBoolean(WidgetRefreshScheduler.KEY_MANUAL, false)
        if (!WidgetRefreshPolicy.shouldRun(settings, manual)) return Result.success()
        if (WidgetDevicePolicy.shouldDefer(applicationContext)) return Result.success()

        return try {
            WidgetDevicePolicy.monitor(applicationContext) {
                val store = VaresaStore(applicationContext)
                val automatic = if (settings.mode == WidgetFeedMode.SAVED) {
                    emptyList()
                } else {
                    val catalogue = KitsuRepository.fetchAnime("", store.catalogSort, store)
                    if (WidgetDevicePolicy.shouldDefer(applicationContext)) return@monitor
                    widgetMediaForAnime(catalogue.items)
                }
                val savedItems = savedItemsForWidget(settings, store.savedAnime, store.collections)
                val saved = widgetMediaForAnime(savedItems)
                val candidates = selectWidgetMedia(settings.mode, automatic, saved)
                WidgetImageLoadLimiter.semaphore.withPermit {
                    WidgetRenderer.updateWithCandidates(applicationContext, widgetId, candidates)
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            when (widgetFailureDisposition(error, runAttemptCount)) {
                WidgetFailureDisposition.RETRY -> Result.retry()
                WidgetFailureDisposition.STOP -> Result.failure()
                WidgetFailureDisposition.PERIODIC_NEXT -> Result.success()
            }
        }
    }

}

internal object WidgetDevicePolicy {
    fun shouldDefer(context: Context): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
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
        return shouldDeferWidgetDiscovery(power.isInteractive, power.isPowerSaveMode, thermalStatus, severeStatus)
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
                if (intent?.action == Intent.ACTION_BATTERY_LOW || shouldDefer(context)) {
                    job.cancel(DeviceConditionChangedException())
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
                        job.cancel(DeviceConditionChangedException())
                    }
                }
                power.addThermalStatusListener(Executor { it.run() }, listener)
                val remove: () -> Unit = { power.removeThermalStatusListener(listener) }
                remove
            }.getOrNull()
        }
        try {
            if (!registered) throw DeviceConditionChangedException()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power != null && removeThermalListener == null) {
                throw DeviceConditionChangedException()
            }
            if (shouldDefer(context)) throw DeviceConditionChangedException()
            block()
        } finally {
            runCatching { removeThermalListener?.invoke() }
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
}

private class DeviceConditionChangedException : CancellationException("Widget work paused due to device conditions.")

private object WidgetImageLoadLimiter {
    val semaphore = Semaphore(2)
}
