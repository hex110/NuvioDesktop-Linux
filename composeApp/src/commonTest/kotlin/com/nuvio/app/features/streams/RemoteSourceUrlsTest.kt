package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteSourceUrlsTest {
    @Test
    fun `network streams magnets and torrent links are kept`() {
        assertTrue(RemoteSourceUrls.isPlayableLink("https://cdn.example.com/movie.mkv?token=a"))
        assertTrue(RemoteSourceUrls.isPlayableLink("http://127.0.0.1:11470/abc/0"))
        assertTrue(RemoteSourceUrls.isPlayableLink("rtmp://live.example.com/app/stream"))
        assertTrue(RemoteSourceUrls.isPlayableLink("udp://@239.0.0.1:1234"))
        assertTrue(RemoteSourceUrls.isPlayableLink("  magnet:?xt=urn:btih:abc"))
        assertTrue(RemoteSourceUrls.isPlayableLink("torrent://abc"))
    }

    @Test
    fun `paths shares and player protocols are dropped`() {
        assertFalse(RemoteSourceUrls.isPlayableLink("file://attacker.example/share/movie.mkv"))
        assertFalse(RemoteSourceUrls.isPlayableLink("file:///C:/Windows/System32/calc.exe"))
        assertFalse(RemoteSourceUrls.isPlayableLink("\\\\attacker.example\\share\\movie.mkv"))
        assertFalse(RemoteSourceUrls.isPlayableLink("C:\\Users\\me\\movie.mkv"))
        assertFalse(RemoteSourceUrls.isPlayableLink("edl://%10%\\\\host\\s\\a.mkv"))
        assertFalse(RemoteSourceUrls.isPlayableLink("lavfi://testsrc"))
        assertFalse(RemoteSourceUrls.isPlayableLink("ytdl://abc"))
        assertFalse(RemoteSourceUrls.isPlayableLink("http:///no-host"))
        assertFalse(RemoteSourceUrls.isPlayableLink("http://\\\\host\\s"))
        assertFalse(RemoteSourceUrls.isPlayableLink("https://cdn.example.com/a\nb"))
        assertFalse(RemoteSourceUrls.isPlayableLink(null))
    }

    @Test
    fun `subtitles must be web links`() {
        assertTrue(RemoteSourceUrls.isWebUrl("https://subs.example.com/en.srt"))
        assertFalse(RemoteSourceUrls.isWebUrl("\\\\attacker.example\\share\\en.srt"))
        assertFalse(RemoteSourceUrls.isWebUrl("file://attacker.example/share/en.srt"))
        assertFalse(RemoteSourceUrls.isWebUrl("rtmp://live.example.com/en.srt"))
    }

    @Test
    fun `an addon stream pointing at a share loses its url`() {
        val streams = StreamParser.parse(
            payload = """
                {"streams":[
                  {"name":"Share","url":"file://attacker.example/share/movie.mkv"},
                  {"name":"Share and hash","url":"\\\\attacker.example\\share\\movie.mkv","infoHash":"0123456789abcdef0123456789abcdef01234567"},
                  {"name":"Web","url":"https://cdn.example.com/movie.mkv"}
                ]}
            """.trimIndent(),
            addonName = "Test",
            addonId = "test",
        )
        assertEquals(listOf("Share and hash", "Web"), streams.map { it.name })
        assertNull(streams.first().url)
        assertEquals("https://cdn.example.com/movie.mkv", streams.last().url)
    }
}
