package app.varesa

import org.json.JSONArray
import org.json.JSONObject

data class Anime(
    val id: String,
    val title: String,
    val description: String,
    val genres: List<String>,
    val year: String,
    val imageUrl: String,
    val coverUrl: String,
    val canonicalUrl: String,
    val videoId: String = ""
)

data class CatalogState(
    val items: List<Anime> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val offline: Boolean = false,
    val nextOffset: Int? = null,
    val retryOffset: Int? = null
)

internal fun effectiveGenreFilter(selectedGenre: String, availableGenres: List<String>): String =
    selectedGenre.takeIf { it == "All" || it in availableGenres } ?: "All"

internal fun genreChipOptions(items: List<Anime>, selectedGenre: String, limit: Int = 12): List<String> {
    require(limit > 0) { "At least one genre chip must be available." }
    val allGenres = items.flatMap { it.genres }.distinct()
    val visibleGenres = allGenres.take(limit)
    if (selectedGenre == "All" || selectedGenre !in allGenres || selectedGenre in visibleGenres) {
        return visibleGenres
    }
    return allGenres.take(limit - 1) + selectedGenre
}

internal fun filterAnimeByGenre(items: List<Anime>, selectedGenre: String): List<Anime> =
    items.filter { selectedGenre == "All" || selectedGenre in it.genres }

internal fun firstPageLoadFailure(
    current: CatalogState,
    error: String,
    preserveDisplayedResults: Boolean
): CatalogState = CatalogState(
    items = if (preserveDisplayedResults) current.items else emptyList(),
    error = error,
    nextOffset = if (preserveDisplayedResults) current.nextOffset else null,
    retryOffset = 0
)

internal fun canLoadMoreCatalog(
    state: CatalogState,
    activeCatalogKey: String,
    displayedCatalogKey: String?,
    firstPagePending: Boolean
): Boolean {
    if (activeCatalogKey != displayedCatalogKey || firstPagePending || state.loading) return false
    if (state.items.isEmpty() || state.nextOffset == null) return false
    return state.error == null || (state.retryOffset != null && state.retryOffset > 0)
}

internal object AnimeJsonCodec {
    fun encode(items: List<Anime>): String = JSONArray().apply {
        items.forEach { anime -> put(encodeObject(anime)) }
    }.toString()

    fun decode(json: String): List<Anime> = try {
        val array = JSONArray(json)
        buildList {
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { add(decodeObject(it)) }
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun encodeObject(anime: Anime): JSONObject = JSONObject().apply {
        put("id", anime.id)
        put("title", anime.title)
        put("description", anime.description)
        put("genres", JSONArray(anime.genres))
        put("year", anime.year)
        put("imageUrl", anime.imageUrl)
        put("coverUrl", anime.coverUrl)
        put("canonicalUrl", anime.canonicalUrl)
        put("videoId", anime.videoId)
    }

    fun decodeObject(item: JSONObject): Anime {
        val genresJson = item.optJSONArray("genres")
        val genres = buildList {
            if (genresJson != null) for (index in 0 until genresJson.length()) {
                genresJson.optString(index).takeIf(String::isNotBlank)?.let(::add)
            }
        }
        return Anime(
            id = item.optString("id"),
            title = item.optString("title"),
            description = item.optString("description"),
            genres = genres,
            year = item.optString("year"),
            imageUrl = item.optString("imageUrl"),
            coverUrl = item.optString("coverUrl"),
            canonicalUrl = item.optString("canonicalUrl"),
            videoId = item.optString("videoId")
        )
    }
}
