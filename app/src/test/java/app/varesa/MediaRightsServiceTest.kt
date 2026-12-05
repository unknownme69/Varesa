package app.varesa

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRightsServiceTest {

    private val now = 1_700_000_000_000L
    private val cache = NormalizedCache(InMemoryCacheStorage(), maxSize = 500)
    private val review = MediaRightsReview()
    private val service = MediaRightsService(review, cache)

    private val posterId = ProviderQualifiedId(ProviderId("kitsu"), "42:poster")
    private val coverId = ProviderQualifiedId(ProviderId("kitsu"), "42:cover")
    private val videoId = ProviderQualifiedId(ProviderId("kitsu"), "42:video")

    private fun posterAsset(): MediaAsset = MediaAsset(
        id = posterId,
        entityIds = setOf(ContentEntityId("varesa:anime:kitsu:42")),
        kind = MediaKind.POSTER,
        mediaUrl = WebUrl("https://example.com/poster.jpg"),
        canonicalSourceUrl = WebUrl("https://kitsu.io/anime/42"),
        attribution = MediaAttribution(creator = "Creator", credit = "Creator / CC BY", sourceName = "Kitsu"),
        license = MediaLicense(name = "CC BY 4.0"),
        permissions = MediaPermissions(),
        retrievedAtEpochMillis = now
    )

    private fun coverAsset(): MediaAsset = MediaAsset(
        id = coverId,
        entityIds = setOf(ContentEntityId("varesa:anime:kitsu:42")),
        kind = MediaKind.COVER,
        mediaUrl = WebUrl("https://example.com/cover.jpg"),
        canonicalSourceUrl = WebUrl("https://kitsu.io/anime/42"),
        attribution = MediaAttribution(sourceName = "Kitsu"),
        license = MediaLicense(),
        permissions = MediaPermissions(),
        retrievedAtEpochMillis = now
    )

    private fun videoAsset(): MediaAsset = MediaAsset(
        id = videoId,
        entityIds = setOf(ContentEntityId("varesa:anime:kitsu:42")),
        kind = MediaKind.VIDEO_LINK,
        mediaUrl = WebUrl("https://www.youtube.com/watch?v=abc123"),
        canonicalSourceUrl = WebUrl("https://kitsu.io/anime/42"),
        attribution = MediaAttribution(sourceName = "Kitsu"),
        license = MediaLicense(),
        permissions = MediaPermissions(),
        retrievedAtEpochMillis = now
    )

    @Test
    fun cacheReviewedAssetsStoresDefaultDeniedAssetsWhenUnreviewed() = runBlocking {
        val stored = service.cacheReviewedAssets(listOf(posterAsset()), now)
        assertEquals(1, stored.size)
        // Default-denied: no use is permitted.
        assertFalse(stored.single().permissions.permittedUses.contains(MediaUse.REMOTE_DISPLAY))
        assertNull(service.getAssetForUse(posterId, MediaUse.REMOTE_DISPLAY, now))
        assertNull(service.getAssetForUse(posterId, MediaUse.DISK_CACHE, now))
    }

    @Test
    fun cacheReviewedAssetsGrantsOnlyReviewedUses() = runBlocking {
        review.review(
            posterId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY, MediaUse.MEMORY_CACHE))
        )
        val stored = service.cacheReviewedAssets(listOf(posterAsset()), now)
        assertEquals(1, stored.size)
        assertEquals(RightsReviewStatus.VERIFIED, stored.single().permissions.reviewStatus)
        assertTrue(stored.single().permissions.permittedUses.contains(MediaUse.REMOTE_DISPLAY))
        assertFalse(stored.single().permissions.permittedUses.contains(MediaUse.DISK_CACHE))

        // Rights-gated retrieval: display and memory cache OK, disk cache denied.
        assertNotNull(service.getAssetForUse(posterId, MediaUse.REMOTE_DISPLAY, now))
        assertNotNull(service.getAssetForUse(posterId, MediaUse.MEMORY_CACHE, now))
        assertNull(service.getAssetForUse(posterId, MediaUse.DISK_CACHE, now))
        assertNull(service.getAssetForUse(posterId, MediaUse.WIDGET_PERSISTENCE, now))
        assertNull(service.getAssetForUse(posterId, MediaUse.OFFLINE_DOWNLOAD, now))
        assertNull(service.getAssetForUse(posterId, MediaUse.REDISTRIBUTION, now))
    }

    @Test
    fun eachAssetIsReviewedIndependently() = runBlocking {
        review.review(
            posterId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        // Cover is a different asset from the same title/provider: not reviewed.
        val stored = service.cacheReviewedAssets(listOf(posterAsset(), coverAsset()), now)
        assertEquals(2, stored.size)
        val byId = stored.associateBy { it.id }
        assertTrue(byId[posterId]!!.permissions.permittedUses.contains(MediaUse.REMOTE_DISPLAY))
        assertFalse(byId[coverId]!!.permissions.permittedUses.contains(MediaUse.REMOTE_DISPLAY))
        assertNull(service.getAssetForUse(coverId, MediaUse.REMOTE_DISPLAY, now))
    }

    @Test
    fun assetsPermittedForDisplayFiltersByReviewedPermission() = runBlocking {
        review.review(
            posterId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        review.review(
            coverId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.DISK_CACHE))
        )
        service.cacheReviewedAssets(listOf(posterAsset(), coverAsset(), videoAsset()), now)

        val permitted = service.assetsPermittedForDisplay(
            listOf(posterAsset(), coverAsset(), videoAsset()), now
        )
        assertEquals(1, permitted.size)
        assertEquals(posterId, permitted.single().id)
    }

    @Test
    fun assetsPermittedForPersistentStorageChecksDiskWidgetAndOffline() = runBlocking {
        review.review(
            posterId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.WIDGET_PERSISTENCE))
        )
        review.review(
            coverId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.OFFLINE_DOWNLOAD))
        )
        // videoAsset is unreviewed.
        service.cacheReviewedAssets(listOf(posterAsset(), coverAsset(), videoAsset()), now)

        val permitted = service.assetsPermittedForPersistentStorage(
            listOf(posterAsset(), coverAsset(), videoAsset()), now
        )
        assertEquals(2, permitted.size)
        assertTrue(permitted.any { it.id == posterId })
        assertTrue(permitted.any { it.id == coverId })
        assertFalse(permitted.any { it.id == videoId })
    }

    @Test
    fun assetsPermittedForWidgetRequiresBothDisplayAndPersistence() = runBlocking {
        // Display only: not permitted for the widget.
        review.review(
            posterId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        // Persistence only: not permitted for the widget.
        review.review(
            coverId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.WIDGET_PERSISTENCE))
        )
        // Both: permitted for the widget.
        review.review(
            videoId,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = setOf(MediaUse.REMOTE_DISPLAY, MediaUse.WIDGET_PERSISTENCE)
            )
        )
        service.cacheReviewedAssets(listOf(posterAsset(), coverAsset(), videoAsset()), now)

        val permitted = service.assetsPermittedForWidget(
            listOf(posterAsset(), coverAsset(), videoAsset()), now
        )
        assertEquals(1, permitted.size)
        assertEquals(videoId, permitted.single().id)
    }

    @Test
    fun getAssetReturnsRawMetadataWithoutRightsCheck() = runBlocking {
        service.cacheReviewedAssets(listOf(posterAsset()), now)
        val raw = service.getAsset(posterId, now)
        assertNotNull(raw)
        // Raw getter bypasses rights; even default-denied assets are readable as metadata.
        assertEquals(MediaKind.POSTER, raw!!.kind)
    }

    // Kotlin does not allow a `func` prefix; this test name is intentionally valid.
    @Test
    fun reviewedAssetCountTracksOnlyReviewedAssets() = runBlocking {
        assertEquals(0, service.reviewedAssetCount())
        review.review(
            posterId,
            MediaPermissions(reviewStatus = RightsReviewStatus.VERIFIED, permittedUses = setOf(MediaUse.REMOTE_DISPLAY))
        )
        assertEquals(1, service.reviewedAssetCount())
        review.clearReview(posterId)
        assertEquals(0, service.reviewedAssetCount())
    }
}
