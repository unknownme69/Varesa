package app.varesa

/**
 * Per-asset rights review. Never grants blanket permissions based on a provider,
 * domain, or licence category. Each asset is reviewed independently and only the
 * uses explicitly permitted for that individual asset are allowed.
 *
 * An asset starts default-denied ([RightsReviewStatus.UNKNOWN] with empty
 * [MediaPermissions.permittedUses]). A review decision moves it to
 * [RightsReviewStatus.VERIFIED] with the specific permitted uses for that
 * individual asset. Clearing a decision returns the asset to default-denied.
 */
class MediaRightsReview {

    /** Review decisions keyed by asset ID. Empty map = all assets default-denied. */
    private val decisions = mutableMapOf<ProviderQualifiedId, MediaPermissions>()

    /**
     * Record an explicit per-asset review decision. Replaces any prior decision for
     * the same asset. The decision must set VERIFIED status; default-denied is the
     * absence of a decision, not a VERIFIED decision with empty permissions.
     */
    fun review(assetId: ProviderQualifiedId, permissions: MediaPermissions) {
        require(permissions.reviewStatus == RightsReviewStatus.VERIFIED) {
            "A review decision must set VERIFIED status; use clearReview() to deny."
        }
        decisions[assetId] = permissions
    }

    /** Clear a review decision, returning the asset to default-denied (all uses denied). */
    fun clearReview(assetId: ProviderQualifiedId) {
        decisions.remove(assetId)
    }

    /**
     * Apply the review decision (if any) to an asset, returning a rights-reviewed copy.
     * Assets without a decision are returned unchanged (still default-denied).
     * Asset-level expiry and retention are preserved from the original asset.
     */
    fun reviewAsset(asset: MediaAsset): MediaAsset {
        val decision = decisions[asset.id] ?: return asset
        return asset.copy(
            permissions = MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = decision.permittedUses,
                validUntilEpochMillis = decision.validUntilEpochMillis
            )
        )
    }

    /**
     * Check whether an asset permits a use, applying any review decision.
     * Returns false for unreviewed assets and for uses the review does not permit.
     */
    fun permits(asset: MediaAsset, use: MediaUse, nowEpochMillis: Long): Boolean {
        return reviewAsset(asset).permits(use, nowEpochMillis)
    }

    /** All currently reviewed asset IDs. */
    fun reviewedAssetIds(): Set<ProviderQualifiedId> = decisions.keys.toSet()

    /** Number of assets with an active review decision. */
    fun reviewCount(): Int = decisions.size
}
