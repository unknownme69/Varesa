package app.varesa

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Settings and the last visible media are isolated by Android's widget instance ID. */
internal object WidgetStateStore {
    const val FAVOURITES_COLLECTION = "__favourites__"
    private const val PREFERENCES = "varesa_widget_state"
    private const val SLOT_COUNT = 4

    private fun deletedKey(widgetId: Int) = "widget.$widgetId.deleted"
    private fun scheduledKey(widgetId: Int) = "widget.$widgetId.schedule"

    fun markActive(context: Context, widgetId: Int) {
        WidgetMutationGate.activate(widgetId) {
            preferences(context).edit().remove(deletedKey(widgetId)).apply()
        }
    }

    fun isActiveWidget(context: Context, widgetId: Int, activeIds: IntArray): Boolean =
        WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }) {
            !preferences(context).getBoolean(deletedKey(widgetId), false)
        } == true

    fun <T> withActiveWidget(context: Context, widgetId: Int, activeIds: IntArray, block: () -> T): T? =
        WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }) {
            if (preferences(context).getBoolean(deletedKey(widgetId), false)) null else block()
        }

    fun scheduledSignature(context: Context, widgetId: Int): String? =
        preferences(context).getString(scheduledKey(widgetId), null)

    fun saveScheduledSignature(context: Context, widgetId: Int, signature: String) {
        preferences(context).edit().putString(scheduledKey(widgetId), signature).apply()
    }

    fun settings(context: Context, widgetId: Int): WidgetSettings {
        return try {
            val json = preferences(context).getString(widgetSettingsKey(widgetId), null)
                ?.let { JSONObject(it) } ?: return WidgetSettings()
            WidgetSettings(
                mode = WidgetFeedMode.from(json.optString("mode")),
                collectionName = json.optString("collection", FAVOURITES_COLLECTION),
                intervalMinutes = WidgetRefreshPolicy.intervalOrDefault(json.optInt("interval", 30)),
                paused = json.optBoolean("paused", false),
                rotationOffset = json.optInt("rotationOffset", 0)
            )
        } catch (_: Exception) {
            WidgetSettings()
        }
    }

    fun saveSettings(context: Context, widgetId: Int, settings: WidgetSettings) {
        val safeSettings = settings.copy(
            intervalMinutes = WidgetRefreshPolicy.intervalOrDefault(settings.intervalMinutes)
        )
        val old = settings(context, widgetId)
        if (old.mode != safeSettings.mode || old.collectionName != safeSettings.collectionName) {
            saveMedia(context, widgetId, emptyList())
        }
        val json = JSONObject().apply {
            put("mode", safeSettings.mode.value)
            put("collection", safeSettings.collectionName)
            put("interval", safeSettings.intervalMinutes)
            put("paused", safeSettings.paused)
            put("rotationOffset", safeSettings.rotationOffset)
        }
        preferences(context).edit().putString(widgetSettingsKey(widgetId), json.toString()).apply()
    }

    fun saveSettingsIfActive(context: Context, widgetId: Int, activeIds: IntArray, settings: WidgetSettings): Boolean =
        WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }) {
            if (preferences(context).getBoolean(deletedKey(widgetId), false)) false
            else {
                saveSettings(context, widgetId, settings)
                true
            }
        } == true

    fun media(context: Context, widgetId: Int): List<WidgetMedia> = try {
        val json = preferences(context).getString(widgetMediaKey(widgetId), "[]") ?: "[]"
        val array = JSONArray(json)
        buildList {
            for (index in 0 until minOf(array.length(), SLOT_COUNT)) {
                val item = array.optJSONObject(index) ?: continue
                val imageUrl = item.optString("imageUrl")
                val sourceUrl = item.optString("sourceUrl")
                if (imageUrl.isBlank() || sourceUrl.isBlank()) continue
                add(
                    WidgetMedia(
                        identity = item.optString("identity"),
                        animeId = item.optString("animeId"),
                        imageUrl = imageUrl,
                        sourceUrl = sourceUrl,
                        kind = runCatching { WidgetMediaKind.valueOf(item.optString("kind")) }
                            .getOrDefault(WidgetMediaKind.ARTWORK),
                        cacheToken = item.optString("cacheToken")
                    )
                )
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun saveMedia(context: Context, widgetId: Int, media: List<WidgetMedia>) = synchronized(this) {
        val limited = media.take(SLOT_COUNT)
        val json = JSONArray().apply {
            limited.forEach { item ->
                put(
                    JSONObject().apply {
                        put("identity", item.identity)
                        put("animeId", item.animeId)
                        put("imageUrl", item.imageUrl)
                        put("sourceUrl", item.sourceUrl)
                        put("kind", item.kind.name)
                        put("cacheToken", item.cacheToken)
                    }
                )
            }
        }
        val committed = preferences(context).edit().putString(widgetMediaKey(widgetId), json.toString()).commit()
        if (committed) cleanupArtworkFiles(context, widgetId, limited)
        committed
    }

    fun clear(context: Context, widgetId: Int) = synchronized(this) {
        preferences(context).edit()
            .remove(widgetSettingsKey(widgetId))
            .remove(widgetMediaKey(widgetId))
            .remove(scheduledKey(widgetId))
            .apply()
        cleanupArtworkFiles(context, widgetId, emptyList())
        WidgetDiagnostics.clear(context, widgetId)
    }

    fun retireAndClear(context: Context, widgetId: Int) = WidgetMutationGate.retire(widgetId) {
        synchronized(this) {
            preferences(context).edit()
                .putBoolean(deletedKey(widgetId), true)
                .remove(widgetSettingsKey(widgetId))
                .remove(widgetMediaKey(widgetId))
                .remove(scheduledKey(widgetId))
                .apply()
            cleanupArtworkFiles(context, widgetId, emptyList())
            WidgetDiagnostics.clear(context, widgetId)
        }
    }

    fun saveBitmapIfActive(
        context: Context,
        widgetId: Int,
        activeIds: IntArray,
        slot: Int,
        cacheToken: String,
        bitmap: Bitmap
    ): Boolean = WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }) {
        if (preferences(context).getBoolean(deletedKey(widgetId), false)) false
        else saveBitmap(context, widgetId, slot, cacheToken, bitmap)
    } == true

    fun saveMediaIfActive(context: Context, widgetId: Int, activeIds: IntArray, media: List<WidgetMedia>): Boolean =
        WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }) {
            if (preferences(context).getBoolean(deletedKey(widgetId), false)) false
            else saveMedia(context, widgetId, media)
        } == true

    fun cleanupOrphanedArtwork(context: Context, widgetId: Int, activeIds: IntArray) {
        WidgetMutationGate.withActive(widgetId, { widgetId in activeIds }) {
            if (!preferences(context).getBoolean(deletedKey(widgetId), false)) {
                synchronized(this) { cleanupArtworkFiles(context, widgetId, media(context, widgetId)) }
            }
        }
    }

    fun migrateWidget(context: Context, oldId: Int, newId: Int) =
        WidgetMutationGate.migrate(oldId, newId) {
            synchronized(this) {
                if (oldId == newId) return@synchronized
                val prefs = preferences(context)
                val oldSettings = prefs.getString(widgetSettingsKey(oldId), null)
                val oldMediaItems = media(context, oldId)
                val diagnostics = context.applicationContext
                    .getSharedPreferences("varesa_widget_diagnostics", Context.MODE_PRIVATE)
                val oldDiagnostic = diagnostics.getString("widget.$oldId.last_refresh", null)
                val artworkRestore = migrateWidgetArtworkMetadata(oldMediaItems) { oldSlot, item, newSlot ->
                    val source = imageFile(context, oldId, oldSlot, item.cacheToken)
                    val destination = imageFile(context, newId, newSlot, item.cacheToken)
                    source.isFile && writeFileAtomically(destination) { output ->
                        FileInputStream(source).use { input -> input.copyTo(output) }
                        true
                    }
                }
                val mediaSaved = saveMedia(context, newId, artworkRestore.media)
                val refetchRequired = artworkRestore.needsRefetch || !mediaSaved
                if (!mediaSaved) preferences(context).edit().remove(widgetMediaKey(newId)).commit()
                prefs.edit().apply {
                    oldSettings?.let { putString(widgetSettingsKey(newId), it) }
                    remove(deletedKey(newId))
                    apply()
                }
                val migratedDiagnostic = oldDiagnostic?.let { encoded ->
                    val restoredDiagnostic = runCatching { JSONObject(encoded) }.getOrDefault(JSONObject())
                    restoredDiagnostic.remove("currentOneTimeWorkId")
                    if (refetchRequired) {
                        restoredDiagnostic.put("workStatus", "Restored · artwork refresh required")
                        restoredDiagnostic.put("failureStage", "restore_artwork_copy")
                        restoredDiagnostic.put("errorMessage", "Some cached artwork could not be restored; it will be fetched again.")
                    }
                    restoredDiagnostic.toString()
                } ?: if (refetchRequired) {
                    JSONObject().put("workStatus", "Restored · artwork refresh required")
                        .put("failureStage", "restore_artwork_copy")
                        .put("errorMessage", "Some cached artwork could not be restored; it will be fetched again.")
                        .toString()
                } else null
                diagnostics.edit().apply {
                    migratedDiagnostic?.let { putString("widget.$newId.last_refresh", it) }
                    remove("widget.$oldId.last_refresh")
                    apply()
                }
            }
        }

    fun readBitmap(context: Context, widgetId: Int, item: WidgetMedia, slot: Int, maxPixels: Int): Bitmap? {
        val file = imageFile(context, widgetId, slot, item.cacheToken)
        if (!file.isFile || maxPixels <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPixels && bounds.outHeight / (sample * 2) >= maxPixels) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    fun bitmapFileExists(context: Context, widgetId: Int, item: WidgetMedia, slot: Int): Boolean =
        bitmapFileExists(context, widgetId, slot, item.cacheToken)

    fun bitmapFileExists(context: Context, widgetId: Int, slot: Int, cacheToken: String): Boolean =
        imageFile(context, widgetId, slot, cacheToken).isFile

    fun saveBitmap(context: Context, widgetId: Int, slot: Int, cacheToken: String, bitmap: Bitmap): Boolean =
        writeFileAtomically(imageFile(context, widgetId, slot, cacheToken)) { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, output)
        }

    fun newCacheToken(): String = UUID.randomUUID().toString()

    private fun cleanupArtworkFiles(context: Context, widgetId: Int, keep: List<WidgetMedia>) {
        val keepNames = keep.mapIndexed { slot, item -> imageFile(context, widgetId, slot, item.cacheToken).name }.toSet()
        imageDirectory(context).listFiles()
            ?.filter { it.name.startsWith("widget-$widgetId-") && it.name !in keepNames }
            ?.forEach { it.delete() }
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun imageDirectory(context: Context) = File(context.filesDir, "varesa_widget_artwork")

    private fun imageFile(context: Context, widgetId: Int, slot: Int, token: String = "") =
        File(
            imageDirectory(context),
            if (token.isBlank()) "widget-${widgetId}-slot-$slot.jpg" else "widget-${widgetId}-$token-slot-$slot.jpg"
        )
}

internal fun writeFileAtomically(target: File, write: (FileOutputStream) -> Boolean): Boolean {
    val parent = target.parentFile ?: return false
    val temporary = File(parent, "${target.name}.tmp")
    return try {
        if (!parent.exists() && !parent.mkdirs()) return false
        FileOutputStream(temporary).use { output ->
            if (!write(output)) {
                temporary.delete()
                return false
            }
            output.fd.sync()
        }
        try {
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (_: Exception) {
        temporary.delete()
        false
    }
}
