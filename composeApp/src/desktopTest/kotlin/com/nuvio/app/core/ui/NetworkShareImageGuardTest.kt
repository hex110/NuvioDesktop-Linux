package com.nuvio.app.core.ui

import coil3.filePath
import coil3.toUri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkShareImageGuardTest {
    @Test
    fun `coil reads an encoded file URL as a network share`() {
        // Why the guard exists: Coil's file fetcher opens this path, and Windows signs in to the host.
        assertEquals("\\\\host\\share\\x.jpg", "file:///%5C%5Chost%5Cshare%5Cx.jpg".toUri().filePath)
    }

    @Test
    fun `share artwork is refused, everything else passes`() {
        assertTrue(isNetworkShareAddress("file:///%5C%5Chost%5Cshare%5Cx.jpg"))
        assertTrue(isNetworkShareAddress("\\\\host\\share\\x.jpg"))
        assertTrue(isNetworkShareAddress("file://host/share/x.jpg"))
        assertTrue(isNetworkShareAddress("jar:file:////host/share/x.jar!/p.png"))
        // A bad escape after the path, and drive-less mixed-slash forms.
        assertTrue(isNetworkShareAddress("file:///%5C%5Chost%5Cshare%5Cx.jpg#%"))
        assertTrue(isNetworkShareAddress("file:///%5C%5Chost%5Cshare%5Cx.jpg?%ZZ"))
        assertTrue(isNetworkShareAddress("file://\\host\\share\\x.jpg"))
        assertTrue(isNetworkShareAddress("file:/\\\\host\\share\\x.jpg"))
        // No scheme: Coil's file fetcher decodes these itself.
        assertEquals("\\\\host\\share\\x.jpg", "/%5C%5Chost%5Cshare%5Cx.jpg".toUri().filePath)
        assertTrue(isNetworkShareAddress("/%5C%5Chost%5Cshare%5Cx.jpg"))
        assertTrue(isNetworkShareAddress("%5C%5Chost/x.jpg"))
        assertTrue(isNetworkShareAddress("file:%5C%5Chost%5Cx.jpg"))
        assertTrue(isNetworkShareAddress("jar:jar:file:////host/share/x.jar!/p.png"))

        assertFalse(isNetworkShareAddress("https://image.tmdb.org/t/p/w500/x.jpg"))
        assertFalse(isNetworkShareAddress("http://192.168.1.5:8080/poster.jpg"))
        assertFalse(isNetworkShareAddress("C:\\Users\\me\\AppData\\Local\\NuvioHTPC\\cache\\p.jpg"))
        assertFalse(isNetworkShareAddress("file:///C:/Users/me/p.jpg"))
        assertFalse(isNetworkShareAddress("data:image/png;base64,AAAA"))
        assertFalse(isNetworkShareAddress("/%5Cfolder%5Cp.jpg"))
    }
}
