package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryRepositoryTest {

    @Test
    fun aggregatesSuccessfulPagesFromMultipleProviders() = runBlocking {
        val kitsu = RecordingProvider(KITSU_PROVIDER, pageOfKitsu("1", "2"))
        val commons = RecordingProvider(ProviderIdentity(ProviderId("commons"), "commons"), pageOfCommons("a"))

        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(kitsu)
        repo.registerProvider(commons)

        val result = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        assertEquals(3, result.entities.size)
        assertEquals(2, result.providerPages.size)
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf("1", "2", "a"), result.entities.map { it.externalIds.singleOrNull()?.remoteId })
    }

    @Test
    fun sameTitleFromDifferentProvidersIsDeduplicatedAndExternalIdsMerged() = runBlocking {
        val kitsu = RecordingProvider(
            KITSU_PROVIDER,
            ProviderPage(
                entities = listOf(
                    ContentEntity(
                        id = ContentEntityId("varesa:anime:kitsu:naruto"),
                        kind = ContentEntityKind.ANIME,
                        display = EntityDisplayMetadata(title = "Naruto"),
                        externalIds = setOf(ProviderQualifiedId(ProviderId("kitsu"), "naruto"))
                    )
                ),
                assets = emptyList(),
                nextCursor = null,
                freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis())
            )
        )
        val commons = RecordingProvider(
            ProviderIdentity(ProviderId("commons"), "commons"),
            ProviderPage(
                entities = listOf(
                    ContentEntity(
                        id = ContentEntityId("varesa:anime:commons:naruto"),
                        kind = ContentEntityKind.ANIME,
                        display = EntityDisplayMetadata(title = "naruto"),
                        externalIds = setOf(ProviderQualifiedId(ProviderId("commons"), "c-naruto"))
                    )
                ),
                assets = emptyList(),
                nextCursor = null,
                freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis())
            )
        )

        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(kitsu)
        repo.registerProvider(commons)

        val result = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        // Two providers, same normalized title -> one entity with both external IDs.
        assertEquals(1, result.entities.size)
        val merged = result.entities.single()
        assertEquals("Naruto", merged.display.title)
        assertEquals(2, merged.externalIds.size)
        assertTrue(merged.externalIds.contains(ProviderQualifiedId(ProviderId("kitsu"), "naruto")))
        assertTrue(merged.externalIds.contains(ProviderQualifiedId(ProviderId("commons"), "c-naruto")))
        assertEquals(2, result.providerPages.size)
        assertTrue(result.errors.isEmpty())
    }

    @Test
    fun partialTitleMatchesAreNotAutomaticallyMerged() = runBlocking {
        val kitsu = RecordingProvider(
            KITSU_PROVIDER,
            ProviderPage(
                entities = listOf(
                    ContentEntity(
                        id = ContentEntityId("varesa:anime:kitsu:naruto"),
                        kind = ContentEntityKind.ANIME,
                        display = EntityDisplayMetadata(title = "Naruto"),
                        externalIds = setOf(ProviderQualifiedId(ProviderId("kitsu"), "naruto"))
                    )
                ),
                assets = emptyList(),
                nextCursor = null,
                freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis())
            )
        )
        val commons = RecordingProvider(
            ProviderIdentity(ProviderId("commons"), "commons"),
            ProviderPage(
                entities = listOf(
                    ContentEntity(
                        id = ContentEntityId("varesa:anime:commons:shippuden"),
                        kind = ContentEntityKind.ANIME,
                        display = EntityDisplayMetadata(title = "Naruto Shippuden"),
                        externalIds = setOf(ProviderQualifiedId(ProviderId("commons"), "c-shippuden"))
                    )
                ),
                assets = emptyList(),
                nextCursor = null,
                freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis())
            )
        )

        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(kitsu)
        repo.registerProvider(commons)

        val result = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        // Partial title overlap is only a potential match; the two anime stay separate.
        assertEquals(2, result.entities.size)
        assertEquals(2, result.providerPages.size)
        assertTrue(result.errors.isEmpty())
        assertEquals(
            setOf("varesa:anime:kitsu:naruto", "varesa:anime:commons:shippuden"),
            result.entities.map { it.id.value }.toSet()
        )
        // Neither entity absorbs the other's external ID.
        assertTrue(result.entities.all { it.externalIds.size == 1 })
    }

    @Test
    fun oneProviderErrorDoesNotEraseAnotherProvidersResults() = runBlocking {
        val failing = RecordingProvider(ProviderIdentity(ProviderId("failing"), "failing"), throwOnFetch = RuntimeException("down"))
        val ok = RecordingProvider(ProviderIdentity(ProviderId("ok"), "ok"), pageOfKitsu("9"))

        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(failing)
        repo.registerProvider(ok)

        val result = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        assertEquals(1, result.entities.size)
        assertEquals(1, result.errors.size)
        assertEquals(ProviderErrorKind.UNKNOWN, result.errors[ProviderId("failing")]!!.kind)
        assertEquals("down", result.errors[ProviderId("failing")]!!.message)
        assertEquals(ProviderId("failing"), result.errors[ProviderId("failing")]!!.providerId)
        assertNull(result.errors[ProviderId("ok")])
    }

    @Test
    fun trendingPopularSortIsPassedThroughToAllProviders() = runBlocking {
        val kitsu = RecordingProvider(KITSU_PROVIDER, pageOfKitsu("1", "2"))
        val commons = RecordingProvider(ProviderIdentity(ProviderId("commons"), "commons"), pageOfCommons("a"))

        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(kitsu)
        repo.registerProvider(commons)

        // Trending/popular discovery uses the popularityRank sort filter.
        val result = repo.fetch(
            DiscoveryRequest(
                DiscoveryOperation.DISCOVER,
                query = "",
                filters = mapOf("sort" to "popularityRank")
            )
        )

        assertEquals(3, result.entities.size)
        assertTrue(result.errors.isEmpty())
        // Both providers received the trending sort filter.
        assertEquals(listOf("popularityRank"), kitsu.calls.map { it.filters["sort"] })
        assertEquals(listOf("popularityRank"), commons.calls.map { it.filters["sort"] })
    }

    @Test
    fun concurrentIdenticalRequestsAreDeduplicated() = runBlocking {
        val provider = RecordingProvider(KITSU_PROVIDER, pageOfKitsu("1"), delayMillis = 50)
        val repo = DiscoveryRepository(Dispatchers.Default)
        repo.registerProvider(provider)

        val request = DiscoveryRequest(DiscoveryOperation.SEARCH, query = "Naruto")
        val first = async(start = CoroutineStart.LAZY) { repo.fetch(request) }
        val second = async(start = CoroutineStart.LAZY) { repo.fetch(request) }
        first.start()
        second.start()

        assertEquals(first.await().entities, second.await().entities)
        assertEquals(1, provider.calls.size)
    }

    @Test
    fun sequentialRequestsAreFetchedSeparately() = runBlocking {
        val provider = RecordingProvider(KITSU_PROVIDER, pageOfKitsu("1"))
        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(provider)

        val request = DiscoveryRequest(DiscoveryOperation.SEARCH, query = "Naruto")
        repo.fetch(request)
        repo.fetch(request)

        assertEquals(2, provider.calls.size)
    }

    @Test
    fun concurrentRequestsAreBounded() = runBlocking {
        val provider = RecordingProvider(KITSU_PROVIDER, pageOfKitsu("1"), delayMillis = 50)
        val repo = DiscoveryRepository(Dispatchers.Unconfined, maxConcurrentRequests = 1)
        repo.registerProvider(provider)

        // Two sequential fetches with concurrency 1 still complete (serialized).
        val first = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        val second = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, pageSizeHint = 5))

        assertEquals(1, first.entities.size)
        assertEquals(1, second.entities.size)
        assertEquals(2, provider.calls.size)
    }

    @Test
    fun perProviderRateLimitsArePreserved() = runBlocking {
        val provider = RecordingProvider(
            KITSU_PROVIDER,
            pageOfKitsu("1"),
            rateLimit = ProviderRateLimitMetadata(retryAfterMillis = 1_000L)
        )
        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(provider)

        val result = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        assertEquals(
            ProviderRateLimitMetadata(retryAfterMillis = 1_000L),
            result.rateLimits[KITSU_PROVIDER.id]
        )
    }

    @Test
    fun cancellationPropagatesWithoutSwallowing() = runBlocking {
        val provider = object : ContentProvider {
            override val identity: ProviderIdentity = KITSU_PROVIDER
            override val capabilities: ProviderCapabilities = ProviderCapabilities(
                entityKinds = setOf(ContentEntityKind.ANIME),
                mediaKinds = emptySet(),
                permittedMediaUses = emptySet(),
                cursorStrategies = setOf(ProviderCursorStrategy.OFFSET),
                supportsSearch = false,
                supportsDiscovery = false,
                attributionRequirements = emptySet()
            )
            override suspend fun fetch(request: DiscoveryRequest): ProviderPage =
                withContext(Dispatchers.IO) {
                    throw CancellationException("caller cancelled")
                }
        }
        val repo = DiscoveryRepository(Dispatchers.IO)
        repo.registerProvider(provider)

        var propagated = false
        try {
            repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        } catch (e: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }

    @Test
    fun requestCursorIsPassedThroughToEachProviderUnchanged() = runBlocking {
        val cursor = ProviderCursor.Offset(ProviderId("kitsu"), 20, 20)
        val kitsu = RecordingProvider(KITSU_PROVIDER, pageOfKitsu("1"))
        val commons = RecordingProvider(ProviderIdentity(ProviderId("commons"), "commons"), pageOfCommons("a"))
        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(kitsu)
        repo.registerProvider(commons)

        repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, cursor = cursor))

        assertEquals(1, kitsu.calls.size)
        assertEquals(1, commons.calls.size)
        assertEquals(cursor, kitsu.calls.single().cursor)
        assertEquals(cursor, commons.calls.single().cursor)
    }

    @Test
    fun providerExceptionBecomesSourceScopedErrorPage() = runBlocking {
        val provider = RecordingProvider(KITSU_PROVIDER, throwOnFetch = IllegalArgumentException("bad cursor"))
        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        repo.registerProvider(provider)

        val result = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        assertTrue(result.entities.isEmpty())
        assertEquals(1, result.errors.size)
        assertEquals(ProviderId("kitsu"), result.errors.keys.single())
        assertEquals("bad cursor", result.errors[ProviderId("kitsu")]!!.message)
    }

    @Test
    fun emptyProviderRegistryReturnsEmptyResult() = runBlocking {
        val repo = DiscoveryRepository(Dispatchers.Unconfined)
        val result = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        assertTrue(result.isEmpty)
        assertTrue(result.entities.isEmpty())
        assertTrue(result.providerPages.isEmpty())
    }

    // ---- Test doubles ----

    private data class RecordingProvider(
        override val identity: ProviderIdentity,
        private val page: ProviderPage? = null,
        private val delayMillis: Long = 0,
        private val throwOnFetch: Throwable? = null,
        private val rateLimit: ProviderRateLimitMetadata? = null
    ) : ContentProvider {
        val calls = mutableListOf<DiscoveryRequest>()
        override val capabilities: ProviderCapabilities = ProviderCapabilities(
            entityKinds = setOf(ContentEntityKind.ANIME),
            mediaKinds = emptySet(),
            permittedMediaUses = emptySet(),
            cursorStrategies = setOf(ProviderCursorStrategy.OFFSET),
            supportsSearch = true,
            supportsDiscovery = true,
            attributionRequirements = emptySet()
        )

        override suspend fun fetch(request: DiscoveryRequest): ProviderPage {
            calls += request
            if (delayMillis > 0) withContext(Dispatchers.IO) { kotlinx.coroutines.delay(delayMillis) }
            throwOnFetch?.let { throw it }
            val base = page ?: ProviderPage(
                entities = emptyList(),
                assets = emptyList(),
                nextCursor = null,
                freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis())
            )
            return base.copy(rateLimit = rateLimit)
        }
    }

    private fun pageOfKitsu(vararg ids: String): ProviderPage {
        val entities = ids.map { id ->
            ContentEntity(
                id = ContentEntityId("varesa:anime:kitsu:$id"),
                kind = ContentEntityKind.ANIME,
                display = EntityDisplayMetadata(title = "Title $id"),
                externalIds = setOf(ProviderQualifiedId(ProviderId("kitsu"), id))
            )
        }
        return ProviderPage(
            entities = entities,
            assets = emptyList(),
            nextCursor = null,
            freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis())
        )
    }

    private fun pageOfCommons(vararg ids: String): ProviderPage {
        val entities = ids.map { id ->
            ContentEntity(
                id = ContentEntityId("varesa:anime:commons:$id"),
                kind = ContentEntityKind.ANIME,
                display = EntityDisplayMetadata(title = "Commons $id"),
                externalIds = setOf(ProviderQualifiedId(ProviderId("commons"), id))
            )
        }
        return ProviderPage(
            entities = entities,
            assets = emptyList(),
            nextCursor = null,
            freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis())
        )
    }
}
