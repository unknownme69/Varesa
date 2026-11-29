package app.varesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KitsuRepositoryTest {
    @Test
    fun buildsEncodedSearchAndSortRequests() {
        val endpoint = KitsuRepository.endpoint("Cowboy Bebop & more", "recent")

        assertTrue(endpoint.contains("filter%5Btext%5D=Cowboy+Bebop+%26+more"))
        assertTrue(endpoint.contains("sort=-startDate"))
        assertTrue(endpoint.contains("page%5Blimit%5D=24"))
        assertTrue(endpoint.contains("page%5Boffset%5D=0"))
        assertTrue(KitsuRepository.endpoint("", "popular", 48).contains("page%5Boffset%5D=48"))
    }

    @Test
    fun parsesAnimeFieldsAndIncludedGenres() {
        val response = """
            {
              "data": [{
                "id": "1",
                "type": "anime",
                "attributes": {
                  "canonicalTitle": "Cowboy Bebop",
                  "slug": "cowboy-bebop",
                  "synopsis": "A crew travels through space.",
                  "startDate": "1998-04-03",
                  "youtubeVideoId": "abc123xyz00",
                  "posterImage": {"medium": "https://media.kitsu.io/poster.jpg"},
                  "coverImage": {"large": "https://media.kitsu.io/cover.jpg"}
                },
                "relationships": {"genres": {"data": [{"id": "7", "type": "genres"}]}}
              }],
              "included": [{"id": "7", "type": "genres", "attributes": {"name": "Action"}}]
            }
        """.trimIndent()

        val anime = KitsuRepository.parseResponse(response).single()

        assertEquals("1", anime.id)
        assertEquals("Cowboy Bebop", anime.title)
        assertEquals("1998", anime.year)
        assertEquals(listOf("Action"), anime.genres)
        assertEquals("https://media.kitsu.io/poster.jpg", anime.imageUrl)
        assertEquals("https://media.kitsu.io/cover.jpg", anime.coverUrl)
        assertEquals("https://kitsu.io/anime/cowboy-bebop", anime.canonicalUrl)
        assertEquals("abc123xyz00", anime.videoId)
    }

    @Test
    fun missingDataProducesAnEmptyCatalogue() {
        assertTrue(KitsuRepository.parseResponse("{} ").isEmpty())
    }

    @Test
    fun animeRecordsRoundTripThroughOfflineCacheFormat() {
        val anime = Anime(
            id = "42",
            title = "Varesa's Choice",
            description = "A cached synopsis",
            genres = listOf("Action", "Fantasy"),
            year = "2024",
            imageUrl = "https://images.example/poster.jpg",
            coverUrl = "https://images.example/cover.jpg",
            canonicalUrl = "https://kitsu.io/anime/varesa-choice"
        )

        assertEquals(listOf(anime), AnimeJsonCodec.decode(AnimeJsonCodec.encode(listOf(anime))))
        assertTrue(AnimeJsonCodec.decode("not-json").isEmpty())
    }
}
