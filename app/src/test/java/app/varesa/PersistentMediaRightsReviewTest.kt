package app.varesa

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentMediaRightsReviewTest {

    private val now = 1_700_000_000_000L
    private val posterId = ProviderQualifiedId(ProviderId("kitsu"), "42:poster")

    private fun posterAsset(): MediaAsset = MediaAsset(
        id = posterId,
        entityIds = setOf(ContentEntityId("varesa:anime:kitsu:42")),
        kind = MediaKind.POSTER,
        mediaUrl = WebUrl("https://example.com/poster.jpg"),
        canonicalSourceUrl = WebUrl("https://kitsu.io/anime/42"),
        attribution = MediaAttribution(creator = "Creator", credit = "CC BY", sourceName = "Kitsu"),
        license = MediaLicense(name = "CC BY 4.0"),
        retrievedAtEpochMillis = now
    )

    private fun displayAndWidgetPermissions() = MediaPermissions(
        reviewStatus = RightsReviewStatus.VERIFIED,
        permittedUses = setOf(MediaUse.REMOTE_DISPLAY, MediaUse.WIDGET_PERSISTENCE),
        validUntilEpochMillis = null,
        evidence = "Commons CC BY 4.0; attribution Creator; source https://kitsu.io/anime/42"
    )

    @Test
    fun unreviewedAssetsRemainDenied() {
        val storage = InMemoryMediaRightsStorage()
        val review = MediaRightsReview(storage)
        assertEquals(0, review.reviewCount())
        assertFalse(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(posterAsset(), MediaUse.WIDGET_PERSISTENCE, now))
        assertFalse(review.permits(posterAsset(), MediaUse.OFFLINE_DOWNLOAD, now))
    }

    @Test
    fun approvedAssetsRemainApprovedAfterRepositoryRecreation() {
        val storage = InMemoryMediaRightsStorage()
        val first = MediaRightsReview(storage)
        first.review(posterId, displayAndWidgetPermissions())
        assertEquals(1, first.reviewCount())

        // Simulate repository/worker recreation: a new review over the same persistent
        // storage must see the same persisted decision.
        val recreated = MediaRightsReview(storage)
        assertEquals(1, recreated.reviewCount())
        assertTrue(recreated.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        assertTrue(recreated.permits(posterAsset(), MediaUse.WIDGET_PERSISTENCE, now))
    }

    @Test
    fun revokedAssetsBecomeDenied() {
        val storage = InMemoryMediaRightsStorage()
        val review = MediaRightsReview(storage)
        review.review(posterId, displayAndWidgetPermissions())
        assertTrue(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))

        review.clearReview(posterId)
        assertEquals(0, review.reviewCount())
        assertFalse(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(posterAsset(), MediaUse.WIDGET_PERSISTENCE, now))
        // Revocation survives recreation.
        assertFalse(MediaRightsReview(storage).permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
    }

    @Test
    fun expiredApprovalsAreNotUsed() {
        val storage = InMemoryMediaRightsStorage()
        val review = MediaRightsReview(storage)
        review.review(
            posterId,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = setOf(MediaUse.REMOTE_DISPLAY),
                validUntilEpochMillis = now + 500,
                evidence = "time-limited approval"
            )
        )
        assertTrue(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now + 1000))
        // Expiry survives recreation.
        assertFalse(MediaRightsReview(storage).permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now + 1000))
    }

    @Test
    fun widgetPersistenceApprovalIndependentOfRemoteDisplayApproval() {
        val storage = InMemoryMediaRightsStorage()
        val review = MediaRightsReview(storage)
        // Display only: must not be usable for the widget.
        review.review(
            posterId,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = setOf(MediaUse.REMOTE_DISPLAY),
                evidence = "display only"
            )
        )
        assertTrue(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(posterAsset(), MediaUse.WIDGET_PERSISTENCE, now))
    }

    @Test
    fun offlineDownloadPermissionIndependentOfWidgetPermission() {
        val storage = InMemoryMediaRightsStorage()
        val review = MediaRightsReview(storage)
        // Offline download only: must not be usable for the widget or display.
        review.review(
            posterId,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = setOf(MediaUse.OFFLINE_DOWNLOAD),
                evidence = "offline only"
            )
        )
        assertTrue(review.permits(posterAsset(), MediaUse.OFFLINE_DOWNLOAD, now))
        assertFalse(review.permits(posterAsset(), MediaUse.WIDGET_PERSISTENCE, now))
        assertFalse(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
    }

    @Test
    fun workerSeesSamePersistedApprovalsAsApp() {
        val sharedStorage = InMemoryMediaRightsStorage()
        val appReview = MediaRightsReview(sharedStorage)
        val workerReview = MediaRightsReview(sharedStorage)

        appReview.review(posterId, displayAndWidgetPermissions())

        // The background worker, over the same persistent storage, sees the approval.
        assertTrue(workerReview.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
        assertTrue(workerReview.permits(posterAsset(), MediaUse.WIDGET_PERSISTENCE, now))
        assertEquals(1, workerReview.reviewCount())

        // A decision recorded by the worker is visible to the app.
        workerReview.clearReview(posterId)
        assertFalse(appReview.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
    }

    @Test
    fun invalidEvidenceCannotCreateAnApproval() {
        val review = MediaRightsReview()
        // UNKNOWN status is rejected by review().
        assertFailsWith<IllegalArgumentException> {
            review.review(
                posterId,
                MediaPermissions(
                    reviewStatus = RightsReviewStatus.UNKNOWN,
                    permittedUses = setOf(MediaUse.REMOTE_DISPLAY),
                    evidence = "incomplete"
                )
            )
        }
        assertEquals(0, review.reviewCount())
        assertFalse(review.permits(posterAsset(), MediaUse.REMOTE_DISPLAY, now))
    }

    @Test
    fun reviewFromSourceMetadataGrantsApplicableUsesAndStoresEvidence() = runBlocking {
        val review = MediaRightsReview()
        val service = MediaRightsService(review, NormalizedCache(InMemoryCacheStorage()))
        val asset = posterAsset().copy(
            license = MediaLicense(name = "CC BY 4.0"),
            attribution = MediaAttribution(creator = "Creator", credit = "CC BY 4.0", sourceName = "Commons"),
            canonicalSourceUrl = WebUrl("https://commons.wikimedia.org/wiki/File:Example.jpg")
        )
        assertTrue(service.reviewFromSourceMetadata(asset, now))
        assertEquals(1, review.reviewCount())
        assertTrue(review.permits(asset, MediaUse.REMOTE_DISPLAY, now))
        assertTrue(review.permits(asset, MediaUse.WIDGET_PERSISTENCE, now))
        assertTrue(review.permits(asset, MediaUse.OFFLINE_DOWNLOAD, now))
        assertFalse(review.permits(asset, MediaUse.REDISTRIBUTION, now))
        // Evidence is stored with the decision and round-trips through storage.
        val evidence = review.reviewAsset(asset).permissions.evidence
        assertNotNull(evidence)
        assertTrue(evidence!!.contains("CC BY 4.0"))
        assertTrue(evidence!!.contains("https://commons.wikimedia.org/wiki/File:Example.jpg"))
        val storageReview = MediaRightsReview(InMemoryMediaRightsStorage())
        storageReview.review(
            asset.id,
            MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = setOf(MediaUse.REMOTE_DISPLAY, MediaUse.WIDGET_PERSISTENCE),
                evidence = evidence
            )
        )
        assertTrue(storageReview.reviewAsset(asset).permissions.evidence?.contains("CC BY 4.0") == true)
    }

    @Test
    fun reviewFromSourceMetadataDeniesMissingLicenceAttributionOrSource() = runBlocking {
        val review = MediaRightsReview()
        val service = MediaRightsService(review, NormalizedCache(InMemoryCacheStorage()))

        val noLicence = posterAsset().copy(
            license = MediaLicense(),
            attribution = MediaAttribution(creator = "Creator"),
            canonicalSourceUrl = WebUrl("https://commons.wikimedia.org/wiki/File:Example.jpg")
        )
        assertFalse(service.reviewFromSourceMetadata(noLicence, now))

        val noAttribution = posterAsset().copy(
            license = MediaLicense(name = "CC BY 4.0"),
            attribution = MediaAttribution(),
            canonicalSourceUrl = WebUrl("https://commons.wikimedia.org/wiki/File:Example.jpg")
        )
        assertFalse(service.reviewFromSourceMetadata(noAttribution, now))

        assertEquals(0, review.reviewCount())

        // A complete asset (licence + attribution + source page) is approved.
        val complete = posterAsset().copy(
            license = MediaLicense(name = "CC BY 4.0"),
            attribution = MediaAttribution(creator = "Creator", credit = "CC BY 4.0", sourceName = "Commons"),
            canonicalSourceUrl = WebUrl("https://commons.wikimedia.org/wiki/File:Example.jpg")
        )
        assertTrue(service.reviewFromSourceMetadata(complete, now))
        assertEquals(1, review.reviewCount())
        assertTrue(review.permits(complete, MediaUse.REMOTE_DISPLAY, now))
        assertTrue(review.permits(complete, MediaUse.WIDGET_PERSISTENCE, now))
    }

    @Test
    fun restrictiveLicencesAreNotGrantedPersistence() = runBlocking {
        val review = MediaRightsReview()
        val service = MediaRightsService(review, NormalizedCache(InMemoryCacheStorage()))
        val base = posterAsset().copy(
            attribution = MediaAttribution(creator = "Creator", credit = "CC BY-ND 4.0", sourceName = "Commons"),
            canonicalSourceUrl = WebUrl("https://commons.wikimedia.org/wiki/File:Example.jpg")
        )
        assertTrue(service.reviewFromSourceMetadata(base.copy(license = MediaLicense(name = "CC BY-ND 4.0")), now))
        // No derivatives: remote display only, no persistence.
        assertTrue(review.permits(base, MediaUse.REMOTE_DISPLAY, now))
        assertFalse(review.permits(base, MediaUse.WIDGET_PERSISTENCE, now))
        assertFalse(review.permits(base, MediaUse.OFFLINE_DOWNLOAD, now))
        assertEquals(1, review.reviewCount())
    }

    private inline fun <reified T : Throwable> assertFailsWith(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (e: Throwable) {
            threw = T::class.java.isInstance(e)
        }
        assertTrue("Expected ${T::class.java.simpleName} to be thrown", threw)
    }
}
