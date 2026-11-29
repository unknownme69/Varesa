package app.varesa

import java.net.URI

/** Pure orchestration around Coil and the widget's bitmap store. */
internal interface WidgetImageLoader<T> {
    suspend fun load(url: String): WidgetImageLoad<T>
}

internal sealed interface WidgetImageLoad<out T> {
    data class Success<T>(val value: T, val downloadedFromNetwork: Boolean = true) : WidgetImageLoad<T>
    data class Failure(val message: String) : WidgetImageLoad<Nothing>
}

internal interface WidgetImagePersistence<T> {
    fun saveBitmap(widgetId: Int, slot: Int, token: String, image: T): Boolean
    fun saveMedia(widgetId: Int, media: List<WidgetMedia>): Boolean
    fun canDecode(widgetId: Int, slot: Int, media: WidgetMedia): Boolean
    fun cacheDecodeFailure(widgetId: Int, slot: Int, media: WidgetMedia): String? = null
}

internal data class WidgetImagePipelineResult(
    val media: List<WidgetMedia>,
    val validUrlCandidates: Int,
    val successfulDownloads: Int,
    val savedFiles: Int,
    val metadataPersisted: Boolean,
    val decodedImages: Int,
    val failureStage: String? = null,
    val errorMessage: String? = null
)

internal data class WidgetImagePipelineProgress(
    val stage: String,
    val validUrlCandidates: Int = 0,
    val successfulDownloads: Int = 0,
    val savedFiles: Int = 0,
    val metadataPersisted: Boolean = false,
    val decodedImages: Int = 0,
    val failureStage: String? = null,
    val errorMessage: String? = null
)

internal fun isValidWidgetImageUrl(value: String): Boolean = runCatching {
    val uri = URI(value)
    (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) &&
        !uri.host.isNullOrBlank()
}.getOrDefault(false)

internal suspend fun <T> runWidgetImagePipeline(
    widgetId: Int,
    candidates: List<WidgetMedia>,
    tileCount: Int,
    cacheToken: String,
    loader: WidgetImageLoader<T>,
    persistence: WidgetImagePersistence<T>,
    emptyCandidateFailureStage: String = "catalogue",
    clearMediaOnEmpty: Boolean = false,
    onProgress: (WidgetImagePipelineProgress) -> Unit = {}
): WidgetImagePipelineResult {
    val validCandidates = candidates.filter { isValidWidgetImageUrl(it.imageUrl) }
    var successCount = 0
    var savedCount = 0
    var decodedCount = 0
    var metadataPersisted = false
    var failureStage: String? = null
    var errorMessage: String? = null
    val loaded = mutableListOf<WidgetMedia>()

    fun report(stage: String) = onProgress(
        WidgetImagePipelineProgress(
            stage = stage,
            validUrlCandidates = validCandidates.size,
            successfulDownloads = successCount,
            savedFiles = savedCount,
            metadataPersisted = metadataPersisted,
            decodedImages = decodedCount,
            failureStage = failureStage,
            errorMessage = errorMessage
        )
    )

    report("image_candidates")
    if (candidates.isEmpty()) {
        failureStage = emptyCandidateFailureStage
        errorMessage = when (emptyCandidateFailureStage) {
            "catalogue" -> "The online catalogue returned no items."
            "saved_collection" -> "The selected saved collection contains no items."
            else -> "The catalogue items did not produce usable media candidates."
        }
        if (clearMediaOnEmpty) {
            metadataPersisted = persistence.saveMedia(widgetId, emptyList())
            if (!metadataPersisted) {
                failureStage = "media_metadata"
                errorMessage = "The empty saved collection could not be written to widget metadata."
            }
        }
        report("catalogue_empty")
        return WidgetImagePipelineResult(emptyList(), 0, 0, 0, metadataPersisted, 0, failureStage, errorMessage)
    }
    if (validCandidates.isEmpty()) {
        failureStage = "image_url_validation"
        errorMessage = "No candidate had a valid HTTP image URL."
        report("image_url_validation_failed")
        return WidgetImagePipelineResult(emptyList(), 0, 0, 0, false, 0, failureStage, errorMessage)
    }

    for (candidate in validCandidates.take((tileCount.coerceAtLeast(1) * 2))) {
        if (loaded.size >= tileCount.coerceAtLeast(1)) break
        report("image_download")
        val image = when (val result = loader.load(candidate.imageUrl)) {
            is WidgetImageLoad.Success -> {
                if (result.downloadedFromNetwork) successCount++
                result.value
            }
            is WidgetImageLoad.Failure -> {
                failureStage = failureStage ?: "image_download"
                errorMessage = errorMessage ?: result.message
                report("image_download_failed")
                continue
            }
        }
        val slot = loaded.size
        if (!persistence.saveBitmap(widgetId, slot, cacheToken, image)) {
            failureStage = failureStage ?: "image_file_write"
            errorMessage = errorMessage ?: "Downloaded artwork could not be saved."
            report("image_file_write_failed")
            continue
        }
        savedCount++
        val savedMedia = candidate.copy(cacheToken = cacheToken)
        loaded += savedMedia
        if (persistence.canDecode(widgetId, slot, savedMedia)) {
            decodedCount++
        } else {
            loaded.removeAt(loaded.lastIndex)
            failureStage = failureStage ?: "cached_bitmap_decode"
            errorMessage = errorMessage ?: persistence.cacheDecodeFailure(widgetId, slot, savedMedia)
                ?: "Saved artwork could not be decoded from cache."
            report("cached_bitmap_decode_failed")
        }
    }

    // Commit metadata only when at least one new image is usable. An empty or failed
    // refresh must leave the previous working artwork and its metadata untouched.
    if (loaded.isNotEmpty()) {
        metadataPersisted = persistence.saveMedia(widgetId, loaded)
        if (!metadataPersisted) {
            failureStage = "media_metadata"
            errorMessage = "Artwork files were saved, but media metadata could not be persisted."
            report("media_metadata_failed")
            return WidgetImagePipelineResult(
                emptyList(), validCandidates.size, successCount, savedCount, false,
                decodedCount, failureStage, errorMessage
            )
        }
    } else if (failureStage == null) {
        failureStage = "image_download"
        errorMessage = "No candidate image could be rendered."
    }
    report(if (loaded.isEmpty()) "refresh_preserved_previous_artwork" else "refresh_complete")
    return WidgetImagePipelineResult(
        media = loaded,
        validUrlCandidates = validCandidates.size,
        successfulDownloads = successCount,
        savedFiles = savedCount,
        metadataPersisted = metadataPersisted,
        decodedImages = decodedCount,
        failureStage = failureStage,
        errorMessage = errorMessage
    )
}

internal fun widgetImageDomain(url: String): String = runCatching { URI(url).host.orEmpty() }
    .getOrDefault("")
    .take(200)

internal fun redactWidgetDiagnostic(value: String): String =
    value.replace(Regex("https?://[^\\s)\\]}]+", RegexOption.IGNORE_CASE), "[URL]")
        .take(240)
