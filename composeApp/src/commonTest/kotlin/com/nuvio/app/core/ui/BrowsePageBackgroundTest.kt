package com.nuvio.app.core.ui

import androidx.compose.ui.graphics.Color
import com.nuvio.app.features.settings.ThemeSettingsRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class BrowsePageBackgroundTest {

    @Test
    fun fromStorageOrDefaultResolvesAllModesAndFallsBack() {
        assertEquals(BrowsePageBackgroundMode.SettingsSky, BrowsePageBackgroundMode.fromStorageOrDefault(null))
        assertEquals(BrowsePageBackgroundMode.SettingsSky, BrowsePageBackgroundMode.fromStorageOrDefault("unknown"))
        assertEquals(BrowsePageBackgroundMode.MatchBackground, BrowsePageBackgroundMode.fromStorageOrDefault("MatchBackground"))
        assertEquals(BrowsePageBackgroundMode.SettingsSky, BrowsePageBackgroundMode.fromStorageOrDefault("SettingsSky"))
        assertEquals(BrowsePageBackgroundMode.AccentGradient, BrowsePageBackgroundMode.fromStorageOrDefault("accentgradient"))
    }

    @Test
    fun accentGradientEndpointsUseBothStopsWhenGradientEndPresent() {
        val bg = Color(0xFF0D0D0D)
        val accent = Color(0xFFFF0000)
        val accentEnd = Color(0xFF0000FF)

        val (start, end) = accentGradientBackdropEndpoints(bg, accent, accentEnd)

        assertNotEquals(start, end)
        assertTrue(start.red > start.blue, "Start should be tinted toward red accent")
        assertTrue(end.blue > end.red, "End should be tinted toward blue accentGradientEnd")
        assertTrue(start.red < 0.4f && end.blue < 0.4f, "Backdrop should remain dark for text legibility")
    }

    @Test
    fun accentGradientEndpointsEaseTowardBackgroundWhenFlatAccent() {
        val bg = Color(0xFF0D0D0D)
        val accent = Color(0xFF00E5FF)

        val (start, end) = accentGradientBackdropEndpoints(bg, accent, accentGradientEnd = null)

        assertNotEquals(start, end)
        assertTrue(start.blue > end.blue, "Start should carry stronger accent tint than tail")
        assertTrue(end.blue > bg.blue, "Tail should still carry a subtle accent tint")
    }

    @Test
    fun themeSettingsRepositoryPersistsBrowsePageBackgroundMode() {
        val original = ThemeSettingsRepository.browsePageBackgroundMode.value
        try {
            ThemeSettingsRepository.setBrowsePageBackgroundMode(BrowsePageBackgroundMode.AccentGradient)
            assertEquals(BrowsePageBackgroundMode.AccentGradient, ThemeSettingsRepository.browsePageBackgroundMode.value)

            ThemeSettingsRepository.clearLocalState()
            assertEquals(BrowsePageBackgroundMode.Default, ThemeSettingsRepository.browsePageBackgroundMode.value)

            ThemeSettingsRepository.ensureLoaded()
            assertEquals(BrowsePageBackgroundMode.AccentGradient, ThemeSettingsRepository.browsePageBackgroundMode.value)
        } finally {
            ThemeSettingsRepository.setBrowsePageBackgroundMode(original)
        }
    }
}
