package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONException
import java.io.IOException

/**
 * Kitsu implementation of the [ContentProvider] contract.
 *
 * Reuses KitsuRepository's HTTP client ([UrlConnectionKitsuClient]), endpoint construction,
 * parsing, retry policy, Retry-After handling and request deduplication. It does not open a
 * second HTTP path and preserves every existing legacy KitsuRepository method and behaviour.
 */
class KitsuContentProvider internal constructor(
    private val httpClient: KitsuHttpClient = KitsuRepository.UrlConnectionKitsuClient,
    private val waitBeforeRetry: suspend (Long) -> Unit = { delay(it) }
) : ContentProvider {

    override val identity: ProviderIdentity = KITSU_PROVIDER

    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        entityKinds = setOf(ContentEntityKind.ANIME),
        mediaKinds = setOf(MediaKind.POSTER, MediaKind.COVER, MediaKind.VIDEO_LINK),
        // Kitsu media rights are unreviewed: all uses are default-denied until reviewed.
        permittedMediaUses = emptySet(),
        cursorStrategies = setOf(ProviderCursorStrategy.OFFSET),
        supportsSearch = true,
        supportsDiscovery = true,
        attributionRequirements = setOf(AttributionRequirement.SOURCE_LINK)
    )

    override suspend fun fetch(request: DiscoveryRequest): ProviderPage {
        // Reject cursors belonging to another provider before any network work.
        val requestCursor = request.cursorFor(identity.id)

        // Reject cursor strategies Kitsu does not support. Never silently restart pagination
        // when an unsupported cursor type is supplied.
        val offsetCursor = when (val cursor = requestCursor) {
            null -> null
            is ProviderCursor.Offset -> cursor
            else -> throw IllegalArgumentException(
                "Kitsu does not support the ${cursor::class.simpleName} cursor strategy."
            )
        }
        // Reject invalid Kitsu cursor limits: Kitsu caps page size at PAGE_SIZE.
        offsetCursor?.takeIf { it.limit > KitsuRepository.PAGE_SIZE }?.let {
            throw IllegalArgumentException(
                "Kitsu cursor limit ${it.limit} exceeds the maximum page size of ${KitsuRepository.PAGE_SIZE}."
            )
        }

        val pageSize = (offsetCursor?.limit ?: request.pageSizeHint ?: KitsuRepository.PAGE_SIZE)
            .coerceIn(1, KitsuRepository.PAGE_SIZE)
        val offset = offsetCursor?.offset ?: 0
        val query = request.query.orEmpty()
        // KitsuRepository.endpoint() owns the sort translation: it converts the literal "recent"
        // to "-startDate". Pass the literal value so recent discovery uses the recent sort order.
        val sort = when (request.filters["sort"]) {
            "recent" -> "recent"
            else -> "popularityRank"
        }

        val url = KitsuRepository.endpoint(query, sort, offset, pageSize)

        return try {
            val response = KitsuRepository.requestWithRetry(url, httpClient, waitBeforeRetry = waitBeforeRetry)
            println("DEBUG_KITSU_FETCH url=$url status=${response.statusCode} bodyLen=${response.body.length}")
            if (response.statusCode !in 200..299) {
                buildErrorPage(classifyStatus(response.statusCode, response.retryAfterMillis), pageSize)
            } else {
                buildSuccessPage(response, offset, pageSize)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exhausted: KitsuRetryExhaustedException) {
            buildErrorPage(classifyExhausted(exhausted), pageSize)
        } catch (error: IOException) {
            buildErrorPage(networkError(), pageSize)
        } catch (error: Exception) {
            println("DEBUG_KITSU_FETCH_EXCEPTION url=$url error=$error")
            buildErrorPage(parseError(error), pageSize)
        }
    }

    private fun buildSuccessPage(
        response: KitsuHttpResponse,
        offset: Int,
        pageSize: Int
    ): ProviderPage {
        val parsed = KitsuRepository.parsePage(response.body)
        println("DEBUG_KITSU_PARSE items=${parsed.items.size} rawRecordCount=${parsed.rawRecordCount} body=${response.body}")
        val entities = mutableListOf<ContentEntity>()
        val assets = mutableListOf<MediaAsset>()
        for (anime in parsed.items) {
            val record = anime.toNormalizedRecord()
            entities.add(record.entity)
            assets.addAll(record.assets)
        }
        // The next cursor is derived from the raw provider record count, not the number of
        // successfully parsed Anime records (malformed records still consume provider slots).
        val nextCursor = if (parsed.rawRecordCount >= pageSize) {
            ProviderCursor.Offset(identity.id, offset + parsed.rawRecordCount, pageSize)
        } else null
        return ProviderPage(
            entities = entities,
            assets = assets,
            nextCursor = nextCursor,
            freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis()),
            rateLimit = rateLimitMetadata(response)
        )
    }

    private fun buildErrorPage(error: ProviderError, pageSize: Int): ProviderPage =
        ProviderPage(
            entities = emptyList(),
            assets = emptyList(),
            nextCursor = null,
            freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis()),
            error = error
        )

    private fun rateLimitMetadata(response: KitsuHttpResponse): ProviderRateLimitMetadata? =
        response.retryAfterMillis?.let { ProviderRateLimitMetadata(retryAfterMillis = it) }

    private fun classifyStatus(statusCode: Int, retryAfterMillis: Long?): ProviderError {
        val (kind, retryability) = when (statusCode) {
            429 -> ProviderErrorKind.RATE_LIMITED to ProviderRetryability.TRANSIENT
            401, 403 -> ProviderErrorKind.AUTHENTICATION to ProviderRetryability.PERMANENT
            in 400..499 -> ProviderErrorKind.CLIENT to ProviderRetryability.PERMANENT
            in 500..599 -> ProviderErrorKind.SERVER to ProviderRetryability.TRANSIENT
            else -> ProviderErrorKind.UNKNOWN to ProviderRetryability.UNKNOWN
        }
        return ProviderError(
            providerId = identity.id,
            kind = kind,
            message = when (statusCode) {
                429 -> "Kitsu is receiving too many requests. Wait a moment, then retry."
                401, 403 -> "Kitsu rejected the request. Authentication may be required or invalid."
                in 500..599 -> "Kitsu is temporarily unavailable. Please try again later."
                else -> "Kitsu returned error $statusCode."
            },
            retryability = retryability,
            httpStatus = statusCode,
            rateLimit = if (statusCode == 429) {
                ProviderRateLimitMetadata(retryAfterMillis = retryAfterMillis)
            } else null
        )
    }

    private fun classifyExhausted(exhausted: KitsuRetryExhaustedException): ProviderError {
        val cause = exhausted.cause
        return when (cause) {
            is KitsuHttpException -> classifyStatus(cause.statusCode, null)
            is IOException -> ProviderError(
                providerId = identity.id,
                kind = ProviderErrorKind.NETWORK,
                message = cause.message ?: "Kitsu request failed after its bounded retry policy.",
                retryability = ProviderRetryability.TRANSIENT
            )
            null -> ProviderError(
                providerId = identity.id,
                kind = ProviderErrorKind.UNKNOWN,
                message = exhausted.message ?: "Kitsu request failed after its bounded retry policy.",
                retryability = ProviderRetryability.UNKNOWN
            )
            else -> ProviderError(
                providerId = identity.id,
                kind = ProviderErrorKind.UNKNOWN,
                message = exhausted.message ?: "Kitsu request failed after its bounded retry policy.",
                retryability = ProviderRetryability.UNKNOWN
            )
        }
    }

    private fun networkError(): ProviderError = ProviderError(
        providerId = identity.id,
        kind = ProviderErrorKind.NETWORK,
        message = "Could not reach Kitsu. Check your connection and retry.",
        retryability = ProviderRetryability.TRANSIENT
    )

    private fun parseError(error: Exception): ProviderError {
        val kind = if (error is JSONException) ProviderErrorKind.PARSE else ProviderErrorKind.UNKNOWN
        return ProviderError(
            providerId = identity.id,
            kind = kind,
            message = error.message ?: "Failed to parse Kitsu response.",
            retryability = if (kind == ProviderErrorKind.PARSE) ProviderRetryability.PERMANENT
            else ProviderRetryability.UNKNOWN
        )
    }
}
