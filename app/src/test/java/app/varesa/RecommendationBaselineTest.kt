package app.varesa

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationBaselineTest {

    private val now = 1_700_000_000_000L

    private fun animeItem(id: String, genres: List<String>, external: Boolean): FeedRatioEnforcer.FeedItem =
        FeedRatioEnforcer.FeedItem(
            entity = ContentEntity(
                id = ContentEntityId("varesa:anime:test:$id"),
                kind = ContentEntityKind.ANIME,
                display = EntityDisplayMetadata(title = "Anime $id"),
                genres = genres
            ),
            assets = emptyList(),
            kind = ContentEntityKind.ANIME,
            aiProvenance = if (external) AiProvenanceStatus.NOT_AI else AiProvenanceStatus.AI,
            isExternalVerified = external
        )

    private fun genshinItem(id: String, genres: List<String> = emptyList()): FeedRatioEnforcer.FeedItem =
        FeedRatioEnforcer.FeedItem(
            entity = ContentEntity(
                id = ContentEntityId("varesa:genshin:test:$id"),
                kind = ContentEntityKind.GENSHIN_GAME,
                display = EntityDisplayMetadata(title = "Genshin $id"),
                genres = genres
            ),
            assets = emptyList(),
            kind = ContentEntityKind.GENSHIN_GAME,
            aiProvenance = AiProvenanceStatus.NOT_AI,
            isExternalVerified = true
        )

    @Test
    fun recommendationsRestrictedToAnimeAndGenshin() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val baseline = RecommendationBaseline(enforcer)
        val savedAnime = listOf(
            Anime(id = "1", title = "Saved", description = "", genres = listOf("Action"), year = "2020",
                imageUrl = "", coverUrl = "", canonicalUrl = "")
        )
        val candidates = (1..15).map { animeItem(it.toString(), listOf("Action"), true) } +
            (1..3).map { genshinItem(it.toString()) }

        val result = baseline.recommend(savedAnime, candidates, "seq1", now)

        assertTrue(result.items.all { it.kind == ContentEntityKind.ANIME ||
            it.kind == ContentEntityKind.GENSHIN_GAME })
    }

    @Test
    fun savedGenresDriveRanking() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val baseline = RecommendationBaseline(enforcer)
        val savedAnime = listOf(
            Anime(id = "1", title = "Saved", description = "", genres = listOf("Sci-Fi"), year = "2020",
                imageUrl = "", coverUrl = "", canonicalUrl = "")
        )
        // Action anime should rank below Sci-Fi anime.
        val actionAnime = animeItem("action", listOf("Action"), true)
        val scifiAnime = animeItem("scifi", listOf("Sci-Fi"), true)
        val candidates = listOf(actionAnime, scifiAnime) +
            (1..18).map { animeItem("filler$it", listOf("Drama"), true) }

        val result = baseline.recommend(savedAnime, candidates, "seq2", now)

        val scifiIndex = result.items.indexOfFirst { it.entity.id.value.contains("scifi") }
        val actionIndex = result.items.indexOfFirst { it.entity.id.value.contains("action") }
        // Sci-Fi should appear before Action (higher genre overlap).
        assertTrue(scifiIndex >= 0 && actionIndex >= 0)
        assertTrue(scifiIndex < actionIndex)
    }

    @Test
    fun nonAnimeAndNonGenshinAreExcluded() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val baseline = RecommendationBaseline(enforcer)
        val savedAnime: List<Anime> = emptyList()

        // No non-anime/non-genshin kinds exist in our model, but ensure only those kinds appear.
        val candidates = (1..20).map { animeItem(it.toString(), listOf("Action"), true) }

        val result = baseline.recommend(savedAnime, candidates, "seq3", now)

        assertTrue(result.items.all { it.kind == ContentEntityKind.ANIME ||
            it.kind == ContentEntityKind.GENSHIN_GAME ||
            it.kind == ContentEntityKind.GENSHIN_CHARACTER })
    }

    @Test
    fun emptySavedAnimeStillProducesPopularBaseline() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val baseline = RecommendationBaseline(enforcer)
        val candidates = (1..25).map { animeItem(it.toString(), listOf("Action"), true) } +
            (1..5).map { animeItem(it.toString(), listOf("Action"), false) } +
            (1..5).map { genshinItem(it.toString()) }

        val result = baseline.recommend(emptyList(), candidates, "seq4", now)

        assertEquals(20, result.items.size)
        assertFalse(result.isPartial)
    }

    @Test
    fun ratiosAppliedToRecommendations() = runBlocking {
        val enforcer = FeedRatioEnforcer(slateSize = 20)
        val baseline = RecommendationBaseline(enforcer)
        val savedAnime = listOf(
            Anime(id = "1", title = "Saved", description = "", genres = listOf("Action"), year = "2020",
                imageUrl = "", coverUrl = "", canonicalUrl = "")
        )
        val candidates = (1..25).map { animeItem(it.toString(), listOf("Action"), true) } +
            (1..5).map { animeItem(it.toString(), listOf("Action"), false) } +
            (1..5).map { genshinItem(it.toString()) }

        val result = baseline.recommend(savedAnime, candidates, "seq5", now)

        val animeCount = result.items.count { it.kind == ContentEntityKind.ANIME }
        val genshinCount = result.items.count { it.kind != ContentEntityKind.ANIME }
        assertEquals(19, animeCount)
        assertEquals(1, genshinCount)
    }
}
