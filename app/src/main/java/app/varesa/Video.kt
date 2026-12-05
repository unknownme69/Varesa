package app.varesa

import org.json.JSONArray
import org.json.JSONObject

/** A video reference discovered in the catalogue (YouTube-backed). */
data class Video(
    val id: String,
    val title: String,
    val channel: String? = null,
    val thumbnailUrl: String? = null,
    val description: String? = null,
    val videoUrl: String
) {
    init {
        require(id.isNotBlank()) { "Video id must not be blank." }
        require(title.isNotBlank()) { "Video title must not be blank." }
        require(videoUrl.isNotBlank()) { "Video url must not be blank." }
    }
}

/** JSON codec for persisted video collections (favourites, queue, watched set). */
internal object VideoJsonCodec {
    fun encode(items: List<Video>): String = JSONArray().apply {
        items.forEach { put(encodeObject(it)) }
    }.toString()

    fun decode(json: String): List<Video> = try {
        val array = JSONArray(json)
        buildList {
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { add(decodeObject(it)) }
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun encodeObject(video: Video): JSONObject = JSONObject().apply {
        put("id", video.id)
        put("title", video.title)
        putNullable("channel", video.channel)
        putNullable("thumbnailUrl", video.thumbnailUrl)
        putNullable("description", video.description)
        put("videoUrl", video.videoUrl)
    }

    fun decodeObject(item: JSONObject): Video = Video(
        id = item.optString("id"),
        title = item.optString("title"),
        channel = item.optNullableString("channel"),
        thumbnailUrl = item.optNullableString("thumbnailUrl"),
        description = item.optNullableString("description"),
        videoUrl = item.optString("videoUrl")
    )

    private fun JSONObject.putNullable(name: String, value: Any?) { put(name, value ?: JSONObject.NULL) }
    private fun JSONObject.optNullableString(name: String): String? =
        if (isNull(name) || !has(name)) null else optString(name)
}
