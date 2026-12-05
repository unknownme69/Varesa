package app.varesa

import kotlin.random.Random
import java.io.IOException
import java.util.HashSet
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class WidgetFeedMode(val value: String) {
    AUTOMATIC("automatic"),
    SAVED("saved"),
    MIXED("mixed");

    companion object {
        fun from(value: String?): WidgetFeedMode = entries.firstOrNull { it.value == value } ?: AUTOMATIC
    }
}

internal enum class WidgetMediaKind { ARTWORK, VIDEO }

internal data class WidgetMedia(
    val identity: String,
    val animeId: String,
    val imageUrl: String,
    val sourceUrl: String,
    val kind: WidgetMediaKind,
    val cacheToken: String = ""
)

internal data class WidgetSettings(
    val mode: WidgetFeedMode = WidgetFeedMode.AUTOMATIC,
    val collectionName: String = WidgetStateStore.FAVOURITES_COLLECTION,
    val intervalMinutes: Int = WidgetRefreshPolicy.DEFAULT_INTERVAL_MINUTES,
    val paused: Boolean = false,
    val rotationOffset: Int = 0
)

internal enum class WidgetLayoutKind(val tileCount: Int) {
    SINGLE(1),
    TWO_HORIZONTAL(2),
    TWO_VERTICAL(2),
    GRID(4)
}

internal object WidgetSizePolicy {
    const val MIN_WIDTH_DP = 110
    const val MIN_HEIGHT_DP = 110
    const val ADAPTIVE_THRESHOLD_DP = 160
}

/** Still-image media asset kinds that qualify as widget artwork. Video is never artwork. */
internal val WidgetArtworkKinds = setOf(MediaKind.POSTER, MediaKind.COVER, MediaKind.ILLUSTRATION)

/**
 * Builds widget artwork candidates from media assets that have already been
 * rights-permitted for the widget (see [MediaRightsService.assetsPermittedForWidget]).
 *
 * Only still-artwork assets are included; video thumbnails and video links are never
 * treated as artwork images. Duplicate media URLs are collapsed so one image is never
 * presented as a collection, and every candidate keeps a stable, provider-qualified
 * identity tied to its source asset.
 *
 * Returns an empty list (an honest shortfall) when no artwork asset is available.
 */
internal fun widgetMediaFromAssets(
    assets: List<MediaAsset>,
): List<WidgetMedia> {
    val seenUrls = HashSet<String>()
    return assets
        .filter { it.kind in WidgetArtworkKinds }
        .filter { seenUrls.add(it.mediaUrl.value) }
        .map { asset ->
            val entityId = asset.entityIds.firstOrNull()?.value ?: asset.id.remoteId
            WidgetMedia(
                identity = "${asset.id.providerId.value}:${asset.id.remoteId}",
                animeId = entityId,
                imageUrl = asset.mediaUrl.value,
                sourceUrl = asset.canonicalSourceUrl.value,
                kind = WidgetMediaKind.ARTWORK,
                cacheToken = ""
            )
        }
}

internal object WidgetRefreshPolicy {
    const val DEFAULT_INTERVAL_MINUTES = 30
    const val MIN_INTERVAL_MINUTES = 15
    val supportedIntervalsMinutes = listOf(30, 60, 120, 360)

    fun intervalOrDefault(minutes: Int): Int =
        minutes.takeIf { it >= MIN_INTERVAL_MINUTES && it in supportedIntervalsMinutes }
            ?: DEFAULT_INTERVAL_MINUTES

    fun requiresNetwork(mode: WidgetFeedMode): Boolean = mode != WidgetFeedMode.SAVED
    fun shouldRun(settings: WidgetSettings, manualRefresh: Boolean): Boolean = !settings.paused || manualRefresh

    fun periodicWorkName(widgetId: Int): String = "varesa-widget-periodic-$widgetId"
    fun refreshWorkName(widgetId: Int): String = "varesa-widget-refresh-$widgetId"
}

internal data class WidgetSchedulePlan(
    val updatePeriodic: Boolean,
    val cancelAll: Boolean,
    val enqueueRefresh: Boolean,
    val replaceRefresh: Boolean,
    val signature: String
)

internal fun widgetSchedulePlan(
    oldSignature: String?,
    settings: WidgetSettings,
    refreshNow: Boolean
): WidgetSchedulePlan {
    val signature = listOf(
        settings.mode.value,
        settings.collectionName,
        settings.intervalMinutes,
        settings.paused
    ).joinToString("|")
    val changed = oldSignature != signature
    return WidgetSchedulePlan(
        updatePeriodic = changed && !settings.paused,
        cancelAll = changed && settings.paused,
        enqueueRefresh = refreshNow && changed && !settings.paused,
        replaceRefresh = changed && refreshNow && !settings.paused,
        signature = signature
    )
}

internal enum class WidgetFailureDisposition { RETRY, STOP, PERIODIC_NEXT }

internal const val WIDGET_WORKER_MAX_RETRIES = 2

internal fun widgetFailureDisposition(
    error: Throwable,
    runAttemptCount: Int,
    maxRetries: Int = WIDGET_WORKER_MAX_RETRIES
): WidgetFailureDisposition {
    val chain = generateSequence(error) { it.cause }.toList()
    if (chain.any { it is KitsuRetryExhaustedException }) return WidgetFailureDisposition.PERIODIC_NEXT
    val httpFailure = chain.filterIsInstance<KitsuHttpException>().firstOrNull()
    if (httpFailure != null) {
        return if (httpFailure.statusCode == 429 || httpFailure.statusCode in 500..599) {
            WidgetFailureDisposition.PERIODIC_NEXT
        } else {
            WidgetFailureDisposition.STOP
        }
    }
    val rootCause = chain.lastOrNull() ?: error
    val transient = rootCause is IOException && rootCause !is KitsuHttpException
    if (!transient) return WidgetFailureDisposition.STOP
    return if (runAttemptCount < maxRetries) WidgetFailureDisposition.RETRY
    else WidgetFailureDisposition.PERIODIC_NEXT
}

internal fun restoredWidgetPairs(oldIds: IntArray, newIds: IntArray): List<Pair<Int, Int>> =
    (0 until minOf(oldIds.size, newIds.size)).map { oldIds[it] to newIds[it] }

internal fun restoredWidgetFileName(fileName: String, oldId: Int, newId: Int): String? {
    val oldPrefix = "widget-$oldId-"
    return fileName.takeIf { it.startsWith(oldPrefix) }
        ?.replaceFirst(oldPrefix, "widget-$newId-")
}

internal data class WidgetArtworkRestoreResult(
    val media: List<WidgetMedia>,
    val failedCopies: Int
) {
    val needsRefetch: Boolean get() = failedCopies > 0
}

/** Retains only media whose artwork copy succeeded and compacts the resulting slots. */
internal fun migrateWidgetArtworkMetadata(
    media: List<WidgetMedia>,
    copyArtwork: (oldSlot: Int, item: WidgetMedia, newSlot: Int) -> Boolean
): WidgetArtworkRestoreResult {
    val restored = mutableListOf<WidgetMedia>()
    var failedCopies = 0
    media.forEachIndexed { oldSlot, item ->
        val newSlot = restored.size
        if (copyArtwork(oldSlot, item, newSlot)) restored += item else failedCopies++
    }
    return WidgetArtworkRestoreResult(restored, failedCopies)
}

internal fun shouldMigrateRestoredWidget(oldWidgetId: Int, newWidgetId: Int): Boolean =
    oldWidgetId != newWidgetId

internal fun widgetWriteAllowed(isBound: Boolean, isRetired: Boolean): Boolean = isBound && !isRetired

internal fun trustedWidgetConfigureCaller(
    callerPackage: String?,
    defaultHomePackage: String?,
    internalLaunch: Boolean
): Boolean = internalLaunch || (!callerPackage.isNullOrBlank() && callerPackage == defaultHomePackage)

internal object WidgetRefreshLocks {
    private val locks = ConcurrentHashMap<Int, Mutex>()

    suspend fun <T> withWidgetLock(widgetId: Int, block: suspend () -> T): T =
        locks.computeIfAbsent(widgetId) { Mutex() }.withLock { block() }
}

internal object WidgetOneTimeScheduleLocks {
    private val locks = ConcurrentHashMap<Int, Any>()

    fun <T> withWidgetLock(widgetId: Int, action: () -> T): T =
        synchronized(locks.computeIfAbsent(widgetId) { Any() }) { action() }
}

internal object WidgetMutationGate {
    private val locks = ConcurrentHashMap<Int, Any>()
    private val retiredIds = ConcurrentHashMap.newKeySet<Int>()

    fun activate(widgetId: Int, action: () -> Unit = {}) = synchronized(locks.computeIfAbsent(widgetId) { Any() }) {
        retiredIds.remove(widgetId)
        action()
    }

    fun retire(widgetId: Int, action: () -> Unit) = synchronized(locks.computeIfAbsent(widgetId) { Any() }) {
        retiredIds.add(widgetId)
        action()
    }

    fun migrate(oldId: Int, newId: Int, action: () -> Unit) {
        // An identical restored ID already owns the active configuration. Treat
        // this as a no-op so callers cannot accidentally retire that instance.
        if (oldId == newId) return
        val oldLock = locks.computeIfAbsent(oldId) { Any() }
        val newLock = locks.computeIfAbsent(newId) { Any() }
        val first = if (oldId <= newId) oldLock else newLock
        val second = if (oldId <= newId) newLock else oldLock
        synchronized(first) {
            synchronized(second) {
                retiredIds.add(oldId)
                retiredIds.remove(newId)
                action()
            }
        }
    }

    fun <T> withActive(widgetId: Int, isBound: () -> Boolean, action: () -> T): T? =
        synchronized(locks.computeIfAbsent(widgetId) { Any() }) {
            if (widgetId in retiredIds || !isBound()) null else action()
        }
}

internal fun widgetLayoutForSize(widthDp: Int, heightDp: Int): WidgetLayoutKind = when {
    widthDp >= WidgetSizePolicy.ADAPTIVE_THRESHOLD_DP && heightDp >= WidgetSizePolicy.ADAPTIVE_THRESHOLD_DP -> WidgetLayoutKind.GRID
    widthDp >= WidgetSizePolicy.ADAPTIVE_THRESHOLD_DP -> WidgetLayoutKind.TWO_HORIZONTAL
    heightDp >= WidgetSizePolicy.ADAPTIVE_THRESHOLD_DP -> WidgetLayoutKind.TWO_VERTICAL
    else -> WidgetLayoutKind.SINGLE
}

internal fun widgetSettingsKey(widgetId: Int): String = "widget.$widgetId.settings"
internal fun widgetMediaKey(widgetId: Int): String = "widget.$widgetId.media"

internal fun shouldDeferWidgetDiscovery(
    screenInteractive: Boolean,
    batterySaver: Boolean,
    thermalStatus: Int,
    severeThermalStatus: Int
): Boolean = !screenInteractive || batterySaver || thermalStatus >= severeThermalStatus

internal fun widgetMediaForAnime(items: List<Anime>): List<WidgetMedia> = buildList {
    items.forEach { anime ->
        val sourceUrl = anime.canonicalUrl
        if (sourceUrl.isNotBlank()) {
            // Poster artwork.
            anime.imageUrl.takeIf { it.isNotBlank() }?.let { poster ->
                add(
                    WidgetMedia(
                        identity = "${anime.id}:poster",
                        animeId = anime.id,
                        imageUrl = poster,
                        sourceUrl = sourceUrl,
                        kind = WidgetMediaKind.ARTWORK
                    )
                )
            }
            // Cover artwork, only when it is a distinct image from the poster (no fabricated duplicates).
            anime.coverUrl.takeIf { it.isNotBlank() && it != anime.imageUrl }?.let { cover ->
                add(
                    WidgetMedia(
                        identity = "${anime.id}:cover",
                        animeId = anime.id,
                        imageUrl = cover,
                        sourceUrl = sourceUrl,
                        kind = WidgetMediaKind.ARTWORK
                    )
                )
            }
            // Video thumbnail artwork.
            anime.videoId.takeIf { it.isNotBlank() }?.let { videoId ->
                add(
                    WidgetMedia(
                        identity = "${anime.id}:video:$videoId",
                        animeId = anime.id,
                        imageUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                        sourceUrl = "https://www.youtube.com/watch?v=$videoId",
                        kind = WidgetMediaKind.VIDEO
                    )
                )
            }
        }
    }
}

internal fun savedItemsForWidget(
    settings: WidgetSettings,
    favourites: List<Anime>,
    collections: Map<String, List<Anime>>
): List<Anime> = if (settings.collectionName == WidgetStateStore.FAVOURITES_COLLECTION) {
    favourites
} else {
    collections[settings.collectionName].orEmpty()
}

/** Automatic results are shuffled; mixed results alternate shuffled items from both sources. */
internal fun selectWidgetMedia(
    mode: WidgetFeedMode,
    automatic: List<WidgetMedia>,
    saved: List<WidgetMedia>,
    random: Random = Random.Default
): List<WidgetMedia> {
    val online = automatic.shuffled(random)
    val personal = saved.shuffled(random)
    val selected = when (mode) {
        WidgetFeedMode.AUTOMATIC -> online
        WidgetFeedMode.SAVED -> personal
        WidgetFeedMode.MIXED -> buildList {
            val count = maxOf(online.size, personal.size)
            repeat(count) { index ->
                online.getOrNull(index)?.let(::add)
                personal.getOrNull(index)?.let(::add)
            }
        }
    }
    val seen = HashSet<String>()
    return selected.filter { seen.add(it.identity) }
}

/**
 * Rotates [media] by [offset] positions so a different window of eligible images is
 * shown on each refresh. Rotation is stable: given the same media and offset the
 * output is identical. Returns the input unchanged when empty.
 */
internal fun rotateWidgetMedia(media: List<WidgetMedia>, offset: Int): List<WidgetMedia> {
    if (media.isEmpty()) return media
    val effectiveOffset = ((offset % media.size) + media.size) % media.size
    return if (effectiveOffset == 0) media else media.drop(effectiveOffset) + media.take(effectiveOffset)
}
