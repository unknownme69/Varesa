package app.varesa

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.work.WorkInfo
import androidx.work.WorkManager

open class WidgetConfigureActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    protected open val internalSettingsEntry: Boolean = false
    private val diagnosticHandler = Handler(Looper.getMainLooper())
    private var diagnosticText: TextView? = null
    private var diagnosticQueryGeneration = 0
    private val diagnosticRefresh = object : Runnable {
        override fun run() {
            refreshDiagnosticText()
            diagnosticHandler.postDelayed(this, 2_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED, resultIntent())
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val manager = AppWidgetManager.getInstance(this)
        val expectedProvider = ComponentName(this, VaresaWidgetProvider::class.java)
        val widgetInfo = manager.getAppWidgetInfo(widgetId)
        val caller = callingPackage ?: callingActivity?.packageName
        if (widgetInfo?.provider != expectedProvider ||
            !trustedWidgetConfigureCaller(caller, defaultHomePackage(), internalSettingsEntry)
        ) {
            finish()
            return
        }

        val current = WidgetStateStore.settings(this, widgetId)
        val modes = listOf(WidgetFeedMode.AUTOMATIC, WidgetFeedMode.SAVED, WidgetFeedMode.MIXED)
        val names = collectionNames()
        val intervals = WidgetRefreshPolicy.supportedIntervalsMinutes
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(20))
            setBackgroundColor(0xFFF8F6FC.toInt())
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val modeSpinner = spinner(modes.map(::modeLabel)).apply { setSelection(modes.indexOf(current.mode).coerceAtLeast(0)) }
        val collectionSpinner = spinner(names.map(::collectionLabel)).apply {
            setSelection(names.indexOf(current.collectionName).coerceAtLeast(0))
        }
        val intervalSpinner = spinner(intervals.map(::intervalLabel)).apply {
            setSelection(intervals.indexOf(WidgetRefreshPolicy.intervalOrDefault(current.intervalMinutes)).coerceAtLeast(0))
        }
        val pausedSwitch = Switch(this).apply {
            text = getString(R.string.widget_config_paused)
            isChecked = current.paused
            setPadding(0, dp(12), 0, dp(12))
        }

        content.addView(label(getString(R.string.widget_config_mode)))
        content.addView(modeSpinner, matchWidth())
        content.addView(label(getString(R.string.widget_config_collection)))
        content.addView(collectionSpinner, matchWidth())
        content.addView(label(getString(R.string.widget_config_interval)))
        content.addView(intervalSpinner, matchWidth())
        content.addView(pausedSwitch, matchWidth())

        content.addView(label(getString(R.string.widget_diagnostic_title)))
        diagnosticText = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF5F576A.toInt())
            setPadding(0, dp(4), 0, dp(8))
            text = renderWidgetDiagnostic(WidgetDiagnostics.get(this@WidgetConfigureActivity, widgetId), System.currentTimeMillis())
        }
        content.addView(diagnosticText, matchWidth())
        val diagnosticButton = Button(this).apply {
            text = getString(R.string.widget_diagnostic_refresh)
            setOnClickListener {
                val ids = AppWidgetManager.getInstance(this@WidgetConfigureActivity).getAppWidgetIds(expectedProvider)
                if (WidgetStateStore.isActiveWidget(this@WidgetConfigureActivity, widgetId, ids)) {
                    WidgetRefreshScheduler.enqueueRefresh(
                        this@WidgetConfigureActivity,
                        widgetId,
                        manual = true
                    )
                    refreshDiagnosticText()
                }
            }
        }
        content.addView(diagnosticButton, matchWidth())

        fun updateCollectionEnabled() {
            collectionSpinner.isEnabled = modes.getOrNull(modeSpinner.selectedItemPosition) != WidgetFeedMode.AUTOMATIC
        }
        modeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = updateCollectionEnabled()
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        updateCollectionEnabled()

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(18), 0, 0)
        }
        val cancel = Button(this).apply {
            text = getString(R.string.widget_config_cancel)
            setOnClickListener { finish() }
        }
        val save = Button(this).apply {
            text = getString(R.string.widget_config_save)
            setOnClickListener {
                val selectedMode = modes.getOrElse(modeSpinner.selectedItemPosition) { WidgetFeedMode.AUTOMATIC }
                val selectedCollection = names.getOrElse(collectionSpinner.selectedItemPosition) { WidgetStateStore.FAVOURITES_COLLECTION }
                val selectedInterval = intervals.getOrElse(intervalSpinner.selectedItemPosition) { WidgetRefreshPolicy.DEFAULT_INTERVAL_MINUTES }
                val settings = WidgetSettings(selectedMode, selectedCollection, selectedInterval, pausedSwitch.isChecked)
                val activeIds = AppWidgetManager.getInstance(this@WidgetConfigureActivity)
                    .getAppWidgetIds(expectedProvider)
                if (!WidgetStateStore.saveSettingsIfActive(this@WidgetConfigureActivity, widgetId, activeIds, settings)) {
                    finish()
                    return@setOnClickListener
                }
                WidgetRefreshScheduler.applySettings(this@WidgetConfigureActivity, widgetId, settings, refreshNow = true)
                WidgetRenderer.updateFromCache(this@WidgetConfigureActivity, widgetId)
                setResult(RESULT_OK, resultIntent())
                finish()
            }
        }
        buttons.addView(cancel)
        buttons.addView(save)
        content.addView(buttons, matchWidth())

        val scroll = ScrollView(this).apply { addView(content) }
        root.addView(label(getString(R.string.widget_config_title), title = true))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun resultIntent() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)

    override fun onResume() {
        super.onResume()
        diagnosticHandler.removeCallbacks(diagnosticRefresh)
        diagnosticHandler.post(diagnosticRefresh)
    }

    override fun onPause() {
        diagnosticHandler.removeCallbacks(diagnosticRefresh)
        super.onPause()
    }

    private fun refreshDiagnosticText() {
        val view = diagnosticText ?: return
        val queryGeneration = ++diagnosticQueryGeneration
        val diagnostic = WidgetDiagnostics.get(this, widgetId)
        view.text = renderWidgetDiagnostic(diagnostic, System.currentTimeMillis())
        val manager = WorkManager.getInstance(this)
        val periodicFuture = manager.getWorkInfosForUniqueWork(WidgetRefreshPolicy.periodicWorkName(widgetId))
        val oneTimeFuture = manager.getWorkInfosForUniqueWork(WidgetRefreshPolicy.refreshWorkName(widgetId))
        val executor = java.util.concurrent.Executor { command -> runOnUiThread(command) }
        var periodicStates: List<WidgetWorkState>? = null
        var oneTimeStates: List<WidgetWorkRequestState>? = null

        fun renderWhenReady() {
            val periodic = periodicStates ?: return
            val oneTime = oneTimeStates ?: return
            if (isFinishing || isDestroyed || diagnosticText !== view || queryGeneration != diagnosticQueryGeneration) return
            val latestDiagnostic = WidgetDiagnostics.get(this, widgetId)
            val workStatus = combinedWidgetWorkStatus(
                latestRelevantWidgetWorkState(periodic),
                exactWidgetWorkState(oneTime, latestDiagnostic.currentOneTimeWorkId)
            )
            view.text = renderWidgetDiagnostic(
                diagnostic = latestDiagnostic,
                now = System.currentTimeMillis(),
                workManagerStatus = workStatus ?: latestDiagnostic.workStatus
            )
        }

        periodicFuture.addListener({
            periodicStates = runCatching { periodicFuture.get().map { it.state.toWidgetWorkState() } }.getOrDefault(emptyList())
            renderWhenReady()
        }, executor)
        oneTimeFuture.addListener({
            oneTimeStates = runCatching {
                oneTimeFuture.get().map { WidgetWorkRequestState(it.id.toString(), it.state.toWidgetWorkState()) }
            }.getOrDefault(emptyList())
            renderWhenReady()
        }, executor)
    }

    private fun WorkInfo.State.toWidgetWorkState(): WidgetWorkState = when (this) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> WidgetWorkState.PENDING
        WorkInfo.State.RUNNING -> WidgetWorkState.RUNNING
        WorkInfo.State.SUCCEEDED -> WidgetWorkState.SUCCEEDED
        WorkInfo.State.FAILED -> WidgetWorkState.FAILED
        WorkInfo.State.CANCELLED -> WidgetWorkState.CANCELLED
    }

    private fun collectionNames(): List<String> {
        val collections = VaresaStore(this).collections.keys.sortedBy { it.lowercase() }
        return listOf(WidgetStateStore.FAVOURITES_COLLECTION) + collections
    }

    @Suppress("DEPRECATION")
    private fun defaultHomePackage(): String? = try {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    } catch (_: Exception) {
        null
    }

    private fun collectionLabel(name: String) =
        if (name == WidgetStateStore.FAVOURITES_COLLECTION) "Favourites" else name

    private fun modeLabel(mode: WidgetFeedMode) = when (mode) {
        WidgetFeedMode.AUTOMATIC -> "Automatic discovery"
        WidgetFeedMode.SAVED -> "Saved collection"
        WidgetFeedMode.MIXED -> "Mixed automatic and saved"
    }

    private fun intervalLabel(minutes: Int) = when (minutes) {
        60 -> "Every hour"
        120 -> "Every 2 hours"
        360 -> "Every 6 hours"
        else -> "Every 30 minutes"
    }

    private fun spinner(items: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(this@WidgetConfigureActivity, android.R.layout.simple_spinner_item, items).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun label(value: String, title: Boolean = false) = TextView(this).apply {
        text = value
        textSize = if (title) 22f else 14f
        setTextColor(if (title) 0xFF30283A.toInt() else 0xFF5F576A.toInt())
        setPadding(0, if (title) dp(8) else dp(16), 0, dp(4))
    }

    private fun matchWidth() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_RECONFIGURE = "app.varesa.widget.CONFIGURE"
    }
}

class WidgetSettingsActivity : WidgetConfigureActivity() {
    override val internalSettingsEntry: Boolean = true
}
