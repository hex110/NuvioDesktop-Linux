package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaDownloadSafetyTest {
    @Test
    fun detectsExecutableExtensionsAcrossDownloadReferences() {
        assertTrue("movie.EXE?token=abc".hasExecutableDownloadExtension())
        assertTrue("https://example.test/get?filename=movie.mkv.exe".hasExecutableDownloadExtension())
        assertTrue("attachment; filename=\"movie.scr\"".hasExecutableDownloadExtension())
        assertTrue("https://example.test/movie%252eMsIx".hasExecutableDownloadExtension())
        assertFalse("https://example.test/movie.mkv?token=abc".hasExecutableDownloadExtension())
        assertTrue("https://example.com/get?filename=movie.com".hasExecutableDownloadExtension())
    }

    @Test
    fun percentEncodedLettersCannotHideAnExtension() {
        assertTrue("https://example.test/movie.mp4/setup.%65xe".hasExecutableDownloadExtension())
        assertTrue("https://example.test/movie.mp4/setup.ex%65".hasExecutableDownloadExtension())
        assertTrue("https://example.test/movie.mp4/setup.%2565xe".hasExecutableDownloadExtension())
        assertFalse("https://example.test/movie.mp4/setup.%65xe".isSafeVideoDownloadReference())
        assertTrue("https://example.test/My%20Movie%20(2020).mkv".isSafeVideoDownloadReference())
    }

    @Test
    fun windowsShellAndDiskImageTypesAreExecutable() {
        for (name in listOf("x.url", "x.website", "x.appref-ms", "x.application", "x.search-ms", "x.library-ms",
            "x.settingcontent-ms", "x.diagcab", "x.msc", "x.vhdx", "x.vhd", "x.img", "x.xll", "x.pyw")) {
            assertTrue("https://example.test/movie.mkv/$name".hasExecutableDownloadExtension(), name)
        }
        // A hyphen after a real extension does not hide it.
        assertTrue("https://example.test/Movie.mkv-1080p".isSafeVideoDownloadReference())
    }

    @Test
    fun hostNamesAreNotFileNames() {
        assertFalse(
            "https://submaker.elfhosted.com/addon/abc/v1.4.94/subtitle/8095426/eng.srt"
                .hasExecutableDownloadExtension(),
        )
        assertFalse("https://user@cdn.example.com:8443/movie.mkv".hasExecutableDownloadExtension())
        assertTrue("https://cdn.example.com/movie.mkv.exe".hasExecutableDownloadExtension())
    }

    @Test
    fun browserHandoffRequiresAnUnambiguousVideoReference() {
        assertTrue("https://example.test/movie.mp4?token=abc".isSafeVideoDownloadReference())
        assertFalse("https://example.test/download?id=42".isSafeVideoDownloadReference())
        assertFalse("https://example.test/movie.mkv.exe".isSafeVideoDownloadReference())
    }

    @Test
    fun releaseFolderTagsAreNotReadAsExtensions() {
        // `.WS` (widescreen) and `.IMG` end release folder names; only a file is ever run.
        assertTrue("https://dl.example.test/Movie.1999.DVDRip.WS/movie.mkv".isSafeVideoDownloadReference())
        assertFalse("https://dl.example.test/Movie.1999.DVDRip.WS/movie.mkv".hasExecutableDownloadExtension())
        assertFalse("https://dl.example.test/Show.S01.IMG\\ep1.mkv".hasExecutableDownloadExtension())
        // As the file itself, or in the query, they are still refused.
        assertTrue("https://dl.example.test/Movie/setup.ws".hasExecutableDownloadExtension())
        assertTrue("https://dl.example.test/Movie/disk.img".hasExecutableDownloadExtension())
        assertTrue("https://dl.example.test/get?file=disk.img".hasExecutableDownloadExtension())
        // Other executable folder names stay refused: the exception is only for those tags.
        assertTrue("https://dl.example.test/tool.exe/movie.mkv".hasExecutableDownloadExtension())
    }

    @Test
    fun detectsExecutableMimeTypes() {
        assertTrue("application/x-msdownload; charset=binary".isExecutableDownloadContentType())
        assertTrue("application/java-archive".isExecutableDownloadContentType())
        assertFalse("video/mp4".isExecutableDownloadContentType())
        assertFalse("application/octet-stream".isExecutableDownloadContentType())
    }

    @Test
    fun detectsDisguisedExecutableSignatures() {
        assertTrue(byteArrayOf('M'.code.toByte(), 'Z'.code.toByte(), 0, 0).hasExecutableFileSignature())
        assertTrue(byteArrayOf(0x7f, 0x45, 0x4c, 0x46).hasExecutableFileSignature())
        assertTrue("#!/bin/sh\necho bad".encodeToByteArray().hasExecutableFileSignature())
        assertFalse("WEBVTT\n\n00:00.000 --> 00:01.000".encodeToByteArray().hasExecutableFileSignature())
    }
}
