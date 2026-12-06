package com.nuvio.app.features.remote

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneRemoteYouTubeTest {

    @Test
    fun `parses YOUTUBE feed requests and rejects unknown feeds`() {
        assertEquals(RemoteMessage.YouTubeFeed("home"), PhoneRemoteProtocol.parse("YOUTUBE home"))
        assertEquals(RemoteMessage.YouTubeFeed("subscriptions"), PhoneRemoteProtocol.parse("YOUTUBE subscriptions"))
        assertEquals(RemoteMessage.YouTubeFeed("history"), PhoneRemoteProtocol.parse("YOUTUBE history"))
        assertNull(PhoneRemoteProtocol.parse("YOUTUBE trending"))
        assertNull(PhoneRemoteProtocol.parse("YOUTUBE"))
    }

    @Test
    fun `parses YT_SEARCH queries and rejects blank ones`() {
        assertEquals(
            RemoteMessage.YouTubeSearch("lofi beats"),
            PhoneRemoteProtocol.parse("YT_SEARCH lofi%20beats"),
        )
        assertNull(PhoneRemoteProtocol.parse("YT_SEARCH"))
        assertNull(PhoneRemoteProtocol.parse("YT_SEARCH %20%20"))
    }

    @Test
    fun `formats YOUTUBE and YT_SEARCH_RESULTS lines`() {
        val video = RemoteYouTubeVideo(
            videoId = "dQw4w9WgXcQ",
            title = "Hello World",
            channel = "Test Channel",
            details = "1M views",
            duration = "3:32",
            thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            watchedPercent = 42,
        )

        val feedLine = PhoneRemoteLibraryLines.youtubeFeedLine(
            feed = PhoneRemoteLibraryLines.YOUTUBE_HOME,
            ready = true,
            videos = listOf(video),
        )
        assertTrue(feedLine.startsWith("YOUTUBE home 1 - "))
        assertTrue(feedLine.contains("dQw4w9WgXcQ,Hello%20World,Test%20Channel,1M%20views,3%3A32,"))
        assertTrue(feedLine.endsWith(",42"))

        val emptyFeed = PhoneRemoteLibraryLines.youtubeFeedLine(
            feed = PhoneRemoteLibraryLines.YOUTUBE_SUBSCRIPTIONS,
            ready = true,
            videos = emptyList(),
            error = "Sign in required",
        )
        assertEquals("YOUTUBE subscriptions 1 Sign%20in%20required -", emptyFeed)

        val searchLine = PhoneRemoteLibraryLines.youtubeSearchLine(
            query = "lofi beats",
            loading = false,
            videos = listOf(video.copy(watchedPercent = null)),
        )
        assertTrue(searchLine.startsWith("YT_SEARCH_RESULTS 0 lofi%20beats - "))
        assertTrue(searchLine.endsWith(",-"))
    }

    @Test
    fun `server dispatches YOUTUBE and YT_SEARCH to listener and sends replies`() {
        val receivedFeeds = mutableListOf<String>()
        val receivedQueries = mutableListOf<String>()
        val listener = object : PhoneRemoteListener {
            override fun onKey(key: RemoteKey) = Unit
            override fun onText(text: String) = Unit

            override fun onYouTubeFeed(feed: String, reply: (String) -> Unit) {
                receivedFeeds += feed
                reply(PhoneRemoteLibraryLines.youtubeFeedLine(feed, ready = true, videos = emptyList()))
            }

            override fun onYouTubeSearch(query: String, reply: (String) -> Unit) {
                receivedQueries += query
                reply(PhoneRemoteLibraryLines.youtubeSearchLine(query, loading = false, videos = emptyList()))
            }
        }
        val pairing = object : PhoneRemotePairing {
            override fun pin() = "123456"
            override fun isKnownToken(token: String) = token == "tok1"
            override fun issueToken(deviceName: String) = "tok1"
        }
        val server = PhoneRemoteServer(
            name = { "TestPC" },
            pairing = pairing,
            listener = listener,
            preferredPort = 0,
            discoveryPort = 0,
        )
        server.start()
        try {
            val port = requireNotNull(server.port) { "Server did not bind a port" }
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
                writer.write("HELLO 1 tok1 Phone\n")
                writer.flush()
                assertEquals("WELCOME TestPC", reader.readLine())

                writer.write("YOUTUBE home\n")
                writer.flush()
                assertEquals("YOUTUBE home 1 - -", reader.readLine())

                writer.write("YT_SEARCH synthwave%20mix\n")
                writer.flush()
                assertEquals("YT_SEARCH_RESULTS 0 synthwave%20mix - -", reader.readLine())
            }
            assertEquals(listOf("home"), receivedFeeds)
            assertEquals(listOf("synthwave mix"), receivedQueries)
        } finally {
            server.stop()
        }
    }
}
