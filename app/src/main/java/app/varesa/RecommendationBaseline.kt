package app.varesa

/**
 * Recommendation baseline restricted to anime and Genshin content.
 *
 * Ranks discovery candidates using viewing behaviour (genre overlap with saved
 * anime) while respecting the anime/Genshin content restrictions and feed ratios.
 * Only anime and Genshin candidates are ever recommended.
 */
class RecommendationBaseline(
    private val ratioEnforcer: FeedRatioEnforcer
) {

    /**
     * Build a recommendation slate from candidates based on saved anime viewing
     * behaviour, restricted to anime and Genshin.
     *
     * @param savedAnime the user's saved/favourited anime (viewing behaviour signal).
     * @param candidates all candidate entities/assets (already rights-filtered).
     * @param sequenceKey feed sequence key for rolling quota persistence.
     * @param nowEpochMillis current time.
     */
    suspend fun recommend(
        savedAnime: List<Anime>,
        candidates: List<FeedRatioEnforcer.FeedItem>,
        sequenceKey: String,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): FeedRatioEnforcer.EnforcedFeed {
        // Restrict candidates to anime and Genshin only.
        val restricted = candidates.filter { item ->
            item.kind == ContentEntityKind.ANIME ||
                item.kind == ContentEntityKind.GENSHIN_GAME ||
                item.kind == ContentEntityKind.GENSHIN_CHARACTER
        }

        // Score candidates by genre overlap with saved anime.
        val savedGenreSet = savedAnime.flatMap { it.genres }.toSet()
        val scored = restricted.sortedWith(
            compareByDescending<FeedRatioEnforcer.FeedItem> { item ->
                genreOverlapScore(item.entity, savedGenreSet)
            }.thenBy { item.entity.id.value }
        )

        return ratioEnforcer.enforce(sequenceKey, scored, nowEpochMillis)
    }

    private fun genreOverlapScore(entity: ContentEntity, savedGenres: Set<String>): Int {
        val entityGenres = entity.genres.toSet()
        return entityGenres.intersect(savedGenres).size
    }
}
