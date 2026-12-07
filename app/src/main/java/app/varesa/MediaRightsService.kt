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
     * Review an asset from its verifiable source metadata (licence, attribution,
     * canonical source page, provenance) and record an explicit per-asset decision.
     *
     * This is the real approval pathway: an asset is approved only when its actual
     * reuse rights can be verified from source metadata. A reachable URL, a working
     * provider API, or a public posting is not, by itself, a grant of rights.
     *
     * Returns true when a VERIFIED review decision was recorded; false when the
     * asset's metadata does not establish sufficient rights (it stays default-denied).
     *
     * Permission grants are conservative and use-specific:
     * - CC0 / public domain: display, memory cache, disk cache, widget persistence,
     *   and offline download (attribution given when available). Redistribution is
     *   never implied.
     * - CC BY / CC BY-SA: display, memory cache, disk cache, widget persistence,
     *   and offline download with attribution. Redistribution is never implied.
     * - CC BY-ND / CC BY-NC-ND: remote display only (no derivatives, no persistence).
     * - CC BY-NC / CC BY-NC-SA: remote display only (non-commercial, no persistence).
     * - Unknown or unverifiable licence: default-denied, no review recorded.
     *
     * Redistribution ([MediaUse.REDISTRIBUTION]) is never granted by this pathway.
     */
    fun reviewFromSourceMetadata(
        asset: MediaAsset,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): Boolean {
        // A review requires a canonical source page and attribution to be auditable.
        // null attribution fields are treated as blank (missing).
        if (asset.canonicalSourceUrl.value.isBlank()) return false
        if ((asset.attribution.creator?.isBlank() ?: true)
            && (asset.attribution.credit?.isBlank() ?: true)
            && (asset.attribution.sourceName?.isBlank() ?: true)
        ) {
            return false
        }
        val licenceName = (asset.license.name ?: "").lowercase()
        val uses = permittedUsesForLicence(licenceName) ?: return false
        val displayLicence = asset.license.name?.ifBlank { "unspecified" } ?: "unspecified"
        val evidence = buildString {
            append("Rights reviewed from source metadata. ")
            append("Licence: ${displayLicence}. ")
            asset.license.url?.let { append("Licence URL: ${it.value}. ") }
            append("Attribution: ${asset.attribution.creator ?: asset.attribution.credit ?: asset.attribution.sourceName ?: "unknown"}. ")
            append("Source page: ${asset.canonicalSourceUrl.value}.")
        }
        review.review(
            asset.id,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = uses,
                validUntilEpochMillis = null,
                evidence = evidence.trimEnd()
            )
        )
        return true
    }

    /**
     * Returns the media uses a Commons-style licence permits, or null when the
     * licence is unknown or does not establish sufficient reuse rights. Never
     * returns REDISTRIBUTION: redistribution always requires an explicit grant.
     */
    private fun permittedUsesForLicence(licenceName: String): Set<MediaUse>? {
        val lower = licenceName.lowercase()
        return when {
            lower.contains("cc0") || lower.contains("public domain") ->
                setOf(MediaUse.REMOTE_DISPLAY, MediaUse.MEMORY_CACHE, MediaUse.DISK_CACHE,
                    MediaUse.WIDGET_PERSISTENCE, MediaUse.OFFLINE_DOWNLOAD)
            lower.contains("cc by-sa") && !lower.contains("nc") && !lower.contains("nd") ->
                setOf(MediaUse.REMOTE_DISPLAY, MediaUse.MEMORY_CACHE, MediaUse.DISK_CACHE,
                    MediaUse.WIDGET_PERSISTENCE, MediaUse.OFFLINE_DOWNLOAD)
            lower.contains("cc by") && !lower.contains("sa") && !lower.contains("nc") && !lower.contains("nd") ->
                setOf(MediaUse.REMOTE_DISPLAY, MediaUse.MEMORY_CACHE, MediaUse.DISK_CACHE,
                    MediaUse.WIDGET_PERSISTENCE, MediaUse.OFFLINE_DOWNLOAD)
            lower.contains("cc by-nd") || lower.contains("cc by-nc-nd") ->
                setOf(MediaUse.REMOTE_DISPLAY)
            lower.contains("cc by-nc-sa") || lower.contains("cc by-nc") ->
                setOf(MediaUse.REMOTE_DISPLAY)
            else -> null
        }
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
