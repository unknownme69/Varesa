package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KitsuRepositoryTest {
    @Test
    fun buildsEncodedSearchAndSortRequestsWithProviderPageSizeAndOffsets() {
        val firstPage = KitsuRepository.endpoint("Cowboy Bebop & more", "recent")
        val secondPage = KitsuRepository.endpoint("", "popular", 20)

        assertTrue(firstPage.contains("filter%5Btext%5D=Cowboy+Bebop+%26+more"))
        assertTrue(firstPage.contains("sort=-startDate"))
        assertTrue(firstPage.contains("page%5Blimit%5D=20"))
        assertTrue(firstPage.contains("page%5Boffset%5D=0"))
        assertTrue(secondPage.contains("page%5Blimit%5D=20"))
        assertTrue(secondPage.contains("page%5Boffset%5D=20"))
    }

    @Test
    fun rawProviderCountDrivesNextOffsetWhenSomeRecordsAreMalformed() = runBlocking {
        val firstBody = responseJson((1..20).map { id -> if (id == 7) "{}" else record(id.toString()) })
        val secondBody = responseJson(listOf(record("21")))
        val client = SequenceClient(
            KitsuHttpResponse(200, firstBody),
            KitsuHttpResponse(200, secondBody)
        )

        val first = KitsuRepository.loadPage("", "popular", 0, null, client = client)
        val second = KitsuRepository.loadPage(
            "", "popular", first.nextOffset!!, null,
            existingItems = first.items,
            client = client
        )

        assertEquals(19, first.items.size)
        assertEquals(20, first.nextOffset)
        assertEquals(2, client.urls.size)
        assertTrue(client.urls[0].contains("page%5Boffset%5D=0"))
        assertTrue(client.urls[1].contains("page%5Boffset%5D=20"))
        assertEquals(20, second.items.size)
        assertNull(second.nextOffset)
    }

    @Test
    fun shortAndEmptyPagesStopPagination() = runBlocking {
        val short = KitsuRepository.loadPage(
            "", "popular", 0, null,
            client = SequenceClient(KitsuHttpResponse(200, responseJson(listOf(record("1"), record("2")))))
        )
        val empty = KitsuRepository.loadPage(
            "", "popular", 20, null,
            existingItems = short.items,
            client = SequenceClient(KitsuHttpResponse(200, responseJson(emptyList())))
        )

        assertEquals(2, short.items.size)
        assertNull(short.nextOffset)
        assertEquals(short.items, empty.items)
        assertNull(empty.nextOffset)
    }

    @Test
    fun duplicateIdsAcrossPagesAreRemovedWithoutChangingFirstOccurrenceOrder() = runBlocking {
        val first = listOf(anime("1", "First"), anime("2", "Second"))
        val duplicatePage = listOf(anime("2", "Updated second"), anime("3", "Third"))
        val state = KitsuRepository.loadPage(
            "", "popular", 20, null,
            existingItems = first + anime("1", "Duplicate first"),
            client = SequenceClient(KitsuHttpResponse(200, responseAnime(duplicatePage)))
        )

        assertEquals(listOf("1", "2", "3"), state.items.map { it.id })
        assertEquals("Second", state.items[1].title)
    }

    @Test
    fun failedSubsequentPagePreservesExistingItemsAndRetryOffset() = runBlocking {
        val existing = listOf(anime("1", "Already loaded"))
        val state = KitsuRepository.loadPage(
            "", "popular", 20, cachedItems = listOf(anime("stale", "Old first-page cache")),
            existingItems = existing,
            client = SequenceClient(
                KitsuHttpResponse(503, "temporary"),
                KitsuHttpResponse(503, "temporary"),
                KitsuHttpResponse(503, "temporary")
            ),
            waitBeforeRetry = {}
        )

        assertEquals(existing, state.items)
        assertEquals(20, state.nextOffset)
        assertEquals(20, state.retryOffset)
        assertTrue(state.error.orEmpty().contains("temporarily unavailable"))
    }

    @Test
    fun networkIoFailuresRetryOnlyUpToTheConfiguredLimit() = runBlocking {
        var calls = 0
        val client = KitsuHttpClient {
            calls++
            throw java.io.IOException("network unavailable")
        }
        val cached = listOf(anime("cached", "Cached"))

        val result = KitsuRepository.loadPage(
            "", "popular", 0,
            cachedItems = cached,
            client = client,
            waitBeforeRetry = {}
        )

        assertEquals(KitsuRepository.MAX_ATTEMPTS, calls)
        assertEquals(cached, result.items)
        assertTrue(result.offline)
    }

    @Test
    fun malformedJsonIsNotRetriedAndIsClassifiedAsPermanent() = runBlocking {
        var calls = 0
        val client = KitsuHttpClient {
            calls++
            KitsuHttpResponse(200, "{ malformed JSON")
        }

        val failure = try {
            KitsuRepository.loadPage(
                "", "popular", 0,
                cachedItems = null,
                client = client,
                waitBeforeRetry = {}
            )
            null
        } catch (error: java.io.IOException) {
            error
        }

        assertNotNull(failure)
        assertEquals(1, calls)
        assertEquals(WidgetFailureDisposition.STOP, widgetFailureDisposition(failure!!, 0))
    }

    @Test
    fun firstPageFallsBackToCachedItemsOnNetworkFailure() = runBlocking {
        val cached = listOf(anime("cached", "Cached title"))
        val state = KitsuRepository.loadPage(
            "", "popular", 0,
            cachedItems = cached,
            client = SequenceClient(
                KitsuHttpResponse(500, "temporary"),
                KitsuHttpResponse(500, "temporary"),
                KitsuHttpResponse(500, "temporary")
            ),
            waitBeforeRetry = {}
        )

        assertEquals(cached, state.items)
        assertTrue(state.offline)
        assertTrue(state.error.orEmpty().isNotBlank())
        assertNull(state.nextOffset)
        assertEquals(0, state.retryOffset)
    }

    @Test
    fun successfulFirstPageRefreshReplacesOldItemsInsteadOfAppending() = runBlocking {
        val old = anime("old", "Old cached result")
        val refreshed = anime("new", "Fresh result")
        var saved: List<Anime> = emptyList()
        val state = KitsuRepository.loadPage(
            "new query", "recent", 0,
            cachedItems = listOf(old),
            existingItems = listOf(old),
            client = SequenceClient(KitsuHttpResponse(200, responseAnime(listOf(refreshed)))),
            saveItems = { saved = it }
        )

        assertEquals(listOf("new"), state.items.map { it.id })
        assertEquals(listOf("new"), saved.map { it.id })
    }

    @Test
    fun transientFailuresRetryAtMostThreeTimesAndRespectRetryAfter() = runBlocking {
        var waits = mutableListOf<Long>()
        val client = SequenceClient(
            KitsuHttpResponse(429, "rate limited", retryAfter = "3"),
            KitsuHttpResponse(200, responseJson(listOf(record("1"))))
        )
        val result = KitsuRepository.loadPage(
            "", "popular", 0, null,
            client = client,
            waitBeforeRetry = { waits += it }
        )
        assertEquals(2, client.urls.size)
        assertEquals(listOf(3_000L), waits)
        assertEquals("1", result.items.single().id)

        val failingClient = SequenceClient(
            KitsuHttpResponse(500, "temporary"),
            KitsuHttpResponse(500, "temporary"),
            KitsuHttpResponse(500, "temporary"),
            KitsuHttpResponse(200, responseJson(listOf(record("unexpected"))))
        )
        val fallback = KitsuRepository.loadPage(
            "", "popular", 0,
            cachedItems = listOf(anime("cached", "Cached")),
            client = failingClient,
            waitBeforeRetry = {}
        )
        assertEquals(3, failingClient.urls.size)
        assertEquals("cached", fallback.items.single().id)
    }

    @Test
    fun permanentClientErrorsAreNotRetried() = runBlocking {
        val client = SequenceClient(KitsuHttpResponse(400, "bad request"))
        val state = KitsuRepository.loadPage(
            "", "popular", 0,
            cachedItems = listOf(anime("cached", "Cached")),
            client = client,
            waitBeforeRetry = {}
        )
        assertEquals(1, client.urls.size)
        assertTrue(state.offline)
    }

    @Test
    fun cancellationIsPropagatedWithoutRetry() = runBlocking {
        var calls = 0
        val client = KitsuHttpClient {
            calls++
            throw CancellationException("cancelled")
        }
        var cancelled = false
        try {
            KitsuRepository.loadPage("", "popular", 0, null, client = client, waitBeforeRetry = {})
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(1, calls)
    }

    @Test
    fun overlappingRequestsForTheSamePageShareOneNetworkCall() = runBlocking {
        val requestStarted = CompletableDeferred<Unit>()
        val allowResponse = CompletableDeferred<Unit>()
        var calls = 0
        val client = KitsuHttpClient {
            calls++
            requestStarted.complete(Unit)
            allowResponse.await()
            KitsuHttpResponse(200, responseJson(listOf(record("1"))))
        }
        val first = async { KitsuRepository.loadPage("", "popular", 0, null, client = client) }
        requestStarted.await()
        val second = async { KitsuRepository.loadPage("", "popular", 0, null, client = client) }
        yield()
        allowResponse.complete(Unit)

        assertEquals(first.await().items, second.await().items)
        assertEquals(1, calls)
    }

    @Test
    fun parsesAnimeFieldsAndIncludedGenres() {
        val response = """
            {
              "data": [{
                "id": "1",
                "type": "anime",
                "attributes": {
                  "canonicalTitle": "Cowboy Bebop",
                  "slug": "cowboy-bebop",
                  "synopsis": "A crew travels through space.",
                  "startDate": "1998-04-03",
                  "youtubeVideoId": "abc123xyz00",
                  "posterImage": {"medium": "https://media.kitsu.io/poster.jpg"},
                  "coverImage": {"large": "https://media.kitsu.io/cover.jpg"}
                },
                "relationships": {"genres": {"data": [{"id": "7", "type": "genres"}]}}
              }],
              "included": [{"id": "7", "type": "genres", "attributes": {"name": "Action"}}]
            }
        """.trimIndent()

        val parsedPage = KitsuRepository.parsePage(response)
        val anime = parsedPage.items.single()

        assertEquals(1, parsedPage.rawRecordCount)
        assertEquals("1", anime.id)
        assertEquals("Cowboy Bebop", anime.title)
        assertEquals("1998", anime.year)
        assertEquals(listOf("Action"), anime.genres)
        assertEquals("https://media.kitsu.io/poster.jpg", anime.imageUrl)
        assertEquals("https://media.kitsu.io/cover.jpg", anime.coverUrl)
        assertEquals("https://kitsu.io/anime/cowboy-bebop", anime.canonicalUrl)
        assertEquals("abc123xyz00", anime.videoId)
    }

    @Test
    fun missingDataProducesAnEmptyCatalogue() {
        assertTrue(KitsuRepository.parseResponse("{} ").isEmpty())
        assertEquals(0, KitsuRepository.parsePage("{} ").rawRecordCount)
    }

    @Test
    fun animeRecordsRoundTripThroughOfflineCacheFormat() {
        val item = anime("42", "Varesa's Choice")
        assertEquals(listOf(item), AnimeJsonCodec.decode(AnimeJsonCodec.encode(listOf(item))))
        assertTrue(AnimeJsonCodec.decode("not-json").isEmpty())
    }

    @Test
    fun youtubeSearchUrlAlwaysUsesTheExactRequiredQuery() {
        assertEquals("anime", REQUIRED_YOUTUBE_QUERY)
        assertEquals("https://www.youtube.com/results?search_query=anime", youtubeSearchUrl())
    }

    @Test
    fun genreFilterFallsBackToAllWhenTheSelectedGenreIsNoLongerAvailable() {
        val action = anime("1", "Action title")
        val drama = anime("2", "Drama title").copy(genres = listOf("Drama"))

        assertEquals("All", effectiveGenreFilter("Action", listOf("Drama")))
        assertEquals(listOf(action), filterAnimeByGenre(listOf(action, drama), "Action"))
        assertEquals(listOf(action, drama), filterAnimeByGenre(listOf(action, drama), "All"))
    }

    @Test
    fun searchChangeImmediatelyInvalidatesOldPaginationAndPendingFirstPageDisablesIt() {
        val state = CatalogState(items = listOf(anime("1", "Old result")), nextOffset = 20)

        assertFalse(canLoadMoreCatalog(state, "new query\u0000popular", "old query\u0000popular", false))
        assertFalse(canLoadMoreCatalog(state, "same query\u0000popular", "same query\u0000popular", true))
    }

    @Test
    fun failedFirstPageRefreshPreservesItemsAndDisablesLoadMoreUntilRefreshSucceeds() {
        val shown = listOf(anime("1", "Shown result"))
        val beforeRefresh = CatalogState(items = shown, nextOffset = 20)
        val failed = firstPageLoadFailure(beforeRefresh, "Refresh failed", preserveDisplayedResults = true)

        assertEquals(shown, failed.items)
        assertEquals(20, failed.nextOffset)
        assertEquals(0, failed.retryOffset)
        assertFalse(canLoadMoreCatalog(failed, "query\u0000popular", "query\u0000popular", false))

        val refreshed = CatalogState(items = shown + anime("2", "Next result"), nextOffset = 40)
        assertTrue(canLoadMoreCatalog(refreshed, "query\u0000popular", "query\u0000popular", false))
    }

    @Test
    fun selectedGenreRemainsVisibleWithinTheGenreChipLimit() {
        val items = (1..13).map { index ->
            anime(index.toString(), "Title $index").copy(genres = listOf("Genre $index"))
        }

        val chips = genreChipOptions(items, "Genre 13")

        assertEquals(12, chips.size)
        assertTrue("Genre 13" in chips)
        assertEquals("Genre 13", effectiveGenreFilter("Genre 13", chips))
        assertEquals(listOf(items.last()), filterAnimeByGenre(items, "Genre 13"))
    }

    private fun record(id: String): String =
        """{"id":"$id","type":"anime","attributes":{"canonicalTitle":"Title $id"}}"""

    private fun responseJson(records: List<String>): String = """{"data":[${records.joinToString(",")}]}"""

    private fun responseAnime(records: List<Anime>): String = """{"data":[${records.joinToString(",") { record(it.id) }}]}"""

    private fun anime(id: String, title: String) = Anime(
        id = id,
        title = title,
        description = "A synopsis",
        genres = listOf("Action"),
        year = "2024",
        imageUrl = "https://images.example/$id-poster.jpg",
        coverUrl = "https://images.example/$id-cover.jpg",
        canonicalUrl = "https://kitsu.io/anime/$id"
    )

    private class SequenceClient(vararg responses: KitsuHttpResponse) : KitsuHttpClient {
        private val queuedResponses = ArrayDeque(responses.toList())
        val urls = mutableListOf<String>()

        override suspend fun get(url: String): KitsuHttpResponse {
            urls += url
            return queuedResponses.removeFirst()
        }
    }
}
