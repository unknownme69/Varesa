package app.varesa

import kotlin.math.min

/**
 * Cross-provider duplicate detection for discovery entities.
 *
 * The same anime or character may be returned by different providers under different
 * Varesa entity IDs (for example Kitsu's `varesa:anime:kitsu:42` and Wikimedia
 * Commons' `varesa:anime:commons:Hunter_x_Hunter`). [ContentEntity.id] is a Varesa
 * internal identifier, while [ContentEntity.externalIds] retain each provider's
 * original identifiers.
 *
 * This detector groups entities whose normalized titles match, retains every
 * provider's original IDs, and records the evidence and confidence for each proposed
 * match. It never merges, discards, or relabels entities; callers decide how to use
 * the groups (for example, to avoid showing the same title twice in a feed or to
 * let the user pick a preferred source).
 */
data class EntityMatch(
    /** The matched entity. */
    val entity: ContentEntity,
    /** Provider that returned this entity. */
    val providerId: ProviderId,
    /** Provider's original remote identifier for this entity. */
    val remoteId: String,
    /** Match confidence, 0.0 (weak) to 1.0 (exact normalized title match). */
    val confidence: Float,
    /** Human-readable evidence for the match. Never fabricated. */
    val evidence: String
)

/** One group of entities that appear to be the same title across providers. */
data class DuplicateGroup(
    /** Preferred representative of the group (the first, richest entry). */
    val primary: ContentEntity,
    /** Other entities that appear to be the same title. */
    val matches: List<EntityMatch>,
    /** Reason the group was formed. */
    val reason: String
)

class DuplicateDetector {

    /**
     * Detects potential duplicate entities across providers.
     *
     * Entities are grouped by their normalized display title. Within each group the
     * first entity is the [primary]; every other entity becomes an [EntityMatch] with
     * its provider and remote ID preserved. Matching is deterministic: given the same
     * input order the output order is identical.
     */
    fun detectDuplicates(entities: List<ContentEntity>): List<DuplicateGroup> {
        val byNormalizedTitle = entities.groupBy { normalizeTitle(it.display.title) }
        return byNormalizedTitle.entries
            .filter { it.value.size > 1 }
            .map { (normalizedTitle, members) ->
                val primary = members.first()
                val matches = members.drop(1).mapIndexed { index, entity ->
                    val externalId = entity.externalIds.firstOrNull()
                    val providerId = externalId?.providerId ?: ProviderId("unknown")
                    val remoteId = externalId?.remoteId ?: entity.id.value
                    val confidence = matchConfidence(entity.display.title, primary.display.title)
                    EntityMatch(
                        entity = entity,
                        providerId = providerId,
                        remoteId = remoteId,
                        confidence = confidence,
                        evidence = "Normalized title '$normalizedTitle' matches '${entity.display.title}' ~ '${primary.display.title}'"
                    )
                }
                DuplicateGroup(
                    primary = primary,
                    matches = matches,
                    reason = "Same normalized title: $normalizedTitle"
                )
            }
    }

    private fun normalizeTitle(title: String): String {
        return title
            .lowercase()
            .replace(Regex("[\\p{Punct}\\s]+"), " ")
            .trim()
    }

    private fun matchConfidence(candidate: String, primary: String): Float {
        val normalizedCandidate = normalizeTitle(candidate)
        val normalizedPrimary = normalizeTitle(primary)
        return if (normalizedCandidate == normalizedPrimary) 1.0f else similarityScore(normalizedCandidate, normalizedPrimary)
    }

    /** Dice-style token overlap similarity, 0.0 to 1.0, used as a lower-confidence signal. */
    private fun similarityScore(a: String, b: String): Float {
        val tokensA = a.split(" ").filter { it.isNotBlank() }.toSet()
        val tokensB = b.split(" ").filter { it.isNotBlank() }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0f
        val intersection = tokensA.intersect(tokensB).size
        val union = tokensA.union(tokensB).size
        return min(intersection / union.toFloat(), 0.9f) // below exact-match confidence
    }
}
