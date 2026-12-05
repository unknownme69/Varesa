package app.varesa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * Shared, provider-isolated discovery repository.
 *
 * Orchestrates [ContentProvider] instances without any Compose or UI dependency.
 * Each provider is fetched with its own native cursor and page size; one provider's
 * failure never erases another provider's successful results.
 *
 * Concurrency is bounded per repository instance. Identical in-flight requests for
 * the same provider share a single network call (request deduplication).
 */
class DiscoveryRepository private constructor(
    private val dispatcher: CoroutineDispatcher,
    private val maxConcurrentRequests: Int,
) {

    private val providers = ConcurrentHashMap<ProviderId, ContentProvider>()
    private val inFlight =
        ConcurrentHashMap<String, CompletableDeferred<ProviderOutcome>>()
    private val semaphore = Semaphore(maxConcurrentRequests)

    constructor(
        dispatcher: CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
        maxConcurrentRequests: Int = 4,
    ) : this(dispatcher, maxConcurrentRequests)

    /** Registers a provider. Duplicate provider IDs replace the previous registration. */
    fun registerProvider(provider: ContentProvider) {
        providers[provider.identity.id] = provider
    }

    /** Currently registered providers, in registration order is not guaranteed. */
    fun providers(): List<ContentProvider> = providers.values.toList()

    /**
     * Fetches from every registered provider concurrently (bounded by
     * [maxConcurrentRequests]) and aggregates into a single [DiscoveryResult].
     *
     * Each provider receives [request] unchanged, including its cursor, so providers
     * apply their own native pagination and reject cursors belonging to other
     * providers. A provider that throws returns a source-scoped error page instead of
     * failing the whole aggregation.
     *
     * Cancellation propagates; partial results from providers that already completed
     * are still returned.
     */
    suspend fun fetch(request: DiscoveryRequest): DiscoveryResult =
        withContext(dispatcher) {
            supervisorScope {
                val jobs = providers.values.map { provider ->
                    async(start = CoroutineStart.LAZY) {
                        semaphore.acquire()
                        try {
                            fetchProviderOutcome(provider, request)
                        } finally {
                            semaphore.release()
                        }
                    }
                }
                jobs.forEach { it.start() }
                val outcomes = jobs.map { it.await() }
                aggregate(outcomes)
            }
        }

    /**
     * A provider page paired with the provider that produced it, so aggregation can
     * attribute results and errors to the correct source even when the page carries
     * no error.
     */
    private data class ProviderOutcome(
        val providerId: ProviderId,
        val page: ProviderPage
    )

    private suspend fun fetchProviderOutcome(provider: ContentProvider, request: DiscoveryRequest): ProviderOutcome {
        val key = requestKey(provider.identity.id, request)
        val owned = CompletableDeferred<ProviderOutcome>()
        val existing = inFlight.putIfAbsent(key, owned)
        val deferred = existing ?: owned

        return if (existing == null) {
            try {
                val page = provider.fetch(request)
                val outcome = ProviderOutcome(provider.identity.id, page)
                deferred.complete(outcome)
                outcome
            } catch (cancelled: CancellationException) {
                deferred.completeExceptionally(cancelled)
                throw cancelled
            } catch (error: Exception) {
                val outcome = ProviderOutcome(
                    provider.identity.id,
                    buildErrorPage(provider, error)
                )
                deferred.complete(outcome)
                outcome
            } finally {
                inFlight.remove(key, owned)
            }
        } else {
            deferred.await()
        }
    }

    private fun requestKey(providerId: ProviderId, request: DiscoveryRequest): String {
        val cursor = request.cursor?.let { ProviderCursorCodec.encode(it) } ?: "none"
        return "${providerId.value}|${request.operation.name}|${request.query.orEmpty()}" +
            "|${request.pageSizeHint ?: -1}|${request.filters.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }}" +
            "|$cursor"
    }

    private fun buildErrorPage(provider: ContentProvider, error: Exception): ProviderPage =
        ProviderPage(
            entities = emptyList(),
            assets = emptyList(),
            nextCursor = null,
            freshness = ProviderFreshness(retrievedAtEpochMillis = System.currentTimeMillis()),
            error = ProviderError(
                providerId = provider.identity.id,
                kind = ProviderErrorKind.UNKNOWN,
                message = error.message ?: "Provider ${provider.identity.id.value} failed.",
                retryability = ProviderRetryability.UNKNOWN
            )
        )

    private fun aggregate(outcomes: List<ProviderOutcome>): DiscoveryResult {
        val providerPages = buildMap<ProviderId, ProviderPage>() {
            outcomes.forEach { put(it.providerId, it.page) }
        }

        val entities = buildList {
            val seen = HashSet<ContentEntityId>()
            outcomes.forEach { outcome ->
                outcome.page.entities.forEach { entity ->
                    if (entity.id in seen) return@forEach
                    seen.add(entity.id)
                    add(entity)
                }
            }
        }

        val assets = buildList {
            val seen = HashSet<ProviderQualifiedId>()
            outcomes.forEach { outcome ->
                outcome.page.assets.forEach { asset ->
                    if (asset.id in seen) return@forEach
                    seen.add(asset.id)
                    add(asset)
                }
            }
        }

        val errors = buildMap<ProviderId, ProviderError>() {
            outcomes.forEach { (providerId, page) ->
                page.error?.let { put(providerId, it) }
            }
        }

        val rateLimits = buildMap<ProviderId, ProviderRateLimitMetadata>() {
            outcomes.forEach { (providerId, page) ->
                page.rateLimit?.let { put(providerId, it) }
            }
        }

        return DiscoveryResult(
            entities = entities,
            assets = assets,
            providerPages = providerPages,
            errors = errors,
            rateLimits = rateLimits
        )
    }

    /** Aggregated discovery result. One provider's error never removes another's data. */
    data class DiscoveryResult(
        val entities: List<ContentEntity>,
        val assets: List<MediaAsset>,
        /** One entry per provider that participated in the request. */
        val providerPages: Map<ProviderId, ProviderPage>,
        /** Source-scoped errors; keys are provider IDs only. */
        val errors: Map<ProviderId, ProviderError>,
        /** Per-provider rate-limit metadata, where reported. */
        val rateLimits: Map<ProviderId, ProviderRateLimitMetadata>
    ) {
        val isEmpty: Boolean get() = entities.isEmpty() && assets.isEmpty() && errors.isEmpty()
        val hasErrors: Boolean get() = errors.isNotEmpty()
    }
}
