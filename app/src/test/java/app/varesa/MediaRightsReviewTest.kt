package app.varesa

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRightsReviewTest {

    private val assetId = ProviderQualifiedId(ProviderId("kitsu"), "42:poster")
    private val now = 1_700_000_000_000L

    private fun posterAsset(uses: Set<MediaUse> = emptySet()): MediaAsset = MediaAsset(
        id = assetId,
        entityIds = setOf(ContentEntityId("varesa:anime:kitsu:42")),
        kind = MediaKind.POSTER,
        mediaUrl = WebUrl("https://example.com/poster.jpg"),
        canonicalSourceUrl = WebUrl("https://kitsu.io/anime/42"),
        attribution = MediaAttribution(creator = "Creator", credit = "Creator / CC BY", sourceName = "Kitsu"),
        license = MediaLicense(name = "CC BY 4.0", url = WebUrl("https://creativecommons.org/licenses/by/4.0/")),
        permissions = MediaPermissions(reviewStatus = RightsReviewStatus.UNKNOWN, permittedUses = uses),
        retrievedAtEpochMillis = now
    )

    @Test
    fun newReviewIsEmptyAndDeniesEveryAsset() = runBlocking {
        val review = MediaRightsReview()
        assertEquals(0, review.reviewCount())
        assertTrue(review.reviewedAssetIds().isEmpty())
        assertFalse(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(posterAsset(), MediaUse.DISK_CACHE, now))
        assertFalse(review.permits(posterAsset(), MediaUse.REDISTRIBUTION, now))
    }

    @Test
    fun reviewGrantsOnlyPermittedUsesForThatAsset() = runBlocking {
        val review = MediaRightsReview()
        review.review(
            assetId,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = setOf(MediaUse.REMOTE_DISPLAY, MediaUse.MEMORY_CACHE)
            )
        )
        val asset = posterAsset()
        // Granted uses are permitted.
        assertTrue(review.permits(asset, MediaUse.REMOTE_DISPLAY, now))
        assertTrue(review.permits(asset, MediaUse.MEMORY_CACHE, now))
        // Uses not in the decision are denied for this same asset.
        assertFalse(review.permits(asset, MediaUse.DISK_CACHE, now))
        assertFalse(review.permits(asset, MediaUse.WIDGET_PERSISTENCE, now))
        assertFalse(review.permits(asset, MediaUse.OFFLINE_DOWNLOAD, now))
        assertFalse(review.permits(asset, MediaUse.REDISTRIBUTION, now))
        assertEquals(1, review.reviewCount())
        assertTrue(review.reviewedAssetIds().contains(assetId))
    }

    @Test
    fun unreviewedAssetIsDeniedEvenWithSameProviderAsReviewedAsset() = runBlocking {
        val review = MediaRightsReview()
        val otherId = ProviderQualifiedId(ProviderId("kitsu"), "99:poster")
        review.review(
            assetId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        // A different asset from the same provider is not covered by the review.
        val otherAsset = posterAsset().copy(id = otherId)
        assertFalse(review.permits(otherAsset, MediaUse.REMOTE_DISPLAY, now))
    }

    @Test
    fun reviewAppliesToAssetCopyPreservingExpiryAndRetention() = runBlocking {
        val review = MediaRightsReview()
        review.review(
            assetId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        val asset = posterAsset().copy(
            expiresAtEpochMillis = now + 1000,
            retentionUntilEpochMillis = now + 1000
        )
        val reviewed = review.reviewAsset(asset)
        assertEquals(RightsReviewStatus.VERIFIED, reviewed.permissions.reviewStatus)
        assertTrue(reviewed.permissions.permittedUses.contains(MediaUse.REMOTE_DISPLAY))
        assertEquals(now + 1000, reviewed.expiresAtEpochMillis)
        assertEquals(now + 1000, reviewed.retentionUntilEpochMillis)
        // Expiry and retention are still enforced after review.
        assertTrue(review.permits(asset, MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(asset, MediaUse.REMOTE_DISPLAY, now + 2000))
    }

    @Test
    fun reviewDoesNotGrantBlanketPermissionByLicenceOrProvider() = runBlocking {
        val review = MediaRightsReview()
        // Review one CC BY asset for display only.
        review.review(
            assetId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        // A different CC BY asset from the same provider/domain receives nothing automatically.
        val sameProviderOtherId = ProviderQualifiedId(ProviderId("kitsu"), "43:poster")
        val otherAsset = posterAsset().copy(id = sameProviderOtherId)
        assertFalse(review.permits(otherAsset, MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(otherAsset, MediaUse.DISK_CACHE, now))
    }

    @Test
    fun clearReviewReturnsAssetToDefaultDenied() = runBlocking {
        val review = MediaRightsReview()
        review.review(
            assetId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        assertTrue(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        review.clearReview(assetId)
        assertEquals(0, review.reviewCount())
        assertFalse(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
    }

    @Test
    fun reviewRequiresVerifiedStatus() {
        val review = MediaRightsReview()
        assertFailsWith<IllegalArgumentException> {
            review.review(
                assetId,
                MediaPermissions(reviewStatus = RightsReviewStatus.UNKNOWN, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
            )
        }
        assertFailsWith<IllegalArgumentException> {
            review.review(
                assetId,
                MediaPermissions(reviewStatus = RightsReviewStatus.PROHIBITED, permittedUses = emptySet())
            )
        }
    }

    @Test
    fun allSixUsesAreIndependentlyEnforced() = runBlocking {
        val review = MediaRightsReview()
        val allUses = setOf(
            MediaUse.REMOTE_DISPLAY, MediaUse.MEMORY_CACHE, MediaUse.DISK_CACHE,
            MediaUse.WIDGET_PERSISTENCE, MediaUse.OFFLINE_DOWNLOAD, MediaUse.REDISTRIBUTION
        )
        // Grant only remote display and offline download.
        review.review(
            assetId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY, MediaUse.OFFLINE_DOWNLOAD))
        )
        val asset = posterAsset()
        for (use in allUses) {
            val expected = use == MediaUse.REMOTE_DISPLAY || use == MediaUse.OFFLINE_DOWNLOAD
            assertEquals(
                "Unexpected permission for $use",
                expected,
                review.permits(asset, use, now)
            )
        }
        // Redistribution is never implied by display or download.
        assertFalse(review.permits(asset, MediaUse.REDISTRIBUTION, now))
    }

    @Test
    fun validUntilIsEnforcedAfterReview() = runBlocking {
        val review = MediaRightsReview()
        review.review(
            assetId,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = setOf(MediaUse.REMOTE_DISPLAY),
                validUntilEpochMillis = now + 500
            )
        )
        val asset = posterAsset()
        assertTrue(review.permits(asset, MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(asset, MediaUse.REMOTE_DISPLAY, now + 1000))
    }

    private fun assertFailsWith(expectedClass: Class<out Throwable>, block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (e: Throwable) {
            threw = expectedClass.isInstance(e)
        }
        assertTrue("Expected ${expectedClass.simpleName} to be thrown", threw)
    }
}
