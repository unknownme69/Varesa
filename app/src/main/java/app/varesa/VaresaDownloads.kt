package app.varesa

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Bitmap.Config
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import java.io.File
import java.util.concurrent.CancellationException
import coil.Coil
import coil.decode.DataSource
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult

/**
 * Rights-preserving offline downloads.
 *
 * Artwork is only downloaded when the individual asset explicitly permits
 * [MediaUse.OFFLINE_DOWNLOAD] (reviewed per-asset via [MediaRightsService]).
 * Downloaded files are stored in the app-private files directory and tracked
 * in SharedPreferences so they survive process death.
 */
object VaresaDownloads {

    private const val PREFERENCES = "varesa_downloads"
    private const val KEY_DOWNLOADED = "downloaded_asset_ids"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun downloadDirectory(context: Context): File =
        File(context.applicationContext.filesDir, "varesa_downloads").apply { mkdirs() }

    /** File where an asset's downloaded artwork is stored. */
    fun downloadedFile(context: Context, assetId: ProviderQualifiedId): File =
        File(
            downloadDirectory(context),
            "${assetId.providerId.value}_${assetId.remoteId.replace('/', '_').replace(':', '_')}.jpg"
        )

    fun isDownloaded(context: Context, assetId: ProviderQualifiedId): Boolean =
        downloadedFile(context, assetId).isFile

    /** All asset IDs currently downloaded for offline use. */
    fun listDownloaded(context: Context): List<ProviderQualifiedId> {
        val stored = prefs(context).getString(KEY_DOWNLOADED, null) ?: return emptyList()
        return parseDownloadedIds(stored)
    }

    /** Parses the comma-separated "providerId:remoteId" stored string into asset IDs. */
    internal fun parseDownloadedIds(stored: String): List<ProviderQualifiedId> {
        return buildList {
            for (item in stored.split(",")) {
                if (item.isBlank()) continue
                val parts = item.split(":", limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank())
                    add(ProviderQualifiedId(ProviderId(parts[0]), parts[1]))
            }
        }
    }

    /**
     * Downloads [asset] for offline use when it explicitly permits
     * [MediaUse.OFFLINE_DOWNLOAD]. Returns true when the file is available
     * (already downloaded or newly downloaded). Never downloads an asset whose
     * rights are unknown, denied, or expired.
     */
    suspend fun downloadArtwork(
        context: Context,
        asset: MediaAsset,
        nowEpochMillis: Long,
        rightsService: MediaRightsService
    ): Boolean {
        if (!asset.permits(MediaUse.OFFLINE_DOWNLOAD, nowEpochMillis)) return false
        val file = downloadedFile(context, asset.id)
        if (file.isFile) return true
        return try {
            val request = ImageRequest.Builder(context)
                .data(asset.mediaUrl.value)
                .size(1024, 1024)
                .allowHardware(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .networkCachePolicy(CachePolicy.ENABLED)
                .build()
            val result = Coil.imageLoader(context).execute(request)
            val drawable = when (result) {
                is SuccessResult -> if (result.dataSource == DataSource.NETWORK || result.dataSource == DataSource.DISK || result.dataSource == DataSource.MEMORY) result.drawable else null
                else -> null
            } ?: return false
            val bitmap = drawable.toDownloadBitmap() ?: return false
            val saved = writeFileAtomically(file) { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)
                bitmap.recycle()
                true
            }
            if (saved) recordDownloaded(context, asset.id)
            saved
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /** Removes a downloaded file and its tracking record. */
    fun removeDownload(context: Context, assetId: ProviderQualifiedId): Boolean {
        val file = downloadedFile(context, assetId)
        val deleted = file.delete()
        val remaining = listDownloaded(context).filter { it != assetId }
        prefs(context).edit().putString(KEY_DOWNLOADED, serializeDownloadedIds(remaining)).apply()
        return deleted
    }

    private fun recordDownloaded(context: Context, assetId: ProviderQualifiedId) {
        val current = listDownloaded(context).toMutableList()
        if (assetId !in current) current.add(assetId)
        prefs(context).edit().putString(KEY_DOWNLOADED, serializeDownloadedIds(current)).apply()
    }

    /** Serializes asset IDs into the comma-separated "providerId:remoteId" stored string. */
    internal fun serializeDownloadedIds(ids: List<ProviderQualifiedId>): String =
        ids.joinToString(",") { "${it.providerId.value}:${it.remoteId}" }

    private fun Drawable.toDownloadBitmap(): Bitmap? {
        val width = intrinsicWidth.takeIf { it > 0 } ?: 512
        val height = intrinsicHeight.takeIf { it > 0 } ?: 512
        return runCatching {
            Bitmap.createBitmap(width, height, Config.ARGB_8888).also { bitmap ->
                Canvas(bitmap).also { canvas -> setBounds(0, 0, width, height); draw(canvas) }
            }
        }.getOrNull()
    }
}
