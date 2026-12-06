package com.spydermahn.nuvioremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lines as the PC's PhoneRemoteLibraryLines.youtubeFeedLine / youtubeSearchLine write them. */
class YouTubeLinesTest {
    private val video = "dQw4w9WgXcQ,Hello%20World%2C%20Again,Test%20Channel,1M%20views,3%3A32," +
        "https%3A%2F%2Fi.ytimg.com%2Fvi%2FdQw4w9WgXcQ%2Fhqdefault.jpg,42"

    @Test
    fun readsAFeed() {
        val parsed = ServerLine.parse("YOUTUBE home 1 - $video;abcdefghijk,Second,-,-,-,-,-", 0L) as ServerLine.YouTube
        assertEquals("home", parsed.feed)
        assertTrue(parsed.ready)
        assertNull(parsed.error)
        assertEquals(
            listOf(
                YouTubeVideoInfo(
                    "dQw4w9WgXcQ", "Hello World, Again", "Test Channel", "1M views", "3:32",
                    "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", 42,
                ),
                YouTubeVideoInfo("abcdefghijk", "Second", null, null, null, null, null),
            ),
            parsed.videos,
        )
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", parsed.videos[0].watchUrl)
    }

    @Test
    fun readsAnErrorWithNoVideos() {
        val parsed = ServerLine.parse("YOUTUBE subscriptions 1 Sign%20in%20required -", 0L) as ServerLine.YouTube
        assertEquals("Sign in required", parsed.error)
        assertTrue(parsed.videos.isEmpty())
    }

    @Test
    fun readsSearchResults() {
        val parsed = ServerLine.parse("YT_SEARCH_RESULTS 0 lofi%20beats - $video", 0L) as ServerLine.YouTubeSearch
        assertEquals(false, parsed.loading)
        assertEquals("lofi beats", parsed.query)
        assertEquals(1, parsed.videos.size)
        val loading = ServerLine.parse("YT_SEARCH_RESULTS 1 lofi%20beats - -", 0L) as ServerLine.YouTubeSearch
        assertTrue(loading.loading)
        assertTrue(loading.videos.isEmpty())
    }

    @Test
    fun shortLinesAreOther() {
        assertEquals(ServerLine.Other, ServerLine.parse("YOUTUBE home", 0L))
        assertEquals(ServerLine.Other, ServerLine.parse("YT_SEARCH_RESULTS 0", 0L))
    }
}
