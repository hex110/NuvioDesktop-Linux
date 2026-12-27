package com.nuvio.app.features.mdblist

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the wire shape against MDBList's documented examples.
 *
 * The API accepts several spellings; these assert the exact one we emit, so a refactor cannot
 * quietly switch to a form the server interprets differently.
 */
class MdbListScrobbleBodyTest {
    private val expectedAppVersion = AppVersionConfig.DESKTOP_VERSION_NAME.ifBlank { "dev" }

    @AfterTest
    fun tearDown() {
        MdbListProgressRepository.clearLocalState()
    }

    @Test
    fun `movie body matches the documented movie scrobble shape`() {
        val body = MdbListScrobbleRepository.encodeBodyForTest(
            MdbListScrobbleItem.Movie(
                ids = MdbListScrobbleRepository.MdbListIds(imdb = "tt0111161", tmdb = 278),
            ),
            progress = 15.5f,
        )

        assertEquals(
            """{"movie":{"ids":{"imdb":"tt0111161","tmdb":278}},"progress":15.5,"app_name":"NuvioDesktop","app_version":"$expectedAppVersion"}""",
            body,
        )
    }

    @Test
    fun `episode body uses the flat season and episode form`() {
        val body = MdbListScrobbleRepository.encodeBodyForTest(
            MdbListScrobbleItem.Episode(
                ids = MdbListScrobbleRepository.MdbListIds(tmdb = 1396),
                season = 1,
                episode = 2,
            ),
            progress = 10f,
        )

        assertEquals(
            """{"show":{"ids":{"tmdb":1396},"season":1,"episode":2},"progress":10.0,"app_name":"NuvioDesktop","app_version":"$expectedAppVersion"}""",
            body,
        )
    }

    @Test
    fun `scrobble start pause and stop use v2 endpoints while clear stays on v1`() {
        assertEquals("/v2/scrobble/start", MdbListScrobbleRepository.endpointPath("start"))
        assertEquals("/v2/scrobble/pause", MdbListScrobbleRepository.endpointPath("pause"))
        assertEquals("/v2/scrobble/stop", MdbListScrobbleRepository.endpointPath("stop"))
        assertEquals("/scrobble/clear", MdbListScrobbleRepository.endpointPath("clear"))
    }

    @Test
    fun `a 409 conflict on stop counts as a confirmed watch while 409 on pause does not`() {
        val stopConflict = MdbListScrobbleRepository.interpretScrobbleResponse(
            action = "stop",
            status = 409,
            body = """{"error":"Item already scrobbled"}""",
        )
        val pauseConflict = MdbListScrobbleRepository.interpretScrobbleResponse(
            action = "pause",
            status = 409,
            body = """{"error":"conflict"}""",
        )

        assertTrue(stopConflict.handled)
        assertTrue(stopConflict.confirmsWatched)
        assertTrue(pauseConflict.handled)
        assertFalse(pauseConflict.confirmsWatched)
    }

    @Test
    fun `marking watched drops covered paused movie and show episode sessions`() {
        val movieEntry = WatchProgressEntry(
            contentType = "movie",
            parentMetaId = "tt1",
            parentMetaType = "movie",
            videoId = "tt1",
            title = "Movie 1",
            lastPositionMs = 1_000L,
            durationMs = 10_000L,
            progressPercent = 40f,
            lastUpdatedEpochMs = 10L,
        )
        val otherMovieEntry = movieEntry.copy(parentMetaId = "tt2", videoId = "tt2", title = "Movie 2")
        val episodeEntry = WatchProgressEntry(
            contentType = "series",
            parentMetaId = "tt9",
            parentMetaType = "series",
            videoId = "tt9:1:2",
            title = "Show 9",
            seasonNumber = 1,
            episodeNumber = 2,
            lastPositionMs = 1_000L,
            durationMs = 10_000L,
            progressPercent = 50f,
            lastUpdatedEpochMs = 20L,
        )
        MdbListProgressRepository.seedEntriesForTest(
            entries = listOf(movieEntry, otherMovieEntry, episodeEntry),
            clearTargets = mapOf(
                "tt1" to MdbListScrobbleItem.Movie(MdbListScrobbleRepository.MdbListIds(imdb = "tt1")),
                "tt2" to MdbListScrobbleItem.Movie(MdbListScrobbleRepository.MdbListIds(imdb = "tt2")),
                "tt9:1:2" to MdbListScrobbleItem.Episode(MdbListScrobbleRepository.MdbListIds(imdb = "tt9"), 1, 2),
            ),
        )

        val removed = MdbListProgressRepository.dropSessionsCoveredByWatched(
            movieIds = listOf(MdbListScrobbleRepository.MdbListIds(imdb = "tt1")),
            showIds = listOf(MdbListScrobbleRepository.MdbListIds(imdb = "tt9")),
        )

        assertTrue(removed)
        assertEquals(listOf("tt2"), MdbListProgressRepository.uiState.value.entries.map { it.videoId })
    }

    @Test
    fun `absent ids are omitted rather than sent as null`() {
        val body = MdbListScrobbleRepository.encodeBodyForTest(
            MdbListScrobbleItem.Movie(MdbListScrobbleRepository.MdbListIds(tmdb = 550)),
            progress = 1f,
        )

        assertFalse(body.contains("null"))
        assertFalse(body.contains("imdb"))
        assertTrue(body.contains("\"tmdb\":550"))
    }

    @Test
    fun `progress never exceeds the five-digit decimal MDBList accepts`() {
        // Regression: a raw Float serialised as 10.443218 and every request came back
        // {"error":{"progress":["Ensure that there are no more than 5 digits in total."]}}.
        listOf(0f, 0.024895826f, 10.443218f, 19.949999f, 99.999f, 100f).forEach { raw ->
            val body = MdbListScrobbleRepository.encodeBodyForTest(
                MdbListScrobbleItem.Movie(MdbListScrobbleRepository.MdbListIds(tmdb = 550)),
                progress = raw,
            )
            val rendered = body.substringAfter("\"progress\":").substringBefore(",")
            val digits = rendered.count(Char::isDigit)
            assertTrue(digits <= 5, "progress $rendered rendered $digits digits for input $raw")
        }
    }

    @Test
    fun `progress is rounded rather than truncated and stays in range`() {
        assertEquals(10.44, MdbListScrobbleRepository.wireProgress(10.443218f))
        assertEquals(19.95, MdbListScrobbleRepository.wireProgress(19.949999f))
        assertEquals(100.0, MdbListScrobbleRepository.wireProgress(140f))
        assertEquals(0.0, MdbListScrobbleRepository.wireProgress(-5f))
    }

    @Test
    fun `item keys distinguish episodes of the same show`() {
        val ids = MdbListScrobbleRepository.MdbListIds(tmdb = 1396)
        val first = MdbListScrobbleItem.Episode(ids, season = 1, episode = 1)
        val second = MdbListScrobbleItem.Episode(ids, season = 1, episode = 2)
        val otherSeason = MdbListScrobbleItem.Episode(ids, season = 2, episode = 1)

        assertEquals(3, setOf(first.itemKey, second.itemKey, otherSeason.itemKey).size)
    }

    @Test
    fun `item key prefers imdb then falls back through the accepted namespaces`() {
        fun key(ids: MdbListScrobbleRepository.MdbListIds) = MdbListScrobbleItem.Movie(ids).itemKey

        assertEquals("movie:tt0111161", key(MdbListScrobbleRepository.MdbListIds(imdb = "tt0111161", tmdb = 278)))
        assertEquals("movie:tmdb:278", key(MdbListScrobbleRepository.MdbListIds(tmdb = 278)))
        assertEquals("movie:tvdb:81189", key(MdbListScrobbleRepository.MdbListIds(tvdb = 81189)))
        assertEquals("movie:trakt:389", key(MdbListScrobbleRepository.MdbListIds(trakt = 389)))
        assertEquals("movie:mdblist:a0", key(MdbListScrobbleRepository.MdbListIds(mdblist = "a0")))
    }
}
