package com.nuvio.app.features.watching.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SeriesContinuityTest {
    private val show = WatchingContentRef(type = "series", id = "show")
    private val episodes = listOf(
        WatchingReleasedEpisode(videoId = "ep1", seasonNumber = 1, episodeNumber = 1, title = "Episode 1", releasedDate = "2026-03-01"),
        WatchingReleasedEpisode(videoId = "ep2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-03-08"),
        WatchingReleasedEpisode(videoId = "ep3", seasonNumber = 1, episodeNumber = 3, title = "Episode 3", releasedDate = "2026-03-15"),
    )

    @Test
    fun resumeProgressForSeries_ignores_a_row_with_no_episode_for_the_bare_show_id() {
        val episodeRow = WatchingProgressRecord(
            content = show, videoId = "show:1:2", seasonNumber = 1, episodeNumber = 2,
            lastUpdatedEpochMs = 100L, lastPositionMs = 1_000L,
        )
        val bareShowRow = WatchingProgressRecord(
            content = show, videoId = "show", seasonNumber = null, episodeNumber = null,
            lastUpdatedEpochMs = 200L, lastPositionMs = 1_000L,
        )

        val resume = resumeProgressForSeries(content = show, progressRecords = listOf(episodeRow, bareShowRow))

        assertEquals("show:1:2", resume?.videoId)
    }

    @Test
    fun decideSeriesPrimaryAction_prefers_up_next_when_completed_is_newer_than_resume() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:2",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    lastUpdatedEpochMs = 100L,
                    lastPositionMs = 1_000L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 1,
                    episodeNumber = 2,
                    markedAtEpochMs = 200L,
                ),
            ),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Up Next • S1E3", action.label)
        assertEquals("show:1:3", action.videoId)
        assertEquals(3, action.episodeNumber)
    }

    @Test
    fun decideSeriesPrimaryAction_prefers_resume_when_resume_is_newer_than_completed() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:2",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    lastUpdatedEpochMs = 300L,
                    lastPositionMs = 1_500L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 1,
                    episodeNumber = 1,
                    markedAtEpochMs = 200L,
                ),
            ),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Resume S1E2", action.label)
        assertEquals("show:1:2", action.videoId)
        assertEquals(1_500L, action.resumePositionMs)
    }

    @Test
    fun decideSeriesPrimaryAction_skips_specials_for_initial_play() {
        val episodesWithSpecials = listOf(
            WatchingReleasedEpisode(videoId = "sp1", seasonNumber = 0, episodeNumber = 1, title = "Special 1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "ep1", seasonNumber = 1, episodeNumber = 1, title = "Pilot", releasedDate = "2026-01-15"),
            WatchingReleasedEpisode(videoId = "ep2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-01-22"),
            WatchingReleasedEpisode(videoId = "ep3", seasonNumber = 2, episodeNumber = 1, title = "S2 Premiere", releasedDate = "2026-03-01"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodesWithSpecials,
            progressRecords = emptyList(),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Play S1E1", action.label)
        assertEquals("show:1:1", action.videoId)
    }

    @Test
    fun nextReleasedEpisodeAfter_global_index_fallback_ignores_specials() {
        val episodesWithSpecials = listOf(
            WatchingReleasedEpisode(videoId = "sp1", seasonNumber = 0, episodeNumber = 1, title = "Special 1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "s1e1", seasonNumber = 1, episodeNumber = 1, title = "Episode 1", releasedDate = "2026-01-08"),
            WatchingReleasedEpisode(videoId = "s1e2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-01-15"),
            WatchingReleasedEpisode(videoId = "s2e1", seasonNumber = 2, episodeNumber = 1, title = "Episode 3", releasedDate = "2026-01-22"),
            WatchingReleasedEpisode(videoId = "s2e2", seasonNumber = 2, episodeNumber = 2, title = "Episode 4", releasedDate = "2026-01-29"),
        )

        val nextEpisode = nextReleasedEpisodeAfter(
            content = show,
            episodes = episodesWithSpecials,
            seasonNumber = 1,
            episodeNumber = 3,
            todayIsoDate = "2026-02-01",
        )

        assertNotNull(nextEpisode)
        assertEquals(2, nextEpisode.seasonNumber)
        assertEquals(2, nextEpisode.episodeNumber)
        assertEquals("s2e2", nextEpisode.videoId)
    }

    @Test
    fun decideSeriesPrimaryAction_falls_back_to_specials_when_no_main_season() {
        val specialsOnly = listOf(
            WatchingReleasedEpisode(videoId = "sp1", seasonNumber = 0, episodeNumber = 1, title = "Special 1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "sp2", seasonNumber = 0, episodeNumber = 2, title = "Special 2", releasedDate = "2026-01-15"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = specialsOnly,
            progressRecords = emptyList(),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Play S0E1", action.label)
    }

    @Test
    fun decideSeriesPrimaryAction_continues_an_active_rewatch_after_a_watched_finale() {
        // The original watch reached the finale; the rewatch has just finished S1E2.
        val finaleWatched = listOf(
            WatchingWatchedRecord(content = show, seasonNumber = 1, episodeNumber = 3, markedAtEpochMs = 100L),
        )

        val withoutRewatch = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = emptyList(),
            watchedRecords = finaleWatched,
            todayIsoDate = "2026-03-30",
        )
        val duringRewatch = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = emptyList(),
            watchedRecords = finaleWatched,
            todayIsoDate = "2026-03-30",
            rewatchSeed = WatchingCompletedEpisode(seasonNumber = 1, episodeNumber = 2, markedAtEpochMs = 500L),
        )

        assertEquals(null, withoutRewatch)
        assertNotNull(duringRewatch)
        assertEquals("Up Next • S1E3", duringRewatch.label)
        assertEquals("show:1:3", duringRewatch.videoId)
    }

    @Test
    fun decideSeriesPrimaryAction_skips_watched_episodes_after_rewatch() {
        val twoSeasons = listOf(
            WatchingReleasedEpisode(videoId = "ep1", seasonNumber = 1, episodeNumber = 1, title = "S1E1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "ep2", seasonNumber = 1, episodeNumber = 2, title = "S1E2", releasedDate = "2026-01-08"),
            WatchingReleasedEpisode(videoId = "ep3", seasonNumber = 1, episodeNumber = 3, title = "S1E3", releasedDate = "2026-01-15"),
            WatchingReleasedEpisode(videoId = "ep4", seasonNumber = 2, episodeNumber = 1, title = "S2E1", releasedDate = "2026-03-01"),
            WatchingReleasedEpisode(videoId = "ep5", seasonNumber = 2, episodeNumber = 2, title = "S2E2", releasedDate = "2026-03-08"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = twoSeasons,
            progressRecords = listOf(
                // All of season 1 completed
                WatchingProgressRecord(content = show, videoId = "show:1:1", seasonNumber = 1, episodeNumber = 1, lastUpdatedEpochMs = 100L, isCompleted = true),
                WatchingProgressRecord(content = show, videoId = "show:1:2", seasonNumber = 1, episodeNumber = 2, lastUpdatedEpochMs = 200L, isCompleted = true),
                WatchingProgressRecord(content = show, videoId = "show:1:3", seasonNumber = 1, episodeNumber = 3, lastUpdatedEpochMs = 300L, isCompleted = true),
                // S2E1 completed
                WatchingProgressRecord(content = show, videoId = "show:2:1", seasonNumber = 2, episodeNumber = 1, lastUpdatedEpochMs = 400L, isCompleted = true),
                // Re-watched S1E1 recently — newer timestamp but earlier episode
                WatchingProgressRecord(content = show, videoId = "show:1:1", seasonNumber = 1, episodeNumber = 1, lastUpdatedEpochMs = 900L, isCompleted = true),
            ),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Up Next • S2E2", action.label)
        assertEquals("show:2:2", action.videoId)
    }

    @Test
    fun shouldPreferResume_true_keeps_resume_when_completion_is_behind_resume_position() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 15_000L,
        )
        val completionBehind = WatchingCompletedEpisode(
            seasonNumber = 2,
            episodeNumber = 2,
            markedAtEpochMs = 300L,
        )

        assertTrue(shouldPreferResume(resume, completionBehind, preferFurthestEpisode = true))
        assertFalse(shouldPreferResume(resume, completionBehind, preferFurthestEpisode = false))
    }

    @Test
    fun shouldPreferResume_true_drops_resume_when_completion_at_same_episode_and_newer() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 15_000L,
        )
        val completionAtSame = WatchingCompletedEpisode(
            seasonNumber = 2,
            episodeNumber = 4,
            markedAtEpochMs = 200L,
        )

        assertFalse(shouldPreferResume(resume, completionAtSame, preferFurthestEpisode = true))
    }

    @Test
    fun shouldPreferResume_drops_resume_when_completion_is_after_resume_and_newer() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 15_000L,
        )
        val completionAfter = WatchingCompletedEpisode(
            seasonNumber = 2,
            episodeNumber = 5,
            markedAtEpochMs = 200L,
        )

        assertFalse(shouldPreferResume(resume, completionAfter, preferFurthestEpisode = true))
        assertFalse(shouldPreferResume(resume, completionAfter, preferFurthestEpisode = false))
    }

    @Test
    fun shouldPreferResume_true_keeps_resume_when_completion_after_position_but_older() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 300L,
            lastPositionMs = 15_000L,
        )
        val completionAfterOlder = WatchingCompletedEpisode(
            seasonNumber = 3,
            episodeNumber = 1,
            markedAtEpochMs = 100L,
        )

        assertTrue(shouldPreferResume(resume, completionAfterOlder, preferFurthestEpisode = true))
    }

    @Test
    fun decideSeriesPrimaryAction_prefers_resume_when_watchedRecord_is_behind_resume_position() {
        val twoSeasonEpisodes = listOf(
            WatchingReleasedEpisode(videoId = "s2e1", seasonNumber = 2, episodeNumber = 1, title = "S2E1", releasedDate = "2026-02-01"),
            WatchingReleasedEpisode(videoId = "s2e2", seasonNumber = 2, episodeNumber = 2, title = "S2E2", releasedDate = "2026-02-08"),
            WatchingReleasedEpisode(videoId = "s2e3", seasonNumber = 2, episodeNumber = 3, title = "S2E3", releasedDate = "2026-02-15"),
            WatchingReleasedEpisode(videoId = "s2e4", seasonNumber = 2, episodeNumber = 4, title = "S2E4", releasedDate = "2026-02-22"),
            WatchingReleasedEpisode(videoId = "s2e5", seasonNumber = 2, episodeNumber = 5, title = "S2E5", releasedDate = "2026-03-01"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = twoSeasonEpisodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:2:4",
                    seasonNumber = 2,
                    episodeNumber = 4,
                    lastUpdatedEpochMs = 100L,
                    lastPositionMs = 15_000L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 2,
                    episodeNumber = 2,
                    markedAtEpochMs = 300L,
                ),
            ),
            todayIsoDate = "2026-03-30",
            preferFurthestEpisode = true,
        )

        assertNotNull(action)
        assertEquals("Resume S2E4", action.label)
        assertEquals("show:2:4", action.videoId)
        assertEquals(15_000L, action.resumePositionMs)
    }

    @Test
    fun decideSeriesPrimaryAction_drops_resume_when_watchedRecord_behind_but_prefer_furthest_is_false() {
        val twoSeasonEpisodes = listOf(
            WatchingReleasedEpisode(videoId = "s2e1", seasonNumber = 2, episodeNumber = 1, title = "S2E1", releasedDate = "2026-02-01"),
            WatchingReleasedEpisode(videoId = "s2e2", seasonNumber = 2, episodeNumber = 2, title = "S2E2", releasedDate = "2026-02-08"),
            WatchingReleasedEpisode(videoId = "s2e3", seasonNumber = 2, episodeNumber = 3, title = "S2E3", releasedDate = "2026-02-15"),
            WatchingReleasedEpisode(videoId = "s2e4", seasonNumber = 2, episodeNumber = 4, title = "S2E4", releasedDate = "2026-02-22"),
            WatchingReleasedEpisode(videoId = "s2e5", seasonNumber = 2, episodeNumber = 5, title = "S2E5", releasedDate = "2026-03-01"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = twoSeasonEpisodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:2:4",
                    seasonNumber = 2,
                    episodeNumber = 4,
                    lastUpdatedEpochMs = 100L,
                    lastPositionMs = 15_000L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 2,
                    episodeNumber = 2,
                    markedAtEpochMs = 300L,
                ),
            ),
            todayIsoDate = "2026-03-30",
            preferFurthestEpisode = false,
        )

        assertNotNull(action)
        assertEquals("Up Next • S2E3", action.label)
        assertEquals("show:2:3", action.videoId)
        assertNull(action.resumePositionMs)
    }

    @Test
    fun continueWatchingProgressEntries_keeps_resume_when_completion_is_behind_with_preferFurthestEpisode_true() {
        val records = listOf(
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                lastUpdatedEpochMs = 100L,
                lastPositionMs = 15_000L,
            ),
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:2",
                seasonNumber = 2,
                episodeNumber = 2,
                lastUpdatedEpochMs = 200L,
                isCompleted = true,
            ),
        )

        assertEquals(listOf("show:2:4"), continueWatchingProgressEntries(records, preferFurthestEpisode = true).map { it.videoId })
        assertEquals(emptyList(), continueWatchingProgressEntries(records, preferFurthestEpisode = false))
    }

    @Test
    fun continueWatchingProgressEntries_drops_resume_when_completion_at_same_position_and_newer() {
        val records = listOf(
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                lastUpdatedEpochMs = 100L,
                lastPositionMs = 15_000L,
            ),
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                lastUpdatedEpochMs = 200L,
                isCompleted = true,
            ),
        )

        assertEquals(emptyList(), continueWatchingProgressEntries(records, preferFurthestEpisode = true))
        assertEquals(emptyList(), continueWatchingProgressEntries(records, preferFurthestEpisode = false))
    }
}
