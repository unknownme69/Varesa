package app.varesa

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Normalized cache for discovery entities and media assets.
 *
 * Stores [ContentEntity] and [MediaAsset] metadata keyed by their stable,
 * provider-qualified identifiers. Media bytes themselves are NOT cached here
 * (metadata caching is separated from media-byte caching); this layer records
 * *where* media lives and *whether* it may be used.
 *
 * Every media operation is rights-gated: [getAssetForUse] returns an asset only
 * when [MediaAsset.permits] allows the requested [MediaUse] at the given time.
 * Until a Kitsu asset's rights are reviewed, [MediaPermissions.permittedUses]
 * is empty and every use is denied (default-denied).
 *
 * Concurrency: all mutable state is guarded by a single lock so the cache is
 * safe to call from multiple coroutines/dispatchers.
 *
 * Storage is pluggable via [CacheStorage]; a [SharedPreferencesCacheStorage]
 * implementation reuses Android SharedPreferences (the same mechanism
 * [VaresaStore] uses) so no new persistence technology is introduced.
 */
class NormalizedCache private constructor(
    private val storage: CacheStorage,
    private val maxSize: Int,
) {

    private val lock = Any()
    /** Entries currently resident in memory, mirrored to storage. */
    private val entries = ConcurrentHashMap<String, CacheEntry>()
    /** providerId -> freshUntilEpochMillis (provider-level cache freshness TTL). */
    private val providerFreshUntil = ConcurrentHashMap<String, Long>()

    constructor(storage: CacheStorage) : this(storage, 500)

    constructor(storage: CacheStorage, maxSize: Int) : this(storage, maxSize)

    /** Put an entity, tagged with the current time and its provider TTL. */
    fun putEntity(entity: ContentEntity, nowEpochMillis: Long = System.currentTimeMillis()) {
        val providerId = providerOf(entity)
        val ttl = providerFreshUntil[providerId?.value ?: ""]
        val expiresAt = if (ttl != null) nowEpochMillis + ttl else null
        val key = entityKey(entity.id)
        lockSynchronized {
            entries[key] = CacheEntry(
                json = DiscoveryDomainJsonCodec.encodeEntity(entity),
                retrievedAt = nowEpochMillis,
                expiresAt = expiresAt,
                providerId = providerId
            )
            persist()
            enforceSizeLimitLocked()
        }
    }

    /** Get an entity if present and not expired. Returns null and evicts if expired. */
    fun getEntity(id: ContentEntityId, nowEpochMillis: Long = System.currentTimeMillis()): ContentEntity? {
        val key = entityKey(id)
        lockSynchronized {
            val entry = entries[key] ?: return null
            if (isExpiredLocked(entry, nowEpochMillis)) {
                entries.remove(key)
                persist()
                return null
            }
            return decodeEntity(entry.json)
        }
    }

    /** Put a media asset. Rights are stored on the asset itself; this records metadata only. */
    fun putAsset(asset: MediaAsset, nowEpochMillis: Long = System.currentTimeMillis()) {
        lockSynchronized {
            entries[assetKey(asset.id)] = CacheEntry(
                json = DiscoveryDomainJsonCodec.encodeAsset(asset),
                retrievedAt = nowEpochMillis,
                expiresAt = asset.expiresAtEpochMillis,
                providerId = asset.id.providerId
            )
            persist()
            enforceSizeLimitLocked()
        }
    }

    /**
     * Get a media asset for a specific use, rights-gated.
     *
     * Returns the asset only when it is present, not expired, and
     * [MediaAsset.permits](use, nowEpochMillis). Otherwise returns null (and
     * evicts expired entries). Never returns an asset whose rights are
     * unreviewed or not permitted for the requested use.
     */
    fun getAssetForUse(
        assetId: ProviderQualifiedId,
        use: MediaUse,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): MediaAsset? {
        val key = assetKey(assetId)
        lockSynchronized {
            val entry = entries[key] ?: return null
            if (isExpiredLocked(entry, nowEpochMillis)) {
                entries.remove(key)
                persist()
                return null
            }
            val asset = decodeAsset(entry.json)
            if (!asset.permits(use, nowEpochMillis)) return null
            return asset
        }
    }

    /** Get raw asset metadata without a rights check. Callers must check [MediaAsset.permits] themselves. */
    fun getAsset(
        assetId: ProviderQualifiedId,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): MediaAsset? {
        val key = assetKey(assetId)
        lockSynchronized {
            val entry = entries[key] ?: return null
            if (isExpiredLocked(entry, nowEpochMillis)) {
                entries.remove(key)
                persist()
                return null
            }
            return decodeAsset(entry.json)
        }
    }

    /** Provider-level cache freshness. Returns true when the provider's data is still fresh. */
    fun isProviderFresh(providerId: ProviderId, nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        val freshUntil = providerFreshUntil[providerId.value]
        return freshUntil != null && nowEpochMillis < freshUntil
    }

    /** Mark a provider's cached data as fresh until the given epoch millis. */
    fun setProviderFreshUntil(providerId: ProviderId, freshUntilEpochMillis: Long) {
        lockSynchronized {
            providerFreshUntil[providerId.value] = freshUntilEpochMillis
            persist()
        }
    }

    /** Remove every cached entry belonging to a provider (invalidation). */
    fun invalidateProvider(providerId: ProviderId) {
        lockSynchronized {
            entries.entries
                .filter { it.value.providerId == providerId }
                .forEach { (key, _) -> entries.remove(key) }
            providerFreshUntil.remove(providerId.value)
            persist()
        }
    }

    /** Evict all entries expired as of now. Returns the number evicted. */
    fun evictExpired(nowEpochMillis: Long = System.currentTimeMillis()): Int {
        lockSynchronized {
            val expired = entries.entries.filter { isExpiredLocked(it.value, nowEpochMillis) }
            expired.forEach { (key, _) -> entries.remove(key) }
            if (expired.isNotEmpty()) persist()
            return expired.size
        }
    }

    /** Enforce the bounded size limit by evicting the eldest entries first. */
    fun enforceSizeLimit() {
        lockSynchronized { enforceSizeLimitLocked() }
    }

    /** Total number of cached entries (entities + assets). */
    fun size(): Int = lockSynchronized { entries.size }

    /** Clear the entire cache. */
    fun clear() {
        lockSynchronized {
            entries.clear()
            providerFreshUntil.clear()
            persist()
        }
    }

    /** Number of entity entries. */
    fun entityCount(): Int = lockSynchronized {
        entries.keys.count { it.startsWith("e:") }
    }

    /** Number of asset entries. */
    fun assetCount(): Int = lockSynchronized {
        entries.keys.count { it.startsWith("a:") }
    }

    // ---- private ----

    private inline fun <T> lockSynchronized(block: () -> T): T = synchronized(lock, block)

    private fun entityKey(id: ContentEntityId) = "e:${id.value}"
    private fun assetKey(id: ProviderQualifiedId) = "a:${id.providerId.value}:${id.remoteId}"

    private fun providerOf(entity: ContentEntity): ProviderId? =
        entity.externalIds.map { it.providerId }.firstOrNull()

    private fun isExpiredLocked(entry: CacheEntry, now: Long): Boolean {
        if (entry.expiresAt != null && now >= entry.expiresAt) return true
        // Provider-level TTL expiry for entries without an explicit expiresAt.
        entry.providerId?.let { pid ->
            val ttl = providerFreshUntil[pid.value]
            if (ttl != null && now >= entry.retrievedAt + ttl) return true
        }
        return false
    }

    private fun enforceSizeLimitLocked() {
        while (entries.size > maxSize) {
            val eldest = entries.entries.minByOrNull { it.value.retrievedAt }?.key
            if (eldest == null) break
            entries.remove(eldest)
        }
        persist()
    }

    private fun persist() {
        val data = JSONObject().apply {
            put("version", 1)
            put("retrievedAt", System.currentTimeMillis())
            val e = JSONObject()
            entries.forEach { (key, entry) ->
                e.put(key, entry.toJson())
            }
            put("entries", e)
            val p = JSONObject()
            providerFreshUntil.forEach { (k, v) -> p.put(k, v) }
            put("providerFreshness", p)
        }
        storage.write(CACHE_KEY, data.toString())
    }

    private fun load() {
        val json = storage.read(CACHE_KEY)
        if (json.isNullOrBlank()) return
        try {
            val root = JSONObject(json)
            val entriesJson = root.optJSONObject("entries") ?: return
            entriesJson.keys().forEach { key ->
                try {
                    entries[key] = CacheEntry.fromJson(entriesJson.getJSONObject(key))
                } catch (_: Exception) {
                    // Corrupt entry: drop it rather than failing the whole cache.
                    entries.remove(key)
                }
            }
            val freshnessJson = root.optJSONObject("providerFreshness") ?: return
            freshnessJson.keys().forEach { k ->
                val v = freshnessJson.optLong(k, -1L)
                if (v != -1L) providerFreshUntil[k] = v
            }
        } catch (_: Exception) {
            // Corrupt cache: reset rather than crashing (corrupt-cache recovery).
            entries.clear()
            providerFreshUntil.clear()
        }
    }

    private fun decodeEntity(json: String): ContentEntity =
        try { DiscoveryDomainJsonCodec.decodeEntity(json) } catch (_: Exception) {
            throw IllegalArgumentException("Corrupt cached entity JSON")
        }

    private fun decodeAsset(json: String): MediaAsset =
        try { DiscoveryDomainJsonCodec.decodeAsset(json) } catch (_: Exception) {
            throw IllegalArgumentException("Corrupt cached asset JSON")
        }

    init { load() }

    private data class CacheEntry(
        val json: String,
        val retrievedAt: Long,
        val expiresAt: Long?,
        val providerId: ProviderId?
    ) {
        val isEntity: Boolean get() = providerId != null && json.contains("\"kind\"")

        fun toJson(): JSONObject = JSONObject().apply {
            put("v", json)
            put("r", retrievedAt)
            put("x", expiresAt ?: -1L)
            if (providerId != null) put("p", providerId.value) else put("p", JSONObject.NULL)
        }

        companion object {
            fun fromJson(json: JSONObject): CacheEntry = CacheEntry(
                json = json.getString("v"),
                retrievedAt = json.optLong("r", 0),
                expiresAt = json.optLong("x", -1L).takeIf { it >= 0 },
                providerId = json.optString("p").takeIf { it.isNotBlank() }?.let { ProviderId(it) }
            )
        }
    }

    companion object {
        private const val CACHE_KEY = "normalized_cache_v1"
    }
}

/** Pluggable storage for the normalized cache. */
interface CacheStorage {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun remove(key: String)
}

/** In-memory storage for tests and non-persisted caches. */
class InMemoryCacheStorage : CacheStorage {
    private val store = ConcurrentHashMap<String, String>()
    override fun read(key: String): String? = store[key]
    override fun write(key: String, value: String) { store[key] = value }
    override fun remove(key: String) { store.remove(key) }
}

/**
 * SharedPreferences-backed storage, reusing the same persistence mechanism
 * [VaresaStore] uses. No new storage technology is introduced.
 */
class SharedPreferencesCacheStorage private constructor(
    private val prefs: SharedPreferences
) : CacheStorage {
    constructor(context: Context, name: String = "varesa_normalized_cache") :
        this(context.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun read(key: String): String? = prefs.getString(key, null)
    override fun write(key: String, value: String) = prefs.edit().putString(key, value).apply()
    override fun remove(key: String) = prefs.edit().remove(key).apply()
}
