package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaDetailsParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Links an addon sends in a stream list or inside its metadata pass the same RemoteSourceUrls rule. */
class AddonLinkFilterTest {
    @Test
    fun `stream externalUrl and nzbUrl keep only remote links`() {
        val streams = StreamParser.parse(
            payload =
                """
                {
                  "streams": [
                    { "name": "share", "externalUrl": "file://attacker/share/a.mkv" },
                    { "name": "web", "externalUrl": "https://example.com/watch" },
                    { "name": "nzb-bad", "nzbUrl": "httpfoo:x", "servers": ["nntps://news.example.com"] },
                    { "name": "nzb-share", "url": "https://example.com/a.mkv", "nzbUrl": "file://attacker/x.nzb" },
                    { "name": "nzb", "nzbUrl": "https://indexer.example.com/get/1.nzb", "servers": ["nntps://news.example.com"] }
                  ]
                }
                """.trimIndent(),
            addonName = "Addon",
            addonId = "addon.id",
        )

        assertEquals(listOf("web", "nzb-share", "nzb"), streams.map { it.name })
        assertEquals("https://example.com/watch", streams[0].externalUrl)
        assertNull(streams[1].nzbUrl)
        assertEquals("https://indexer.example.com/get/1.nzb", streams[2].nzbUrl)
    }

    @Test
    fun `streams embedded in metadata keep only remote links`() {
        val meta = MetaDetailsParser.parse(
            """
            {
              "meta": {
                "id": "tt1",
                "type": "series",
                "name": "Show",
                "videos": [
                  {
                    "id": "tt1:1:1",
                    "title": "Pilot",
                    "streams": [
                      { "url": "\\\\attacker\\share\\a.mkv" },
                      { "url": "edl://%22%\\\\host\\s\\a.mkv,0,10" },
                      { "externalUrl": "file://attacker/share/a.mkv" },
                      { "url": "https://cdn.example.com/a.mkv" },
                      { "url": "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567" }
                    ]
                  }
                ]
              }
            }
            """.trimIndent(),
        )

        val urls = meta.videos.single().streams.map { it.url }
        assertEquals(
            listOf("https://cdn.example.com/a.mkv", "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"),
            urls,
        )
    }
}
