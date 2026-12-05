package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WikimediaCommonsContentProviderTest {

    private val PAGE_TITLE = "File:Anime Girl.svg"

    private val commonsBody = """
        {
          "batchcomplete": "",
          "query": {
            "pages": {
              "5099178": {
                "pageid": 5099178,
                "ns": 6,
                "title": "$PAGE_TITLE",
                "imagerepository": "local",
                "imageinfo": [
                  {
                    "url": "https://upload.wikimedia.org/wikipedia/commons/c/c2/Anime_Girl.svg",
                    "descriptionurl": "https://commons.wikimedia.org/wiki/File:Anime_Girl.svg",
                    "extmetadata": {
                      "LicenseShortName": {"value": "CC BY-SA 4.0"},
                      "LicenseUrl": {"value": "https://creativecommons.org/licenses/by-sa/4.0/"},
                      "Artist": {"value": "Example Artist"},
                      "Credit": {"value": "Example Artist / CC BY-SA 4.0"},
                      "ImageDescription": {"value": "An anime girl illustration."}
                    }
                  }
                ]
              }
            }
          }
        }
    """.trimIndent()

    private val commonsUrlSnippet = "action=query&format=json&generator=search&gsrsearch=anime&gsrnamespace=6&gsrlimit=50&gsroffset=0&prop=imageinfo&iiprop=url|extmetadata&iiurlwidth=800"

    // ---- Test double ---

    private class RecordingCommonsClient : KitsuHttpClient {
        val requestedUrls = mutableListOf<String>()
        var response: KitsuHttpResponse = KitsuHttpResponse(200, "{\"query\":{\"pages\":{}}}", null)
        var throwOnGet: Throwable? = null

        override suspend fun get(url: String): KitsuHttpResponse {
            requestedUrls += url
            throwOnGet?.let { throw it }
            return response
        }
    }

    private fun provider(client: RecordingCommonsClient = RecordingCommonsClient(),
                         waitBeforeRetry: suspend (Long) -> Unit = {}): WikimediaCommonsContentProvider =
        WikimediaCommonsContentProvider(httpClient = client, waitBeforeRetry = waitBeforeRetry)

    private fun okResponse(body: String = commonsBody) = KitsuHttpResponse(200, body, null)

    // ---- fetch success ---

    @Test
    fun fetchSearchReturnsEntityAndAssetsWithAttribution() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse()
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        assertEquals(1, client.requestedUrls.size)
        assertTrue(client.requestedUrls.single().contains(commonsUrlSnippet))
        assertEquals(1, page.entities.size)
        assertEquals(1, page.assets.size) // poster only; thumb matches mediaUrl in this fixture? no—thumb differs
        val entity = page.entities.single()
        assertEquals(ContentEntityId("varesa:anime:commons:File_Anime_Girl.svg"), entity.id)
        assertEquals(ContentEntityKind.ANIME, entity.kind)
        assertEquals("Commons artwork by Example Artist", entity.display.title)
        assertEquals("An anime girl illustration.", entity.display.description)
        assertEquals(setOf(ProviderQualifiedId(ProviderId("commons"), PAGE_TITLE)), entity.externalIds)
        assertEquals("https://commons.wikimedia.org/wiki/File:Anime_Girl.svg", entity.canonicalUrl?.value)

        val asset = page.assets.single()
        assertEquals(ProviderQualifiedId(ProviderId("commons"), "File_Anime_Girl.svg:poster"), asset.id)
        assertEquals(MediaKind.POSTER, asset.kind)
        assertEquals("https://upload.wikimedia.org/wikipedia/commons/c/c2/Anime_Girl.svg", asset.mediaUrl.value)
        assertEquals("Example Artist", asset.attribution.creator)
        assertEquals("Example Artist / CC BY-SA 4.0", asset.attribution.credit)
        assertEquals("Wikimedia Commons", asset.attribution.sourceName)
        assertEquals("CC BY-SA 4.0", asset.license.name)
        assertEquals("https://creativecommons.org/licenses/by-sa/4.0/", asset.license.url?.value)
        assertEquals(AiProvenanceStatus.UNKNOWN, asset.provenance.status)
        assertEquals("Commons licence: CC BY-SA 4.0", asset.provenance.evidence)
        // Default-denied until rights are individually reviewed.
        assertEquals(RightsReviewStatus.UNKNOWN, asset.permissions.reviewStatus)
        assertTrue(asset.permissions.permittedUses.isEmpty())
        assertFalse(asset.permits(MediaUse.REMOTE_DISPLAY, 1000))
        assertFalse(asset.permits(MediaUse.DISK_CACHE, 1000))
    }

    @Test
    fun fetchDiscoveryOperationAlsoReturnsResults() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse()
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.DISCOVER))

        assertEquals(1, page.entities.size)
        assertTrue(client.requestedUrls.single().contains("gsrsearch=anime"))
    }

    @Test
    fun fetchUsesSuppliedQueryAndOffset() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse()
        val repo = provider(client)

        val cursor = ProviderCursor.Offset(ProviderId("commons"), 40, 10)
        repo.fetch(DiscoveryRequest(
            DiscoveryOperation.SEARCH,
            query = "sailor moon",
            cursor = cursor,
            pageSizeHint = 10
        ))

        val url = client.requestedUrls.single()
        assertTrue(url.contains("gsrsearch=sailor+moon"))
        assertTrue(url.contains("gsroffset=40"))
        assertTrue(url.contains("gsrlimit=10"))
    }

    @Test
    fun fetchNextCursorAdvancesOffsetWhenFullPage() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse(commonsBodyWithResults(20))
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(
            DiscoveryOperation.SEARCH,
            query = "anime",
            pageSizeHint = 20
        ))

        assertNotNull(page.nextCursor)
        assertEquals(ProviderId("commons"), page.nextCursor!!.providerId)
        assertEquals(20, (page.nextCursor as ProviderCursor.Offset).offset)
        assertEquals(20, (page.nextCursor as ProviderCursor.Offset).limit)
    }

    @Test
    fun fetchNextCursorIsNullWhenPartialPage() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse(commonsBodyWithResults(3))
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        assertNull(page.nextCursor)
    }

    @Test
    fun fetchNextCursorIsNullWhenEmptyResults() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse("{\"query\":{\"pages\":{}}}")
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        assertTrue(page.entities.isEmpty())
        assertTrue(page.assets.isEmpty())
        assertNull(page.nextCursor)
    }

    // ---- cursor validation ---

    @Test
    fun fetchRejectsForeignCursor() = runBlocking {
        val client = RecordingCommonsClient()
        val repo = provider(client)
        val foreignCursor = ProviderCursor.Offset(ProviderId("kitsu"), 0, 20)
        var threw = false
        try {
            repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, cursor = foreignCursor))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun fetchRejectsContinuationTokenCursor() = runBlocking {
        val client = RecordingCommonsClient()
        val repo = provider(client)
        val tokenCursor = ProviderCursor.ContinuationToken(ProviderId("commons"), "abc")
        var threw = false
        try {
            repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, cursor = tokenCursor))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun fetchRejectsCursorLimitOverMaximum() = runBlocking {
        val client = RecordingCommonsClient()
        val repo = provider(client)
        val oversizedCursor = ProviderCursor.Offset(ProviderId("commons"), 0, 100)
        var threw = false
        try {
            repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, cursor = oversizedCursor))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    // ---- error classification ---

    @Test
    fun fetch429ReturnsRateLimitedErrorAfterBoundedRetries() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = KitsuHttpResponse(429, "{}", "5")
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        assertTrue(page.entities.isEmpty())
        val error = page.error!!
        assertEquals(ProviderId("commons"), error.providerId)
        assertEquals(ProviderErrorKind.RATE_LIMITED, error.kind)
        assertEquals(ProviderRetryability.TRANSIENT, error.retryability)
        assertEquals(429, error.httpStatus)
        // Retries are exhausted, so the response's Retry-After is not propagated.
        assertNull(error.rateLimit?.retryAfterMillis)
        // Bounded retry: 3 attempts total.
        assertEquals(3, client.requestedUrls.size)
    }

    @Test
    fun fetch500ReturnsServerError() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = KitsuHttpResponse(500, "{}", null)
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        val error = page.error!!
        assertEquals(ProviderErrorKind.SERVER, error.kind)
        assertEquals(ProviderRetryability.TRANSIENT, error.retryability)
        assertEquals(500, error.httpStatus)
        assertTrue(error.message.contains("temporarily unavailable"))
        assertEquals(3, client.requestedUrls.size)
    }

    @Test
    fun fetch404ReturnsClientErrorPermanent() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = KitsuHttpResponse(404, "{}", null)
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        val error = page.error!!
        assertEquals(ProviderErrorKind.CLIENT, error.kind)
        assertEquals(ProviderRetryability.PERMANENT, error.retryability)
        assertEquals(404, error.httpStatus)
        // 404 is not retryable, so only a single attempt is made.
        assertEquals(1, client.requestedUrls.size)
    }

    @Test
    fun fetchNetworkErrorReturnsTransientNetworkErrorAfterBoundedRetries() = runBlocking {
        val client = RecordingCommonsClient()
        client.throwOnGet = java.io.IOException("DNS failure")
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        val error = page.error!!
        assertEquals(ProviderErrorKind.NETWORK, error.kind)
        assertEquals(ProviderRetryability.TRANSIENT, error.retryability)
        assertEquals("DNS failure", error.message)
        assertEquals(3, client.requestedUrls.size)
    }

    @Test
    fun fetchInvalidJsonReturnsPermanentParseError() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = KitsuHttpResponse(200, "{not json", null)
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))

        val error = page.error!!
        assertEquals(ProviderErrorKind.PARSE, error.kind)
        assertEquals(ProviderRetryability.PERMANENT, error.retryability)
        assertEquals(1, client.requestedUrls.size) // 200 is not retried
    }

    @Test
    fun fetchCancellationPropagates() = runBlocking {
        val client = RecordingCommonsClient()
        client.throwOnGet = CancellationException("caller cancelled")
        val repo = provider(client)

        var propagated = false
        try {
            repo.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))
        } catch (e: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }

    // ---- capabilities ---

    @Test
    fun capabilitiesDeclareDefaultDeniedRightsAndOffsetPagination() = runBlocking {
        val repo = provider()
        assertEquals(ProviderId("commons"), repo.identity.id)
        assertEquals("Wikimedia Commons", repo.identity.displayName)
        assertTrue(repo.capabilities.entityKinds.contains(ContentEntityKind.ANIME))
        assertTrue(repo.capabilities.mediaKinds.contains(MediaKind.POSTER))
        assertTrue(repo.capabilities.mediaKinds.contains(MediaKind.ILLUSTRATION))
        assertTrue(repo.capabilities.permittedMediaUses.isEmpty()) // default-denied
        assertTrue(repo.capabilities.cursorStrategies.contains(ProviderCursorStrategy.OFFSET))
        assertTrue(repo.capabilities.supportsSearch)
        assertTrue(repo.capabilities.supportsDiscovery)
        assertTrue(repo.capabilities.attributionRequirements.contains(AttributionRequirement.SOURCE_LINK))
        assertTrue(repo.capabilities.attributionRequirements.contains(AttributionRequirement.LICENSE))
    }


    @Test
    fun capabilitiesIncludeGenshinEntityKinds() = runBlocking {
        val repo = provider()
        assertTrue(repo.capabilities.entityKinds.contains(ContentEntityKind.GENSHIN_GAME))
        assertTrue(repo.capabilities.entityKinds.contains(ContentEntityKind.GENSHIN_CHARACTER))
    }

    @Test
    fun fetchGenshinQueryReturnsGenshinGameEntities() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse(genshinBody())
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(
            DiscoveryOperation.SEARCH,
            query = "Genshin Impact"
        ))

        assertEquals(1, page.entities.size)
        val entity = page.entities.single()
        assertEquals(ContentEntityKind.GENSHIN_GAME, entity.kind)
        assertTrue(entity.id.value.contains("varesa:genshin_game:commons:"))
        assertEquals(1, page.assets.size)
    }

    @Test
    fun fetchHonorsExplicitEntityKindsForGenshinCharacter() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse(genshinBody())
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(
            DiscoveryOperation.SEARCH,
            query = "anime",
            entityKinds = setOf(ContentEntityKind.GENSHIN_CHARACTER)
        ))

        assertEquals(1, page.entities.size)
        assertEquals(ContentEntityKind.GENSHIN_CHARACTER, page.entities.single().kind)
    }

    @Test
    fun fetchAnimeQueryDefaultsToAnimeEntities() = runBlocking {
        val client = RecordingCommonsClient()
        client.response = okResponse(commonsBody)
        val repo = provider(client)

        val page = repo.fetch(DiscoveryRequest(
            DiscoveryOperation.SEARCH,
            query = "anime"
        ))

        assertEquals(1, page.entities.size)
        assertEquals(ContentEntityKind.ANIME, page.entities.single().kind)
        assertTrue(page.entities.single().id.value.contains("varesa:anime:commons:"))
    }
    // ---- fixtures ---

    private fun genshinBody(): String = """
      {
        "batchcomplete": "",
        "query": {
          "pages": {
            "12345678": {
              "pageid": 12345678,
              "ns": 6,
              "title": "File:Genshin Impact logo.png",
              "imagerepository": "local",
              "imageinfo": [
                {
                  "url": "https://upload.wikimedia.org/wikipedia/commons/1/12/Genshin_Impact_logo.png",
                  "descriptionurl": "https://commons.wikimedia.org/wiki/File:Genshin_Impact_logo.png",
                  "extmetadata": {
                    "LicenseShortName": {"value": "CC BY-SA 4.0"},
                    "LicenseUrl": {"value": "https://creativecommons.org/licenses/by-sa/4.0/"},
                    "Artist": {"value": "HoYoverse"},
                    "Credit": {"value": "HoYoverse / CC BY-SA 4.0"},
                    "ImageDescription": {"value": "Genshin Impact official logo."}
                  }
                }
              ]
            }
          }
        }
      }
    """.trimIndent()

    private fun commonsBodyWithResults(count: Int): String {
        val pages = buildList<String> {
            for (i in 1..count) {
                add("""
                  "${PAGE_TITLE}$i": {
                    "pageid": $i,
                    "ns": 6,
                    "title": "$PAGE_TITLE$i",
                    "imageinfo": [
                      {
                        "url": "https://upload.wikimedia.org/wikipedia/commons/a/a${i % 10}/File${i}.svg",
                        "descriptionurl": "https://commons.wikimedia.org/wiki/File:File${i}.svg",
                        "extmetadata": {}
                      }
                    ]
                  }
                """.trimIndent())
            }
        }
        return "{\"batchcomplete\":\"\",\"query\":{\"pages\":{${pages.joinToString(",")}}}}"
    }
}
