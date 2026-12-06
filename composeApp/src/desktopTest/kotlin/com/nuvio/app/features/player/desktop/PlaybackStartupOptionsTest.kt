package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.DesktopMpvConfigMode
import com.nuvio.app.features.player.PersistedPlayerTrackPreference
import com.nuvio.app.features.player.PersistedSubtitleSelectionType
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.usenet.UsenetEngine
import com.nuvio.app.features.usenet.UsenetEngineUrls
import com.nuvio.app.features.usenet.UsenetIndexer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class PlaybackStartupOptionsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @AfterTest
    fun tearDown() {
        PlayerSettingsRepository.setDesktopMpvConfigMode(DesktopMpvConfigMode.Off)
        PlayerSettingsRepository.setDesktopMpvPropertyOverride(DESKTOP_DISPLAY_PANEL_OVERRIDE_KEY, "lcd")
        PlayerSettingsRepository.setDesktopMpvPropertyOverride(DESKTOP_INTERPOLATION_OVERRIDE_KEY, "no")
    }

    @Test
    fun guardedInitialStartOptionAllowsTrustedNonPlaceholderBelowEightyPercent() {
        UsenetEngineUrls.remember(43210)
        val usenetUrl = "http://127.0.0.1:43210/stream/abc/video.mkv"

        assertEquals(
            "@nuvio-start-seconds=380.672",
            guardedInitialStartOption(usenetUrl, initialPositionMs = 380_672L, knownDurationMs = 2_979_268L),
        )
        assertEquals(
            "@nuvio-start-seconds=120.000",
            guardedInitialStartOption("C:\\Videos\\movie.mkv", initialPositionMs = 120_000L, knownDurationMs = 5_000_000L),
        )
        assertEquals(
            "@nuvio-start-seconds=60.500",
            guardedInitialStartOption("file:///C:/Videos/movie.mkv", initialPositionMs = 60_500L, knownDurationMs = 3_600_000L),
        )
    }

    @Test
    fun guardedInitialStartOptionRejectsNearEndUnknownDurationAndRemoteHosts() {
        UsenetEngineUrls.remember(43211)
        val usenetUrl = "http://127.0.0.1:43211/stream/abc/video.mkv"

        // >= 80% rejected so cross-cut differences never land at EOF.
        assertNull(guardedInitialStartOption(usenetUrl, initialPositionMs = 800_000L, knownDurationMs = 1_000_000L))
        assertNull(guardedInitialStartOption(usenetUrl, initialPositionMs = 380_672L, knownDurationMs = 0L))
        assertNull(guardedInitialStartOption(usenetUrl, initialPositionMs = 0L, knownDurationMs = 1_000_000L))
        // Remote debrid/provider URLs can be placeholder clips; keep post-load resume guard for them.
        assertNull(
            guardedInitialStartOption(
                "https://cdn.example.com/dld/abc123",
                initialPositionMs = 120_000L,
                knownDurationMs = 3_600_000L,
            ),
        )
    }

    @Test
    fun buildDesktopUserMpvOptionsPrioritizesPersistedSubtitleAndAudioLanguages() {
        PlayerSettingsRepository.setDesktopMpvConfigMode(DesktopMpvConfigMode.Off)
        val pref = PersistedPlayerTrackPreference(
            subtitleType = PersistedSubtitleSelectionType.INTERNAL,
            subtitleLanguage = "pt-BR",
            audioLanguage = "ja",
        )
        val options = buildDesktopUserMpvOptions(
            initialPlaybackSpeed = 1f,
            persistedTrackPreference = pref,
        )
        val slang = options.firstOrNull { it.startsWith("slang=") }
        val alang = options.firstOrNull { it.startsWith("alang=") }
        assertNotNull(slang)
        assertTrue(slang.startsWith("slang=pt-br,pt"), "Expected persisted pt-BR first in $slang")
        assertTrue("sid=auto" in options)
        assertNotNull(alang)
        assertTrue(alang.startsWith("alang=ja"), "Expected persisted audio ja first in $alang")
    }

    @Test
    fun buildDesktopUserMpvOptionsOmitsSidAutoWhenPersistedDisabled() {
        PlayerSettingsRepository.setDesktopMpvConfigMode(DesktopMpvConfigMode.Off)
        val pref = PersistedPlayerTrackPreference(subtitleType = PersistedSubtitleSelectionType.DISABLED)
        val options = buildDesktopUserMpvOptions(
            initialPlaybackSpeed = 1f,
            persistedTrackPreference = pref,
        )
        assertFalse("sid=auto" in options)
        assertTrue(options.none { it.startsWith("slang=") })
    }

    @Test
    fun buildDesktopUserMpvOptionsIncludesOledAndInterpolationBeforeLoadfile() {
        PlayerSettingsRepository.setDesktopMpvConfigMode(DesktopMpvConfigMode.Off)
        PlayerSettingsRepository.setDesktopMpvPropertyOverride(DESKTOP_DISPLAY_PANEL_OVERRIDE_KEY, DESKTOP_DISPLAY_PANEL_OLED)
        PlayerSettingsRepository.setDesktopMpvPropertyOverride(DESKTOP_INTERPOLATION_OVERRIDE_KEY, "yes")

        val options = buildDesktopUserMpvOptions(initialPlaybackSpeed = 1f, animeSvpEnabled = false)
        assertTrue("target-contrast=inf" in options)
        assertTrue("video-sync=display-resample" in options)
        assertTrue("interpolation=yes" in options)

        // When SVP is active, interpolation must not be enabled alongside it.
        val svpOptions = buildDesktopUserMpvOptions(initialPlaybackSpeed = 1f, animeSvpEnabled = true)
        assertTrue("interpolation=no" in svpOptions)
    }

    @Test
    fun usenetStartupMarksFormatsPhaseBreakdown() {
        val obj = json.parseToJsonElement(
            """{"marksMs":{"pool_created":1.2,"nzb_loaded":14.8,"selection_started":15.1,"content_selected":268.4,"session_ready":270.9}}""",
        ).jsonObject
        assertEquals(
            "pool=1ms nzb=14ms selStart=15ms selected=268ms ready=270ms",
            UsenetEngine.formatStartupMarks(obj),
        )
        assertNull(UsenetEngine.formatStartupMarks(null))
    }

    @Test
    fun usenetIndexerAllowPrefetchDefaultsFalseAndRoundTrips() {
        val legacyJson = """{"id":"1","name":"AltHub","apiUrl":"https://api.althub.co.za","apiKey":"k"}"""
        val decoded = json.decodeFromString<UsenetIndexer>(legacyJson)
        assertFalse(decoded.allowPrefetch)

        val enabled = decoded.copy(allowPrefetch = true)
        val roundTripped = json.decodeFromString<UsenetIndexer>(json.encodeToString(enabled))
        assertTrue(roundTripped.allowPrefetch)
    }

    @Test
    fun mpvOptionsAllowSourceReplacementIgnoresPerFileStartSeconds() {
        val resumed = listOf("ytdl=no", "@nuvio-trace-id=1", "@nuvio-start-seconds=380.672", "force-media-title=Ep 1")
        val fresh = listOf("ytdl=no", "@nuvio-trace-id=2", "force-media-title=Ep 2")
        val differentInstance = listOf("ytdl=yes", "@nuvio-trace-id=3")

        assertTrue(mpvOptionsAllowSourceReplacement(resumed, fresh))
        assertTrue(mpvOptionsAllowSourceReplacement(fresh, resumed))
        assertFalse(mpvOptionsAllowSourceReplacement(resumed, differentInstance))
    }
}
