package com.nuvio.app.features.iptv

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The M3U catch-up forms Kodi's IPTV Simple client reads: placeholders and the five modes. */
class IptvM3uCatchupTest {

    private val startMs = Instant.parse("2026-11-12T18:30:00Z").toEpochMilli()
    private val endMs = startMs + 90 * 60_000L
    private val nowMs = startMs + 120 * 60_000L
    private val s = startMs / 1000
    private val e = endMs / 1000
    private val n = nowMs / 1000

    private fun channel(url: String, mode: String?, source: String? = null) =
        IptvChannel(uid = 0, key = "k", num = 1, name = "A", categoryId = "c", url = url, archiveDays = 3, catchup = mode, catchupSource = source)

    @Test
    fun `fills in every placeholder`() {
        val template = "http://h/{utc}/{utcend}/{duration}/{duration:60}/{Y}-{m}-{d}_{H}{M}{S}" +
            "?now={lutc}&o=\${offset}&o2={offset:60}&s=\${start}&en=\${end}&t=\${timestamp}&f={utc:Y-m-d H:M:S}&x={unknown}"
        assertEquals(
            "http://h/$s/$e/5400/90/2026-11-12_183000?now=$n&o=7200&o2=120&s=$s&en=$e&t=$n&f=2026-11-12 18:30:00&x={unknown}",
            IptvM3uCatchup.format(template, s, e, n),
        )
    }

    @Test
    fun `default and append use the source, shift adds utc and lutc`() {
        val default = channel("http://h/a.m3u8", IptvM3uCatchup.DEFAULT, "http://h/a/rec.ts?from={utc}")
        assertEquals("http://h/a/rec.ts?from=$s", IptvM3uCatchup.link(default, startMs, endMs, nowMs)?.url)
        assertEquals(IptvStreamFormat.TS, IptvM3uCatchup.link(default, startMs, endMs, nowMs)?.format)

        val append = channel("http://h/a.m3u8?token=x", IptvM3uCatchup.APPEND, "&utc={utc}&lutc={lutc}")
        assertEquals("http://h/a.m3u8?token=x&utc=$s&lutc=$n", IptvM3uCatchup.link(append, startMs, endMs, nowMs)?.url)

        assertEquals("http://h/a.m3u8?utc=$s&lutc=$n", IptvM3uCatchup.link(channel("http://h/a.m3u8", IptvM3uCatchup.SHIFT), startMs, endMs, nowMs)?.url)
        assertEquals("http://h/a?t=1&utc=$s&lutc=$n", IptvM3uCatchup.link(channel("http://h/a?t=1", IptvM3uCatchup.SHIFT), startMs, endMs, nowMs)?.url)
    }

    @Test
    fun `flussonic rewrites the live path`() {
        val ts = assertNotNull(IptvM3uCatchup.link(channel("http://fs.example/ch1/mpegts?token=x", IptvM3uCatchup.FLUSSONIC), startMs, endMs, nowMs))
        assertEquals("http://fs.example/ch1/timeshift_abs-$s.ts?token=x", ts.url)
        assertEquals(IptvStreamFormat.TS, ts.format)

        val hls = assertNotNull(IptvM3uCatchup.link(channel("http://fs.example/ch1/index.m3u8?token=x", IptvM3uCatchup.FLUSSONIC), startMs, endMs, nowMs))
        assertEquals("http://fs.example/ch1/index-$s-5400.m3u8?token=x", hls.url)
        assertEquals(IptvStreamFormat.HLS, hls.format)

        assertFalse(IptvM3uCatchup.supports(channel("http://fs.example/ch1/stream.mp4", IptvM3uCatchup.FLUSSONIC)))
    }

    @Test
    fun `xc names the start to the minute`() {
        val xc = channel("http://xc.example:8080/live/user/pass/1234.ts", IptvM3uCatchup.XC)
        val link = assertNotNull(IptvM3uCatchup.link(xc, startMs + 90_500L, endMs, nowMs))
        assertEquals("http://xc.example:8080/timeshift/user/pass/89/2026-11-12:18-31/1234.ts", link.url)
        assertEquals(startMs + 60_000L, link.startMs)
        assertTrue(IptvM3uCatchup.supports(channel("http://xc.example/user/pass/1234", IptvM3uCatchup.XC)))
    }

    @Test
    fun `catch-up correction moves every time by the server's offset`() {
        val xc = channel("http://xc.example:8080/live/user/pass/1234.ts", IptvM3uCatchup.XC).copy(catchupCorrectionMinutes = 60)
        val link = assertNotNull(IptvM3uCatchup.link(xc, startMs, endMs, nowMs))
        assertEquals("http://xc.example:8080/timeshift/user/pass/90/2026-11-12:19-30/1234.ts", link.url)
        // Where the recording starts is still the programme's own time.
        assertEquals(startMs, link.startMs)
        val parsed = M3uParser.parse(
            listOf(
                "#EXTM3U catchup-correction=\"1\"",
                "#EXTINF:-1 catchup=\"xc\",A",
                "http://h/u/p/1",
                "#EXTINF:-1 catchup=\"xc\" catchup-correction=\"-0.5\",B",
                "http://h/u/p/2",
            ).asSequence(),
        ).channels
        assertEquals(listOf(60, -30), parsed.map { it.catchupCorrectionMinutes })
    }

    @Test
    fun `nothing to build from means no catch-up`() {
        assertFalse(IptvM3uCatchup.supports(channel("http://h/a.m3u8", IptvM3uCatchup.DEFAULT)))
        assertFalse(IptvM3uCatchup.supports(channel("http://h/a.m3u8", IptvM3uCatchup.APPEND)))
        assertFalse(IptvM3uCatchup.supports(channel("http://h/a.m3u8", null)))
        assertNull(IptvM3uCatchup.link(channel("http://h/a.m3u8", IptvM3uCatchup.DEFAULT), startMs, endMs, nowMs))
        assertNull(IptvM3uCatchup.mode("vod", null))
        assertEquals(IptvM3uCatchup.DEFAULT, IptvM3uCatchup.mode("something", "http://h/{utc}"))
        assertNull(IptvM3uCatchup.mode("something", null))
    }
}
