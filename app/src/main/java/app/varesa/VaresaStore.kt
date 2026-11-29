package app.varesa

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Device-local preferences, catalogue snapshots, favourites and named collections. */
class VaresaStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("varesa_preferences", Context.MODE_PRIVATE)

    var darkMode: Boolean
        get() = preferences.getBoolean("dark", true)
        set(value) { preferences.edit().putBoolean("dark", value).apply() }

    var catalogSort: String
        get() = preferences.getString("catalog_sort", "popular") ?: "popular"
        set(value) { preferences.edit().putString("catalog_sort", value).apply() }

    var compactCards: Boolean
        get() = preferences.getBoolean("compact_cards", false)
        set(value) { preferences.edit().putBoolean("compact_cards", value).apply() }

    val savedAnime: List<Anime>
        get() {
            val stored = preferences.getString(KEY_SAVED, null)
            if (stored != null) return AnimeJsonCodec.decode(stored)
            val legacy = preferences.getStringSet("saved", emptySet()).orEmpty()
                .filter(String::isNotBlank)
                .map { title ->
                    Anime(
                        id = "legacy:${title.trim().lowercase()}",
                        title = title.trim(),
                        description = "Previously saved in Varesa. Open this title from Discover to refresh its details.",
                        genres = emptyList(),
                        year = "Year unknown",
                        imageUrl = "",
                        coverUrl = "",
                        canonicalUrl = ""
                    )
                }
            if (legacy.isNotEmpty()) preferences.edit().putString(KEY_SAVED, AnimeJsonCodec.encode(legacy)).apply()
            return legacy
        }

    val collections: Map<String, List<Anime>>
        get() = decodeCollections(preferences.getString(KEY_COLLECTIONS, "{}").orEmpty())

    fun toggleSaved(anime: Anime): List<Anime> {
        val updated = savedAnime.toMutableList()
        val index = updated.indexOfFirst {
            it.id == anime.id || (it.id.startsWith("legacy:") && it.title.equals(anime.title, ignoreCase = true))
        }
        if (index >= 0) {
            if (updated[index].id.startsWith("legacy:") && !anime.id.startsWith("legacy:")) updated[index] = anime
            else updated.removeAt(index)
        } else updated.add(0, anime)
        preferences.edit().putString(KEY_SAVED, AnimeJsonCodec.encode(updated)).apply()
        return updated
    }

    fun saveCatalog(query: String, sort: String, items: List<Anime>) {
        val key = cacheKey(query, sort)
        val previousKeys = decodeCacheIndex(preferences.getString(KEY_CACHE_INDEX, "[]").orEmpty())
        val nextKeys = (listOf(key) + previousKeys.filterNot { it == key }).take(MAX_CACHED_CATALOGUES)
        val editor = preferences.edit()
            .putString(key, AnimeJsonCodec.encode(items))
            .putString(KEY_CACHE_INDEX, JSONArray(nextKeys).toString())
        (previousKeys - nextKeys.toSet()).forEach { editor.remove(it) }
        editor.apply()
    }

    fun cachedCatalog(query: String, sort: String): List<Anime>? {
        val value = preferences.getString(cacheKey(query, sort), null) ?: return null
        return AnimeJsonCodec.decode(value)
    }

    fun clearCatalogCache() {
        val keys = decodeCacheIndex(preferences.getString(KEY_CACHE_INDEX, "[]").orEmpty())
        preferences.edit().apply {
            keys.forEach(::remove)
            remove(KEY_CACHE_INDEX)
            apply()
        }
    }

    fun createCollection(name: String): Boolean {
        val cleanName = name.trim().take(40)
        if (cleanName.isBlank()) return false
        val current = collections.toMutableMap()
        if (current.keys.any { it.equals(cleanName, ignoreCase = true) }) return false
        current[cleanName] = emptyList()
        persistCollections(current)
        return true
    }

    fun addToCollection(name: String, anime: Anime): Map<String, List<Anime>> {
        val current = collections.toMutableMap()
        val items = current[name].orEmpty().toMutableList()
        if (items.none { it.id == anime.id }) items.add(0, anime)
        current[name] = items
        persistCollections(current)
        return current
    }

    fun removeFromCollection(name: String, animeId: String): Map<String, List<Anime>> {
        val current = collections.toMutableMap()
        if (name in current) current[name] = current.getValue(name).filterNot { it.id == animeId }
        persistCollections(current)
        return current
    }

    fun deleteCollection(name: String): Map<String, List<Anime>> {
        val current = collections.toMutableMap()
        current.remove(name)
        persistCollections(current)
        return current
    }

    private fun persistCollections(value: Map<String, List<Anime>>) {
        val json = JSONObject().apply {
            value.forEach { (name, anime) -> put(name, JSONArray(AnimeJsonCodec.encode(anime))) }
        }
        preferences.edit().putString(KEY_COLLECTIONS, json.toString()).apply()
    }

    private fun decodeCollections(json: String): Map<String, List<Anime>> = try {
        val root = JSONObject(json)
        buildMap {
            val keys = root.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val value = root.optJSONArray(name) ?: continue
                put(name, AnimeJsonCodec.decode(value.toString()))
            }
        }
    } catch (_: Exception) {
        emptyMap()
    }

    private fun decodeCacheIndex(value: String): List<String> = try {
        val array = JSONArray(value)
        buildList { for (index in 0 until array.length()) array.optString(index).takeIf(String::isNotBlank)?.let(::add) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun cacheKey(query: String, sort: String): String =
        "catalog_${sort}_${query.trim().lowercase().hashCode().toString(16)}"

    private companion object {
        const val KEY_SAVED = "saved_anime"
        const val KEY_COLLECTIONS = "anime_collections"
        const val KEY_CACHE_INDEX = "catalog_cache_index"
        const val MAX_CACHED_CATALOGUES = 6
    }
}
