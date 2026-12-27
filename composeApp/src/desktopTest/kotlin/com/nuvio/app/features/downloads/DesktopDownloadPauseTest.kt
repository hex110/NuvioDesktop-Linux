package com.nuvio.app.features.downloads

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopDownloadPauseTest {
    @Test
    fun `cancelling a stalled response interrupts the blocking read promptly`() {
        val headersReceived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failed = AtomicBoolean(false)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            exchange.sendResponseHeaders(200, 1024)
            exchange.responseBody.write(byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()))
            exchange.responseBody.flush()
            release.await(15, TimeUnit.SECONDS)
            runCatching { exchange.close() }
        }
        server.start()

        val tempDir = Files.createTempDirectory("nuvio-download-pause-test").toFile()
        val fileName = "pause-test-${System.nanoTime()}.mkv"
        try {
            val handle = DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    sourceUrl = "http://127.0.0.1:${server.address.port}/video.mkv",
                    sourceHeaders = emptyMap(),
                    destinationFileName = fileName,
                    destinationDirOverride = tempDir.absolutePath,
                ),
                onProgress = { _, _ -> headersReceived.countDown() },
                onSuccess = { _, _ -> },
                onFailure = { _, _ -> failed.set(true) },
            ) as DesktopDownloadsTaskHandle

            assertTrue(headersReceived.await(5, TimeUnit.SECONDS), "expected response headers")
            handle.cancel()
            runBlocking {
                withTimeout(5_000L) {
                    handle.awaitCompletion()
                }
            }
            assertFalse(failed.get(), "cancelled download should not report failure")
        } finally {
            release.countDown()
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }
}
