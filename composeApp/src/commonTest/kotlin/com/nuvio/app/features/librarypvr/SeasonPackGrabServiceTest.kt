package com.nuvio.app.features.librarypvr

import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.streams.StreamAddonData
import com.nuvio.app.features.streams.StreamAddonTorrentData
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SeasonPackGrabServiceTest {

    @Test
    fun `completed download only blocks an episode while its file still exists`() {
        assertFalse(downloadBlocksSeasonEpisode(DownloadStatus.Completed, completedFileExists = false))
        assertTrue(downloadBlocksSeasonEpisode(DownloadStatus.Completed, completedFileExists = true))
        assertTrue(downloadBlocksSeasonEpisode(DownloadStatus.Downloading, completedFileExists = false))
        assertTrue(downloadBlocksSeasonEpisode(DownloadStatus.Paused, completedFileExists = false))
        assertFalse(downloadBlocksSeasonEpisode(DownloadStatus.Failed, completedFileExists = false))
    }

    @Test
    fun `matches AIOStreams Usenet rows for the same NZB across episodes`() {
        val selected = stream(
            data = StreamAddonData(
                type = "usenet",
                serviceId = "aiostreams",
                nzbUrl = "https://aio.example/nzb/season-pack",
                releaseKey = "wd1:u:season-pack",
            ),
        )
        val nextEpisode = stream(
            data = StreamAddonData(
                type = "usenet",
                serviceId = "aiostreams",
                nzbUrl = "https://aio.example/nzb/season-pack",
                releaseKey = "wd1:u:season-pack",
            ),
        )

        val identity = assertNotNull(selected.seasonReleaseIdentity())
        assertTrue(nextEpisode.matchesSeasonRelease(identity))
    }

    @Test
    fun `rejects a different Usenet release`() {
        val selected = stream(
            data = StreamAddonData(type = "usenet", nzbUrl = "https://aio.example/nzb/pack-a"),
        )
        val other = stream(
            data = StreamAddonData(type = "usenet", nzbUrl = "https://aio.example/nzb/pack-b"),
        )

        assertFalse(other.matchesSeasonRelease(assertNotNull(selected.seasonReleaseIdentity())))
    }

    /** AIOStreams torz rows: no structured hash, only the pack's hash in each episode's link path. */
    @Test
    fun `matches debrid links that carry the pack hash only in their path`() {
        fun torz(hash: String, episode: Int) = StreamItem(
            url = "https://st.myaio.xyz/stremio/torz/eyJzdG9yZXMi/_/strem/tt26598805:1:$episode/tb/" +
                "$hash/${episode - 1}/Nocturne.S01E0$episode.mkv",
            addonName = "AIOStreams",
            addonId = "addon:aio",
        )
        val pack = "b7e7f03a174fdfda828cbb0f43d83886ecd652be"
        val otherPack = "0bc6905c8b8efc521bd4511949367453e067e8db"

        val identity = assertNotNull(torz(pack, 1).seasonReleaseIdentity())
        assertTrue(torz(pack, 2).matchesSeasonRelease(identity))
        assertFalse(torz(otherPack, 2).matchesSeasonRelease(identity))
    }

    @Test
    fun `episode lists collapse runs`() {
        assertEquals("", SeasonPackGrabService.episodeList(emptyList()))
        assertEquals("E7", SeasonPackGrabService.episodeList(listOf(7)))
        assertEquals("E1, E2", SeasonPackGrabService.episodeList(listOf(2, 1)))
        assertEquals("E2–E5, E9–E13", SeasonPackGrabService.episodeList(listOf(9, 2, 3, 4, 5, 10, 11, 12, 13)))
        assertEquals("E1, E6, E8", SeasonPackGrabService.episodeList(listOf(1, 6, 8, 6)))
    }

    @Test
    fun `a second search of the same season is refused until the first ends`() {
        val key = SeasonPackGrabService.searchKey("tt-guard-test", 1)
        assertTrue(SeasonPackGrabService.tryBeginSearch(key))
        try {
            assertFalse(SeasonPackGrabService.tryBeginSearch(key))
            val otherSeason = SeasonPackGrabService.searchKey("tt-guard-test", 2)
            assertTrue(SeasonPackGrabService.tryBeginSearch(otherSeason))
            SeasonPackGrabService.endSearch(otherSeason)
        } finally {
            SeasonPackGrabService.endSearch(key)
        }
        assertTrue(SeasonPackGrabService.tryBeginSearch(key))
        SeasonPackGrabService.endSearch(key)
    }

    @Test
    fun `matches AIOStreams debrid rows by nested torrent hash`() {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val selected = stream(
            data = StreamAddonData(
                type = "debrid",
                serviceId = "torbox",
                torrent = StreamAddonTorrentData(infoHash = hash, fileIdx = 0),
            ),
        )
        val nextEpisode = stream(
            data = StreamAddonData(
                type = "debrid",
                serviceId = "torbox",
                torrent = StreamAddonTorrentData(infoHash = hash, fileIdx = 1),
            ),
        )

        assertTrue(nextEpisode.matchesSeasonRelease(assertNotNull(selected.seasonReleaseIdentity())))
    }

    @Test
    fun `does not cross AIOStreams services even when source identity is shared`() {
        val selected = stream(
            data = StreamAddonData(
                type = "usenet",
                serviceId = "aiostreams",
                releaseKey = "wd1:u:shared",
            ),
        )
        val otherService = stream(
            data = StreamAddonData(
                type = "usenet",
                serviceId = "torbox",
                releaseKey = "wd1:u:shared",
            ),
        )

        assertFalse(otherService.matchesSeasonRelease(assertNotNull(selected.seasonReleaseIdentity())))
    }

    private fun stream(data: StreamAddonData): StreamItem = StreamItem(
        url = "https://aio.example/playback/file",
        addonName = "AIOStreams",
        addonId = "addon:aio",
        streamData = data,
    )

    @Test
    fun `a usenet pack row keeps its own numbering unless it was searched by another`() {
        val plain = StreamItem(name = "Usenet", addonName = "Built-in Usenet", addonId = "usenet:built-in", nzbUrl = "https://indexer/nzb/1")
        with(SeasonPackGrabService) {
            val other = plain.forPackEpisode(currentEpisode = 3, episode = 7)
            assertNull(other.usenetSeason)
            assertNull(other.usenetEpisode)
            assertEquals("https://indexer/nzb/1", other.nzbUrl)

            // An anime entry whose S2 the indexers number as S1E13 onwards.
            val searched = plain.copy(usenetSeason = 1, usenetEpisode = 15)
            val shifted = searched.forPackEpisode(currentEpisode = 3, episode = 7)
            assertEquals(1, shifted.usenetSeason)
            assertEquals(19, shifted.usenetEpisode)
        }
    }
}
