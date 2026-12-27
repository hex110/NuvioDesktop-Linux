package com.nuvio.app.features.player.skip

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.player.PlayerAutoPlayMode
import com.nuvio.app.features.player.resolveAutoPlayEpisode
import com.nuvio.app.features.playlist.PlaylistRandomEpisodes
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerNextEpisodeRulesTest {

    @Test
    fun resolvesSeasonlessAbsoluteAnimeEpisode() {
        val videos = listOf(
            MetaVideo(id = "anime-3", title = "Episode 3", episode = 3),
            MetaVideo(id = "anime-1", title = "Episode 1", episode = 1),
            MetaVideo(id = "anime-2", title = "Episode 2", episode = 2),
        )

        val next = PlayerNextEpisodeRules.resolveNextEpisode(
            videos = videos,
            currentSeason = null,
            currentEpisode = 1,
        )

        assertEquals("anime-2", next?.id)
    }

    @Test
    fun seasonlessAnimeTreatsPlaybackSeasonOneAsRegularEpisodes() {
        val videos = listOf(
            MetaVideo(id = "kitsu:486:60", title = "Episode 60", episode = 60),
            MetaVideo(id = "kitsu:486:61", title = "Episode 61", episode = 61),
            MetaVideo(id = "kitsu:486:62", title = "Episode 62", episode = 62),
        )

        val next = PlayerNextEpisodeRules.resolveNextEpisode(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 61,
            currentVideoId = "kitsu:486:61",
            parentMetaId = "kitsu:486",
        )

        assertEquals("kitsu:486:62", next?.id)
    }

    @Test
    fun absoluteAnimePositionAdvancesAcrossProviderSeasons() {
        val videos = listOf(
            MetaVideo(id = "s1e1", title = "One", season = 1, episode = 1),
            MetaVideo(id = "s1e2", title = "Two", season = 1, episode = 2),
            MetaVideo(id = "s2e1", title = "Three", season = 2, episode = 1),
            MetaVideo(id = "s2e2", title = "Four", season = 2, episode = 2),
        )

        val next = PlayerNextEpisodeRules.resolveNextEpisode(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 3,
        )

        assertEquals("s2e2", next?.id)
    }

    @Test
    fun regularRunDoesNotAdvanceIntoSpecials() {
        val videos = listOf(
            MetaVideo(id = "s1e1", title = "One", season = 1, episode = 1),
            MetaVideo(id = "special", title = "Special", season = 0, episode = 1),
        )

        val next = PlayerNextEpisodeRules.resolveNextEpisode(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 1,
        )

        assertEquals(null, next)
    }

    @Test
    fun preservesSeasonAndEpisodeOrdering() {
        val videos = listOf(
            MetaVideo(id = "s2e1", title = "S2 E1", season = 2, episode = 1),
            MetaVideo(id = "s1e2", title = "S1 E2", season = 1, episode = 2),
            MetaVideo(id = "s1e1", title = "S1 E1", season = 1, episode = 1),
        )

        val next = PlayerNextEpisodeRules.resolveNextEpisode(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 2,
        )

        assertEquals("s2e1", next?.id)
    }

    private val fillerRun = listOf(
        MetaVideo(id = "kitsu:11:25", title = "Ep 25", released = "2003-04-02", season = 1, episode = 25),
        MetaVideo(id = "kitsu:11:26", title = "Ep 26", released = "2003-04-09", season = 1, episode = 26),
        MetaVideo(id = "kitsu:11:27", title = "Ep 27", released = "2003-04-16", season = 1, episode = 27),
        MetaVideo(id = "kitsu:11:28", title = "Ep 28", released = "2003-04-23", season = 1, episode = 28),
        MetaVideo(id = "kitsu:11:29", title = "Ep 29", released = "2099-01-01", season = 1, episode = 29),
    )

    private fun nextFrom(episode: Int, skipped: Set<String>) = PlayerNextEpisodeRules.resolveNextEpisodeSkipping(
        videos = fillerRun,
        currentSeason = 1,
        currentEpisode = episode,
        currentVideoId = "kitsu:11:$episode",
        parentMetaId = "kitsu:11",
        isSkipped = { it.id in skipped },
    )

    @Test
    fun skipFillerPassesOverAFillerRun() {
        assertEquals("kitsu:11:28", nextFrom(25, setOf("kitsu:11:26", "kitsu:11:27"))?.id)
    }

    @Test
    fun skipFillerKeepsTheNextEpisodeWhenItIsNotSkipped() {
        assertEquals("kitsu:11:26", nextFrom(25, setOf("kitsu:11:27"))?.id)
    }

    @Test
    fun skipFillerFallsBackWhenOnlyFillerFollows() {
        assertEquals("kitsu:11:26", nextFrom(25, setOf("kitsu:11:26", "kitsu:11:27", "kitsu:11:28", "kitsu:11:29"))?.id)
    }

    @Test
    fun skipFillerFallsBackWhenTheNextKeptEpisodeHasNotAired() {
        // A filler arc that is airing now: the canon episode after it is still in the future.
        assertEquals("kitsu:11:27", nextFrom(26, setOf("kitsu:11:27", "kitsu:11:28"))?.id)
    }

    @Test
    fun skipFillerFallsBackWhenTheNextKeptEpisodeHasNoAirDateInDatedShow() {
        val videos = listOf(
            MetaVideo(id = "kitsu:11:25", title = "Ep 25", released = "2026-12-01", season = 1, episode = 25),
            MetaVideo(id = "kitsu:11:26", title = "Ep 26", released = "2026-12-08", season = 1, episode = 26),
            MetaVideo(id = "kitsu:11:27", title = "Ep 27", released = null, season = 1, episode = 27),
        )
        val next = PlayerNextEpisodeRules.resolveNextEpisodeSkipping(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 25,
            currentVideoId = "kitsu:11:25",
            parentMetaId = "kitsu:11",
            isSkipped = { it.id == "kitsu:11:26" },
        )
        assertEquals("kitsu:11:26", next?.id)
    }

    @Test
    fun filterAiredEpisodesExcludesTbaFutureSeasonLikeSouthParkSeason30() {
        val episodes = listOf(
            MetaVideo(id = "tmdb:2190:2:15", title = "Spookyfish", released = "1998-10-28", season = 2, episode = 15),
            MetaVideo(id = "tmdb:2190:29:6", title = "Season 29 Finale", released = "2026-11-18", season = 29, episode = 6),
            MetaVideo(id = "tmdb:2190:30:1", title = "Episode 1", released = null, season = 30, episode = 1),
            MetaVideo(id = "tmdb:2190:30:10", title = "Episode 10", released = null, season = 30, episode = 10),
        )

        val aired = PlayerNextEpisodeRules.filterAiredEpisodes(episodes, todayIsoDate = "2026-12-20")

        assertEquals(listOf("tmdb:2190:2:15", "tmdb:2190:29:6"), aired.map(MetaVideo::id))
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired(episodes[2], episodes, todayIsoDate = "2026-12-20"))
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired(episodes[3], episodes, todayIsoDate = "2026-12-20"))
    }

    @Test
    fun filterAiredEpisodesExcludesFuturePartialDatesAndTbaTailInOngoingSeason() {
        val episodes = listOf(
            MetaVideo(id = "s5e1", title = "E1", released = "2026-11-01", season = 5, episode = 1),
            MetaVideo(id = "s5e2", title = "E2", released = "2026-12-20", season = 5, episode = 2),
            MetaVideo(id = "s5e3", title = "E3", released = "2026-12-27", season = 5, episode = 3),
            MetaVideo(id = "s5e4", title = "E4", released = null, season = 5, episode = 4),
            MetaVideo(id = "s6e1", title = "S6E1", released = "2027", season = 6, episode = 1),
            MetaVideo(id = "s6e2", title = "S6E2", released = "2027-04", season = 6, episode = 2),
            MetaVideo(id = "s6e3", title = "S6E3", released = "2027-07-01 00:00:00", season = 6, episode = 3),
        )

        val aired = PlayerNextEpisodeRules.filterAiredEpisodes(episodes, todayIsoDate = "2026-12-20")

        assertEquals(listOf("s5e1", "s5e2"), aired.map(MetaVideo::id))
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired("2027", todayIsoDate = "2026-12-20"))
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired("2027-04", todayIsoDate = "2026-12-20"))
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("2026-12", todayIsoDate = "2026-12-20"))
    }

    @Test
    fun filterAiredEpisodesExcludesAllEpisodesOfUnairedNewShowWithDatedPremiere() {
        val episodes = listOf(
            MetaVideo(id = "s1e1", title = "Premiere", released = "2027-03-01", season = 1, episode = 1),
            MetaVideo(id = "s1e2", title = "Ep 2", released = null, season = 1, episode = 2),
            MetaVideo(id = "s1e3", title = "Ep 3", released = "", season = 1, episode = 3),
        )

        val aired = PlayerNextEpisodeRules.filterAiredEpisodes(episodes, todayIsoDate = "2026-12-20")

        assertEquals(emptyList(), aired)
    }

    @Test
    fun filterAiredEpisodesKeepsHistoricalMissingDateAndDatelessLocalLibraryShows() {
        val datedWithHistoricalGap = listOf(
            MetaVideo(id = "s1e1", title = "E1", released = "2020-01-01", season = 1, episode = 1),
            MetaVideo(id = "s1e2", title = "E2", released = null, season = 1, episode = 2),
            MetaVideo(id = "s1e3", title = "E3", released = "2020-01-15", season = 1, episode = 3),
            MetaVideo(id = "s0e99", title = "Upcoming Special", released = null, season = 0, episode = 99),
        )
        assertEquals(
            listOf("s1e1", "s1e2", "s1e3"),
            PlayerNextEpisodeRules.filterAiredEpisodes(datedWithHistoricalGap, todayIsoDate = "2026-12-20").map(MetaVideo::id),
        )

        val localLibraryShow = listOf(
            MetaVideo(id = "local:1:1", title = "S1 E1", released = null, season = 1, episode = 1),
            MetaVideo(id = "local:1:2", title = "S1 E2", released = null, season = 1, episode = 2),
        )
        assertEquals(
            listOf("local:1:1", "local:1:2"),
            PlayerNextEpisodeRules.filterAiredEpisodes(localLibraryShow, todayIsoDate = "2026-12-20").map(MetaVideo::id),
        )
    }

    @Test
    fun randomAutoPlayAndPlaylistNeverPickUnairedOrTbaFutureSeason() {
        val episodes = listOf(
            MetaVideo(id = "tmdb:2190:2:15", title = "Spookyfish", released = "1998-10-28", season = 2, episode = 15),
            MetaVideo(id = "tmdb:2190:29:6", title = "S29 Finale", released = "2026-11-18", season = 29, episode = 6),
            MetaVideo(id = "tmdb:2190:30:1", title = "S30E01", released = "2027-07-01", season = 30, episode = 1),
            MetaVideo(id = "tmdb:2190:30:10", title = "S30E10", released = null, season = 30, episode = 10),
        )

        repeat(20) { seed ->
            val picked = resolveAutoPlayEpisode(
                videos = episodes,
                currentVideoId = "tmdb:2190:2:15",
                parentMetaId = "tmdb:2190",
                currentSeason = 2,
                currentEpisode = 15,
                mode = PlayerAutoPlayMode.RandomEpisode,
                todayIsoDate = "2026-12-20",
                random = Random(seed),
            )
            assertEquals("tmdb:2190:29:6", picked?.id)
        }

        val meta = MetaDetails(
            id = "tmdb:2190-test-playlist-random",
            type = "series",
            name = "South Park",
            videos = episodes,
        )
        repeat(20) { seed ->
            val picked = PlaylistRandomEpisodes.pick(
                meta = meta,
                seasons = null,
                todayIsoDate = "2026-12-20",
                random = Random(seed),
            )
            assertTrue(picked?.season in setOf(2, 29), "Expected an aired episode, got $picked")
        }
    }

    @Test
    fun outroStartingPastOrAtFileEndFallsBackToConfiguredThreshold() {
        val longReleaseOutro = listOf(SkipInterval(startTime = 2_506.0, endTime = 2_531.0, type = "outro", provider = "introdb"))
        assertFalse(
            PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                positionMs = 2_403_719L,
                durationMs = 2_428_000L,
                skipIntervals = longReleaseOutro,
                thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 0.5f,
            ),
        )
        assertTrue(
            PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                positionMs = 2_403_720L,
                durationMs = 2_428_000L,
                skipIntervals = longReleaseOutro,
                thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 0.5f,
            ),
        )

        val fileEndOutro = listOf(SkipInterval(startTime = 2_428.0, endTime = 2_531.0, type = "outro", provider = "introdb"))
        assertFalse(
            PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                positionMs = 2_397_999L,
                durationMs = 2_428_000L,
                skipIntervals = fileEndOutro,
                thresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 0.5f,
            ),
        )
        assertTrue(
            PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                positionMs = 2_398_000L,
                durationMs = 2_428_000L,
                skipIntervals = fileEndOutro,
                thresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 0.5f,
            ),
        )
    }
}
