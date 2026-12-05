package app.varesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoJsonCodecTest {

    @Test
    fun emptyListEncodesToEmptyArrayAndDecodesBack() {
        val encoded = VideoJsonCodec.encode(emptyList())
        assertEquals("[]", encoded)
        assertTrue(VideoJsonCodec.decode(encoded).isEmpty())
    }

    @Test
    fun malformedJsonDecodesToEmptyList() {
        assertTrue(VideoJsonCodec.decode("{ not valid json").isEmpty())
        assertTrue(VideoJsonCodec.decode("").isEmpty())
        assertTrue(VideoJsonCodec.decode("not json at all").isEmpty())
    }

    @Test
    fun singleVideoRoundTrips() {
        val video = Video(
            id = "dQw4w9WgXcQ",
            title = "Opening Theme",
            channel = "Anime Channel",
            thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            description = "The opening theme for the season.",
            videoUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )
        val encoded = VideoJsonCodec.encode(listOf(video))
        val decoded = VideoJsonCodec.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals(video, decoded.single())
    }

    @Test
    fun multipleVideosRoundTripInOrder() {
        val videos = listOf(
            Video("v1", "First", channel = "Ch1", videoUrl = "https://youtube.com/watch?v=v1"),
            Video("v2", "Second", channel = "Ch2", videoUrl = "https://youtube.com/watch?v=v2"),
            Video("v3", "Third", videoUrl = "https://youtube.com/watch?v=v3")
        )
        val encoded = VideoJsonCodec.encode(videos)
        val decoded = VideoJsonCodec.decode(encoded)
        assertEquals(3, decoded.size)
        assertEquals(videos, decoded)
    }

    @Test
    fun videoWithoutOptionalFieldsRoundTrips() {
        val video = Video(id = "v1", title = "Title", videoUrl = "https://youtube.com/watch?v=v1")
        val decoded = VideoJsonCodec.decode(VideoJsonCodec.encode(listOf(video)))
        assertEquals(1, decoded.size)
        assertEquals("v1", decoded.single().id)
        assertEquals("Title", decoded.single().title)
        assertNull(decoded.single().channel)
        assertNull(decoded.single().thumbnailUrl)
        assertNull(decoded.single().description)
        assertEquals("https://youtube.com/watch?v=v1", decoded.single().videoUrl)
    }

    @Test
    fun nullJsonReturnsEmptyList() {
        assertTrue(VideoJsonCodec.decode("null").isEmpty())
    }

    @Test
    fun codecDoesNotCrashOnNonArrayJson() {
        // A JSON object (not an array) should not crash; it yields an empty list.
        assertTrue(VideoJsonCodec.decode("{\"key\": \"value\"}").isEmpty())
    }

    @Test
    fun encodeProducesValidJsonArray() {
        val video = Video(id = "v1", title = "Title", videoUrl = "https://youtube.com/watch?v=v1")
        val encoded = VideoJsonCodec.encode(listOf(video))
        assertNotNull(encoded)
        assertTrue(encoded.startsWith("["))
        assertTrue(encoded.endsWith("]"))
    }

    @Test
    fun savedVideosToggleAddRemoveRoundTrips() {
        // Mirrors VaresaStore.toggleSavedVideo: add when absent, remove when present.
        val video = Video("v1", "Opening", videoUrl = "https://youtube.com/watch?v=v1")
        var saved = emptyList<Video>()
        saved = if (saved.any { it.id == video.id }) saved.filterNot { it.id == video.id }
        else saved.toMutableList().apply { add(0, video) }
        val afterAdd = VideoJsonCodec.decode(VideoJsonCodec.encode(saved))
        assertEquals(1, afterAdd.size)
        assertEquals(video, afterAdd.single())

        saved = if (saved.any { it.id == video.id }) saved.filterNot { it.id == video.id } else saved
        val afterRemove = VideoJsonCodec.decode(VideoJsonCodec.encode(saved))
        assertTrue(afterRemove.isEmpty())
    }

    @Test
    fun videoQueueAddDeduplicatesAndRoundTrips() {
        // Mirrors VaresaStore.addToQueue: a video already queued is not added again.
        val v1 = Video("v1", "One", videoUrl = "https://youtube.com/watch?v=v1")
        val v2 = Video("v2", "Two", videoUrl = "https://youtube.com/watch?v=v2")
        val queue = mutableListOf<Video>()
        listOf(v1, v2, v1).forEach { candidate ->
            if (queue.none { it.id == candidate.id }) queue.add(candidate)
        }
        assertEquals(listOf(v1, v2), queue)
        val decoded = VideoJsonCodec.decode(VideoJsonCodec.encode(queue))
        assertEquals(listOf(v1, v2), decoded)
    }

    @Test
    fun videoQueueRemoveLeavesRemainingVideosRoundTripped() {
        // Mirrors VaresaStore.removeFromQueue: filter by id, then persist.
        val v1 = Video("v1", "One", videoUrl = "https://youtube.com/watch?v=v1")
        val v2 = Video("v2", "Two", videoUrl = "https://youtube.com/watch?v=v2")
        val queue = mutableListOf(v1, v2)
        queue.removeIf { it.id == "v1" }
        assertEquals(listOf(v2), queue)
        val decoded = VideoJsonCodec.decode(VideoJsonCodec.encode(queue))
        assertEquals(listOf(v2), decoded)
        assertEquals(1, decoded.size)
        assertNull(decoded.single().channel)
    }
}
