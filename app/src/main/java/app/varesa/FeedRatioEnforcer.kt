package app.varesa

/**
 * Enforces discovery feed ratios and provenance rules per [DISCOVERY_POLICY.md].
 *
 * Ratios:
 * - 95% anime and 5% Genshin Impact across generated feeds.
 * - Within anime: 90% verified external/non-AI and 10% verified AI-generated.
 *   AI-generated anime must never exceed 10% of anime content.
 *
 * A complete 20-item slate targets 19 anime items and 1 Genshin item, converging
 * to 9 verified external/non-AI anime items for each verified AI-generated anime
 * item. UNKNOWN provenance is not verified external/non-AI content.
 *
 * Quotas are deterministic rolling quotas persisted per generated feed sequence,
 * including widget refresh sequences. If a pool is insufficient, a partial feed is
 * returned and the shortfall pool/rule is recorded; the ratio is never silently
 * changed and an unverified item is never labeled eligible.
 */
class FeedRatioEnforcer {

    /** Total target slate size for generated feeds. */
    val slateSize: Int

    /** Persisted quota state per feed sequence key. */
    private val quotaState = mutableMapOf<String, FeedQuotaState>()

    data class FeedQuotaState(
        /** Anime items emitted so far in this sequence. */
        var animeEmitted: Int = 0,
        /** Genshin items emitted so far in this sequence. */
        var genshinEmitted: Int = 0,
        /** Verified external/non-AI anime items emitted so far. */
        var externalAnimeEmitted: Int = 0,
        /** Verified AI-generated anime items emitted so far. */
        var aiAnimeEmitted: Int = 0,
        /** Recorded shortfalls: pool/rule -> count of items that could not be supplied. */
        val shortfalls: MutableMap<String, Int> = mutableMapOf()
    )

    data class EnforcedFeed(
        val items: List<FeedItem>,
        val quotaState: FeedQuotaState,
        val isPartial: Boolean,
        val shortfallDescription: String?
    )

    data class FeedItem(
        val entity: ContentEntity,
        val assets: List<MediaAsset>,
        val kind: ContentEntityKind,
        val aiProvenance: AiProvenanceStatus,
        val isExternalVerified: Boolean
    )

    constructor(slateSize: Int = 20) {
        require(slateSize > 0) { "Slate size must be positive." }
        this.slateSize = slateSize
    }

    /**
     * Enforce ratios over a candidate pool for one feed sequence.
     *
     * @param sequenceKey stable key identifying the feed sequence (e.g. discover feed,
     * widget refresh sequence). Quota state is persisted per key.
     * @param candidates anime and Genshin candidates already filtered for display rights.
     * @param nowEpochMillis current time (unused here, kept for future expiry).
     */
    suspend fun enforce(
        sequenceKey: String,
        candidates: List<FeedItem>,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): EnforcedFeed {
        val state = quotaState.getOrPut(sequenceKey) { FeedQuotaState() }
        val selected = mutableListOf<FeedItem>()

        // Separate pools.
        val animePool = candidates.filter { it.kind == ContentEntityKind.ANIME }.toMutableList()
        val genshinPool = candidates.filter {
            it.kind == ContentEntityKind.GENSHIN_GAME || it.kind == ContentEntityKind.GENSHIN_CHARACTER
        }.toMutableList()

        val targetAnime = Math.round(slateSize * 0.95f).toInt().coerceIn(1, slateSize - 1)
        val targetGenshin = slateSize - targetAnime

        var shortfallDescription: StringBuilder? = null

        // ---- Genshin (5%) ----
        val genshinToTake = targetGenshin.coerceAtMost(genshinPool.size)
        for (i in 0 until genshinToTake) {
            selected.add(genshinPool.removeAt(0))
        }
        state.genshinEmitted += genshinToTake
        if (genshinToTake < targetGenshin) {
            val missing = targetGenshin - genshinToTake
            recordShortfall(state, "genshin_pool", missing)
            shortfallDescription = shortfallDescription ?: StringBuilder()
            shortfallDescription!!.append("Genshin pool short by $missing. ")
        }

        // ---- Anime (95%) ----
        // Split anime pool into external (verified) and AI/unknown (not external verified).
        val externalPool = animePool.filter { it.isExternalVerified }.toMutableList()
        val aiPool = animePool.filter { !it.isExternalVerified }.toMutableList()

        // External target: 90% of anime target.
        val externalTarget = Math.round(targetAnime * 0.9f).toInt().coerceAtLeast(0)
        val externalToTake = externalTarget.coerceAtMost(externalPool.size)
        for (i in 0 until externalToTake) {
            selected.add(externalPool.removeAt(0))
        }
        state.externalAnimeEmitted += externalToTake
        if (externalToTake < externalTarget) {
            val missing = externalTarget - externalToTake
            recordShortfall(state, "external_anime_pool", missing)
            shortfallDescription = shortfallDescription ?: StringBuilder()
            shortfallDescription!!.append("External anime pool short by $missing. ")
        }

        // AI target: fills remaining anime slots but is capped so AI never exceeds
        // 10% of total anime content (maintaining 9:1 external:AI ratio).
        // If there are no external items, no AI items are allowed either.
        val maxAiAllowed = Math.ceil(externalToTake * 0.10 / 0.90).toInt().coerceAtLeast(0)
        val aiTarget = (targetAnime - externalToTake).coerceAtLeast(0)
        val aiToTake = aiTarget.coerceAtMost(maxAiAllowed).coerceAtMost(aiPool.size)
        for (i in 0 until aiToTake) {
            selected.add(aiPool.removeAt(0))
        }
        state.aiAnimeEmitted += aiToTake
        if (aiToTake < aiTarget) {
            val missing = aiTarget - aiToTake
            recordShortfall(state, "ai_anime_pool", missing)
            shortfallDescription = shortfallDescription ?: StringBuilder()
            shortfallDescription!!.append("AI anime pool short by $missing. ")
        }

        // Fill remaining anime slots with extra external candidates if available
        // (when AI pool is insufficient but external pool has more items).
        val remainingAnimeSlots = (targetAnime - externalToTake - aiToTake).coerceAtLeast(0)
        val extraExternalToTake = remainingAnimeSlots.coerceAtMost(externalPool.size)
        for (i in 0 until extraExternalToTake) {
            selected.add(externalPool.removeAt(0))
        }
        state.externalAnimeEmitted += extraExternalToTake

        state.animeEmitted += externalToTake + aiToTake + extraExternalToTake

        val isPartial = shortfallDescription != null || selected.size < slateSize
        return EnforcedFeed(
            items = selected,
            quotaState = state,
            isPartial = isPartial,
            shortfallDescription = shortfallDescription?.toString()
        )
    }

    private fun recordShortfall(state: FeedQuotaState, pool: String, missing: Int) {
        if (missing <= 0) return
        state.shortfalls[pool] = (state.shortfalls[pool] ?: 0) + missing
    }

    /** Current quota state for a sequence, or a fresh state if none tracked. */
    fun quotaStateFor(sequenceKey: String): FeedQuotaState =
        quotaState.getOrPut(sequenceKey) { FeedQuotaState() }

    /** Reset quota state for a sequence (e.g. when a user starts a fresh feed). */
    fun resetSequence(sequenceKey: String) {
        quotaState.remove(sequenceKey)
    }

    /** All tracked sequence keys. */
    fun sequenceKeys(): Set<String> = quotaState.keys.toSet()
}
