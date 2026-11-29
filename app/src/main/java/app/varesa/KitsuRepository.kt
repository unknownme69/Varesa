package app.varesa

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Public Kitsu catalogue reads; no API key or user account is needed. */
object KitsuRepository {
    private const val BASE_URL = "https://kitsu.io/api/edge/anime"
    private const val PAGE_SIZE = 24

    suspend fun fetchAnime(query: String, sort: String, store: VaresaStore, offset: Int = 0): CatalogState = withContext(Dispatchers.IO) {
        val connection = URL(endpoint(query, sort, offset)).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 12_000
            connection.readTimeout = 18_000
            connection.setRequestProperty("Accept", "application/vnd.api+json")
            connection.setRequestProperty("User-Agent", "VaresaAndroid/1.0 (anime discovery)")
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }?.let(::errorDetail)
                throw IOException(
                    when (status) {
                        429 -> "Kitsu is receiving too many requests. Wait a moment, then retry."
                        in 500..599 -> "Kitsu is temporarily unavailable. Please try again later."
                        else -> detail ?: "Kitsu returned error $status."
                    }
                )
            }
            val pageItems = parseResponse(connection.inputStream.bufferedReader().use { it.readText() })
            val items = if (offset == 0) pageItems else store.cachedCatalog(query, sort).orEmpty() + pageItems
            store.saveCatalog(query, sort, items)
            CatalogState(items = items, nextOffset = (offset + PAGE_SIZE).takeIf { pageItems.size >= PAGE_SIZE })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val cached = store.cachedCatalog(query, sort)
            if (cached != null) {
                CatalogState(
                    items = cached,
                    error = error.message ?: "Could not reach Kitsu. Showing the last saved catalogue.",
                    offline = true,
                    nextOffset = null
                )
            } else {
                throw IOException(error.message ?: "Could not reach Kitsu. Check your connection and retry.", error)
            }
        } finally {
            connection.disconnect()
        }
    }

    internal fun endpoint(query: String, sort: String, offset: Int = 0): String {
        val params = mutableListOf(
            "page%5Blimit%5D=$PAGE_SIZE",
            "page%5Boffset%5D=$offset",
            "include=genres",
            "sort=${if (sort == "recent") "-startDate" else "popularityRank"}"
        )
        if (query.isNotBlank()) {
            params += "filter%5Btext%5D=${URLEncoder.encode(query.trim(), "UTF-8")}" 
        }
        return "$BASE_URL?${params.joinToString("&")}" 
    }

    internal fun parseResponse(body: String): List<Anime> {
        val root = JSONObject(body)
        val included = root.optJSONArray("included")
        val genreNamesById = buildMap {
            if (included != null) for (index in 0 until included.length()) {
                val resource = included.optJSONObject(index) ?: continue
                if (resource.optString("type") != "genres") continue
                val name = resource.optJSONObject("attributes")?.optString("name")
                if (!name.isNullOrBlank() && name != "null") put(resource.optString("id"), name)
            }
        }
        val data = root.optJSONArray("data") ?: return emptyList()
        return buildList {
            for (index in 0 until data.length()) {
                val item = data.optJSONObject(index) ?: continue
                val attrs = item.optJSONObject("attributes") ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val titles = attrs.optJSONObject("titles")
                val title = attrs.optString("canonicalTitle")
                    .takeIf { it.isNotBlank() && it != "null" }
                    ?: titles?.optString("en")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: titles?.optString("en_jp")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: continue
                val genreData = item.optJSONObject("relationships")
                    ?.optJSONObject("genres")?.optJSONArray("data")
                val genres = mutableListOf<String>()
                if (genreData != null) for (genreIndex in 0 until genreData.length()) {
                    val genreId = genreData.optJSONObject(genreIndex)?.optString("id")
                    if (!genreId.isNullOrBlank()) genreNamesById[genreId]?.let(genres::add)
                }
                val poster = attrs.optJSONObject("posterImage")
                val cover = attrs.optJSONObject("coverImage")
                val startDate = attrs.optString("startDate")
                val year = startDate.takeIf { it.length >= 4 && it != "null" }?.take(4) ?: "Year unknown"
                val slug = attrs.optString("slug").takeIf { it.isNotBlank() && it != "null" } ?: id
                add(
                    Anime(
                        id = id,
                        title = title,
                        description = attrs.optString("synopsis").takeIf { it.isNotBlank() && it != "null" }
                            ?: "No synopsis is available yet.",
                        genres = genres.distinct(),
                        year = year,
                        imageUrl = imageVariant(poster, "medium", "small"),
                        coverUrl = imageVariant(cover, "large", "small"),
                        canonicalUrl = "https://kitsu.io/anime/$slug",
                        videoId = attrs.optString("youtubeVideoId").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                    )
                )
            }
        }
    }

    private fun imageVariant(images: JSONObject?, primary: String, fallback: String): String =
        images?.optString(primary)?.takeIf { it.isNotBlank() && it != "null" }
            ?: images?.optString(fallback)?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()

    private fun errorDetail(body: String): String? = try {
        val errors = JSONObject(body).optJSONArray("errors")
        errors?.optJSONObject(0)?.optString("detail")?.takeIf { it.isNotBlank() && it != "null" }
    } catch (_: Exception) {
        null
    }
}
