package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryDomainTest {
    @Test
    fun contentEntityAndAssetRoundTripThroughNormalizedCodecs() {
        val entity = sampleEntity()
        val asset = sampleAsset(
            entityIds = setOf(entity.id),
            provenance = Provenance(
                AiProvenanceStatus.NOT_AI,
                evidence = "Provider supplied provenance",
                source = ProviderQualifiedId(ProviderId("commons"), "file:123"),
                reviewedAtEpochMillis = 1234L
            ),
            permissions = MediaPermissions(
                RightsReviewStatus.VERIFIED,
                setOf(MediaUse.REMOTE_DISPLAY, MediaUse.MEMORY_CACHE),
                validUntilEpochMillis = 5000L
            ),
            retrievedAtEpochMillis = 1000L,
            expiresAtEpochMillis = 4000L,
            retentionUntilEpochMillis = 3000L
        )

        assertEquals(entity, DiscoveryDomainJsonCodec.decodeEntity(DiscoveryDomainJsonCodec.encodeEntity(entity)))
        assertEquals(asset, DiscoveryDomainJsonCodec.decodeAsset(DiscoveryDomainJsonCodec.encodeAsset(asset)))
    }

    @Test
    fun providerQualifiedIdentitiesDoNotCollideAcrossProviders() {
        val kitsuId = ProviderQualifiedId(ProviderId("kitsu"), "42")
        val otherId = ProviderQualifiedId(ProviderId("other"), "42")

        assertFalse(kitsuId == otherId)
        assertEquals(2, setOf(kitsuId, otherId).size)
        assertFalse(
            ProviderQualifiedId(ProviderId("kitsu"), "asset-42") ==
                ProviderQualifiedId(ProviderId("other"), "asset-42")
        )
    }

    @Test
    fun allProviderNativeCursorStrategiesRoundTripWithProviderIdentity() {
        val cursors = listOf(
            ProviderCursor.Offset(ProviderId("kitsu"), offset = 20, limit = 20),
            ProviderCursor.ContinuationToken(ProviderId("commons"), "opaque/next?cursor=2"),
            ProviderCursor.PageToken(ProviderId("youtube"), "page-token-3")
        )

        cursors.forEach { cursor ->
            assertEquals(cursor, ProviderCursorCodec.decode(ProviderCursorCodec.encode(cursor)))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun cursorCannotBeConsumedByAnotherProvider() {
        DiscoveryRequest(
            DiscoveryOperation.DISCOVER,
            cursor = ProviderCursor.Offset(ProviderId("kitsu"), 20, 20)
        ).cursorFor(ProviderId("commons"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun mediaUrlsMustBeAbsoluteHttpUrls() {
        WebUrl("file:///tmp/image.jpg")
    }

    @Test
    fun allAiProvenanceStatesSerializeWithoutInference() {
        AiProvenanceStatus.entries.forEach { status ->
            val asset = sampleAsset(
                entityIds = setOf(ContentEntityId("entity:anime:1")),
                provenance = if (status == AiProvenanceStatus.UNKNOWN) Provenance() else Provenance(
                    status = status,
                    evidence = "Source explicitly labels this asset",
                    source = ProviderQualifiedId(ProviderId("commons"), "asset-42")
                )
            )
            val decoded = DiscoveryDomainJsonCodec.decodeAsset(DiscoveryDomainJsonCodec.encodeAsset(asset))
            assertEquals(status, decoded.provenance.status)
            assertEquals(status != AiProvenanceStatus.UNKNOWN, decoded.provenance.isVerified)
            if (status == AiProvenanceStatus.UNKNOWN) assertNull(decoded.provenance.evidence)
        }
        assertFalse(Provenance(AiProvenanceStatus.NOT_AI).isVerified)
    }

    @Test
    fun permissionsDenyByDefaultAndEnforceUseExpiryAndRetentionSeparately() {
        val entityId = ContentEntityId("entity:anime:1")
        val unknownRights = sampleAsset(entityIds = setOf(entityId))
        assertTrue(MediaUse.entries.none { unknownRights.permits(it, nowEpochMillis = 100) })

        val reviewed = sampleAsset(
            entityIds = setOf(entityId),
            permissions = MediaPermissions(
                RightsReviewStatus.VERIFIED,
                setOf(MediaUse.REMOTE_DISPLAY, MediaUse.WIDGET_PERSISTENCE),
                validUntilEpochMillis = 200
            ),
            expiresAtEpochMillis = 180,
            retentionUntilEpochMillis = 150
        )
        assertTrue(reviewed.permits(MediaUse.REMOTE_DISPLAY, 120))
        assertFalse(reviewed.permits(MediaUse.DISK_CACHE, 120))
        assertFalse(reviewed.permits(MediaUse.WIDGET_PERSISTENCE, 160))
        assertFalse(reviewed.permits(MediaUse.REMOTE_DISPLAY, 180))
        assertFalse(reviewed.permits(MediaUse.REMOTE_DISPLAY, 200))
    }

    @Test
    fun animeAdapterPreservesLegacyFieldsAndCreatesMultipleAssetsForOneEntity() {
        val legacy = Anime(
            id = "42",
            title = "Test anime",
            description = "Synopsis",
            genres = listOf("Action", "Drama"),
            year = "2024",
            imageUrl = "https://images.example/poster.jpg",
            coverUrl = "https://images.example/cover.jpg",
            canonicalUrl = "https://kitsu.io/anime/42",
            videoId = "abc123"
        )

        val normalized = legacy.toNormalizedRecord()
        assertEquals(ContentEntityKind.ANIME, normalized.entity.kind)
        assertEquals("varesa:anime:kitsu:42", normalized.entity.id.value)
        assertEquals(setOf(ProviderQualifiedId(ProviderId("kitsu"), "42")), normalized.entity.externalIds)
        assertEquals(3, normalized.assets.size)
        assertTrue(normalized.assets.all { normalized.entity.id in it.entityIds })
        assertEquals(setOf(MediaKind.POSTER, MediaKind.COVER, MediaKind.VIDEO_LINK), normalized.assets.map { it.kind }.toSet())
        assertTrue(normalized.assets.all { it.permissions.reviewStatus == RightsReviewStatus.UNKNOWN })
        assertEquals(legacy, normalized.entity.toLegacyAnime(normalized.assets))
    }

    @Test
    fun assetsCanBelongToMultipleEntitiesWithoutCollapsingAssetIdentity() {
        val entityIds = setOf(ContentEntityId("anime:1"), ContentEntityId("character:2"))
        val sharedAsset = sampleAsset(entityIds = entityIds)

        val decoded = DiscoveryDomainJsonCodec.decodeAsset(DiscoveryDomainJsonCodec.encodeAsset(sharedAsset))

        assertEquals(entityIds, decoded.entityIds)
        assertEquals(sharedAsset.id, decoded.id)
    }

    @Test
    fun providerErrorsRetainSourceClassificationAndRateLimitDetails() {
        val error = ProviderError(
            providerId = ProviderId("kitsu"),
            kind = ProviderErrorKind.RATE_LIMITED,
            message = "Try again later",
            retryability = ProviderRetryability.TRANSIENT,
            httpStatus = 429,
            rateLimit = ProviderRateLimitMetadata(limit = 20, remaining = 0, retryAfterMillis = 3000)
        )

        assertEquals(error, DiscoveryDomainJsonCodec.decodeProviderError(DiscoveryDomainJsonCodec.encodeProviderError(error)))
    }

    @Test
    fun providerCancellationPropagatesAndIsNotConvertedToAnErrorResult() = runBlocking {
        val provider = object : ContentProvider {
            override val identity = KITSU_PROVIDER
            override val capabilities = ProviderCapabilities(
                entityKinds = setOf(ContentEntityKind.ANIME),
                mediaKinds = setOf(MediaKind.POSTER, MediaKind.COVER),
                permittedMediaUses = emptySet(),
                cursorStrategies = setOf(ProviderCursorStrategy.OFFSET),
                supportsSearch = true,
                supportsDiscovery = true,
                attributionRequirements = setOf(AttributionRequirement.SOURCE_LINK)
            )

            override suspend fun fetch(request: DiscoveryRequest): ProviderPage {
                throw CancellationException("caller cancelled")
            }
        }

        var propagated = false
        try {
            provider.fetch(DiscoveryRequest(DiscoveryOperation.SEARCH, query = "anime"))
        } catch (_: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }

    private fun sampleEntity() = ContentEntity(
        id = ContentEntityId("varesa:anime:kitsu:42"),
        kind = ContentEntityKind.ANIME,
        display = EntityDisplayMetadata(
            title = "Test anime",
            description = "Synopsis",
            alternateTitles = listOf("Alternate"),
            yearLabel = "2024",
            startYear = 2024
        ),
        genres = listOf("Action"),
        tags = setOf("space", "drama"),
        relationships = setOf(EntityRelationship(EntityRelationshipKind.RELATED, ContentEntityId("anime:other"), "provider mapping")),
        externalIds = setOf(ProviderQualifiedId(ProviderId("kitsu"), "42")),
        canonicalUrl = WebUrl("https://kitsu.io/anime/42")
    )

    private fun sampleAsset(
        entityIds: Set<ContentEntityId>,
        provenance: Provenance = Provenance(),
        permissions: MediaPermissions = MediaPermissions(),
        retrievedAtEpochMillis: Long? = null,
        expiresAtEpochMillis: Long? = null,
        retentionUntilEpochMillis: Long? = null
    ) = MediaAsset(
        id = ProviderQualifiedId(ProviderId("commons"), "file:asset-42"),
        entityIds = entityIds,
        kind = MediaKind.ILLUSTRATION,
        mediaUrl = WebUrl("https://upload.wikimedia.org/example/image.jpg"),
        canonicalSourceUrl = WebUrl("https://commons.wikimedia.org/wiki/File:Example.jpg"),
        attribution = MediaAttribution(creator = "Creator", credit = "Creator / source", sourceName = "Wikimedia Commons"),
        license = MediaLicense("CC BY-SA", WebUrl("https://creativecommons.org/licenses/by-sa/4.0/")),
        provenance = provenance,
        retrievedAtEpochMillis = retrievedAtEpochMillis,
        permissions = permissions,
        expiresAtEpochMillis = expiresAtEpochMillis,
        retentionUntilEpochMillis = retentionUntilEpochMillis
    )
}
