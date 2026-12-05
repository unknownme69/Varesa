package app.varesa

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedRatioEnforcerTest {

    private val now = 1_700_000_000_000L

    private fun animeItem(id: String, external: Boolean): FeedRatioEnforcer.FeedItem =
        FeedRatioEnforcer.FeedItem(
            entity = ContentEntity(
                id = ContentEntityId("varesa:anime:test:$id"),
                kind = ContentEntityKind.ANIME,
                display = EntityDisplayMetadata(title = "Anime $id")
            ),
            assets = emptyList(),
            kind = ContentEntityKind.ANIME,
            aiProvenance = if (external) AiProvenanceStatus.NOT_AI else AiProvenanceStatus.AI,
            isExternalVerified = external
        )

    private fun genshinItem(id: String): FeedRatioEnforcer.FeedItem =
        FeedRatioEnforcer.FeedItem(
            entity = ContentEntity(
                id = ContentEntityId("varesa:genshin:test:$id"),
                kind = ContentEntityKind.GENSHIN_GAME,
                display = EntityDisplayMetadata(title = "Genshin $id")
            ),
            assets = emptyList(),
            kind = ContentEntityKind.GENSHIN_GAME,
            aiProvenance = AiProvenanceStatus.NOT_AI,
            isExternalVerified = true
        )

    @Test
    fun fullSlateConvergesTo19AnimeAnd1Genshin() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val candidates = (1..20).map { animeItem(it.toString(), true) } +
            (1..5).map { animeItem(it.toString(), false) } +
            (1..3).map { genshinItem(it.toString()) }

        val result = enforcer.enforce("seq1", candidates, now)

        val animeCount = result.items.count { it.kind == ContentEntityKind.ANIME }
        val genshinCount = result.items.count { it.kind != ContentEntityKind.ANIME }
        assertEquals(19, animeCount)
        assertEquals(1, genshinCount)
        assertEquals(20, result.items.size)
        assertFalse(result.isPartial)
        assertNull(result.shortfallDescription)
    }

    @Test
    fun animePortionConvergesTo9ExternalPer1Ai() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        // Plenty of external and AI anime.
        val candidates = (1..17).map { animeItem(it.toString(), true) } +
            (1..3).map { animeItem(it.toString(), false) } +
            (1..3).map { genshinItem(it.toString()) }

        val result = enforcer.enforce("seq2", candidates, now)

        val animeItems = result.items.filter { it.kind == ContentEntityKind.ANIME }
        val externalCount = animeItems.count { it.isExternalVerified }
        val aiCount = animeItems.count { !it.isExternalVerified }
        // 19 anime items with ~9:1 external:AI ratio.
        assertEquals(19, animeItems.size)
        assertTrue("External anime should be ~9, got $externalCount", externalCount >= 8)
        assertTrue("AI anime should be ~1-2, got $aiCount", aiCount <= 2)
    }

    @Test
    fun unknownProvenanceIsNotExternalVerified() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val unknownItem = FeedRatioEnforcer.FeedItem(
            entity = ContentEntity(
                id = ContentEntityId("varesa:anime:test:unknown"),
                kind = ContentEntityKind.ANIME,
                display = EntityDisplayMetadata(title = "Unknown")
            ),
            assets = emptyList(),
            kind = ContentEntityKind.ANIME,
            aiProvenance = AiProvenanceStatus.UNKNOWN,
            isExternalVerified = false
        )
        val candidates = listOf(unknownItem) + (1..18).map { animeItem(it.toString(), true) } +
            (1..2).map { genshinItem(it.toString()) }

        val result = enforcer.enforce("seq3", candidates, now)

        // UNKNOWN item should NOT count toward external quota.
        val animeItems = result.items.filter { it.kind == ContentEntityKind.ANIME }
        val externalCount = animeItems.count { it.isExternalVerified }
        assertTrue("External anime should be >= 8, got $externalCount", externalCount >= 8)
        // UNKNOWN provenance items should appear as non-external.
        val nonExternalAnime = animeItems.count { !it.isExternalVerified }
        assertTrue("UNKNOWN item should be treated as non-external", nonExternalAnime >= 1)
    }

    @Test
    fun insufficientPoolReturnsPartialFeedAndRecordsShortfall() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        // Only 1 external anime, no AI anime, 1 Genshin.
        val candidates = listOf(
            animeItem("1", true),
            genshinItem("1")
        )

        val result = enforcer.enforce("seq4", candidates, now)

        assertTrue(result.isPartial)
        assertNotNull(result.shortfallDescription)
        assertTrue(result.shortfallDescription!!.contains("external_anime_pool") ||
            result.shortfallDescription!!.contains("ai_anime_pool"))
        val state = enforcer.quotaStateFor("seq4")
        assertTrue(state.shortfalls.isNotEmpty())
        // Only the available items should be returned.
        assertEquals(2, result.items.size)
    }

    @Test
    fun rollingQuotaPersistsAcrossCalls() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val candidates = (1..25).map { animeItem(it.toString(), true) } +
            (1..5).map { animeItem(it.toString(), false) } +
            (1..5).map { genshinItem(it.toString()) }

        val first = enforcer.enforce("seq5", candidates, now)
        val stateAfterFirst = enforcer.quotaStateFor("seq5")
        assertEquals(19, stateAfterFirst.animeEmitted)
        assertEquals(1, stateAfterFirst.genshinEmitted)

        val second = enforcer.enforce("seq5", candidates, now)
        val stateAfterSecond = enforcer.quotaStateFor("seq5")
        // Quota accumulates across calls in the same sequence.
        assertEquals(38, stateAfterSecond.animeEmitted)
        assertEquals(2, stateAfterSecond.genshinEmitted)
    }

    @Test
    fun separateSequencesHaveIndependentQuota() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val candidates = (1..25).map { animeItem(it.toString(), true) } +
            (1..5).map { animeItem(it.toString(), false) } +
            (1..5).map { genshinItem(it.toString()) }

        enforcer.enforce("seqA", candidates, now)
        enforcer.enforce("seqB", candidates, now)

        assertEquals(19, enforcer.quotaStateFor("seqA").animeEmitted)
        assertEquals(19, enforcer.quotaStateFor("seqB").animeEmitted)
        assertEquals(2, enforcer.sequenceKeys().size)
    }

    @Test
    fun resetSequenceClearsQuota() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val candidates = (1..17).map { animeItem(it.toString(), true) } +
            (1..3).map { animeItem(it.toString(), false) } +
            (1..5).map { genshinItem(it.toString()) }

        enforcer.enforce("seq6", candidates, now)
        assertEquals(19, enforcer.quotaStateFor("seq6").animeEmitted)

        enforcer.resetSequence("seq6")
        val fresh = enforcer.quotaStateFor("seq6")
        assertEquals(0, fresh.animeEmitted)
        assertEquals(0, fresh.genshinEmitted)
    }

    @Test
    fun emptyCandidatesReturnsEmptyPartialFeed() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val result = enforcer.enforce("seq7", emptyList(), now)

        assertTrue(result.isPartial)
        assertTrue(result.items.isEmpty())
        assertNotNull(result.shortfallDescription)
    }

    @Test
    fun aiAnimeNeverExceedsTenPercentOfAnime() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        // Overwhelmingly AI anime candidates, no external.
        val candidates = (1..25).map { animeItem(it.toString(), false) } +
            (1..5).map { genshinItem(it.toString()) }

        val result = enforcer.enforce("seq8", candidates, now)
        val animeItems = result.items.filter { it.kind == ContentEntityKind.ANIME }

        // With no external items, no AI items are allowed either (9:1 ratio).
        assertTrue("Anime should be empty when no external items available, got ${animeItems.size}",
            animeItems.isEmpty())
        assertTrue(result.isPartial)
    }
}
