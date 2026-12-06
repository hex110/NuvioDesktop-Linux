package com.nuvio.app.features.youtube

import com.sun.net.httpserver.HttpServer
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeFastStreamTest {
    private val file = ByteArray(10_500) { (it * 7 % 251).toByte() }
    /** Ranges starting here or later are answered 403. */
    private val refuseFrom = AtomicInteger(Int.MAX_VALUE)
    private val ranges = Collections.synchronizedList(mutableListOf<String>())
    private val cookies = Collections.synchronizedList(mutableListOf<String>())
    /** While set, the first chunk's request sends half and waits for this latch. */
    private val stallFirstChunk = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>(null)
    private val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newFixedThreadPool(8)
        createContext("/videoplayback") { exchange ->
            exchange.requestHeaders.getFirst("Cookie")?.let(cookies::add)
            val range = exchange.requestHeaders.getFirst("Range")!!
            val start = range.substringAfter('=').substringBefore('-').toInt()
            if (start >= refuseFrom.get()) {
                exchange.sendResponseHeaders(403, -1)
                exchange.close()
                return@createContext
            }
            ranges += range
            val end = range.substringAfter('-').toInt().coerceAtMost(file.size - 1)
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${file.size}")
            exchange.sendResponseHeaders(206, (end - start + 1).toLong())
            val hold = stallFirstChunk.get()
            if (hold != null && start == 0 && end > 0) {
                // Half the first chunk, then nothing until the test lets the rest go.
                val half = (end + 1) / 2
                exchange.responseBody.write(file, 0, half)
                exchange.responseBody.flush()
                hold.await(10, java.util.concurrent.TimeUnit.SECONDS)
                exchange.responseBody.use { it.write(file, half, end + 1 - half) }
                return@createContext
            }
            exchange.responseBody.use { it.write(file, start, end - start + 1) }
        }
        start()
    }
    private val dir = Files.createTempDirectory("faststream-test").toFile()
    private val opened = mutableListOf<FastStreamDownload>()

    private val upstreamUrl get() = "http://127.0.0.1:${upstream.address.port}/videoplayback?itag=1&mime=video%2Fmp4"

    private fun download(connections: Int = 3) = FastStreamDownload(
        upstreamUrl = upstreamUrl,
        headers = YouTubeFastStream.forwardedHeaders(mapOf("User-Agent" to "test", "Cookie" to "SID=secret")),
        file = java.io.File(dir, "d${opened.size}.part"),
        connections = connections,
        chunkSize = 1_000,
        backoff = { 1L },
    ).also { opened += it; it.start() }

    @AfterTest
    fun tearDown() {
        opened.forEach { it.close() }
        upstream.stop(0)
        dir.deleteRecursively()
    }

    private fun fetch(url: String, range: String?): HttpURLConnection =
        (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            range?.let { setRequestProperty("Range", it) }
        }

    @Test
    fun servesRangesFromTheParallelDownload() {
        val download = download()
        val url = FastStreamServer.urlFor(download)
        val connection = fetch(url, "bytes=2500-6999")
        assertEquals(206, connection.responseCode)
        assertEquals("bytes 2500-6999/${file.size}", connection.getHeaderField("Content-Range"))
        assertEquals("video/mp4", connection.contentType)
        assertContentEquals(file.copyOfRange(2500, 7000), connection.inputStream.readBytes())

        val whole = fetch(url, null)
        assertEquals(200, whole.responseCode)
        assertContentEquals(file, whole.inputStream.readBytes())

        val deadline = System.currentTimeMillis() + 5_000
        while (download.downloadedBytes < file.size && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(file.size.toLong(), download.downloadedBytes)
        // Bounded ranges only, each a chunk, and never the account's cookies.
        assertTrue(ranges.all { Regex("bytes=\\d+-\\d+").matches(it) })
        assertEquals(11, ranges.filter { it != "bytes=0-0" }.distinct().size)
        assertTrue(cookies.isEmpty())
    }

    @Test
    fun theFirstBytesOfAChunkReachThePlayerBeforeTheChunkIsComplete() {
        val release = java.util.concurrent.CountDownLatch(1)
        stallFirstChunk.set(release)
        try {
            val download = download()
            val url = FastStreamServer.urlFor(download)
            val connection = fetch(url, "bytes=0-999")
            assertEquals(206, connection.responseCode)
            // The upstream holds the second half of chunk 0: the first half must arrive anyway.
            val firstHalf = ByteArray(500)
            connection.inputStream.let { input ->
                var read = 0
                while (read < firstHalf.size) {
                    val n = input.read(firstHalf, read, firstHalf.size - read)
                    if (n < 0) break
                    read += n
                }
                assertEquals(500, read)
            }
            assertContentEquals(file.copyOfRange(0, 500), firstHalf)
            release.countDown()
            assertContentEquals(file.copyOfRange(500, 1000), connection.inputStream.readBytes())
        } finally {
            release.countDown()
            stallFirstChunk.set(null)
        }
    }

    @Test
    fun refusedStreamRedirectsThePlayerToYouTube() {
        refuseFrom.set(0)
        val download = download()
        val url = FastStreamServer.urlFor(download)
        val connection = fetch(url, "bytes=0-")
        assertEquals(302, connection.responseCode)
        assertEquals(upstreamUrl, connection.getHeaderField("Location"))
        assertTrue(download.failed)
    }

    @Test
    fun repeatedRefusalsGiveUpAfterSlowingDown() {
        refuseFrom.set(5_000)
        val download = download(connections = 3)
        assertTrue(download.awaitReady())
        // A read that can no longer be served ends, so mpv reconnects and gets the redirect.
        val url = FastStreamServer.urlFor(download)
        val connection = fetch(url, "bytes=9000-")
        runCatching { connection.inputStream.readBytes() }
        val deadline = System.currentTimeMillis() + 5_000
        while (!download.failed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(download.failed)
        assertTrue(download.throttled)
        assertEquals(302, fetch(url, "bytes=9000-").responseCode)
    }

    @Test
    fun closeDeletesTheFile() {
        val download = download()
        assertTrue(download.awaitReady())
        val file = dir.listFiles()!!.single()
        download.close()
        assertFalse(file.exists())
        assertEquals(404, fetch(FastStreamServer.urlFor(download), "bytes=0-").responseCode)
    }

    @Test
    fun onlyDirectGooglevideoStreamsQualify() {
        assertTrue(YouTubeFastStream.eligible("https://rr3---sn-abc.googlevideo.com/videoplayback?itag=137&clen=100"))
        assertFalse(YouTubeFastStream.eligible("https://manifest.googlevideo.com/api/manifest/hls_playlist/id/x"))
        assertFalse(YouTubeFastStream.eligible("https://example.com/videoplayback"))
    }

    @Test
    fun rangeHeaders() {
        assertEquals(0L to 99L, FastStreamServer.parseRange(null, 100))
        assertEquals(10L to 99L, FastStreamServer.parseRange("bytes=10-", 100))
        assertEquals(10L to 20L, FastStreamServer.parseRange("bytes=10-20", 100))
        assertEquals(10L to 99L, FastStreamServer.parseRange("bytes=10-500", 100))
        assertEquals(90L to 99L, FastStreamServer.parseRange("bytes=-10", 100))
        assertNull(FastStreamServer.parseRange("bytes=100-", 100))
    }

    @Test
    fun audioTracksKeepTheirLanguageAndTitle() {
        assertEquals("en\tEnglish\thttps://a", YouTubeFastStream.playbackAudio("en\tEnglish\thttps://a"))
        assertNull(YouTubeFastStream.playbackAudio(null))
    }
}
