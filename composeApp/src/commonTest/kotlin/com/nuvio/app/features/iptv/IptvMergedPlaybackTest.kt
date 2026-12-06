package com.nuvio.app.features.iptv

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** fork:live-tv-on-now - a merged channel's other copies as fallbacks, and Start over's recording before the live URLs. */
class IptvMergedPlaybackTest {

    private val playlist = IptvPlaylist(
        id = "merged-p", type = IptvPlaylistType.Xtream, name = "Home",
        server = "http://host:8080", username = "user", password = "pass",
    )
    private val fhd = IptvChannel(uid = 1, key = "11", num = 1, name = "BBC One FHD", categoryId = "c", streamId = "11", archiveDays = 2)
    private val sd = IptvChannel(uid = 2, key = "12", num = 2, name = "BBC One SD", categoryId = "c", streamId = "12")
    private val merged = IptvMergedChannel(listOf(fhd, sd))
    private val alternates = mapOf(fhd.uid to listOf(sd))

    @AfterTest
    fun clear() = IptvPlaybackSession.clear()

    @Test
    fun `a copy that fails hands over to the next copy`() {
        val launch = assertNotNull(IptvPlaybackSession.launchFor(playlist, fhd, alternates = alternates))
        assertEquals("http://host:8080/live/user/pass/11.ts", launch.sourceUrl)
        assertTrue(IptvPlaybackSession.hasAlternates())
        val urls = generateSequence(launch.sourceUrl) { IptvPlaybackSession.nextCandidateAfter(it)?.url }.toList()
        assertEquals(
            listOf(
                "http://host:8080/live/user/pass/11.ts",
                "http://host:8080/live/user/pass/11.m3u8",
                "http://host:8080/live/user/pass/12.ts",
                "http://host:8080/live/user/pass/12.m3u8",
            ),
            urls,
        )
    }

    @Test
    fun `a channel with one copy has nothing to hand over to`() {
        assertNotNull(IptvPlaybackSession.launchFor(playlist, sd))
        assertFalse(IptvPlaybackSession.hasAlternates())
    }

    @Test
    fun `start over plays the recording, then joins the channel live`() {
        val start = 1_800_000_000_000L
        val programme = IptvEpgEntry("Paddington 2", start, start + 105 * 60_000L)
        val launch = assertNotNull(IptvPlaybackSession.launchCatchup(playlist, merged, programme, alternates = alternates))
        assertTrue(launch.sourceUrl.startsWith("http://host:8080/timeshift/user/pass/105/"), launch.sourceUrl)
        assertTrue(launch.sourceUrl.endsWith("/11.ts"), launch.sourceUrl)
        assertEquals("Paddington 2", launch.title)
        assertTrue(IptvPlaybackSession.isIptvUrl(launch.sourceUrl))
        assertEquals(programme, IptvPlaybackSession.active.value?.catchup)

        assertEquals("http://host:8080/live/user/pass/11.ts", IptvPlaybackSession.finishCatchup())
        assertNull(IptvPlaybackSession.active.value?.catchup)
        assertNull(IptvPlaybackSession.finishCatchup(), "only once")
    }

    @Test
    fun `a seek in a recording reopens it from there, to the minute`() {
        val start = 1_800_000_000_000L
        val programme = IptvEpgEntry("Paddington 2", start, start + 105 * 60_000L)
        assertNotNull(IptvPlaybackSession.launchCatchup(playlist, merged, programme, alternates = alternates))
        assertEquals(0L, IptvPlaybackSession.active.value?.catchupOffsetMs)

        val url = assertNotNull(IptvPlaybackSession.seekCatchup(30 * 60_000L + 20_000L))
        assertTrue(url.startsWith("http://host:8080/timeshift/user/pass/75/"), url)
        assertTrue(url.endsWith("/11.ts"), url)
        val active = assertNotNull(IptvPlaybackSession.active.value)
        assertEquals(30 * 60_000L, active.catchupOffsetMs)
        assertEquals(url, active.current.url)
        assertTrue(IptvPlaybackSession.isIptvUrl(url))
        // The live channel still follows the recording.
        assertEquals("http://host:8080/live/user/pass/11.ts", IptvPlaybackSession.finishCatchup())
        assertNull(IptvPlaybackSession.seekCatchup(0L), "nothing to seek once live")
    }

    @Test
    fun `a programme left part way carries on from there`() {
        val start = 1_800_000_000_000L
        val programme = IptvEpgEntry("Paddington 2", start, start + 105 * 60_000L)
        try {
            IptvRepository.saveCatchupPosition(playlist.id, fhd.key, programme, 40 * 60_000L + 30_000L, now = start + 3 * 3_600_000L)
            assertEquals(40 * 60_000L + 30_000L, IptvRepository.catchupPosition(playlist.id, fhd.key, programme))
            // Opened at the start and closed again: the place is kept.
            IptvRepository.saveCatchupPosition(playlist.id, fhd.key, programme, 20_000L, now = start + 3 * 3_600_000L)
            assertEquals(40 * 60_000L + 30_000L, IptvRepository.catchupPosition(playlist.id, fhd.key, programme))

            // Resumed: five seconds back from 40:30 is 40:25, which Xtream names as 40:00, with 65 minutes left.
            val resumed = assertNotNull(IptvPlaybackSession.launchCatchup(playlist, merged, programme, resume = true))
            assertTrue(resumed.sourceUrl.startsWith("http://host:8080/timeshift/user/pass/65/"), resumed.sourceUrl)
            assertEquals(40 * 60_000L, IptvPlaybackSession.active.value?.catchupOffsetMs)

            // Start over still starts over.
            val fromStart = assertNotNull(IptvPlaybackSession.launchCatchup(playlist, merged, programme, resume = false))
            assertTrue(fromStart.sourceUrl.startsWith("http://host:8080/timeshift/user/pass/105/"), fromStart.sourceUrl)

            // Near the end counts as watched, and is forgotten.
            IptvRepository.saveCatchupPosition(playlist.id, fhd.key, programme, 104 * 60_000L, now = start + 3 * 3_600_000L)
            assertNull(IptvRepository.catchupPosition(playlist.id, fhd.key, programme))
        } finally {
            IptvRepository.saveCatchupPosition(playlist.id, fhd.key, programme, programme.endMs - programme.startMs)
        }
    }

    @Test
    fun `a recording that will not open falls back to live`() {
        val start = 1_800_000_000_000L
        val launch = assertNotNull(IptvPlaybackSession.launchCatchup(playlist, merged, IptvEpgEntry("News", start, start + 30 * 60_000L)))
        val next = assertNotNull(IptvPlaybackSession.nextCandidateAfter(launch.sourceUrl))
        assertEquals("http://host:8080/live/user/pass/11.ts", next.url)
        assertNull(IptvPlaybackSession.active.value?.catchup)
    }

    @Test
    fun `no recording, no start over`() {
        assertNull(IptvPlaybackSession.launchCatchup(playlist, IptvMergedChannel(listOf(sd)), IptvEpgEntry("News", 1L, 2L)))
        assertNull(IptvPlaybackSession.launchCatchup(playlist.copy(type = IptvPlaylistType.M3u), merged, IptvEpgEntry("News", 1L, 2L)))
    }

    @Test
    fun `an M3U channel with catch-up starts over from its template`() {
        val m3u = IptvPlaylist(id = "merged-m3u", type = IptvPlaylistType.M3u, name = "List", url = "http://list.example/tv.m3u")
        val channel = IptvChannel(
            uid = 5, key = "a", num = 1, name = "A", categoryId = "c", url = "http://h/a.m3u8",
            archiveDays = 3, catchup = IptvM3uCatchup.DEFAULT, catchupSource = "http://h/a/archive.m3u8?from={utc}&len={duration}",
        )
        val start = 1_800_000_000_000L
        val programme = IptvEpgEntry("News", start, start + 30 * 60_000L)
        val launch = assertNotNull(IptvPlaybackSession.launchCatchup(m3u, IptvMergedChannel(listOf(channel)), programme))
        assertEquals("http://h/a/archive.m3u8?from=1800000000&len=1800", launch.sourceUrl)
        assertEquals(IptvStreamFormat.HLS, IptvPlaybackSession.active.value?.current?.format)
        // A template names seconds, so a seek lands exactly where asked.
        val url = assertNotNull(IptvPlaybackSession.seekCatchup(10 * 60_000L + 7_000L))
        assertEquals("http://h/a/archive.m3u8?from=1800000607&len=1193", url)
        assertEquals(10 * 60_000L + 7_000L, IptvPlaybackSession.active.value?.catchupOffsetMs)
    }
}
