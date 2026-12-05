package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/**
 * Wikimedia Commons implementation of the [ContentProvider] contract.
 *
 * Wikimedia Commons is the policy's first candidate for rights-verified media
 * ([DISCOVERY_POLICY.md]). Every asset returned here retains its licence,
 * creator/credit, source page, and attribution data, but usage rights remain
 * default-denied ([MediaPermissions] empty, [RightsReviewStatus.UNKNOWN]) until
 * each asset is individually reviewed. A reachable URL or a returned licence
 * string is not, by itself, a grant of reuse rights.
 *
 * Reuses KitsuRepository's [requestWithRetry] (bounded retries, Retry-After
 * handling, request deduplication) and [UrlConnectionKitsuClient] without
 * opening a second HTTP path or making any internal type public.
 */
class WikimediaCommonsContentProvider internal constructor(
    private val httpClient: KitsuHttpClient = KitsuRepository.UrlConnectionKitsuClient,
    private val waitBeforeRetry: suspend (Long) -> Unit = { delay(it) }
) : ContentProvider {

    override val identity: ProviderIdentity = ProviderIdentity(ProviderId("commons"), "Wikimedia Commons")

    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        entityKinds = setOf(ContentEntityKind.ANIME, ContentEntityKind.GENSHIN_GAME, ContentEntityKind.GENSHIN_CHARACTER),
        mediaKinds = setOf(MediaKind.POSTER, MediaKind.ILLUSTRATION),
        // Default-denied: no use is permitted until each asset is individually reviewed.
        permittedMediaUses = emptySet(),
        cursorStrategies = setOf(ProviderCursorStrategy.OFFSET),
        supportsSearch = true,
        supportsDiscovery = true,
        attributionRequirements = setOf(
            AttributionRequirement.SOURCE_LINK,
            AttributionRequirement.CREATOR,
            AttributionRequirement.CREDIT_TEXT,
            AttributionRequirement.LICENSE
        )
    )

    override suspend fun fetch(request: DiscoveryRequest): ProviderPage {
        val requestCursor = request.cursorFor(identity.id)

        val offsetCursor = when (val cursor = requestCursor) {
            null -> null
            is ProviderCursor.Offset -> cursor
            else -> throw IllegalArgumentException(
                "Wikimedia Commons does not support the ${cursor::class.simpleName} cursor strategy."
            )
        }
        offsetCursor?.takeIf { it.limit > COMMONS_PAGE_SIZE }?.let {
            throw IllegalArgumentException(
                "Wikimedia Commons cursor limit ${it.limit} exceeds the maximum page size of $COMMONS_PAGE_SIZE."
            )
        }

        val pageSize = (offsetCursor?.limit ?: request.pageSizeHint ?: COMMONS_PAGE_SIZE)
            .coerceIn(1, COMMONS_PAGE_SIZE)
        val offset = offsetCursor?.offset ?: 0
        val query = request.query.orEmpty().takeIf { it.isNotBlank() } ?: "anime"
        val entityKind = entityKindForQuery(query, request.entityKinds)

        val url = commonsEndpoint(query, offset, pageSize)

        return try {
            val response = KitsuRepository.requestWithRetry(url, httpClient, waitBeforeRetry = waitBeforeRetry)
            if (response.statusCode !in 200..299) {
                buildErrorPage(classifyStatus(response.statusCode, response.retryAfterMillis), pageSize)
            } else {
                buildSuccessPage(response, offset, pageSize, entityKind)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exhausted: KitsuRetryExhaustedException) {
            buildErrorPage(classifyExhausted(exhausted), pageSize)
        } catch (error: IOException) {
            buildErrorPage(networkError(), pageSize)
        } catch (error: Exception) {
            buildErrorPage(parseError(error), pageSize)
        }
    }

    private fun buildSuccessPage(
        response: KitsuHttpResponse,
        offset: Int,
        pageSize: Int,
        entityKind: ContentEntityKind
    ): ProviderPage {
        val parsed = parsePage(response.body, entityKind)
        val entities = mutableListOf<ContentEntity>()
        val assets = mutableListOf<MediaAsset>()
        for (item in parsed.items) {
            val entity = item.entity
            entities.add(entity)
            assets.addAll(item.assets)
        }
        // Commons search results are unordered; advance by the number of results
        // returned this page. A full page implies more results may exist.
        val nextCursor = if (parsed.items.size >= pageSize) {
            ProviderCursor.Offset(identity.id, offset + parsed.items.size, pageSize)
        } else null
        return ProviderPage(
            entities = entities,
            assets = assets,
            nextCursor = nextCursor,
            freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis()),
            rateLimit = rateLimitMetadata(response)
        )
    }

    /** Determines the entity kind for a Commons query. Honors explicit entityKinds in the request,
     * otherwise infers from the query text. Defaults to ANIME. */
    private fun entityKindForQuery(query: String, entityKinds: Set<ContentEntityKind>): ContentEntityKind {
        if (entityKinds.isNotEmpty()) {
            return entityKinds.first { it != ContentEntityKind.ANIME } ?: ContentEntityKind.ANIME
        }
        val lower = query.lowercase()
        return when {
            lower.contains("genshin") || lower.contains("hoyoverse") || lower.contains("teyvat") ->
                ContentEntityKind.GENSHIN_GAME
            else -> ContentEntityKind.ANIME
        }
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
                429 -> "Wikimedia Commons is receiving too many requests. Wait a moment, then retry."
                401, 403 -> "Wikimedia Commons rejected the request. Authentication may be required or invalid."
                in 500..599 -> "Wikimedia Commons is temporarily unavailable. Please try again later."
                else -> "Wikimedia Commons returned error $statusCode."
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
                message = cause.message ?: "Wikimedia Commons request failed after its bounded retry policy.",
                retryability = ProviderRetryability.TRANSIENT
            )
            null -> ProviderError(
                providerId = identity.id,
                kind = ProviderErrorKind.UNKNOWN,
                message = exhausted.message ?: "Wikimedia Commons request failed after its bounded retry policy.",
                retryability = ProviderRetryability.UNKNOWN
            )
            else -> ProviderError(
                providerId = identity.id,
                kind = ProviderErrorKind.UNKNOWN,
                message = exhausted.message ?: "Wikimedia Commons request failed after its bounded retry policy.",
                retryability = ProviderRetryability.UNKNOWN
            )
        }
    }

    private fun networkError(): ProviderError = ProviderError(
        providerId = identity.id,
        kind = ProviderErrorKind.NETWORK,
        message = "Could not reach Wikimedia Commons. Check your connection and retry.",
        retryability = ProviderRetryability.TRANSIENT
    )

    private fun parseError(error: Exception): ProviderError {
        val kind = if (error is JSONException) ProviderErrorKind.PARSE else ProviderErrorKind.UNKNOWN
        return ProviderError(
            providerId = identity.id,
            kind = kind,
            message = error.message ?: "Failed to parse Wikimedia Commons response.",
            retryability = if (kind == ProviderErrorKind.PARSE) ProviderRetryability.PERMANENT
            else ProviderRetryability.UNKNOWN
        )
    }

    // ---- Commons API parsing ----

    private data class CommonsItem(
        val entity: ContentEntity,
        val assets: List<MediaAsset>
    )

    private fun parsePage(body: String, entityKind: ContentEntityKind): ParsedCommonsPage {
        val root = JSONObject(body)
        val pages = root.optJSONObject("query")?.optJSONObject("pages")
        val items = buildList<CommonsItem>() {
            if (pages != null) {
                val keys = pages.keys()
                while (keys.hasNext()) {
                    val page = pages.getJSONObject(keys.next())
                    val item = parsePageItem(page, entityKind)
                    if (item != null) add(item)
                }
            }
        }
        return ParsedCommonsPage(items, items.size)
    }

    private fun parsePageItem(page: JSONObject, entityKind: ContentEntityKind): CommonsItem? {
        val title = page.optString("title").takeIf { it.isNotBlank() } ?: return null
        val imageInfo = page.optJSONArray("imageinfo") ?: return null
        if (imageInfo.length() == 0) return null
        val info = imageInfo.getJSONObject(0)

        val mediaUrl = info.optString("url").takeIf { it.isNotBlank() }?.let { WebUrl.parseOrNull(it) }
        val thumbUrl = info.optString("thumburl").takeIf { it.isNotBlank() }?.let { WebUrl.parseOrNull(it) }
        val sourceUrl = info.optString("descriptionurl").takeIf { it.isNotBlank() }?.let { WebUrl.parseOrNull(it) }
        if (mediaUrl == null || sourceUrl == null) return null

        val ext = info.optJSONObject("extmetadata")
        val licenceShort = ext?.optJSONObject("LicenseShortName")?.optString("value")?.takeIf { it.isNotBlank() }
        val licenceUrl = ext?.optJSONObject("LicenseUrl")?.optString("value")?.takeIf { it.isNotBlank() }?.let { WebUrl.parseOrNull(it) }
        // Commons extmetadata fields frequently contain raw HTML and HTML entities.
        // Sanitize them before they reach the UI so attribution is never rendered as markup.
        val artist = HtmlSanitizer.sanitize(
            ext?.optJSONObject("Artist")?.optString("value")?.takeIf { it.isNotBlank() }
        )
        val credit = HtmlSanitizer.sanitize(
            ext?.optJSONObject("Credit")?.optString("value")?.takeIf { it.isNotBlank() }
        )
        val description = HtmlSanitizer.sanitize(
            ext?.optJSONObject("ImageDescription")?.optString("value")?.takeIf { it.isNotBlank() }
        )

        val providerId = identity.id
        val remoteId = title
        val entityId = ContentEntityId("varesa:${entityKind.name.lowercase()}:commons:${encodePageId(title)}")
        val externalId = ProviderQualifiedId(providerId, remoteId)

        val entity = ContentEntity(
            id = entityId,
            kind = entityKind,
            display = EntityDisplayMetadata(
                title = artist?.let { "Commons artwork by $it" } ?: title,
                description = description,
                yearLabel = null
            ),
            externalIds = setOf(externalId),
            canonicalUrl = sourceUrl
        )

        val posterAsset = MediaAsset(
            id = ProviderQualifiedId(providerId, "${encodePageId(title)}:poster"),
            entityIds = setOf(entityId),
            kind = MediaKind.POSTER,
            mediaUrl = mediaUrl,
            canonicalSourceUrl = sourceUrl,
            attribution = MediaAttribution(
                creator = artist,
                credit = credit,
                sourceName = identity.displayName
            ),
            license = MediaLicense(name = licenceShort, url = licenceUrl),
            provenance = Provenance(
                status = AiProvenanceStatus.UNKNOWN,
                evidence = licenceShort?.let { "Commons licence: $it" },
                source = externalId,
                reviewedAtEpochMillis = null
            ),
            retrievedAtEpochMillis = null,
            permissions = MediaPermissions() // UNKNOWN / empty: default-denied until reviewed
        )

        val assets = mutableListOf<MediaAsset>(posterAsset)
        // A thumbnail is a distinct rendering of the same work; keep it as an
        // illustration asset only when it differs from the poster URL.
        if (thumbUrl != null && thumbUrl != mediaUrl) {
            assets.add(MediaAsset(
                id = ProviderQualifiedId(providerId, "${encodePageId(title)}:thumb"),
                entityIds = setOf(entityId),
                kind = MediaKind.ILLUSTRATION,
                mediaUrl = thumbUrl,
                canonicalSourceUrl = sourceUrl,
                attribution = posterAsset.attribution,
                license = posterAsset.license,
                provenance = posterAsset.provenance,
                retrievedAtEpochMillis = null,
                permissions = MediaPermissions()
            ))
        }

        return CommonsItem(entity, assets)
    }

    private fun encodePageId(title: String): String =
        title.replace(" ", "_").replace(":", "_")

    // ---- Commons API endpoint ----

    private fun commonsEndpoint(query: String, offset: Int, limit: Int): String {
        val encodedQuery = java.net.URLEncoder.encode(query.trim(), "UTF-8")
        return "https://commons.wikimedia.org/w/api.php?" +
            "action=query" +
            "&format=json" +
            "&generator=search" +
            "&gsrsearch=$encodedQuery" +
            "&gsrnamespace=6" +
            "&gsrlimit=$limit" +
            "&gsroffset=$offset" +
            "&prop=imageinfo" +
            "&iiprop=url|extmetadata" +
            "&iiurlwidth=800"
    }

    companion object {
        /** Wikimedia Commons search `gsrlimit` ceiling used by this client. */
        const val COMMONS_PAGE_SIZE = 50
    }

    /** Raw Commons search result count for this page. */
    private data class ParsedCommonsPage(val items: List<CommonsItem>, val rawRecordCount: Int)
}
