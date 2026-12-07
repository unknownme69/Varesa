package app.varesa

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Stable provider namespace. Remote identifiers are never interpreted without one. */
@JvmInline
value class ProviderId(val value: String) {
    init { require(value.isNotBlank()) { "Provider ID must not be blank." } }
}

data class ProviderIdentity(val id: ProviderId, val displayName: String) {
    init { require(displayName.isNotBlank()) { "Provider display name must not be blank." } }
}

/** Equality includes the provider, so two providers may safely use the same remote ID. */
data class ProviderQualifiedId(val providerId: ProviderId, val remoteId: String) {
    init { require(remoteId.isNotBlank()) { "Provider remote ID must not be blank." } }
}

@JvmInline
value class ContentEntityId(val value: String) {
    init { require(value.isNotBlank()) { "Varesa entity ID must not be blank." } }
}

/** Absolute HTTP(S) URL with a host; invalid or non-web URLs cannot enter media records. */
@JvmInline
value class WebUrl(val value: String) {
    init {
        val uri = URI(value)
        val scheme = uri.scheme.orEmpty().lowercase()
        require(uri.isAbsolute && !uri.host.isNullOrBlank() && scheme in setOf("http", "https")) {
            "Media URL must be an absolute HTTP(S) URL."
        }
    }

    companion object {
        fun parseOrNull(value: String): WebUrl? = try { WebUrl(value) } catch (_: Exception) { null }
    }
}

enum class ContentEntityKind { ANIME, GENSHIN_GAME, GENSHIN_CHARACTER }

data class EntityDisplayMetadata(
    val title: String,
    val description: String? = null,
    val alternateTitles: List<String> = emptyList(),
    val yearLabel: String? = null,
    val startYear: Int? = null,
    val endYear: Int? = null
) {
    init { require(title.isNotBlank()) { "Entity title must not be blank." } }
}

enum class EntityRelationshipKind { FRANCHISE, SEQUEL, PREQUEL, ADAPTATION, CHARACTER_IN, RELATED }

data class EntityRelationship(
    val kind: EntityRelationshipKind,
    val relatedEntityId: ContentEntityId,
    val evidence: String? = null
)

data class ContentEntity(
    val id: ContentEntityId,
    val kind: ContentEntityKind,
    val display: EntityDisplayMetadata,
    val genres: List<String> = emptyList(),
    val tags: Set<String> = emptySet(),
    val relationships: Set<EntityRelationship> = emptySet(),
    val externalIds: Set<ProviderQualifiedId> = emptySet(),
    val canonicalUrl: WebUrl? = null
)

enum class MediaKind {
    POSTER, COVER, ILLUSTRATION, PROMOTIONAL_ARTWORK, WALLPAPER,
    SCREENSHOT, ANIME_SCENE, VIDEO_THUMBNAIL, VIDEO_LINK
}

enum class AiProvenanceStatus { AI, NOT_AI, UNKNOWN }

data class Provenance(
    val status: AiProvenanceStatus = AiProvenanceStatus.UNKNOWN,
    val evidence: String? = null,
    val source: ProviderQualifiedId? = null,
    val reviewedAtEpochMillis: Long? = null
) {
    /** A non-UNKNOWN label without evidence and a source is not verified quota provenance. */
    val isVerified: Boolean
        get() = status != AiProvenanceStatus.UNKNOWN && !evidence.isNullOrBlank() && source != null
}

enum class MediaUse {
    REMOTE_DISPLAY, MEMORY_CACHE, DISK_CACHE, WIDGET_PERSISTENCE, OFFLINE_DOWNLOAD, EMBEDDING, REDISTRIBUTION
}

enum class RightsReviewStatus { UNKNOWN, VERIFIED, PROHIBITED }

/** Empty permissions and UNKNOWN status deny all use until item-specific rights are reviewed. */
data class MediaPermissions(
    val reviewStatus: RightsReviewStatus = RightsReviewStatus.UNKNOWN,
    val permittedUses: Set<MediaUse> = emptySet(),
    val validUntilEpochMillis: Long? = null,
    /** Human-readable evidence supporting the approval (licence, attribution, source, etc.). */
    val evidence: String? = null
) {
    fun permits(use: MediaUse, nowEpochMillis: Long): Boolean =
        reviewStatus == RightsReviewStatus.VERIFIED &&
            use in permittedUses &&
            (validUntilEpochMillis == null || nowEpochMillis < validUntilEpochMillis)
}

data class MediaAttribution(
    val creator: String? = null,
    val credit: String? = null,
    val sourceName: String? = null
)

data class MediaLicense(val name: String? = null, val url: WebUrl? = null)

data class MediaAsset(
    val id: ProviderQualifiedId,
    val entityIds: Set<ContentEntityId>,
    val kind: MediaKind,
    /** URL used to retrieve/display the media. */
    val mediaUrl: WebUrl,
    /** Canonical source page/reference; separate from the media file URL. */
    val canonicalSourceUrl: WebUrl,
    val attribution: MediaAttribution = MediaAttribution(),
    val license: MediaLicense = MediaLicense(),
    val provenance: Provenance = Provenance(),
    val retrievedAtEpochMillis: Long?,
    val permissions: MediaPermissions = MediaPermissions(),
    val expiresAtEpochMillis: Long? = null,
    val retentionUntilEpochMillis: Long? = null
) {
    init {
        require(entityIds.isNotEmpty()) { "A media asset must be associated with an entity." }
        require(retrievedAtEpochMillis == null || retrievedAtEpochMillis >= 0) {
            "Retrieval time must be an epoch timestamp when known."
        }
    }

    fun permits(use: MediaUse, nowEpochMillis: Long): Boolean {
        if (!permissions.permits(use, nowEpochMillis)) return false
        if (expiresAtEpochMillis != null && nowEpochMillis >= expiresAtEpochMillis) return false
        val persistentUse = use in setOf(MediaUse.DISK_CACHE, MediaUse.WIDGET_PERSISTENCE, MediaUse.OFFLINE_DOWNLOAD)
        return !persistentUse || retentionUntilEpochMillis == null || nowEpochMillis < retentionUntilEpochMillis
    }
}

enum class ProviderCursorStrategy { OFFSET, CONTINUATION_TOKEN, PAGE_TOKEN }

/** Each cursor carries its provider identity and native pagination strategy. */
sealed interface ProviderCursor {
    val providerId: ProviderId

    data class Offset(
        override val providerId: ProviderId,
        val offset: Int,
        val limit: Int
    ) : ProviderCursor {
        init { require(offset >= 0 && limit > 0) { "Offset cursor requires a non-negative offset and positive limit." } }
    }

    data class ContinuationToken(
        override val providerId: ProviderId,
        val token: String
    ) : ProviderCursor {
        init { require(token.isNotBlank()) { "Continuation token must not be blank." } }
    }

    data class PageToken(
        override val providerId: ProviderId,
        val token: String
    ) : ProviderCursor {
        init { require(token.isNotBlank()) { "Page token must not be blank." } }
    }
}

data class ProviderCapabilities(
    val entityKinds: Set<ContentEntityKind>,
    val mediaKinds: Set<MediaKind>,
    /** Provider-level ceiling only; individual assets still require their own verified permissions. */
    val permittedMediaUses: Set<MediaUse>,
    val cursorStrategies: Set<ProviderCursorStrategy>,
    val supportsSearch: Boolean,
    val supportsDiscovery: Boolean,
    val attributionRequirements: Set<AttributionRequirement>
)

enum class AttributionRequirement { SOURCE_NAME, CREATOR, CREDIT_TEXT, LICENSE, SOURCE_LINK }

enum class DiscoveryOperation { SEARCH, DISCOVER }

data class DiscoveryRequest(
    val operation: DiscoveryOperation,
    val query: String? = null,
    val entityKinds: Set<ContentEntityKind> = emptySet(),
    val cursor: ProviderCursor? = null,
    /** A provider-specific hint, not a global pagination rule. */
    val pageSizeHint: Int? = null,
    val filters: Map<String, String> = emptyMap()
) {
    init { require(pageSizeHint == null || pageSizeHint > 0) { "Page size hint must be positive." } }
}

/** Providers should use this before interpreting a cursor, preventing cross-provider pagination. */
fun DiscoveryRequest.cursorFor(providerId: ProviderId): ProviderCursor? {
    val requestCursor = cursor ?: return null
    require(requestCursor.providerId == providerId) { "Cursor belongs to a different provider." }
    return requestCursor
}

data class ProviderFreshness(
    val retrievedAtEpochMillis: Long,
    val freshUntilEpochMillis: Long? = null
) {
    init { require(retrievedAtEpochMillis >= 0) }
}

data class ProviderRateLimitMetadata(
    val limit: Int? = null,
    val remaining: Int? = null,
    val resetsAtEpochMillis: Long? = null,
    val retryAfterMillis: Long? = null
)

enum class ProviderErrorKind { NETWORK, RATE_LIMITED, AUTHENTICATION, CLIENT, SERVER, PARSE, UNKNOWN }
enum class ProviderRetryability { TRANSIENT, PERMANENT, UNKNOWN }

data class ProviderError(
    val providerId: ProviderId,
    val kind: ProviderErrorKind,
    val message: String,
    val retryability: ProviderRetryability,
    val httpStatus: Int? = null,
    val rateLimit: ProviderRateLimitMetadata? = null
) {
    init { require(message.isNotBlank()) { "Provider error message must not be blank." } }
}

data class ProviderPage(
    val entities: List<ContentEntity>,
    val assets: List<MediaAsset>,
    val nextCursor: ProviderCursor?,
    val freshness: ProviderFreshness,
    val rateLimit: ProviderRateLimitMetadata? = null,
    /** Allows a provider to return partial results together with a source-scoped error. */
    val error: ProviderError? = null
)

/** Implementations must use only cursors belonging to their own identity and propagate cancellation. */
interface ContentProvider {
    val identity: ProviderIdentity
    val capabilities: ProviderCapabilities
    suspend fun fetch(request: DiscoveryRequest): ProviderPage
}

/** Versioned, JSON-safe codec for opaque provider-native cursor variants. */
object ProviderCursorCodec {
    fun encode(cursor: ProviderCursor): String = JSONObject().apply {
        put("version", VERSION)
        put("provider", cursor.providerId.value)
        when (cursor) {
            is ProviderCursor.Offset -> {
                put("strategy", ProviderCursorStrategy.OFFSET.name)
                put("offset", cursor.offset)
                put("limit", cursor.limit)
            }
            is ProviderCursor.ContinuationToken -> {
                put("strategy", ProviderCursorStrategy.CONTINUATION_TOKEN.name)
                put("token", cursor.token)
            }
            is ProviderCursor.PageToken -> {
                put("strategy", ProviderCursorStrategy.PAGE_TOKEN.name)
                put("token", cursor.token)
            }
        }
    }.toString()

    fun decode(json: String): ProviderCursor {
        val value = JSONObject(json)
        require(value.optInt("version", -1) == VERSION) { "Unsupported provider cursor version." }
        val provider = ProviderId(value.getString("provider"))
        return when (ProviderCursorStrategy.valueOf(value.getString("strategy"))) {
            ProviderCursorStrategy.OFFSET -> ProviderCursor.Offset(
                provider, value.getInt("offset"), value.getInt("limit")
            )
            ProviderCursorStrategy.CONTINUATION_TOKEN -> ProviderCursor.ContinuationToken(
                provider, value.getString("token")
            )
            ProviderCursorStrategy.PAGE_TOKEN -> ProviderCursor.PageToken(
                provider, value.getString("token")
            )
        }
    }

    private const val VERSION = 1
}

/** Explicit, additive bridge. It never changes the legacy preference/cache JSON schema. */
data class NormalizedAnimeRecord(val entity: ContentEntity, val assets: List<MediaAsset>)

fun Anime.toNormalizedRecord(provider: ProviderIdentity = KITSU_PROVIDER): NormalizedAnimeRecord {
    val externalId = ProviderQualifiedId(provider.id, id)
    val entityId = ContentEntityId("varesa:anime:${provider.id.value}:${encodeIdentifier(id)}")
    val sourceUrl = WebUrl.parseOrNull(canonicalUrl)
    val entity = ContentEntity(
        id = entityId,
        kind = ContentEntityKind.ANIME,
        display = EntityDisplayMetadata(
            title = title.ifBlank { id },
            description = description,
            yearLabel = year,
            startYear = year.toIntOrNull()
        ),
        genres = genres.toList(),
        externalIds = setOf(externalId),
        canonicalUrl = sourceUrl
    )
    val assets = buildList {
        val posterUrl = WebUrl.parseOrNull(imageUrl)
        val coverMediaUrl = WebUrl.parseOrNull(coverUrl)
        if (posterUrl != null && sourceUrl != null) {
            add(animeAsset(provider, externalId, entityId, "poster", MediaKind.POSTER, posterUrl, sourceUrl))
        }
        if (coverMediaUrl != null && sourceUrl != null && coverMediaUrl != posterUrl) {
            add(animeAsset(provider, externalId, entityId, "cover", MediaKind.COVER, coverMediaUrl, sourceUrl))
        }
        val videoUrl = WebUrl.parseOrNull("https://www.youtube.com/watch?v=${encodeIdentifier(videoId)}")
        if (videoId.isNotBlank() && sourceUrl != null && videoUrl != null) {
            add(
                animeAsset(
                    provider, externalId, entityId, "video:$videoId", MediaKind.VIDEO_LINK,
                    videoUrl, sourceUrl
                )
            )
        }
    }
    return NormalizedAnimeRecord(entity, assets)
}

/**
 * Compatibility conversion only. The legacy Anime type cannot carry per-asset rights;
 * callers must check MediaAsset.permits before using converted media in new discovery flows.
 */
fun ContentEntity.toLegacyAnime(assets: List<MediaAsset> = emptyList()): Anime? {
    if (kind != ContentEntityKind.ANIME) return null
    val kitsuId = externalIds.firstOrNull { it.providerId == KITSU_PROVIDER.id }?.remoteId ?: return null
    val linkedAssets = assets.filter { id in it.entityIds }
    val poster = linkedAssets.firstOrNull { it.kind == MediaKind.POSTER }?.mediaUrl?.value.orEmpty()
    val cover = linkedAssets.firstOrNull { it.kind == MediaKind.COVER }?.mediaUrl?.value.orEmpty()
    val videoId = linkedAssets.firstNotNullOfOrNull { asset ->
        if (asset.kind != MediaKind.VIDEO_LINK) null else youtubeVideoId(asset.mediaUrl.value)
    }.orEmpty()
    return Anime(
        id = kitsuId,
        title = display.title,
        description = display.description.orEmpty(),
        genres = genres.toList(),
        year = display.yearLabel ?: display.startYear?.toString() ?: "Year unknown",
        imageUrl = poster,
        coverUrl = cover,
        canonicalUrl = canonicalUrl?.value.orEmpty(),
        videoId = videoId
    )
}

private fun animeAsset(
    provider: ProviderIdentity,
    externalId: ProviderQualifiedId,
    entityId: ContentEntityId,
    suffix: String,
    kind: MediaKind,
    mediaUrl: WebUrl,
    canonicalUrl: WebUrl
) = MediaAsset(
    id = ProviderQualifiedId(provider.id, "${externalId.remoteId}:$suffix"),
    entityIds = setOf(entityId),
    kind = kind,
    mediaUrl = mediaUrl,
    canonicalSourceUrl = canonicalUrl,
    attribution = MediaAttribution(sourceName = provider.displayName),
    provenance = Provenance(),
    retrievedAtEpochMillis = null,
    permissions = MediaPermissions()
)

private fun encodeIdentifier(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

private fun youtubeVideoId(url: String): String? {
    return try {
        val uri = URI(url)
        if (uri.host != "www.youtube.com" && uri.host != "youtube.com") return null
        uri.rawQuery?.split('&')?.firstNotNullOfOrNull { parameter ->
            val pair = parameter.split('=', limit = 2)
            if (pair.firstOrNull() == "v" && pair.size == 2) URLDecoder.decode(pair[1], StandardCharsets.UTF_8.name())
            else null
        }
    } catch (_: Exception) {
        null
    }
}

val KITSU_PROVIDER = ProviderIdentity(ProviderId("kitsu"), "Kitsu")

/** JSON codec for normalized entities and assets; legacy AnimeJsonCodec remains untouched. */
object DiscoveryDomainJsonCodec {
    fun encodeEntity(entity: ContentEntity): String = entity.toJson().toString()
    fun decodeEntity(json: String): ContentEntity = decodeEntity(JSONObject(json))
    fun encodeAsset(asset: MediaAsset): String = asset.toJson().toString()
    fun decodeAsset(json: String): MediaAsset = decodeAsset(JSONObject(json))
    fun encodeProviderError(error: ProviderError): String = error.toJson().toString()
    fun decodeProviderError(json: String): ProviderError = decodeProviderError(JSONObject(json))

    private fun ContentEntity.toJson() = JSONObject().apply {
        put("id", id.value)
        put("kind", kind.name)
        put("display", JSONObject().apply {
            put("title", display.title)
            putNullable("description", display.description)
            put("alternateTitles", JSONArray(display.alternateTitles))
            putNullable("yearLabel", display.yearLabel)
            putNullable("startYear", display.startYear)
            putNullable("endYear", display.endYear)
        })
        put("genres", JSONArray(genres))
        put("tags", JSONArray(tags.sorted()))
        put("relationships", JSONArray().apply {
            relationships.sortedWith(compareBy({ it.kind.name }, { it.relatedEntityId.value })).forEach { relationship ->
                put(JSONObject().apply {
                    put("kind", relationship.kind.name)
                    put("relatedEntityId", relationship.relatedEntityId.value)
                    putNullable("evidence", relationship.evidence)
                })
            }
        })
        put("externalIds", JSONArray().apply {
            externalIds.sortedWith(compareBy({ it.providerId.value }, { it.remoteId })).forEach { id ->
                put(JSONObject().put("provider", id.providerId.value).put("remoteId", id.remoteId))
            }
        })
        putNullable("canonicalUrl", canonicalUrl?.value)
    }

    private fun decodeEntity(value: JSONObject): ContentEntity {
        val display = value.getJSONObject("display")
        return ContentEntity(
            id = ContentEntityId(value.getString("id")),
            kind = ContentEntityKind.valueOf(value.getString("kind")),
            display = EntityDisplayMetadata(
                title = display.getString("title"),
                description = display.optNullableString("description"),
                alternateTitles = display.optStringList("alternateTitles"),
                yearLabel = display.optNullableString("yearLabel"),
                startYear = display.optNullableInt("startYear"),
                endYear = display.optNullableInt("endYear")
            ),
            genres = value.optStringList("genres"),
            tags = value.optStringList("tags").toSet(),
            relationships = value.optJSONArray("relationships").objects().map { relationship ->
                EntityRelationship(
                    EntityRelationshipKind.valueOf(relationship.getString("kind")),
                    ContentEntityId(relationship.getString("relatedEntityId")),
                    relationship.optNullableString("evidence")
                )
            }.toSet(),
            externalIds = value.optJSONArray("externalIds").objects().map { external ->
                ProviderQualifiedId(ProviderId(external.getString("provider")), external.getString("remoteId"))
            }.toSet(),
            canonicalUrl = value.optNullableString("canonicalUrl")?.let { WebUrl(it) }
        )
    }

    private fun MediaAsset.toJson() = JSONObject().apply {
        put("id", JSONObject().put("provider", id.providerId.value).put("remoteId", id.remoteId))
        put("entityIds", JSONArray(entityIds.map { it.value }.sorted()))
        put("kind", kind.name)
        put("mediaUrl", mediaUrl.value)
        put("canonicalSourceUrl", canonicalSourceUrl.value)
        put("attribution", JSONObject().apply {
            putNullable("creator", attribution.creator)
            putNullable("credit", attribution.credit)
            putNullable("sourceName", attribution.sourceName)
        })
        put("license", JSONObject().apply {
            putNullable("name", license.name)
            putNullable("url", license.url?.value)
        })
        put("provenance", JSONObject().apply {
            put("status", provenance.status.name)
            putNullable("evidence", provenance.evidence)
            put("source", provenance.source?.let { JSONObject().put("provider", it.providerId.value).put("remoteId", it.remoteId) } ?: JSONObject.NULL)
            putNullable("reviewedAtEpochMillis", provenance.reviewedAtEpochMillis)
        })
        putNullable("retrievedAtEpochMillis", retrievedAtEpochMillis)
        put("permissions", JSONObject().apply {
            put("reviewStatus", permissions.reviewStatus.name)
            put("permittedUses", JSONArray(permissions.permittedUses.map { it.name }.sorted()))
            putNullable("validUntilEpochMillis", permissions.validUntilEpochMillis)
            putNullable("evidence", permissions.evidence)
        })
        putNullable("expiresAtEpochMillis", expiresAtEpochMillis)
        putNullable("retentionUntilEpochMillis", retentionUntilEpochMillis)
    }

    private fun decodeAsset(value: JSONObject): MediaAsset {
        val id = value.getJSONObject("id")
        val attribution = value.getJSONObject("attribution")
        val license = value.getJSONObject("license")
        val provenance = value.getJSONObject("provenance")
        val provenanceSource = provenance.optJSONObject("source")?.let {
            ProviderQualifiedId(ProviderId(it.getString("provider")), it.getString("remoteId"))
        }
        val permissionValue = value.getJSONObject("permissions")
        return MediaAsset(
            id = ProviderQualifiedId(ProviderId(id.getString("provider")), id.getString("remoteId")),
            entityIds = value.optStringList("entityIds").map { ContentEntityId(it) }.toSet(),
            kind = MediaKind.valueOf(value.getString("kind")),
            mediaUrl = WebUrl(value.getString("mediaUrl")),
            canonicalSourceUrl = WebUrl(value.getString("canonicalSourceUrl")),
            attribution = MediaAttribution(
                attribution.optNullableString("creator"), attribution.optNullableString("credit"),
                attribution.optNullableString("sourceName")
            ),
            license = MediaLicense(license.optNullableString("name"), license.optNullableString("url")?.let { WebUrl(it) }),
            provenance = Provenance(
                AiProvenanceStatus.valueOf(provenance.getString("status")),
                provenance.optNullableString("evidence"), provenanceSource,
                provenance.optNullableLong("reviewedAtEpochMillis")
            ),
            retrievedAtEpochMillis = value.optNullableLong("retrievedAtEpochMillis"),
            permissions = MediaPermissions(
                RightsReviewStatus.valueOf(permissionValue.getString("reviewStatus")),
                permissionValue.optStringList("permittedUses").map(MediaUse::valueOf).toSet(),
                permissionValue.optNullableLong("validUntilEpochMillis"),
                permissionValue.optNullableString("evidence")
            ),
            expiresAtEpochMillis = value.optNullableLong("expiresAtEpochMillis"),
            retentionUntilEpochMillis = value.optNullableLong("retentionUntilEpochMillis")
        )
    }

    private fun ProviderError.toJson() = JSONObject().apply {
        put("provider", providerId.value)
        put("kind", kind.name)
        put("message", message)
        put("retryability", retryability.name)
        putNullable("httpStatus", httpStatus)
        put("rateLimit", rateLimit?.let { rate -> JSONObject().apply {
            putNullable("limit", rate.limit)
            putNullable("remaining", rate.remaining)
            putNullable("resetsAtEpochMillis", rate.resetsAtEpochMillis)
            putNullable("retryAfterMillis", rate.retryAfterMillis)
        } } ?: JSONObject.NULL)
    }

    private fun decodeProviderError(value: JSONObject): ProviderError {
        val rate = value.optJSONObject("rateLimit")?.let {
            ProviderRateLimitMetadata(
                it.optNullableInt("limit"), it.optNullableInt("remaining"),
                it.optNullableLong("resetsAtEpochMillis"), it.optNullableLong("retryAfterMillis")
            )
        }
        return ProviderError(
            ProviderId(value.getString("provider")),
            ProviderErrorKind.valueOf(value.getString("kind")),
            value.getString("message"),
            ProviderRetryability.valueOf(value.getString("retryability")),
            value.optNullableInt("httpStatus"), rate
        )
    }

    private fun JSONObject.putNullable(name: String, value: Any?) { put(name, value ?: JSONObject.NULL) }
    private fun JSONObject.optNullableString(name: String): String? = if (isNull(name) || !has(name)) null else optString(name)
    private fun JSONObject.optNullableInt(name: String): Int? = if (isNull(name) || !has(name)) null else optInt(name)
    private fun JSONObject.optNullableLong(name: String): Long? = if (isNull(name) || !has(name)) null else optLong(name)
    private fun JSONObject.optStringList(name: String): List<String> = optJSONArray(name).strings()
    private fun JSONArray?.strings(): List<String> = this?.let { array ->
        buildList { for (index in 0 until array.length()) array.optString(index).takeIf(String::isNotBlank)?.let(::add) }
    } ?: emptyList()
    private fun JSONArray?.objects(): List<JSONObject> = this?.let { array ->
        buildList { for (index in 0 until array.length()) array.optJSONObject(index)?.let(::add) }
    } ?: emptyList()
}
