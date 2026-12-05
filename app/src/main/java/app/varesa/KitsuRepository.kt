package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** Public Kitsu catalogue reads; no API key or user account is needed. */
object KitsuRepository {
    private const val BASE_URL = "https://kitsu.io/api/edge/anime"
    internal const val PAGE_SIZE = 20
    internal const val MAX_ATTEMPTS = 3
    private const val MAX_RETRY_DELAY_MS = 30_000L
    private val inFlightRequests = ConcurrentHashMap<String, CompletableDeferred<KitsuHttpResponse>>()

    suspend fun fetchAnime(
        query: String,
        sort: String,
        store: VaresaStore,
        offset: Int = 0,
        existingItems: List<Anime> = emptyList()
    ): CatalogState = withContext(Dispatchers.IO) {
        loadPage(
            query = query,
            sort = sort,
            offset = offset,
            cachedItems = if (offset == 0) store.cachedCatalog(query, sort) else null,
            existingItems = existingItems,
            client = UrlConnectionKitsuClient,
            waitBeforeRetry = { delay(it) },
            saveItems = { store.saveCatalog(query, sort, it) }
        )
    }

    internal suspend fun loadPage(
        query: String,
        sort: String,
        offset: Int,
        cachedItems: List<Anime>?,
        existingItems: List<Anime> = emptyList(),
        client: KitsuHttpClient,
        waitBeforeRetry: suspend (Long) -> Unit = { delay(it) },
        saveItems: (List<Anime>) -> Unit = {}
    ): CatalogState {
        require(offset >= 0) { "Page offset cannot be negative." }
        require(offset % PAGE_SIZE == 0) { "Page offset must be a multiple of $PAGE_SIZE." }

        try {
            val response = requestWithRetry(endpoint(query, sort, offset), client, waitBeforeRetry)
            if (response.statusCode !in 200..299) {
                throw KitsuHttpException(response.statusCode, response.errorMessage())
            }

            val page = parsePage(response.body)
            val baseItems = if (offset == 0) emptyList() else existingItems
            val items = deduplicate(baseItems + page.items)
            saveItems(items)
            return CatalogState(
                items = items,
                nextOffset = (offset + page.rawRecordCount).takeIf { page.rawRecordCount >= PAGE_SIZE }
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (offset > 0) {
                return CatalogState(
                    items = deduplicate(existingItems),
                    error = error.message ?: "Could not load more titles. Check your connection and retry.",
                    nextOffset = offset,
                    retryOffset = offset
                )
            }
            if (cachedItems != null) {
                return CatalogState(
                    items = deduplicate(cachedItems),
                    error = error.message ?: "Could not reach Kitsu. Showing the last saved catalogue.",
                    offline = true,
                    retryOffset = 0
                )
            }
            throw IOException(error.message ?: "Could not reach Kitsu. Check your connection and retry.", error)
        }
    }

    internal suspend fun requestWithRetry(
        endpoint: String,
        client: KitsuHttpClient,
        waitBeforeRetry: suspend (Long) -> Unit
    ): KitsuHttpResponse {
        var attempt = 1
        while (true) {
            try {
                val response = requestSingleFlight(endpoint, client)
                if (response.statusCode in 200..299 || !response.isRetryable) {
                    return response
                }
                if (attempt >= MAX_ATTEMPTS) {
                    throw KitsuRetryExhaustedException(
                        KitsuHttpException(response.statusCode, response.errorMessage())
                    )
                }
                waitBeforeRetry(response.retryAfterMillis ?: backoffMillis(attempt))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exhausted: KitsuRetryExhaustedException) {
                throw exhausted
            } catch (error: IOException) {
                if (attempt >= MAX_ATTEMPTS) throw KitsuRetryExhaustedException(error)
                waitBeforeRetry(backoffMillis(attempt))
            }
            attempt++
        }
    }

    private fun backoffMillis(attempt: Int): Long = minOf(500L * (1L shl (attempt - 1)), MAX_RETRY_DELAY_MS)

    internal suspend fun requestSingleFlight(url: String, client: KitsuHttpClient): KitsuHttpResponse {
        while (true) {
            val pending = CompletableDeferred<KitsuHttpResponse>()
            val existing = inFlightRequests.putIfAbsent(url, pending)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (_: SharedRequestCancelledException) {
                    // The original caller left; this active caller can take over the request.
                }
                yield()
                continue
            }

            try {
                val response = client.get(url)
                pending.complete(response)
                return response
            } catch (cancelled: CancellationException) {
                pending.completeExceptionally(SharedRequestCancelledException(cancelled))
                throw cancelled
            } catch (error: Throwable) {
                pending.completeExceptionally(error)
                throw error
            } finally {
                inFlightRequests.remove(url, pending)
            }
        }
    }

    internal fun endpoint(query: String, sort: String, offset: Int = 0, limit: Int = PAGE_SIZE): String {
        val params = mutableListOf(
            "page%5Blimit%5D=$limit",
            "page%5Boffset%5D=$offset",
            "include=genres",
            "sort=${if (sort == "recent") "-startDate" else "popularityRank"}"
        )
        if (query.isNotBlank()) {
            params += "filter%5Btext%5D=${URLEncoder.encode(query.trim(), "UTF-8")}"
        }
        return "$BASE_URL?${params.joinToString("&")}"
    }

    internal fun parseResponse(body: String): List<Anime> = parsePage(body).items

    internal fun parsePage(body: String): ParsedAnimePage {
        val root = JSONObject(body)
        val included = root.optJSONArray("included")
        val genreNamesById = buildMap {
            if (included != null) for (index in 0 until included.length()) {
                val resource = included.optJSONObject(index) ?: continue
                if (resource.optString("type") != "genres") continue
                val name = resource.optJSONObject("attributes")?.optString("name")
                if (!name.isNullOrBlank() && name != "null") put(resource.optString("id"), name)
            }
        }
        val data = root.optJSONArray("data") ?: return ParsedAnimePage(emptyList(), 0)
        val parsedItems = buildList {
            for (index in 0 until data.length()) {
                val item = data.optJSONObject(index) ?: continue
                val attrs = item.optJSONObject("attributes") ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val titles = attrs.optJSONObject("titles")
                val title = attrs.optString("canonicalTitle")
                    .takeIf { it.isNotBlank() && it != "null" }
                    ?: titles?.optString("en")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: titles?.optString("en_jp")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: continue
                val genreData = item.optJSONObject("relationships")
                    ?.optJSONObject("genres")?.optJSONArray("data")
                val genres = mutableListOf<String>()
                if (genreData != null) for (genreIndex in 0 until genreData.length()) {
                    val genreId = genreData.optJSONObject(genreIndex)?.optString("id")
                    if (!genreId.isNullOrBlank()) genreNamesById[genreId]?.let(genres::add)
                }
                val poster = attrs.optJSONObject("posterImage")
                val cover = attrs.optJSONObject("coverImage")
                val startDate = attrs.optString("startDate")
                val year = startDate.takeIf { it.length >= 4 && it != "null" }?.take(4) ?: "Year unknown"
                val slug = attrs.optString("slug").takeIf { it.isNotBlank() && it != "null" } ?: id
                add(
                    Anime(
                        id = id,
                        title = title,
                        description = attrs.optString("synopsis").takeIf { it.isNotBlank() && it != "null" }
                            ?: "No synopsis is available yet.",
                        genres = genres.distinct(),
                        year = year,
                        imageUrl = imageVariant(poster, "medium", "small"),
                        coverUrl = imageVariant(cover, "large", "small"),
                        canonicalUrl = "https://kitsu.io/anime/$slug",
                        videoId = attrs.optString("youtubeVideoId").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                    )
                )
            }
        }
        return ParsedAnimePage(parsedItems, data.length())
    }

    internal fun deduplicate(items: List<Anime>): List<Anime> {
        val seenIds = HashSet<String>()
        return items.filter { it.id.isNotBlank() && seenIds.add(it.id) }
    }

    private fun imageVariant(images: JSONObject?, primary: String, fallback: String): String =
        images?.optString(primary)?.takeIf { it.isNotBlank() && it != "null" }
            ?: images?.optString(fallback)?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()

    private fun KitsuHttpResponse.errorMessage(): String {
        val detail = errorDetail(body)
        return when (statusCode) {
            429 -> "Kitsu is receiving too many requests. Wait a moment, then retry."
            in 500..599 -> "Kitsu is temporarily unavailable. Please try again later."
            else -> detail ?: "Kitsu returned error $statusCode."
        }
    }

    private fun errorDetail(body: String): String? = try {
        val errors = JSONObject(body).optJSONArray("errors")
        errors?.optJSONObject(0)?.optString("detail")?.takeIf { it.isNotBlank() && it != "null" }
    } catch (_: Exception) {
        null
    }

    private val KitsuHttpResponse.isRetryable: Boolean
        get() = statusCode == 429 || statusCode in 500..599

    internal object UrlConnectionKitsuClient : KitsuHttpClient {
        override suspend fun get(url: String): KitsuHttpResponse = withContext(Dispatchers.IO) {
            runInterruptible {
                val connection = URL(url).openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "GET"
                    connection.connectTimeout = 12_000
                    connection.readTimeout = 18_000
                    connection.setRequestProperty("Accept", "application/vnd.api+json")
                    connection.setRequestProperty("User-Agent", "VaresaAndroid/1.0 (anime discovery)")
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    KitsuHttpResponse(status, body, connection.getHeaderField("Retry-After"))
                } finally {
                    connection.disconnect()
                }
            }
        }
    }
}

internal data class ParsedAnimePage(val items: List<Anime>, val rawRecordCount: Int)

internal data class KitsuHttpResponse(
    val statusCode: Int,
    val body: String,
    val retryAfter: String? = null
) {
    val retryAfterMillis: Long?
        get() = retryAfter?.let { value ->
            value.toLongOrNull()?.coerceIn(0L, 30L)?.times(1_000L)
                ?: try {
                    val retryAt = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
                    Duration.between(Instant.now(), retryAt).toMillis().coerceIn(0L, 30_000L)
                } catch (_: Exception) {
                    null
                }
        }
}

internal fun interface KitsuHttpClient {
    suspend fun get(url: String): KitsuHttpResponse
}

internal class KitsuHttpException(val statusCode: Int, message: String) : IOException(message)

internal class KitsuRetryExhaustedException(cause: Throwable) :
    IOException(cause.message ?: "Kitsu request failed after its bounded retry policy.", cause)

private class SharedRequestCancelledException(cause: Throwable) :
    IOException("The shared Kitsu request was cancelled before it completed.", cause)
