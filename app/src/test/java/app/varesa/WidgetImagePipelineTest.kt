package app.varesa

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetImagePipelineTest {
    @Test
    fun emptyCatalogueIsReportedWithoutReplacingExistingMedia() = runBlocking {
        val store = FakeImageStore().apply { existing = listOf(media("previous")) }

        val result = runWidgetImagePipeline(
            widgetId = 1,
            candidates = emptyList(),
            tileCount = 1,
            cacheToken = "new-token",
            loader = FakeLoader(),
            persistence = store
        )

        assertEquals("catalogue", result.failureStage)
        assertEquals(listOf(media("previous")), store.existing)
        assertFalse(result.metadataPersisted)
    }

    @Test
    fun emptySavedCollectionClearsMediaThatNoLongerBelongsInTheFeed() = runBlocking {
        val store = FakeImageStore().apply { existing = listOf(media("removed")) }

        val result = runWidgetImagePipeline(
            widgetId = 1,
            candidates = emptyList(),
            tileCount = 1,
            cacheToken = "token",
            loader = FakeLoader(),
            persistence = store,
            emptyCandidateFailureStage = "saved_collection",
            clearMediaOnEmpty = true
        )

        assertTrue(result.metadataPersisted)
        assertTrue(store.metadataWriteAttempted)
        assertTrue(store.existing.isEmpty())
    }

    @Test
    fun invalidImageUrlIsReportedAndNeverSentToLoader() = runBlocking {
        val loader = FakeLoader()

        val result = runWidgetImagePipeline(
            widgetId = 1,
            candidates = listOf(media("bad", "file:///private/image.jpg")),
            tileCount = 1,
            cacheToken = "token",
            loader = loader,
            persistence = FakeImageStore()
        )

        assertEquals("image_url_validation", result.failureStage)
        assertEquals(0, loader.calls)
        assertEquals(0, result.validUrlCandidates)
    }

    @Test
    fun imageDownloadFailurePreservesPreviousWorkingArtwork() = runBlocking {
        val previous = media("previous")
        val store = FakeImageStore().apply { existing = listOf(previous) }
        val loader = FakeLoader { WidgetImageLoad.Failure("HTTP failure") }

        val result = runWidgetImagePipeline(
            widgetId = 1,
            candidates = listOf(media("next")),
            tileCount = 1,
            cacheToken = "token",
            loader = loader,
            persistence = store
        )

        assertEquals("image_download", result.failureStage)
        assertEquals(previous, store.existing.single())
        assertFalse(store.metadataWriteAttempted)
    }

    @Test
    fun successfulImageDownloadIsSavedDecodedAndPersisted() = runBlocking {
        val store = FakeImageStore()

        val result = runWidgetImagePipeline(
            widgetId = 42,
            candidates = listOf(media("new")),
            tileCount = 1,
            cacheToken = "token-42",
            loader = FakeLoader(),
            persistence = store
        )

        assertEquals(1, result.successfulDownloads)
        assertEquals(1, result.savedFiles)
        assertEquals(1, result.decodedImages)
        assertTrue(result.metadataPersisted)
        assertEquals("token-42", store.existing.single().cacheToken)
    }

    @Test
    fun missingCachedBitmapFileIsReportedAndNotCommittedAsVisibleMedia() = runBlocking {
        val store = FakeImageStore().apply {
            decodable = false
            decodeFailure = "Saved image file is missing when read back."
        }

        val result = runWidgetImagePipeline(
            widgetId = 1,
            candidates = listOf(media("corrupt")),
            tileCount = 1,
            cacheToken = "token",
            loader = FakeLoader(),
            persistence = store
        )

        assertEquals("cached_bitmap_decode", result.failureStage)
        assertEquals("Saved image file is missing when read back.", result.errorMessage)
        assertEquals(0, result.decodedImages)
        assertFalse(result.metadataPersisted)
        assertTrue(store.existing.isEmpty())
    }

    @Test
    fun corruptCachedBitmapFileIsReportedSeparatelyFromMissingFile() = runBlocking {
        val store = FakeImageStore().apply {
            decodable = false
            decodeFailure = "Saved image file exists but its bitmap cannot be decoded."
        }

        val result = runWidgetImagePipeline(
            widgetId = 2,
            candidates = listOf(media("corrupt")),
            tileCount = 1,
            cacheToken = "token",
            loader = FakeLoader(),
            persistence = store
        )

        assertEquals("cached_bitmap_decode", result.failureStage)
        assertEquals("Saved image file exists but its bitmap cannot be decoded.", result.errorMessage)
        assertFalse(result.metadataPersisted)
    }

    @Test
    fun progressReportsDownloadSaveMetadataAndDecodeStages() = runBlocking {
        val progress = mutableListOf<WidgetImagePipelineProgress>()

        runWidgetImagePipeline(
            widgetId = 5,
            candidates = listOf(media("one")),
            tileCount = 1,
            cacheToken = "token",
            loader = FakeLoader(),
            persistence = FakeImageStore(),
            onProgress = progress::add
        )

        assertTrue(progress.any { it.stage == "image_download" })
        assertTrue(progress.any { it.stage == "refresh_complete" && it.metadataPersisted })
        assertTrue(progress.last().decodedImages == 1)
    }

    @Test
    fun diagnosticStateUpdatesArePersistentModelDataAndRedactFullUrls() {
        val previous = WidgetRefreshDiagnostic()
        val updated = updateWidgetDiagnostic(
            current = previous,
            now = 1234L,
            status = "Failed",
            stage = "image_download",
            catalogueCount = 20,
            validCandidates = 18,
            successfulDownloads = 0,
            failureStage = "image_download",
            errorMessage = "could not load https://media.example/private/image.jpg?token=secret"
        )

        assertEquals(1234L, updated.updatedAtMillis)
        assertEquals(20, updated.catalogueItemCount)
        assertEquals("Failed · image_download", updated.workStatus)
        assertFalse(updated.errorMessage.orEmpty().contains("https://"))
        assertFalse(updated.errorMessage.orEmpty().contains("secret"))
        assertTrue(renderWidgetDiagnostic(updated, now = 1234L).contains("Valid image URLs: 18"))
    }

    @Test
    fun onlyHttpAndHttpsUrlsWithHostsAreAccepted() {
        assertTrue(isValidWidgetImageUrl("https://media.example/image.jpg"))
        assertTrue(isValidWidgetImageUrl("http://media.example/image.jpg"))
        assertFalse(isValidWidgetImageUrl("file:///image.jpg"))
        assertFalse(isValidWidgetImageUrl("https:///image.jpg"))
        assertNull(widgetImageDomain("bad url").takeIf(String::isNotBlank))
    }

    @Test
    fun periodicAndOneTimeWorkStatusesRemainSeparateAndIgnoreOldTerminalWork() {
        val periodic = latestRelevantWidgetWorkState(listOf(WidgetWorkState.PENDING))
        val oneTime = latestRelevantWidgetWorkState(
            listOf(WidgetWorkState.SUCCEEDED, WidgetWorkState.RUNNING, WidgetWorkState.FAILED)
        )

        assertEquals(WidgetWorkState.PENDING, periodic)
        assertEquals(WidgetWorkState.RUNNING, oneTime)
        assertEquals(
            "Periodic: Pending · One-time: Running",
            combinedWidgetWorkStatus(periodic, oneTime)
        )
        assertEquals(
            "Periodic: Pending · One-time: Succeeded",
            combinedWidgetWorkStatus(periodic, WidgetWorkState.SUCCEEDED)
        )
    }

    @Test
    fun exactCurrentOneTimeRequestIgnoresStaleHistoryAndTracksReplacement() {
        val history = listOf(
            WidgetWorkRequestState("old-request", WidgetWorkState.RUNNING),
            WidgetWorkRequestState("current-request", WidgetWorkState.PENDING)
        )

        assertEquals(WidgetWorkState.PENDING, exactWidgetWorkState(history, "current-request"))
        assertNull(exactWidgetWorkState(history, "not-enqueued-request"))
        assertEquals(
            WidgetWorkState.SUCCEEDED,
            exactWidgetWorkState(listOf(WidgetWorkRequestState("finished", WidgetWorkState.SUCCEEDED)), "finished")
        )
        assertEquals(
            WidgetWorkState.FAILED,
            exactWidgetWorkState(listOf(WidgetWorkRequestState("failed", WidgetWorkState.FAILED)), "failed")
        )
        assertEquals(
            WidgetWorkState.CANCELLED,
            exactWidgetWorkState(listOf(WidgetWorkRequestState("replacement", WidgetWorkState.CANCELLED)), "replacement")
        )
    }

    @Test
    fun diagnosticProgressPreservesCurrentOneTimeRequestIdentity() {
        val current = WidgetRefreshDiagnostic(currentOneTimeWorkId = "request-2")

        val updated = updateWidgetDiagnostic(current, now = 12L, status = "Running", stage = "image_download")

        assertEquals("request-2", updated.currentOneTimeWorkId)
        assertEquals("request-2", workRequestIdForDiagnosticRecord("request-2", "request-1", replace = false))
        assertEquals("request-1", workRequestIdForDiagnosticRecord("request-2", "request-1", replace = true))
        assertNull(workRequestIdForDiagnosticRecord("request-2", null, replace = true))
    }

    @Test
    fun rendererOutcomeDistinguishesSuccessfulPartialAndFailedRefreshes() {
        assertEquals("Succeeded", widgetRefreshOutcomeLabel(null, 0))
        assertEquals("Partial", widgetRefreshOutcomeLabel("image_download", 1))
        assertEquals("Failed", widgetRefreshOutcomeLabel("image_download", 0))
    }

    @Test
    fun perWidgetDiagnosticLoggingGateRejectsWritesAfterDeletion() {
        val widgetId = 9137
        WidgetMutationGate.activate(widgetId)
        var writes = 0
        val activeWriteAccepted = withActiveWidgetDiagnosticWrite(widgetId, intArrayOf(widgetId)) {
            writes++
            true
        }
        assertTrue(activeWriteAccepted == true)
        assertEquals(1, writes)

        WidgetMutationGate.retire(widgetId) { }
        assertNull(withActiveWidgetDiagnosticWrite(widgetId, intArrayOf(widgetId)) { writes++ })
        assertEquals(1, writes)
    }

    @Test
    fun thermalMonitoringCapabilityIsReportedOnlyWhereAndroidSupportsIt() {
        assertFalse(widgetThermalMonitoringSupported(26))
        assertFalse(widgetThermalMonitoringSupported(28))
        assertTrue(widgetThermalMonitoringSupported(29))
        assertTrue(widgetThermalMonitoringSupported(35))
        assertTrue(
            renderWidgetDiagnostic(
                WidgetRefreshDiagnostic(thermalMonitoringSupported = false),
                now = 0L
            ).contains("Unavailable (Android 8–9/API 26–28)")
        )
    }

    private fun media(id: String, url: String = "https://media.example/$id.jpg") = WidgetMedia(
        identity = id,
        animeId = id,
        imageUrl = url,
        sourceUrl = "https://kitsu.io/anime/$id",
        kind = WidgetMediaKind.ARTWORK
    )

    private class FakeLoader(
        private val result: () -> WidgetImageLoad<ByteArray> = { WidgetImageLoad.Success(byteArrayOf(1, 2, 3)) }
    ) : WidgetImageLoader<ByteArray> {
        var calls = 0
        override suspend fun load(url: String): WidgetImageLoad<ByteArray> {
            calls++
            return result()
        }
    }

    private class FakeImageStore : WidgetImagePersistence<ByteArray> {
        var existing = emptyList<WidgetMedia>()
        var metadataWriteAttempted = false
        var decodable = true
        var decodeFailure: String? = null
        private val bytes = mutableMapOf<Pair<Int, String>, ByteArray>()

        override fun saveBitmap(widgetId: Int, slot: Int, token: String, image: ByteArray): Boolean {
            bytes[widgetId to "$token:$slot"] = image.copyOf()
            return true
        }

        override fun saveMedia(widgetId: Int, media: List<WidgetMedia>): Boolean {
            metadataWriteAttempted = true
            existing = media
            return true
        }

        override fun canDecode(widgetId: Int, slot: Int, media: WidgetMedia): Boolean =
            decodable && bytes[widgetId to "${media.cacheToken}:$slot"] != null

        override fun cacheDecodeFailure(widgetId: Int, slot: Int, media: WidgetMedia): String? = decodeFailure
    }
}
