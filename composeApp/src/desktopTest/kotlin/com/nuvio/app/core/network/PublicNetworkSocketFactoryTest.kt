package com.nuvio.app.core.network

import com.nuvio.app.features.addons.httpRequestRaw
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class PublicNetworkSocketFactoryTest {
    private fun ip(text: String) = InetAddress.getByName(text)

    @Test
    fun `loopback link-local unspecified and multicast are not public`() {
        assertTrue(isNonPublicNetworkTarget(ip("127.0.0.1")))
        assertTrue(isNonPublicNetworkTarget(ip("127.8.9.10")))
        assertTrue(isNonPublicNetworkTarget(ip("::1")))
        assertTrue(isNonPublicNetworkTarget(ip("::ffff:127.0.0.1")))
        assertTrue(isNonPublicNetworkTarget(ip("169.254.169.254")))
        assertTrue(isNonPublicNetworkTarget(ip("fe80::1")))
        assertTrue(isNonPublicNetworkTarget(ip("0.0.0.0")))
        assertTrue(isNonPublicNetworkTarget(ip("224.0.0.251")))
        // The home network stays reachable (self-hosted indexers).
        assertFalse(isNonPublicNetworkTarget(ip("192.168.1.20")))
        assertFalse(isNonPublicNetworkTarget(ip("10.0.0.5")))
        assertFalse(isNonPublicNetworkTarget(ip("93.184.216.34")))
    }

    @Test
    fun `a plugin-style request to a loopback server is refused, an ordinary one is not`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("ok"))
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val url = server.url("/torrents").toString()
            val refused = runCatching {
                runBlocking {
                    httpRequestRaw(method = "GET", url = url, headers = emptyMap(), body = "", publicNetworkOnly = true)
                }
            }
            assertTrue(refused.isFailure, "loopback request should fail")
            assertEquals(0, server.requestCount)

            val ordinary = runBlocking {
                httpRequestRaw(method = "GET", url = url, headers = emptyMap(), body = "")
            }
            assertEquals(200, ordinary.status)
        } finally {
            server.shutdown()
        }
    }
}
