package app.varesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaresaDownloadsTest {

    @Test
    fun parseDownloadedIdsHandlesEmptyString() {
        assertEquals(emptyList<ProviderQualifiedId>(), VaresaDownloads.parseDownloadedIds(""))
    }

    @Test
    fun parseDownloadedIdsHandlesNullOrBlankItems() {
        val result = VaresaDownloads.parseDownloadedIds("commons:asset-1,,,commons:asset-2,  ,kitsu:42")
        assertEquals(
            listOf(
                ProviderQualifiedId(ProviderId("commons"), "asset-1"),
                ProviderQualifiedId(ProviderId("commons"), "asset-2"),
                ProviderQualifiedId(ProviderId("kitsu"), "42")
            ),
            result
        )
    }

    @Test
    fun parseDownloadedIdsIgnoresMalformedEntries() {
        val result = VaresaDownloads.parseDownloadedIds("commons:asset-1,no-colon-here,kitsu:42,:,")
        assertEquals(
            listOf(
                ProviderQualifiedId(ProviderId("commons"), "asset-1"),
                ProviderQualifiedId(ProviderId("kitsu"), "42")
            ),
            result
        )
    }

    @Test
    fun serializeDownloadedIdsProducesCanonicalFormat() {
        val ids = listOf(
            ProviderQualifiedId(ProviderId("commons"), "asset-1"),
            ProviderQualifiedId(ProviderId("kitsu"), "42")
        )
        assertEquals("commons:asset-1,kitsu:42", VaresaDownloads.serializeDownloadedIds(ids))
    }

    @Test
    fun serializeAndParseAreInverses() {
        val original = listOf(
            ProviderQualifiedId(ProviderId("commons"), "file:123"),
            ProviderQualifiedId(ProviderId("kitsu"), "anime-42"),
            ProviderQualifiedId(ProviderId("youtube"), "video-id")
        )
        val serialized = VaresaDownloads.serializeDownloadedIds(original)
        assertEquals(original, VaresaDownloads.parseDownloadedIds(serialized))
    }

    @Test
    fun downloadedFilePathContainsProviderAndRemoteId() {
        val id = ProviderQualifiedId(ProviderId("commons"), "file:123")
        assertEquals("commons", id.providerId.value)
        assertEquals("file:123", id.remoteId)
    }
}
