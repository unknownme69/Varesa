package app.varesa

/**
 * Rights-verified media access layer.
 *
 * Sits between provider results and the [NormalizedCache]. Assets are reviewed
 * per-asset before being cached, and every media operation is rights-gated so
 * that an asset is only stored, displayed, or persisted when its individual
 * review status and intended-use permissions explicitly allow it. No provider,
 * domain, or licence category is ever trusted as a blanket grant.
 */
class MediaRightsService(
    private val review: MediaRightsReview,
    private val cache: NormalizedCache
) {

    /**
     * Review each asset and cache only the rights-reviewed copy. Assets without a
     * review decision are cached in their default-denied state (no use permitted).
     * Returns the assets as they were stored (reviewed or default-denied).
     */
    fun cacheReviewedAssets(assets: List<MediaAsset>, nowEpochMillis: Long = System.currentTimeMillis()): List<MediaAsset> {
        val stored = mutableListOf<MediaAsset>()
        assets.forEach { asset ->
            val reviewed = review.reviewAsset(asset)
            cache.putAsset(reviewed, nowEpochMillis)
            stored.add(reviewed)
        }
        return stored
    }

    /**
     * Get an asset for a specific use, rights-gated. Returns null when the asset
     * is absent, expired, unreviewed, or not permitted for the requested use.
     */
    fun getAssetForUse(
        assetId: ProviderQualifiedId,
        use: MediaUse,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): MediaAsset? = cache.getAssetForUse(assetId, use, nowEpochMillis)

    /** Get raw asset metadata without a rights check. Callers must check permissions themselves. */
    fun getAsset(assetId: ProviderQualifiedId, nowEpochMillis: Long = System.currentTimeMillis()): MediaAsset? =
        cache.getAsset(assetId, nowEpochMillis)

    /**
     * Filter a list of assets to those permitted for remote display right now.
     * Used by Gallery/detail surfaces before rendering an asset.
     */
    fun assetsPermittedForDisplay(
        assets: List<MediaAsset>,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): List<MediaAsset> =
        assets.filter { review.permits(it, MediaUse.REMOTE_DISPLAY, nowEpochMillis) }

    /**
     * Filter a list of assets to those permitted for disk persistence (disk cache,
     * widget persistence, or offline download) right now.
     */
    fun assetsPermittedForPersistentStorage(
        assets: List<MediaAsset>,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): List<MediaAsset> =
        assets.filter { asset ->
            setOf(MediaUse.DISK_CACHE, MediaUse.WIDGET_PERSISTENCE, MediaUse.OFFLINE_DOWNLOAD)
                .any { review.permits(asset, it, nowEpochMillis) }
        }

    /**
     * Filter a list of assets to those permitted for the widget: both remote display
     * and widget bitmap persistence must be explicitly permitted for the individual
     * asset. Permission for one use never implies the other. Assets that fail either
     * check are ineligible for the widget and are reported as a shortfall rather than
     * being displayed or persisted.
     */
    fun assetsPermittedForWidget(
        assets: List<MediaAsset>,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): List<MediaAsset> =
        assets.filter { asset ->
            review.permits(asset, MediaUse.REMOTE_DISPLAY, nowEpochMillis) &&
                review.permits(asset, MediaUse.WIDGET_PERSISTENCE, nowEpochMillis)
        }

    /** Total number of reviewed (VERIFIED) assets tracked by the review layer. */
    fun reviewedAssetCount(): Int = review.reviewCount()
}
