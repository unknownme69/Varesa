package app.varesa

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizedCacheTest {

    private val kitsu = ProviderId("kitsu")
    private val commons = ProviderId("commons")

    private fun entity(id: String, provider: ProviderId = kitsu, title: String = "Title $id"): ContentEntity =
        ContentEntity(
            id = ContentEntityId("varesa:anime:${provider.value}:$id"),
            kind = ContentEntityKind.ANIME,
            display = EntityDisplayMetadata(title = title),
            externalIds = setOf(ProviderQualifiedId(provider, id))
        )

    private fun asset(
        remoteId: String,
        provider: ProviderId = kitsu,
        use: MediaUse = MediaUse.REMOTE_DISPLAY,
        reviewStatus: RightsReviewStatus = RightsReviewStatus.UNKNOWN,
        expiresAt: Long? = null,
        retentionUntil: Long? = null
    ): MediaAsset =
        MediaAsset(
            id = ProviderQualifiedId(provider, remoteId),
            entityIds = setOf(ContentEntityId("varesa:anime:${provider.value}:1")),
            kind = MediaKind.POSTER,
            mediaUrl = WebUrl.parseOrNull("https://images.example/$remoteId.jpg")!!,
            canonicalSourceUrl = WebUrl.parseOrNull("https://example.com/source/$remoteId")!!,
            retrievedAtEpochMillis = 1000L,
            permissions = MediaPermissions(
                reviewStatus = reviewStatus,
                permittedUses = setOf(use)
            ),
            expiresAtEpochMillis = expiresAt,
            retentionUntilEpochMillis = retentionUntil
        )

    private fun freshCache(maxSize: Int = 500): NormalizedCache =
        NormalizedCache(InMemoryCacheStorage(), maxSize)

    @Test
    fun entityRoundTrip() = runBlocking {
        val cache = freshCache()
        val e = entity("42")
        cache.putEntity(e, nowEpochMillis = 1000)
        assertEquals(e, cache.getEntity(e.id, nowEpochMillis = 1000))
    }

    @Test
    fun getEntityReturnsNullForUnknownId() = runBlocking {
        val cache = freshCache()
        assertNull(cache.getEntity(ContentEntityId("varesa:anime:kitsu:999"), nowEpochMillis = 1000))
    }

    @Test
    fun entityExpiresByProviderTtl() = runBlocking {
        val cache = freshCache()
        cache.setProviderFreshUntil(kitsu, freshUntilEpochMillis = 1_000L)
        val e = entity("42")
        cache.putEntity(e, nowEpochMillis = 100)
        assertNotNull(cache.getEntity(e.id, nowEpochMillis = 500))      // within TTL
        assertNull(cache.getEntity(e.id, nowEpochMillis = 2_000))      // past TTL (100+1000=1100)
    }

    @Test
    fun entitySurvivesWhenProviderFreshnessNotConfigured() = runBlocking {
        val cache = freshCache()
        val e = entity("42")
        cache.putEntity(e, nowEpochMillis = 100)
        assertNotNull(cache.getEntity(e.id, nowEpochMillis = 99_999_999))
    }

    @Test
    fun assetRoundTrip() = runBlocking {
        val cache = freshCache()
        val a = asset("poster-1")
        cache.putAsset(a, nowEpochMillis = 1000)
        assertEquals(a, cache.getAsset(a.id, nowEpochMillis = 1000))
    }

    @Test
    fun defaultDeniedAssetsAreNotReturnedForAnyUse() = runBlocking {
        val cache = freshCache()
        val a = asset("poster-1") // UNKNOWN status, empty permittedUses
        cache.putAsset(a)
        assertNull(cache.getAssetForUse(a.id, MediaUse.REMOTE_DISPLAY, nowEpochMillis = 1000))
        assertNull(cache.getAssetForUse(a.id, MediaUse.DISK_CACHE, nowEpochMillis = 1000))
        assertNull(cache.getAssetForUse(a.id, MediaUse.WIDGET_PERSISTENCE, nowEpochMillis = 1000))
        assertNull(cache.getAssetForUse(a.id, MediaUse.OFFLINE_DOWNLOAD, nowEpochMillis = 1000))
    }

    @Test
    fun verifiedAssetIsReturnedForPermittedUseOnly() = runBlocking {
        val cache = freshCache()
        val display = asset("poster-1", reviewStatus = RightsReviewStatus.VERIFIED, use = MediaUse.REMOTE_DISPLAY)
        cache.putAsset(display)
        // Permitted use -> returned.
        assertEquals(
            display,
            cache.getAssetForUse(display.id, MediaUse.REMOTE_DISPLAY, nowEpochMillis = 1000)
        )
        // Non-permitted use -> denied.
        assertNull(cache.getAssetForUse(display.id, MediaUse.DISK_CACHE, nowEpochMillis = 1000))
        assertNull(cache.getAssetForUse(display.id, MediaUse.OFFLINE_DOWNLOAD, nowEpochMillis = 1000))
    }

    @Test
    fun assetExpiresAtIsHonored() = runBlocking {
        val cache = freshCache()
        val a = asset("poster-1", reviewStatus = RightsReviewStatus.VERIFIED, use = MediaUse.REMOTE_DISPLAY, expiresAt = 5_000L)
        cache.putAsset(a, nowEpochMillis = 1000)
        assertNotNull(cache.getAssetForUse(a.id, MediaUse.REMOTE_DISPLAY, nowEpochMillis = 4_999))
        assertNull(cache.getAssetForUse(a.id, MediaUse.REMOTE_DISPLAY, nowEpochMillis = 5_000))
    }

    @Test
    fun providerFreshnessTracking() = runBlocking {
        val cache = freshCache()
        assertFalse(cache.isProviderFresh(kitsu, nowEpochMillis = 100))
        cache.setProviderFreshUntil(kitsu, freshUntilEpochMillis = 2_000L)
        assertTrue(cache.isProviderFresh(kitsu, nowEpochMillis = 100))
        assertTrue(cache.isProviderFresh(kitsu, nowEpochMillis = 1_999))
        assertFalse(cache.isProviderFresh(kitsu, nowEpochMillis = 2_000))
    }

    @Test
    fun invalidateProviderRemovesOnlyThatProvidersEntries() = runBlocking {
        val cache = freshCache()
        cache.putEntity(entity("1", kitsu), nowEpochMillis = 100)
        cache.putEntity(entity("1", commons), nowEpochMillis = 100)
        cache.putAsset(asset("a", kitsu), nowEpochMillis = 100)
        cache.putAsset(asset("a", commons), nowEpochMillis = 100)

        cache.invalidateProvider(kitsu)

        assertNull(cache.getEntity(entity("1", kitsu).id, nowEpochMillis = 100))
        assertNotNull(cache.getEntity(entity("1", commons).id, nowEpochMillis = 100))
        assertNull(cache.getAssetForUse(asset("a", kitsu).id, MediaUse.REMOTE_DISPLAY, nowEpochMillis = 100))
        assertNotNull(cache.getAsset(asset("a", commons).id, nowEpochMillis = 100))
    }

    @Test
    fun boundedSizeEvictsEldestEntries() = runBlocking {
        val cache = freshCache(maxSize = 2)
        cache.putEntity(entity("1"), nowEpochMillis = 100)
        cache.putEntity(entity("2"), nowEpochMillis = 200)
        cache.putEntity(entity("3"), nowEpochMillis = 300)

        assertEquals(2, cache.size())
        assertNull(cache.getEntity(entity("1").id, nowEpochMillis = 1000)) // eldest evicted
        assertNotNull(cache.getEntity(entity("2").id, nowEpochMillis = 1000))
        assertNotNull(cache.getEntity(entity("3").id, nowEpochMillis = 1000))
    }

    @Test
    fun evictExpiredRemovesExpiredEntries() = runBlocking {
        val cache = freshCache()
        cache.setProviderFreshUntil(kitsu, freshUntilEpochMillis = 1_000L)
        cache.putEntity(entity("1"), nowEpochMillis = 100)
        cache.putEntity(entity("2"), nowEpochMillis = 100)
        assertEquals(2, cache.evictExpired(nowEpochMillis = 2_000)) // both past TTL (100+1000=1100)
        assertEquals(0, cache.size())
    }

    @Test
    fun providerQualifiedIdsAreDistinctAcrossProviders() = runBlocking {
        val cache = freshCache()
        cache.putEntity(entity("42", kitsu), nowEpochMillis = 100)
        cache.putEntity(entity("42", commons), nowEpochMillis = 100)
        assertEquals(2, cache.entityCount())
        assertNotNull(cache.getEntity(entity("42", kitsu).id, nowEpochMillis = 100))
        assertNotNull(cache.getEntity(entity("42", commons).id, nowEpochMillis = 100))
    }

    @Test
    fun corruptCacheDoesNotCrashAndRecovers() = runBlocking {
        val storage = InMemoryCacheStorage()
        storage.write("normalized_cache_v1", "{ not valid json {{{")
        val cache = NormalizedCache(storage)
        assertEquals(0, cache.size())
        // Still usable after corruption.
        cache.putEntity(entity("1"), nowEpochMillis = 100)
        assertNotNull(cache.getEntity(entity("1").id, nowEpochMillis = 100))
    }

    @Test
    fun clearRemovesAllEntries() = runBlocking {
        val cache = freshCache()
        cache.putEntity(entity("1"), nowEpochMillis = 100)
        cache.putAsset(asset("a"), nowEpochMillis = 100)
        assertEquals(2, cache.size())
        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.getEntity(entity("1").id, nowEpochMillis = 100))
    }
}
