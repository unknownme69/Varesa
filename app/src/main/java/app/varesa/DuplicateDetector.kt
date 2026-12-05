package app.varesa

/** Minimum Dice coefficient for a pair to be reported as a potential duplicate. */
private const val POTENTIAL_MATCH_THRESHOLD = 0.3f

/** Tokenizes a normalized title into a set of non-blank tokens for Dice scoring. */
private fun tokenizeTitle(title: String): Set<String> =
    title.split(" ").filter { it.isNotBlank() }.toSet()

/**
 * Cross-provider duplicate detection for discovery entities.
 *
 * The same anime or character may be returned by different providers under different
 * Varesa entity IDs (for example Kitsu's `varesa:anime:kitsu:42` and Wikimedia
 * Commons' `varesa:anime:commons:Hunter_x_Hunter`). [ContentEntity.id] is a Varesa
 * internal identifier, while [ContentEntity.externalIds] retain each provider's
 * original identifiers.
 *
 * Two tiers of matching are provided:
 *
 * * [detectDuplicates] returns only confirmed duplicates: entities whose normalized
 *   titles match exactly. These are the only matches that may be automatically
 *   deduplicated and merged into a primary entity.
 * * [detectPotentialDuplicates] returns lower-confidence cross-provider title
 *   similarities (fuzzy matches) using the Dice token coefficient. These are never
 *   automatically merged; they are surfaced for review only.
 *
 * Neither matcher merges, discards, or relabels entities; callers decide how to use
 * the results. Matching is deterministic: given the same input order the output order
 * is identical.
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
     * Detects confirmed duplicate entities across providers.
     *
     * Entities are grouped by their normalized display title. Only exact normalized-title
     * matches are confirmed; these are the only matches that
     * [DiscoveryRepository.deduplicateByTitle] may automatically deduplicate and merge
     * into a primary entity. Original provider IDs, external IDs, entity kinds, and
     * deterministic ordering are preserved.
     */
    fun detectDuplicates(entities: List<ContentEntity>): List<DuplicateGroup> {
        val byNormalizedTitle = entities.groupBy { normalizeTitle(it.display.title) }
        return byNormalizedTitle.entries
            .filter { it.value.size > 1 }
            .map { (normalizedTitle, members) ->
                val primary = members.first()
                val matches = members.drop(1).map { entity ->
                    val externalId = entity.externalIds.firstOrNull()
                    EntityMatch(
                        entity = entity,
                        providerId = externalId?.providerId ?: ProviderId("unknown"),
                        remoteId = externalId?.remoteId ?: entity.id.value,
                        confidence = 1.0f,
                        evidence = "Exact normalized title: $normalizedTitle"
                    )
                }
                DuplicateGroup(
                    primary = primary,
                    matches = matches,
                    reason = "Same normalized title: $normalizedTitle"
                )
            }
    }

    /**
     * Detects potential duplicate entities across providers.
     *
     * Identifies lower-confidence cross-provider title similarities using the Dice token
     * coefficient without treating them as confirmed duplicates. Results never reach
     * confidence 1.0, never match an entity against itself, and never match different
     * [ContentEntityKind] values. Provider IDs and remote IDs are preserved.
     */
    fun detectPotentialDuplicates(entities: List<ContentEntity>): List<DuplicateGroup> {
        val prepared = entities.map { entity ->
            Prepared(
                entity = entity,
                normalizedTitle = normalizeTitle(entity.display.title),
                providerId = externalProviderId(entity),
                remoteId = externalRemoteId(entity)
            )
        }

        return prepared.mapIndexed { index, primary ->
            val matches = prepared.drop(index + 1).mapNotNull { candidate ->
                if (primary.entity.id == candidate.entity.id) null
                else if (primary.entity.kind != candidate.entity.kind) null
                else if (primary.providerId == candidate.providerId) null
                else {
                    val score = diceCoefficient(primary.tokens, candidate.tokens)
                    if (score >= POTENTIAL_MATCH_THRESHOLD && score < 1.0f) {
                        EntityMatch(
                            entity = candidate.entity,
                            providerId = candidate.providerId,
                            remoteId = candidate.remoteId,
                            confidence = score,
                            evidence = "Dice similarity ${"%.3f".format(score)} between '${primary.entity.display.title}' and '${candidate.entity.display.title}'"
                        )
                    } else null
                }
            }
            if (matches.isNotEmpty()) {
                DuplicateGroup(
                    primary = primary.entity,
                    matches = matches,
                    reason = "Potential title similarity"
                )
            } else null
        }.filterNotNull()
    }

    private data class Prepared(
        val entity: ContentEntity,
        val normalizedTitle: String,
        val providerId: ProviderId,
        val remoteId: String,
        val tokens: Set<String> = tokenizeTitle(normalizedTitle)
    )

    /** Dice token coefficient: 2 * intersection / (tokenCountA + tokenCountB). */
    private fun diceCoefficient(tokensA: Set<String>, tokensB: Set<String>): Float {
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0f
        val intersection = tokensA.intersect(tokensB).size
        return (2.0f * intersection) / (tokensA.size + tokensB.size)
    }

    private fun normalizeTitle(title: String): String {
        return title
            .lowercase()
            .replace(Regex("[\\p{Punct}\\s]+"), " ")
            .trim()
    }

    private fun externalProviderId(entity: ContentEntity): ProviderId =
        entity.externalIds.firstOrNull()?.providerId ?: ProviderId("unknown")

    private fun externalRemoteId(entity: ContentEntity): String =
        entity.externalIds.firstOrNull()?.remoteId ?: entity.id.value
}
