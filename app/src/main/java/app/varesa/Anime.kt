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
    val nextOffset: Int? = null
)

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
