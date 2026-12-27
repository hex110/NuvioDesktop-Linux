package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackUserAgentFallbackTest {
    private val fallback = "User-Agent" to PlaybackUserAgentFallback.USER_AGENT

    @Test
    fun `only 403 and 428 are a refused User-Agent`() {
        assertTrue(PlaybackUserAgentFallback.isRejection("https: HTTP error 403 Forbidden"))
        assertTrue(PlaybackUserAgentFallback.isRejection("https: HTTP error 428 Precondition Required"))
        assertFalse(PlaybackUserAgentFallback.isRejection("https: HTTP error 404 Not Found"))
        assertFalse(PlaybackUserAgentFallback.isRejection(null))
    }

    @Test
    fun `a refusing host is remembered until the other User-Agent fails too`() {
        val url = "https://refuses.example/a.mkv"
        val requested = mapOf("Referer" to "https://site.example/", "user-agent" to "Mozilla/5.0 Test")
        val expected = mapOf("Referer" to "https://site.example/", fallback)
        assertEquals(requested, PlaybackUserAgentFallback.headersFor(url, requested))
        assertEquals(expected, PlaybackUserAgentFallback.retryHeaders(url, requested, requested))
        assertEquals(mapOf(fallback), PlaybackUserAgentFallback.headersFor("https://refuses.example/b.mkv", emptyMap()))
        PlaybackUserAgentFallback.forget(url)
        assertEquals(requested, PlaybackUserAgentFallback.headersFor(url, requested))
    }

    @Test
    fun `a remembered host that refuses the fallback goes back to the first headers`() {
        val url = "https://changed.example/a.mkv"
        PlaybackUserAgentFallback.retryHeaders(url, emptyMap(), emptyMap())
        val sent = PlaybackUserAgentFallback.headersFor(url, emptyMap())
        assertEquals(mapOf(fallback), sent)
        assertEquals(emptyMap(), PlaybackUserAgentFallback.retryHeaders(url, sent, emptyMap()))
        assertEquals(emptyMap(), PlaybackUserAgentFallback.headersFor(url, emptyMap()))
    }

    @Test
    fun `an addon's own player User-Agent and this PC are left alone`() {
        val own = mapOf("User-Agent" to "VLC/3.0")
        assertNull(PlaybackUserAgentFallback.retryHeaders("https://other.example/a.mkv", own, own))
        assertNull(PlaybackUserAgentFallback.retryHeaders("http://127.0.0.1:8080/a.mkv", emptyMap(), emptyMap()))
    }

    @Test
    fun `urls without a parseable host return headers unchanged without throwing`() {
        val headers = mapOf("Referer" to "https://site.example/")
        val paths = listOf(
            """C:\Users\Public\Videos\recap.mp4""",
            "file:///C:/Users/Public/Videos/recap.mp4",
            "/tmp/video.mkv",
            "https://cdn.example/video with space.mp4",
            "",
        )
        for (path in paths) {
            assertEquals(headers, PlaybackUserAgentFallback.headersFor(path, headers))
            assertNull(PlaybackUserAgentFallback.retryHeaders(path, headers, headers))
            PlaybackUserAgentFallback.forget(path)
        }
    }
}
