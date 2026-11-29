package app.varesa

import android.content.Context
import android.content.ComponentName
import android.appwidget.AppWidgetManager
import android.util.Log
import android.os.Build
import org.json.JSONObject

internal data class WidgetRefreshDiagnostic(
    val lastRefreshAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
    val workStatus: String = "Not run",
    val catalogueItemCount: Int = 0,
    val validImageUrlCandidates: Int = 0,
    val successfulImageDownloads: Int = 0,
    val savedImageFiles: Int = 0,
    val mediaMetadataPersisted: Boolean = false,
    val decodedImages: Int = 0,
    val failureStage: String? = null,
    val errorMessage: String? = null,
    val thermalMonitoringSupported: Boolean = true,
    val currentOneTimeWorkId: String? = null
)

internal fun widgetThermalMonitoringSupported(sdkInt: Int): Boolean = sdkInt >= 29

internal enum class WidgetWorkState { PENDING, RUNNING, SUCCEEDED, FAILED, CANCELLED }

internal data class WidgetWorkRequestState(val id: String, val state: WidgetWorkState)

internal fun workRequestIdForDiagnosticRecord(
    latestRequestId: String?,
    requestedRequestId: String?,
    replace: Boolean
): String? = if (replace) requestedRequestId else latestRequestId

/** Prefer an active request over terminal history returned for the same unique work name. */
internal fun latestRelevantWidgetWorkState(states: List<WidgetWorkState>): WidgetWorkState? =
    states.firstOrNull { it == WidgetWorkState.RUNNING }
        ?: states.firstOrNull { it == WidgetWorkState.PENDING }
        ?: states.lastOrNull()

internal fun exactWidgetWorkState(
    requests: List<WidgetWorkRequestState>,
    currentRequestId: String?
): WidgetWorkState? = currentRequestId?.let { id -> requests.firstOrNull { it.id == id }?.state }

internal fun combinedWidgetWorkStatus(
    periodic: WidgetWorkState?,
    oneTime: WidgetWorkState?
): String? {
    val parts = buildList {
        periodic?.let { add("Periodic: ${it.displayName()}") }
        oneTime?.let { add("One-time: ${it.displayName()}") }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal fun widgetRefreshOutcomeLabel(failureStage: String?, decodedImages: Int): String = when {
    failureStage == null -> "Succeeded"
    decodedImages > 0 -> "Partial"
    else -> "Failed"
}

private fun WidgetWorkState.displayName(): String = when (this) {
    WidgetWorkState.PENDING -> "Pending"
    WidgetWorkState.RUNNING -> "Running"
    WidgetWorkState.SUCCEEDED -> "Succeeded"
    WidgetWorkState.FAILED -> "Failed"
    WidgetWorkState.CANCELLED -> "Cancelled"
}

internal fun <T> withActiveWidgetDiagnosticWrite(
    widgetId: Int,
    activeIds: IntArray,
    action: () -> T
): T? = WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }, action)

internal fun updateWidgetDiagnostic(
    current: WidgetRefreshDiagnostic,
    now: Long,
    lastRefreshAt: Long = current.lastRefreshAtMillis,
    status: String = current.workStatus,
    stage: String? = null,
    catalogueCount: Int = current.catalogueItemCount,
    validCandidates: Int = current.validImageUrlCandidates,
    successfulDownloads: Int = current.successfulImageDownloads,
    savedFiles: Int = current.savedImageFiles,
    metadataPersisted: Boolean = current.mediaMetadataPersisted,
    decodedImages: Int = current.decodedImages,
    failureStage: String? = current.failureStage,
    errorMessage: String? = current.errorMessage
) = current.copy(
    lastRefreshAtMillis = lastRefreshAt,
    updatedAtMillis = now,
    workStatus = stage?.let { "$status · $it" } ?: status,
    catalogueItemCount = catalogueCount,
    validImageUrlCandidates = validCandidates,
    successfulImageDownloads = successfulDownloads,
    savedImageFiles = savedFiles,
    mediaMetadataPersisted = metadataPersisted,
    decodedImages = decodedImages,
    failureStage = failureStage,
    errorMessage = errorMessage?.let(::redactWidgetDiagnostic)
)

internal object WidgetDiagnostics {
    const val TAG = "VaresaWidget"
    private const val PREFERENCES = "varesa_widget_diagnostics"

    fun get(context: Context, widgetId: Int): WidgetRefreshDiagnostic {
        val json = runCatching {
            context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getString(key(widgetId), null)?.let(::JSONObject)
        }.getOrNull() ?: return WidgetRefreshDiagnostic(
            thermalMonitoringSupported = widgetThermalMonitoringSupported(Build.VERSION.SDK_INT)
        )
        return WidgetRefreshDiagnostic(
            lastRefreshAtMillis = json.optLong("lastRefreshAtMillis"),
            updatedAtMillis = json.optLong("updatedAtMillis"),
            workStatus = json.optString("workStatus", "Not run"),
            catalogueItemCount = json.optInt("catalogueItemCount"),
            validImageUrlCandidates = json.optInt("validImageUrlCandidates"),
            successfulImageDownloads = json.optInt("successfulImageDownloads"),
            savedImageFiles = json.optInt("savedImageFiles"),
            mediaMetadataPersisted = json.optBoolean("mediaMetadataPersisted"),
            decodedImages = json.optInt("decodedImages"),
            failureStage = json.optString("failureStage").takeUnless { it.isBlank() || it == "null" },
            errorMessage = json.optString("errorMessage").takeUnless { it.isBlank() || it == "null" },
            thermalMonitoringSupported = json.optBoolean(
                "thermalMonitoringSupported",
                widgetThermalMonitoringSupported(Build.VERSION.SDK_INT)
            ),
            currentOneTimeWorkId = json.optString("currentOneTimeWorkId")
                .takeUnless { it.isBlank() || it == "null" }
        )
    }

    fun record(
        context: Context,
        widgetId: Int,
        diagnostic: WidgetRefreshDiagnostic,
        replaceCurrentOneTimeWorkId: Boolean = false
    ) {
        val appContext = context.applicationContext
        val manager = AppWidgetManager.getInstance(appContext)
        val provider = ComponentName(appContext, VaresaWidgetProvider::class.java)
        val activeIds = manager.getAppWidgetIds(provider)
        withActiveWidgetDiagnosticWrite(widgetId, activeIds) {
            val currentRequestId = workRequestIdForDiagnosticRecord(
                latestRequestId = get(appContext, widgetId).currentOneTimeWorkId,
                requestedRequestId = diagnostic.currentOneTimeWorkId,
                replace = replaceCurrentOneTimeWorkId
            )
            val safe = diagnostic.copy(
                errorMessage = diagnostic.errorMessage?.let(::redactWidgetDiagnostic),
                currentOneTimeWorkId = currentRequestId
            )
            val json = JSONObject().apply {
                put("lastRefreshAtMillis", safe.lastRefreshAtMillis)
                put("updatedAtMillis", safe.updatedAtMillis)
                put("workStatus", safe.workStatus)
                put("catalogueItemCount", safe.catalogueItemCount)
                put("validImageUrlCandidates", safe.validImageUrlCandidates)
                put("successfulImageDownloads", safe.successfulImageDownloads)
                put("savedImageFiles", safe.savedImageFiles)
                put("mediaMetadataPersisted", safe.mediaMetadataPersisted)
                put("decodedImages", safe.decodedImages)
                put("failureStage", safe.failureStage)
                put("errorMessage", safe.errorMessage)
                put("thermalMonitoringSupported", safe.thermalMonitoringSupported)
                put("currentOneTimeWorkId", safe.currentOneTimeWorkId)
            }
            appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(key(widgetId), json.toString()).apply()
        }
    }

    fun setCurrentOneTimeWorkId(context: Context, widgetId: Int, requestId: String) {
        WidgetOneTimeScheduleLocks.withWidgetLock(widgetId) {
            val current = get(context, widgetId)
            record(
                context,
                widgetId,
                current.copy(
                    currentOneTimeWorkId = requestId,
                    updatedAtMillis = System.currentTimeMillis(),
                    workStatus = "Scheduled · one-time refresh queued"
                ),
                replaceCurrentOneTimeWorkId = true
            )
        }
    }

    fun failOneTimeWorkEnqueue(context: Context, widgetId: Int, requestId: String, error: Throwable) {
        WidgetOneTimeScheduleLocks.withWidgetLock(widgetId) {
            val current = get(context, widgetId)
            if (current.currentOneTimeWorkId != requestId) return@withWidgetLock
            record(
                context,
                widgetId,
                current.copy(
                    currentOneTimeWorkId = null,
                    updatedAtMillis = System.currentTimeMillis(),
                    workStatus = "Failed · one-time refresh scheduling",
                    failureStage = "work_scheduling",
                    errorMessage = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
                ),
                replaceCurrentOneTimeWorkId = true
            )
            log(context, widgetId, "one_time_work_enqueue_failed", error.message)
        }
    }

    fun update(
        context: Context,
        widgetId: Int,
        status: String,
        stage: String? = null,
        catalogueCount: Int? = null,
        progress: WidgetImagePipelineProgress? = null,
        failureStage: String? = null,
        error: String? = null
    ) {
        val current = get(context, widgetId)
        val diagnostic = updateWidgetDiagnostic(
            current = current,
            now = System.currentTimeMillis(),
            status = status,
            stage = stage,
            catalogueCount = catalogueCount ?: current.catalogueItemCount,
            validCandidates = progress?.validUrlCandidates ?: current.validImageUrlCandidates,
            successfulDownloads = progress?.successfulDownloads ?: current.successfulImageDownloads,
            savedFiles = progress?.savedFiles ?: current.savedImageFiles,
            metadataPersisted = progress?.metadataPersisted ?: current.mediaMetadataPersisted,
            decodedImages = progress?.decodedImages ?: current.decodedImages,
            failureStage = failureStage ?: progress?.failureStage ?: current.failureStage,
            errorMessage = error ?: progress?.errorMessage ?: current.errorMessage
        )
        record(context, widgetId, diagnostic)
        log(context, widgetId, stage ?: status, error ?: progress?.errorMessage)
    }

    fun clear(context: Context, widgetId: Int) {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().remove(key(widgetId)).apply()
    }

    fun log(context: Context, widgetId: Int, stage: String, message: String? = null): Boolean {
        val safeMessage = message?.let(::redactWidgetDiagnostic)
        val appContext = context.applicationContext
        val activeIds = runCatching {
            AppWidgetManager.getInstance(appContext).getAppWidgetIds(
                ComponentName(appContext, VaresaWidgetProvider::class.java)
            )
        }.getOrNull() ?: return false
        return withActiveWidgetDiagnosticWrite(widgetId, activeIds) {
            if (safeMessage == null) Log.i(TAG, "widget=$widgetId stage=${redactWidgetDiagnostic(stage)}")
            else Log.w(TAG, "widget=$widgetId stage=${redactWidgetDiagnostic(stage)} error=$safeMessage")
            true
        } == true
    }

    private fun key(widgetId: Int) = "widget.$widgetId.last_refresh"
}

internal fun renderWidgetDiagnostic(
    diagnostic: WidgetRefreshDiagnostic,
    now: Long,
    workManagerStatus: String = diagnostic.workStatus
): String {
    val time = diagnostic.lastRefreshAtMillis.takeIf { it > 0L }?.let {
        java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))
    } ?: "Never"
    val waitingNote = if (diagnostic.workStatus.startsWith("Scheduled", ignoreCase = true)) {
        "WorkManager has not reported a run yet; network, battery and storage constraints may be delaying it."
    } else null
    val age = if (diagnostic.updatedAtMillis > 0L) now - diagnostic.updatedAtMillis else 0L
    val status = if (age > 60_000L && workManagerStatus.contains("Running", true)) {
        "Last recorded status: $workManagerStatus"
    } else workManagerStatus
    return buildList {
        add("Last refresh: $time")
        add("WorkManager: $status")
        add("Last refresh result: ${diagnostic.workStatus}")
        waitingNote?.let(::add)
        add("Catalogue items: ${diagnostic.catalogueItemCount}")
        add("Valid image URLs: ${diagnostic.validImageUrlCandidates}")
        add("Image downloads: ${diagnostic.successfulImageDownloads}")
        add("Image files saved: ${diagnostic.savedImageFiles}")
        add("Media metadata saved: ${diagnostic.mediaMetadataPersisted}")
        add("Images decoded for display: ${diagnostic.decodedImages}")
        add(
            "Thermal monitoring: " + if (diagnostic.thermalMonitoringSupported) {
                "Available (Android 10/API 29 and newer)"
            } else {
                "Unavailable (Android 8–9/API 26–28); screen, battery and Battery Saver safeguards remain active"
            }
        )
        diagnostic.failureStage?.let { add("Failure stage: $it") }
        diagnostic.errorMessage?.let { add("Details: $it") }
    }.joinToString("\n")
}
