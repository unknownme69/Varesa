package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KitsuContentProviderTest {

    @Test
    fun supportsAnimeSearchAndDiscoverWithProviderIdentity() = runBlocking {
        val provider = KitsuContentProvider(SequenceClient(KitsuHttpResponse(200, "{\"data\":[]}")))

        assertEquals(KITSU_PROVIDER, provider.identity)
        assertTrue(provider.capabilities.supportsSearch)
        assertTrue(provider.capabilities.supportsDiscovery)
        assertEquals(setOf(ContentEntityKind.ANIME), provider.capabilities.entityKinds)
        assertEquals(setOf(MediaKind.POSTER, MediaKind.COVER, MediaKind.VIDEO_LINK), provider.capabilities.mediaKinds)
        assertEquals(setOf(ProviderCursorStrategy.OFFSET), provider.capabilities.cursorStrategies)
        assertTrue(provider.capabilities.permittedMediaUses.isEmpty())
        assertEquals(setOf(AttributionRequirement.SOURCE_LINK), provider.capabilities.attributionRequirements)
    }

    @Test
    fun discoverReturnsPopularSortAndNextCursorFromRawRecordCount() = runBlocking {
        val waits = mutableListOf<Long>()
        val firstBody = """{"data":[${(1..20).joinToString(",") { record(it.toString()) }}}"""
        val secondBody = """{"data":[${record("21")}]}"""
        val client = SequenceClient(
            KitsuHttpResponse(200, firstBody),
            KitsuHttpResponse(200, secondBody)
        )
        val provider = KitsuContentProvider(client, waitBeforeRetry = { waits += it })

        val first = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertEquals(20, first.entities.size)
        assertNotNull(first.nextCursor)
        val firstCursor = first.nextCursor as ProviderCursor.Offset
        assertEquals(20, firstCursor.offset)
        assertEquals(20, firstCursor.limit)
        assertTrue(client.urls.first().contains("sort=popularityRank"))
        assertTrue(client.urls.first().contains("page%5Boffset%5D=0"))
        assertTrue(client.urls.first().contains("page%5Blimit%5D=20"))

        val second = provider.fetch(
            DiscoveryRequest(DiscoveryOperation.DISCOVER, cursor = first.nextCursor)
        )
        assertEquals(1, second.entities.size)
        assertEquals("21", second.entities.single().externalIds.single().remoteId)
        assertTrue(client.urls.last().contains("page%5Boffset%5D=20"))
        assertNull(second.nextCursor)
    }

    @Test
    fun searchAppliesTextFilterAndPreservesProviderQualifiedIds() = runBlocking {
        val client = SequenceClient(KitsuHttpResponse(200, """{"data":[${record("42")}]}"""))
        val provider = KitsuContentProvider(client)

        val page = provider.fetch(
            DiscoveryRequest(DiscoveryOperation.SEARCH, query = "Cowboy Bebop")
        )

        assertEquals(1, page.entities.size)
        val entity = page.entities.single()
        assertEquals(ContentEntityKind.ANIME, entity.kind)
        assertEquals(
            setOf(ProviderQualifiedId(ProviderId("kitsu"), "42")),
            entity.externalIds
        )
        assertTrue(client.urls.first().contains("filter%5Btext%5D=Cowboy+Bebop"))
    }

    @Test
    fun pageSizeHintIsHonoredAndNeverExceedsTwenty() = runBlocking {
        // Explicit hint smaller than the cap is honored.
        val smallClient = SequenceClient(KitsuHttpResponse(200, """{"data":[${record("1")}]}"""))
        val small = KitsuContentProvider(smallClient)
        small.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, pageSizeHint = 5))
        assertTrue(smallClient.urls.first().contains("page%5Blimit%5D=5"))

        // A hint above the cap is clamped to 20, never exceeding Kitsu's maximum.
        val cappedClient = SequenceClient(
            KitsuHttpResponse(200, """{"data":[${(1..20).joinToString(",") { record(it.toString()) }}}""")
        )
        val capped = KitsuContentProvider(cappedClient)
        capped.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, pageSizeHint = 100))
        assertTrue(cappedClient.urls.first().contains("page%5Blimit%5D=20"))
        assertFalse(cappedClient.urls.first().contains("page%5Blimit%5D=100"))

        // No hint defaults to 20.
        val defaultsClient = SequenceClient(
            KitsuHttpResponse(200, """{"data":[${(1..20).joinToString(",") { record(it.toString()) }}}""")
        )
        val defaults = KitsuContentProvider(defaultsClient)
        defaults.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertTrue(defaultsClient.urls.first().contains("page%5Blimit%5D=20"))
    }

    @Test
    fun recentSortIsHonored() = runBlocking {
        val client = SequenceClient(KitsuHttpResponse(200, "{\"data\":[]}"))
        val provider = KitsuContentProvider(client)
        provider.fetch(
            DiscoveryRequest(DiscoveryOperation.DISCOVER, filters = mapOf("sort" to "recent"))
        )
        assertTrue(client.urls.first().contains("sort=-startDate"))
    }

    @Test
    fun malformedRecordsStillConsumeProviderSlotsForCursor() = runBlocking {
        // 20 raw records, one malformed ({} -> skipped), 19 parsed. Cursor advances by raw count.
        val firstBody = """{"data":[${(1..20).joinToString(",") { id -> if (id == 7) "{}" else record(id.toString()) }}}}"""
        val client = SequenceClient(KitsuHttpResponse(200, firstBody))
        val provider = KitsuContentProvider(client)

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertEquals(19, page.entities.size)
        assertNotNull(page.nextCursor)
        val cursor = page.nextCursor as ProviderCursor.Offset
        assertEquals(20, cursor.offset)
    }

    @Test
    fun malformedJsonIsClassifiedAsParseError() = runBlocking {
        val client = SequenceClient(KitsuHttpResponse(200, "{ malformed JSON"))
        val provider = KitsuContentProvider(client)

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertNotNull(page.error)
        assertEquals(ProviderErrorKind.PARSE, page.error!!.kind)
        assertEquals(ProviderRetryability.PERMANENT, page.error.retryability)
        assertEquals(ProviderId("kitsu"), page.error.providerId)
        assertTrue(page.entities.isEmpty())
        assertNull(page.nextCursor)
    }

    @Test
    fun rateLimitedResponseRetriesAndRespectsRetryAfter() = runBlocking {
        val waits = mutableListOf<Long>()
        val client = SequenceClient(
            KitsuHttpResponse(429, "rate limited", retryAfter = "2"),
            KitsuHttpResponse(200, """{"data":[${record("1")}]}""")
        )
        val provider = KitsuContentProvider(client, waitBeforeRetry = { waits += it })

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertEquals(1, page.entities.size)
        assertEquals(listOf(2_000L), waits)
        assertNull(page.error)
    }

    @Test
    fun exhaustedRateLimitIsReturnedAsRateLimitedError() = runBlocking {
        val client = SequenceClient(
            KitsuHttpResponse(429, "rate limited", retryAfter = "1"),
            KitsuHttpResponse(429, "rate limited", retryAfter = "1"),
            KitsuHttpResponse(429, "rate limited", retryAfter = "1")
        )
        val provider = KitsuContentProvider(client, waitBeforeRetry = {})

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, pageSizeHint = 1))
        assertNotNull(page.error)
        assertEquals(ProviderErrorKind.RATE_LIMITED, page.error!!.kind)
        assertEquals(ProviderRetryability.TRANSIENT, page.error.retryability)
        assertEquals(429, page.error.httpStatus)
    }

    @Test
    fun clientErrorIsClassifiedAsClientAndPermanent() = runBlocking {
        val client = SequenceClient(KitsuHttpResponse(400, "bad request"))
        val provider = KitsuContentProvider(client, waitBeforeRetry = {})

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertNotNull(page.error)
        assertEquals(ProviderErrorKind.CLIENT, page.error!!.kind)
        assertEquals(ProviderRetryability.PERMANENT, page.error.retryability)
        assertEquals(400, page.error.httpStatus)
    }

    @Test
    fun http401IsClassifiedAsAuthenticationError() = runBlocking {
        val client = SequenceClient(KitsuHttpResponse(401, "unauthorized"))
        val provider = KitsuContentProvider(client, waitBeforeRetry = {})

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertNotNull(page.error)
        assertEquals(ProviderErrorKind.AUTHENTICATION, page.error!!.kind)
        assertEquals(ProviderRetryability.PERMANENT, page.error.retryability)
        assertEquals(401, page.error.httpStatus)
        assertEquals("Kitsu rejected the request. Authentication may be required or invalid.", page.error!!.message)
    }

    @Test
    fun http403IsClassifiedAsAuthenticationError() = runBlocking {
        val client = SequenceClient(KitsuHttpResponse(403, "forbidden"))
        val provider = KitsuContentProvider(client, waitBeforeRetry = {})

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertNotNull(page.error)
        assertEquals(ProviderErrorKind.AUTHENTICATION, page.error!!.kind)
        assertEquals(ProviderRetryability.PERMANENT, page.error.retryability)
        assertEquals(403, page.error.httpStatus)
        assertEquals("Kitsu rejected the request. Authentication may be required or invalid.", page.error!!.message)
    }

    @Test
    fun serverErrorIsClassifiedAsServerAndTransient() = runBlocking {
        val client = SequenceClient(
            KitsuHttpResponse(503, "temporary"),
            KitsuHttpResponse(503, "temporary"),
            KitsuHttpResponse(503, "temporary")
        )
        val provider = KitsuContentProvider(client, waitBeforeRetry = {})

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertNotNull(page.error)
        assertEquals(ProviderErrorKind.SERVER, page.error!!.kind)
        assertEquals(ProviderRetryability.TRANSIENT, page.error.retryability)
        assertEquals(503, page.error.httpStatus)
    }

    @Test
    fun networkFailureIsClassifiedAsNetworkAndTransient() = runBlocking {
        val client = object : KitsuHttpClient {
            override suspend fun get(url: String): KitsuHttpResponse =
                throw java.io.IOException("network unavailable")
        }
        val provider = KitsuContentProvider(client, waitBeforeRetry = {})

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertNotNull(page.error)
        assertEquals(ProviderErrorKind.NETWORK, page.error!!.kind)
        assertEquals(ProviderRetryability.TRANSIENT, page.error.retryability)
        assertNull(page.error.httpStatus)
    }

    @Test
    fun cursorBelongingToAnotherProviderIsRejected() = runBlocking {
        val provider = KitsuContentProvider(SequenceClient(KitsuHttpResponse(200, "{\"data\":[]}")))
        val foreignCursor = ProviderCursor.Offset(ProviderId("commons"), 0, 20)

        var thrown = false
        try {
            provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, cursor = foreignCursor))
        } catch (_: IllegalArgumentException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun invalidKitsuCursorLimitIsRejected() = runBlocking {
        val provider = KitsuContentProvider(SequenceClient(KitsuHttpResponse(200, "{\"data\":[]}")))
        val oversizedCursor = ProviderCursor.Offset(ProviderId("kitsu"), 0, 100)

        var thrown = false
        try {
            provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, cursor = oversizedCursor))
        } catch (_: IllegalArgumentException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun unsupportedKitsuCursorStrategyIsRejected() = runBlocking {
        val provider = KitsuContentProvider(SequenceClient(KitsuHttpResponse(200, "{\"data\":[]}")))
        val unsupportedCursors = listOf(
            ProviderCursor.ContinuationToken(ProviderId("kitsu"), "opaque-token"),
            ProviderCursor.PageToken(ProviderId("kitsu"), "page-token")
        )
        for (cursor in unsupportedCursors) {
            var thrown = false
            try {
                provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER, cursor = cursor))
            } catch (_: IllegalArgumentException) {
                thrown = true
            }
            assertTrue(thrown)
        }
    }

    @Test
    fun normalizationPreservesProviderQualifiedIdsAndMultipleAssets() = runBlocking {
        val body = """
            {"data":[{
              "id":"42","type":"anime",
              "attributes":{"canonicalTitle":"Test Anime","slug":"test-anime","synopsis":"Synopsis",
                "startDate":"2024-01-01","youtubeVideoId":"abc123",
                "posterImage":{"medium":"https://images.example/poster.jpg"},
                "coverImage":{"large":"https://images.example/cover.jpg"}}]
            }}
        """.trimIndent()
        val client = SequenceClient(KitsuHttpResponse(200, body))
        val provider = KitsuContentProvider(client)

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "Test Anime"))

        assertEquals(1, page.entities.size)
        val entity = page.entities.single()
        assertEquals("varesa:anime:kitsu:42", entity.id.value)
        assertEquals(setOf(ProviderQualifiedId(ProviderId("kitsu"), "42")), entity.externalIds)
        assertEquals("Test Anime", entity.display.title)
        assertEquals("2024", entity.display.yearLabel)
        assertEquals(3, page.assets.size)
        assertTrue(page.assets.all { entity.id in it.entityIds })
        assertEquals(
            setOf(MediaKind.POSTER, MediaKind.COVER, MediaKind.VIDEO_LINK),
            page.assets.map { it.kind }.toSet()
        )
    }

    @Test
    fun kitsuMediaRightsAreDefaultDeniedWithUnknownPermissions() = runBlocking {
        val body = """{"data":[${fullRecord("1")}]}"""
        val client = SequenceClient(KitsuHttpResponse(200, body))
        val provider = KitsuContentProvider(client)

        val page = provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        assertEquals(3, page.assets.size)
        page.assets.forEach { asset ->
            assertEquals(RightsReviewStatus.UNKNOWN, asset.permissions.reviewStatus)
            assertTrue(asset.permissions.permittedUses.isEmpty())
            assertFalse(asset.permits(MediaUse.REMOTE_DISPLAY, 100))
            assertFalse(asset.permits(MediaUse.DISK_CACHE, 100))
            assertFalse(asset.permits(MediaUse.WIDGET_PERSISTENCE, 100))
            assertFalse(asset.permits(MediaUse.OFFLINE_DOWNLOAD, 100))
        }
    }

    @Test
    fun cancellationPropagatesWithoutConversionToProviderError() = runBlocking {
        val client = object : KitsuHttpClient {
            override suspend fun get(url: String): KitsuHttpResponse =
                throw CancellationException("caller cancelled")
        }
        val provider = KitsuContentProvider(client, waitBeforeRetry = {})

        var propagated = false
        try {
            provider.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))
        } catch (_: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }

    // ---- Test helpers ----

    private fun record(id: String): String =
        """{"id":"$id","type":"anime","attributes":{"canonicalTitle":"Title $id"}}"""

    private fun fullRecord(id: String): String =
        """{"id":"$id","type":"anime","attributes":{"canonicalTitle":"Title $id","slug":"title-$id","synopsis":"Synopsis","startDate":"2024","posterImage":{"medium":"https://images.example/$id-poster.jpg"},"coverImage":{"large":"https://images.example/$id-cover.jpg"},"youtubeVideoId":"vid$id"}}"""

    private class SequenceClient(vararg responses: KitsuHttpResponse) : KitsuHttpClient {
        private val queuedResponses = ArrayDeque(responses.toList())
        val urls = mutableListOf<String>()

        override suspend fun get(url: String): KitsuHttpResponse {
            urls += url
            return queuedResponses.removeFirst()
        }
    }
}
