package app.varesa

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class WidgetLogicTest {
    @Test
    fun automaticFeedDoesNotRequireSavedAnime() {
        val online = media("online-1", WidgetMediaKind.ARTWORK)

        val selected = selectWidgetMedia(
            WidgetFeedMode.AUTOMATIC,
            automatic = listOf(online),
            saved = emptyList(),
            random = Random(1)
        )

        assertEquals(listOf(online), selected)
    }

    @Test
    fun savedFeedUsesOnlySelectedCollectionItems() {
        val online = media("online", WidgetMediaKind.ARTWORK)
        val collection = media("collection", WidgetMediaKind.ARTWORK)

        val selected = selectWidgetMedia(
            WidgetFeedMode.SAVED,
            automatic = listOf(online),
            saved = listOf(collection),
            random = Random(1)
        )

        assertEquals(listOf(collection), selected)
    }

    @Test
    fun savedModeSelectsTheConfiguredCollectionByName() {
        val favourites = listOf(sampleAnime("favourite"))
        val action = listOf(sampleAnime("action"))
        val drama = listOf(sampleAnime("drama"))
        val settings = WidgetSettings(mode = WidgetFeedMode.SAVED, collectionName = "Drama")

        assertEquals(
            drama,
            savedItemsForWidget(settings, favourites, mapOf("Action" to action, "Drama" to drama))
        )
    }

    @Test
    fun mixedFeedIncludesBothSourcesAndAlternatesWhenBothExist() {
        val online = listOf(media("online-1", WidgetMediaKind.ARTWORK), media("online-2", WidgetMediaKind.VIDEO))
        val saved = listOf(media("saved-1", WidgetMediaKind.ARTWORK), media("saved-2", WidgetMediaKind.ARTWORK))

        val selected = selectWidgetMedia(WidgetFeedMode.MIXED, online, saved, Random(7))

        assertEquals(4, selected.size)
        assertTrue(selected[0].identity.startsWith("online"))
        assertTrue(selected[1].identity.startsWith("saved"))
        assertTrue(selected[2].identity.startsWith("online"))
        assertTrue(selected[3].identity.startsWith("saved"))
    }

    @Test
    fun animeOffersPosterCoverAndVideoThumbnailsAsEligibleImages() {
        val anime = sampleAnime("42").copy(videoId = "abc123")

        val media = widgetMediaForAnime(listOf(anime))

        assertEquals(3, media.size)
        assertEquals(WidgetMediaKind.ARTWORK, media[0].kind)
        assertEquals("${anime.id}:poster", media[0].identity)
        assertEquals(anime.imageUrl, media[0].imageUrl)
        assertEquals(WidgetMediaKind.ARTWORK, media[1].kind)
        assertEquals("${anime.id}:cover", media[1].identity)
        assertEquals(anime.coverUrl, media[1].imageUrl)
        assertEquals(WidgetMediaKind.VIDEO, media[2].kind)
        assertEquals("${anime.id}:video:abc123", media[2].identity)
        assertEquals("https://i.ytimg.com/vi/abc123/hqdefault.jpg", media[2].imageUrl)
        assertEquals("https://www.youtube.com/watch?v=abc123", media[2].sourceUrl)
        // Every eligible image belongs to the same stable selection.
        assertTrue(media.all { it.animeId == anime.id })
    }

    @Test
    fun oneSelectionYieldsMultipleEligibleImagesForRotation() {
        val hunter = sampleAnime("hunter").copy(
            imageUrl = "https://images.example/hunter-poster.jpg",
            coverUrl = "https://images.example/hunter-cover.jpg",
            videoId = "xyz"
        )

        val media = widgetMediaForAnime(listOf(hunter))

        assertTrue(media.size >= 2, "A selection with multiple eligible images must not collapse to one")
        assertTrue(media.any { it.kind == WidgetMediaKind.ARTWORK && it.imageUrl.contains("poster") })
        assertTrue(media.any { it.kind == WidgetMediaKind.ARTWORK && it.imageUrl.contains("cover") })
        assertTrue(media.any { it.kind == WidgetMediaKind.VIDEO })
        assertTrue(media.all { it.animeId == "hunter" })
    }

    @Test
    fun animeWithOnlyPosterYieldsSingleImageCollection() {
        val anime = sampleAnime("42").copy(coverUrl = "", videoId = "")

        val media = widgetMediaForAnime(listOf(anime))

        assertEquals(1, media.size)
        assertEquals(WidgetMediaKind.ARTWORK, media[0].kind)
        assertEquals(anime.imageUrl, media[0].imageUrl)
    }

    @Test
    fun animeWithNoArtworkOrVideoYieldsEmptyCollection() {
        val anime = sampleAnime("legacy").copy(imageUrl = "", coverUrl = "", canonicalUrl = "", videoId = "")

        assertTrue(widgetMediaForAnime(listOf(anime)).isEmpty())
    }

    @Test
    fun duplicateArtworkUrlsAreNotDuplicatedInCollection() {
        val poster = sampleAnime("42").imageUrl
        val anime = sampleAnime("42").copy(coverUrl = poster)

        val media = widgetMediaForAnime(listOf(anime))

        val identities = media.map { it.identity }.toSet()
        assertEquals(media.size, identities.size, "Duplicate artwork must not pretend a collection exists")
    }

    @Test
    fun missingArtworkAndVideoDoNotCreateInventedMedia() {
        val anime = sampleAnime("legacy").copy(imageUrl = "", coverUrl = "", canonicalUrl = "")

        assertTrue(widgetMediaForAnime(listOf(anime)).isEmpty())
    }

    @Test
    fun layoutsAdaptFromARealTwoByTwoMinimumToLargerWidthsAndHeights() {
        assertEquals(WidgetSizePolicy.MIN_WIDTH_DP, 110)
        assertEquals(WidgetSizePolicy.MIN_HEIGHT_DP, 110)
        assertEquals(WidgetLayoutKind.SINGLE, widgetLayoutForSize(WidgetSizePolicy.MIN_WIDTH_DP, WidgetSizePolicy.MIN_HEIGHT_DP))
        assertEquals(WidgetLayoutKind.TWO_HORIZONTAL, widgetLayoutForSize(180, 140))
        assertEquals(WidgetLayoutKind.TWO_VERTICAL, widgetLayoutForSize(140, 180))
        assertEquals(WidgetLayoutKind.GRID, widgetLayoutForSize(180, 180))
        assertEquals(1, WidgetLayoutKind.SINGLE.tileCount)
        assertEquals(4, WidgetLayoutKind.GRID.tileCount)
    }

    @Test
    fun settingsMediaAndWorkNamesAreIsolatedByWidgetId() {
        assertNotEquals(widgetSettingsKey(10), widgetSettingsKey(11))
        assertNotEquals(widgetMediaKey(10), widgetMediaKey(11))
        assertNotEquals(WidgetRefreshPolicy.periodicWorkName(10), WidgetRefreshPolicy.periodicWorkName(11))
        assertNotEquals(WidgetRefreshPolicy.refreshWorkName(10), WidgetRefreshPolicy.refreshWorkName(11))
    }

    @Test
    fun refreshPolicyDefaultsToThirtyMinutesAndRejectsUnsupportedIntervals() {
        assertEquals(30, WidgetRefreshPolicy.DEFAULT_INTERVAL_MINUTES)
        assertEquals(30, WidgetRefreshPolicy.intervalOrDefault(30))
        assertEquals(60, WidgetRefreshPolicy.intervalOrDefault(60))
        assertEquals(30, WidgetRefreshPolicy.intervalOrDefault(14))
        assertEquals(30, WidgetRefreshPolicy.intervalOrDefault(45))
        assertTrue(WidgetRefreshPolicy.DEFAULT_INTERVAL_MINUTES >= WidgetRefreshPolicy.MIN_INTERVAL_MINUTES)
        assertFalse(WidgetRefreshPolicy.requiresNetwork(WidgetFeedMode.SAVED))
        assertTrue(WidgetRefreshPolicy.requiresNetwork(WidgetFeedMode.AUTOMATIC))
        assertTrue(WidgetRefreshPolicy.requiresNetwork(WidgetFeedMode.MIXED))
        assertFalse(WidgetRefreshPolicy.shouldRun(WidgetSettings(paused = true), manualRefresh = false))
        assertTrue(WidgetRefreshPolicy.shouldRun(WidgetSettings(paused = true), manualRefresh = true))
    }

    @Test
    fun discoveryDefersWhenScreenIsOffBatterySaverIsOnOrThermalStatusIsSevere() {
        assertTrue(shouldDeferWidgetDiscovery(false, false, 0, 3))
        assertTrue(shouldDeferWidgetDiscovery(true, true, 0, 3))
        assertTrue(shouldDeferWidgetDiscovery(true, false, 3, 3))
        assertFalse(shouldDeferWidgetDiscovery(true, false, 2, 3))
    }

    @Test
    fun transientFailuresRetryWhilePermanentMalformedAndExhaustedFailuresAreBounded() {
        assertEquals(WidgetFailureDisposition.RETRY, widgetFailureDisposition(IOException("timeout"), 0))
        assertEquals(WidgetFailureDisposition.STOP, widgetFailureDisposition(KitsuHttpException(404, "not found"), 0))
        assertEquals(
            WidgetFailureDisposition.PERIODIC_NEXT,
            widgetFailureDisposition(KitsuRetryExhaustedException(IOException("timeout")), 0)
        )
        assertEquals(WidgetFailureDisposition.PERIODIC_NEXT, widgetFailureDisposition(IOException("timeout"), 2))
        assertEquals(
            WidgetFailureDisposition.STOP,
            widgetFailureDisposition(IOException("wrapped", IllegalArgumentException("bad JSON")), 0)
        )
    }

    @Test
    fun repeatedProviderCallbacksKeepExistingScheduleAndSettingsChangesReplaceOnce() {
        val settings = WidgetSettings()
        val first = widgetSchedulePlan(null, settings, refreshNow = true)
        val repeated = widgetSchedulePlan(first.signature, settings, refreshNow = true)
        val changed = widgetSchedulePlan(first.signature, settings.copy(intervalMinutes = 60), refreshNow = true)

        assertTrue(first.updatePeriodic)
        assertTrue(first.enqueueRefresh)
        assertFalse(repeated.updatePeriodic)
        assertFalse(repeated.enqueueRefresh)
        assertTrue(changed.updatePeriodic)
        assertTrue(changed.enqueueRefresh)
        assertTrue(changed.replaceRefresh)
    }

    @Test
    fun pausingCancelsPeriodicScheduleAndResumingRestartsIt() {
        val settings = WidgetSettings(paused = false, intervalMinutes = 30)
        val active = widgetSchedulePlan(null, settings, refreshNow = true)
        assertTrue(active.updatePeriodic)
        assertTrue(active.enqueueRefresh)
        assertFalse(active.cancelAll)

        // Pausing cancels the periodic schedule and does not enqueue an immediate refresh.
        val paused = widgetSchedulePlan(active.signature, settings.copy(paused = true), refreshNow = false)
        assertTrue(paused.cancelAll)
        assertFalse(paused.updatePeriodic)
        assertFalse(paused.enqueueRefresh)

        // Resuming restarts the periodic schedule and enqueues a refresh.
        val resumed = widgetSchedulePlan(paused.signature, settings.copy(paused = false), refreshNow = true)
        assertTrue(resumed.updatePeriodic)
        assertTrue(resumed.enqueueRefresh)
        assertFalse(resumed.cancelAll)
    }

    @Test
    fun refreshesSerializeForSameWidgetButRemainIndependentAcrossWidgets() = runBlocking {
        val firstInside = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondInside = CompletableDeferred<Unit>()
        val first = async {
            WidgetRefreshLocks.withWidgetLock(701) {
                firstInside.complete(Unit)
                releaseFirst.await()
            }
        }
        firstInside.await()
        val sameWidget = async {
            WidgetRefreshLocks.withWidgetLock(701) { secondInside.complete(Unit) }
        }
        yield()
        assertFalse(secondInside.isCompleted)

        val otherWidget = async {
            WidgetRefreshLocks.withWidgetLock(702) { "independent" }
        }
        assertEquals("independent", otherWidget.await())
        releaseFirst.complete(Unit)
        first.await()
        sameWidget.await()
        assertTrue(secondInside.isCompleted)
    }

    @Test
    fun atomicImageWritePreservesPreviousFileOnFailureAndReplacesOnSuccess() {
        val directory = Files.createTempDirectory("varesa-widget-atomic").toFile()
        try {
            val target = File(directory, "tile.jpg").apply { writeText("previous") }
            assertFalse(writeFileAtomically(target) { output ->
                output.write("partial".toByteArray())
                false
            })
            assertEquals("previous", target.readText())
            assertTrue(writeFileAtomically(target) { output ->
                output.write("complete".toByteArray())
                true
            })
            assertEquals("complete", target.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun restorationPairsOnlyCorrespondingOldAndNewIds() {
        assertEquals(
            listOf(10 to 110, 11 to 111),
            restoredWidgetPairs(intArrayOf(10, 11, 12), intArrayOf(110, 111))
        )
        assertEquals(
            "widget-110-abc-slot-2.jpg",
            restoredWidgetFileName("widget-10-abc-slot-2.jpg", oldId = 10, newId = 110)
        )
        assertTrue(restoredWidgetFileName("widget-110-slot-2.jpg", oldId = 10, newId = 110) == null)
    }

    @Test
    fun restoredArtworkMetadataOnlyKeepsFilesThatCopiedSuccessfully() {
        val items = listOf(
            media("copy-ok", WidgetMediaKind.ARTWORK),
            media("copy-failed", WidgetMediaKind.ARTWORK)
        )
        val copySlots = mutableListOf<Pair<Int, Int>>()

        val restored = migrateWidgetArtworkMetadata(items) { oldSlot, item, newSlot ->
            copySlots += oldSlot to newSlot
            item.identity == "copy-ok"
        }

        assertEquals(listOf(items.first()), restored.media)
        assertEquals(1, restored.failedCopies)
        assertTrue(restored.needsRefetch)
        assertEquals(listOf(0 to 0, 1 to 1), copySlots)
    }

    @Test
    fun successfulArtworkRestorationPreservesAllMetadataAndCompactsSlots() {
        val items = listOf(
            media("first", WidgetMediaKind.ARTWORK),
            media("second", WidgetMediaKind.VIDEO)
        )
        val copySlots = mutableListOf<Pair<Int, Int>>()

        val restored = migrateWidgetArtworkMetadata(items) { oldSlot, _, newSlot ->
            copySlots += oldSlot to newSlot
            true
        }

        assertEquals(items, restored.media)
        assertEquals(0, restored.failedCopies)
        assertFalse(restored.needsRefetch)
        assertEquals(listOf(0 to 0, 1 to 1), copySlots)
    }

    @Test
    fun failedEarlyArtworkCopyDoesNotShiftLaterFileMetadataIncorrectly() {
        val items = listOf(
            media("missing", WidgetMediaKind.ARTWORK),
            media("available", WidgetMediaKind.ARTWORK)
        )
        var copiedTargetSlot = -1

        val restored = migrateWidgetArtworkMetadata(items) { oldSlot, _, newSlot ->
            if (oldSlot == 0) false else {
                copiedTargetSlot = newSlot
                true
            }
        }

        assertEquals(listOf(items.last()), restored.media)
        assertEquals(0, copiedTargetSlot)
        assertEquals(1, restored.failedCopies)
        assertTrue(restored.needsRefetch)
    }

    @Test
    fun restorationWithIdenticalWidgetIdsMustNotMigrateOrRetireTheWidget() {
        val widgetId = 81_234
        var migrationActionRan = false
        WidgetMutationGate.activate(widgetId)
        WidgetMutationGate.migrate(widgetId, widgetId) { migrationActionRan = true }

        assertFalse(shouldMigrateRestoredWidget(oldWidgetId = widgetId, newWidgetId = widgetId))
        assertFalse(migrationActionRan)
        assertEquals(7, WidgetMutationGate.withActive(widgetId, { true }) { 7 })
        assertTrue(shouldMigrateRestoredWidget(oldWidgetId = 81, newWidgetId = 82))
    }

    @Test
    fun deletedWidgetCannotPersistOrRenderAfterItIsNoLongerBound() {
        assertTrue(widgetWriteAllowed(isBound = true, isRetired = false))
        assertFalse(widgetWriteAllowed(isBound = false, isRetired = false))
        assertFalse(widgetWriteAllowed(isBound = true, isRetired = true))
    }

    @Test
    fun deletionWaitsForActiveImageCommitThenBlocksLaterCommits() {
        val widgetId = 8701
        WidgetMutationGate.activate(widgetId)
        val writeStarted = CountDownLatch(1)
        val allowWriteToFinish = CountDownLatch(1)
        val deleteStarted = CountDownLatch(1)
        val deleteFinished = CountDownLatch(1)
        val worker = Thread {
            WidgetMutationGate.withActive(widgetId, { true }) {
                writeStarted.countDown()
                allowWriteToFinish.await(2, TimeUnit.SECONDS)
                "committed-before-delete"
            }
        }
        worker.start()
        assertTrue(writeStarted.await(2, TimeUnit.SECONDS))
        val deletion = Thread {
            deleteStarted.countDown()
            WidgetMutationGate.retire(widgetId) { deleteFinished.countDown() }
        }
        deletion.start()
        assertTrue(deleteStarted.await(2, TimeUnit.SECONDS))
        assertFalse(deleteFinished.await(50, TimeUnit.MILLISECONDS))
        allowWriteToFinish.countDown()
        worker.join(2_000)
        deletion.join(2_000)

        assertEquals(0L, deleteFinished.count)
        assertTrue(WidgetMutationGate.withActive(widgetId, { true }) { "must-not-write" } == null)
    }

    @Test
    fun configureOnlyAcceptsDefaultLauncherOrPrivateInAppEntry() {
        assertTrue(trustedWidgetConfigureCaller("launcher", "launcher", internalLaunch = false))
        assertFalse(trustedWidgetConfigureCaller("other.app", "launcher", internalLaunch = false))
        assertFalse(trustedWidgetConfigureCaller(null, "launcher", internalLaunch = false))
        assertTrue(trustedWidgetConfigureCaller(null, null, internalLaunch = true))
    }

    @Test
    fun rotatingEmptyMediaReturnsEmptyList() {
        assertTrue(rotateWidgetMedia(emptyList(), 0).isEmpty())
        assertTrue(rotateWidgetMedia(emptyList(), 3).isEmpty())
    }

    @Test
    fun rotatingSingleItemMediaReturnsSameList() {
        val items = listOf(media("a", WidgetMediaKind.ARTWORK))
        assertEquals(items, rotateWidgetMedia(items, 0))
        assertEquals(items, rotateWidgetMedia(items, 1))
        assertEquals(items, rotateWidgetMedia(items, 100))
    }

    @Test
    fun rotatingByZeroPreservesOrder() {
        val items = listOf(
            media("a", WidgetMediaKind.ARTWORK),
            media("b", WidgetMediaKind.VIDEO),
            media("c", WidgetMediaKind.ARTWORK),
            media("d", WidgetMediaKind.VIDEO)
        )
        assertEquals(items, rotateWidgetMedia(items, 0))
    }

    @Test
    fun rotatingByOneMovesFirstItemToEnd() {
        val items = listOf(
            media("a", WidgetMediaKind.ARTWORK),
            media("b", WidgetMediaKind.VIDEO),
            media("c", WidgetMediaKind.ARTWORK)
        )
        val rotated = rotateWidgetMedia(items, 1)
        assertEquals(listOf("b", "c", "a"), rotated.map { it.identity })
    }

    @Test
    fun rotatingByFullListSizeReturnsOriginalOrder() {
        val items = listOf(
            media("a", WidgetMediaKind.ARTWORK),
            media("b", WidgetMediaKind.VIDEO),
            media("c", WidgetMediaKind.ARTWORK)
        )
        assertEquals(items, rotateWidgetMedia(items, 3))
        assertEquals(items, rotateWidgetMedia(items, 6))
    }

    @Test
    fun rotatingByOffsetLargerThanListWrapsAround() {
        val items = listOf(
            media("a", WidgetMediaKind.ARTWORK),
            media("b", WidgetMediaKind.VIDEO)
        )
        assertEquals(listOf("b", "a"), rotateWidgetMedia(items, 3).map { it.identity })
    }

    @Test
    fun negativeOffsetWrapsForward() {
        val items = listOf(
            media("a", WidgetMediaKind.ARTWORK),
            media("b", WidgetMediaKind.VIDEO),
            media("c", WidgetMediaKind.ARTWORK)
        )
        // -1 mod 3 = 2 -> same as rotating by 2
        assertEquals(listOf("c", "a", "b"), rotateWidgetMedia(items, -1).map { it.identity })
    }

    @Test
    fun rotationIsDeterministicForSameInputAndOffset() {
        val items = listOf(
            media("a", WidgetMediaKind.ARTWORK),
            media("b", WidgetMediaKind.VIDEO),
            media("c", WidgetMediaKind.ARTWORK)
        )
        assertEquals(rotateWidgetMedia(items, 2), rotateWidgetMedia(items, 2))
    }

    private fun media(id: String, kind: WidgetMediaKind) = WidgetMedia(
        identity = id,
        animeId = id,
        imageUrl = "https://images.example/$id.jpg",
        sourceUrl = "https://kitsu.io/anime/$id",
        kind = kind
    )

    private fun sampleAnime(id: String) = Anime(
        id = id,
        title = "Title $id",
        description = "Synopsis",
        genres = listOf("Action"),
        year = "2024",
        imageUrl = "https://images.example/$id-poster.jpg",
        coverUrl = "https://images.example/$id-cover.jpg",
        canonicalUrl = "https://kitsu.io/anime/$id"
    )
}
