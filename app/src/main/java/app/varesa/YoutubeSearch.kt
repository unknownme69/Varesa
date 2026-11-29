package app.varesa

import java.net.URLEncoder

internal const val REQUIRED_YOUTUBE_QUERY = "anime"

internal fun youtubeSearchUrl(): String =
    "https://www.youtube.com/results?search_query=${URLEncoder.encode(REQUIRED_YOUTUBE_QUERY, "UTF-8")}"
