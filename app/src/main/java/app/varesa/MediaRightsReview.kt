package app.varesa

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-asset rights review. Never grants blanket permissions based on a provider,
 * domain, or licence category. Each asset is reviewed independently and only the
 * uses explicitly permitted for that individual asset are allowed.
 *
 * An asset starts default-denied ([RightsReviewStatus.UNKNOWN] with empty
 * [MediaPermissions.permittedUses]). A review decision moves it to
 * [RightsReviewStatus.VERIFIED] with the specific permitted uses for that
 * individual asset. Clearing a decision returns the asset to default-denied.
 *
 * This class is [persistent]: every decision is written through the supplied
 * [MediaRightsStorage], so approvals survive process death, device restart, and
 * WorkManager recreation. Constructing two reviews with the same storage (for
 * example the shared `varesa_media_rights` preferences file) gives the app and
 * the background worker a single auditable rights source.
 */
class MediaRightsReview(
    private val storage: MediaRightsStorage
) {

    /** Review decisions keyed by asset ID. Empty map = all assets default-denied. */
    private val decisions = ConcurrentHashMap<ProviderQualifiedId, MediaPermissions>()

    init {
        storage.readAll().forEach { (id, permissions) -> decisions[id] = permissions }
    }

    /**
     * Create an in-memory review. Decisions are lost when the instance is dropped;
     * useful for tests and short-lived caches, but not shared across the app and
     * the worker.
     */
    constructor() : this(InMemoryMediaRightsStorage())

    /**
     * Create a review backed by Android SharedPreferences. All instances created
     * with the same [name] read and write the same decisions, so the foreground
     * app and background workers share one auditable rights source.
     */
    constructor(context: Context, name: String = DEFAULT_STORAGE_NAME) :
        this(SharedPreferencesMediaRightsStorage(context, name))

    /** Shared preferences file used by the app and the widget worker. */
    companion object {
        private const val DEFAULT_STORAGE_NAME = "varesa_media_rights"
    }

    /**
     * Record an explicit per-asset review decision. Replaces any prior decision for
     * the same asset. The decision must set VERIFIED status; default-denied is the
     * absence of a decision, not a VERIFIED decision with empty permissions.
     * Persisted to [storage] so the decision survives process death.
     */
    fun review(assetId: ProviderQualifiedId, permissions: MediaPermissions) {
        require(permissions.reviewStatus == RightsReviewStatus.VERIFIED) {
            "A review decision must set VERIFIED status; use clearReview() to deny."
        }
        decisions[assetId] = permissions
        storage.write(assetId, permissions)
    }

    /** Clear a review decision, returning the asset to default-denied (all uses denied). */
    fun clearReview(assetId: ProviderQualifiedId) {
        decisions.remove(assetId)
        storage.remove(assetId)
    }

    /**
     * Apply the review decision (if any) to an asset, returning a rights-reviewed copy.
     * Assets without a decision are returned unchanged (still default-denied).
     * Asset-level expiry and retention are preserved from the original asset.
     */
    fun reviewAsset(asset: MediaAsset): MediaAsset {
        val decision = decisions[asset.id] ?: return asset
        return asset.copy(
            permissions = MediaPermissions(
                reviewStatus = RightsReviewStatus.VERIFIED,
                permittedUses = decision.permittedUses,
                validUntilEpochMillis = decision.validUntilEpochMillis,
                evidence = decision.evidence
            )
        )
    }

    /**
     * Check whether an asset permits a use, applying any review decision.
     * Returns false for unreviewed assets and for uses the review does not permit.
     * The decision is read from the authoritative persistent [storage] on every
     * check, so a decision recorded or revoked by another instance (for example the
     * background worker) is visible here, and a local in-memory cache can never hide
     * a revocation.
     */
    fun permits(asset: MediaAsset, use: MediaUse, nowEpochMillis: Long): Boolean {
        val decision = storage.read(asset.id) ?: return false
        decisions[asset.id] = decision
        return reviewAsset(asset).permits(use, nowEpochMillis)
    }

    /** All currently reviewed asset IDs, read from the authoritative persistent storage. */
    fun reviewedAssetIds(): Set<ProviderQualifiedId> = storage.readAll().keys.toSet()

    /** Number of assets with an active review decision, read from the authoritative persistent storage. */
    fun reviewCount(): Int = storage.readAll().size
}

/** Pluggable storage for persisted review decisions. */
interface MediaRightsStorage {
    /** All persisted decisions. */
    fun readAll(): Map<ProviderQualifiedId, MediaPermissions>
    /** A single persisted decision, or null when the asset is unreviewed. */
    fun read(assetId: ProviderQualifiedId): MediaPermissions?
    /** Persist a single decision. */
    fun write(assetId: ProviderQualifiedId, permissions: MediaPermissions)
    /** Remove a persisted decision. */
    fun remove(assetId: ProviderQualifiedId)
}

/** Non-persisted storage for tests and short-lived caches. */
class InMemoryMediaRightsStorage : MediaRightsStorage {
    private val store = ConcurrentHashMap<ProviderQualifiedId, MediaPermissions>()
    override fun readAll(): Map<ProviderQualifiedId, MediaPermissions> = store.toMap()
    override fun read(assetId: ProviderQualifiedId): MediaPermissions? = store[assetId]
    override fun write(assetId: ProviderQualifiedId, permissions: MediaPermissions) {
        store[assetId] = permissions
    }
    override fun remove(assetId: ProviderQualifiedId) {
        store.remove(assetId)
    }
}

/**
 * SharedPreferences-backed storage for review decisions. Decisions are serialized
 * as JSON under one preferences file, keyed by provider-qualified asset identity.
 * All instances using the same preferences name share the same decisions.
 */
class SharedPreferencesMediaRightsStorage private constructor(
    private val prefs: SharedPreferences
) : MediaRightsStorage {
    constructor(context: Context, name: String) :
        this(context.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun readAll(): Map<ProviderQualifiedId, MediaPermissions> {
        return prefs.getString(DECISIONS_KEY, null)?.let { decodeDecisions(it) } ?: emptyMap()
    }

    override fun read(assetId: ProviderQualifiedId): MediaPermissions? {
        return readAll()[assetId]
    }

    override fun write(assetId: ProviderQualifiedId, permissions: MediaPermissions) {
        val current = readAll().toMutableMap()
        current[assetId] = permissions
        prefs.edit().putString(DECISIONS_KEY, encodeDecisions(current)).apply()
    }

    override fun remove(assetId: ProviderQualifiedId) {
        val current = readAll().toMutableMap()
        current.remove(assetId)
        prefs.edit().putString(DECISIONS_KEY, encodeDecisions(current)).apply()
    }

    private companion object {
        private const val DECISIONS_KEY = "media_rights_decisions"

        private fun encodeDecisions(decisions: Map<ProviderQualifiedId, MediaPermissions>): String =
            JSONObject().apply {
                decisions.entries.forEach { (id, permissions) ->
                    put("${id.providerId.value}:${id.remoteId}", encodePermissions(permissions))
                }
            }.toString()

        private fun encodePermissions(permissions: MediaPermissions): String =
            JSONObject().apply {
                put("reviewStatus", permissions.reviewStatus.name)
                put("permittedUses", JSONArray(permissions.permittedUses.map { it.name }.sorted()))
                putNullable("validUntilEpochMillis", permissions.validUntilEpochMillis)
                putNullable("evidence", permissions.evidence)
            }.toString()

        private fun decodeDecisions(json: String): Map<ProviderQualifiedId, MediaPermissions> {
            return try {
                val root = JSONObject(json)
                val result = hashMapOf<ProviderQualifiedId, MediaPermissions>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val providerRemote = key.split(":", limit = 2)
                    if (providerRemote.size != 2) continue
                    try {
                        val perms = decodePermissions(root.getString(key))
                        result[ProviderQualifiedId(ProviderId(providerRemote[0]), providerRemote[1])] = perms
                    } catch (_: Exception) {
                        // Skip a corrupt decision entry rather than failing the whole store.
                        continue
                    }
                }
                result
            } catch (_: Exception) {
                emptyMap()
            }
        }

        private fun decodePermissions(json: String): MediaPermissions {
            return try {
                val root = JSONObject(json)
                MediaPermissions(
                    reviewStatus = RightsReviewStatus.valueOf(root.getString("reviewStatus")),
                    permittedUses = root.optStringList("permittedUses").map(MediaUse::valueOf).toSet(),
                    validUntilEpochMillis = root.optNullableLong("validUntilEpochMillis"),
                    evidence = root.optNullableString("evidence")
                )
            } catch (_: Exception) {
                MediaPermissions()
            }
        }

        private fun JSONObject.putNullable(name: String, value: Any?) { put(name, value ?: JSONObject.NULL) }
        private fun JSONObject.optNullableString(name: String): String? =
            if (isNull(name) || !has(name)) null else optString(name)
        private fun JSONObject.optNullableLong(name: String): Long? =
            if (isNull(name) || !has(name)) null else optLong(name)
        private fun JSONObject.optStringList(name: String): List<String> = optJSONArray(name).strings()
        private fun JSONArray?.strings(): List<String> = this?.let { array ->
            buildList { for (index in 0 until array.length()) array.optString(index).takeIf(String::isNotBlank)?.let(::add) }
        } ?: emptyList()
    }
}
