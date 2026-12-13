package com.nuvio.app.features.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The hover preview is stored per display mode, so the interesting failures are all in the gate
 * rather than in the preview itself: a mode reading the other mode's switch, or TV Mode picking up
 * a stored value at all.
 */
class HoverPreviewModeGateTest {

    @Test
    fun `hover trailer is off by default and basic only`() {
        assertFalse(HomeCatalogSettingsUiState().hoverPreviewTrailerActive(HomeDisplayMode.Basic))
        val on = HomeCatalogSettingsUiState(
            hoverPreviewBasicEnabled = true,
            hoverPreviewAdaptiveEnabled = true,
            hoverPreviewTrailerEnabled = true,
        )
        assertTrue(on.hoverPreviewTrailerActive(HomeDisplayMode.Basic))
        assertFalse(on.hoverPreviewTrailerActive(HomeDisplayMode.Adaptive))
        assertFalse(on.hoverPreviewTrailerActive(HomeDisplayMode.TvMode))
        // No preview, no trailer in it.
        assertFalse(on.copy(hoverPreviewBasicEnabled = false).hoverPreviewTrailerActive(HomeDisplayMode.Basic))
    }

    @Test
    fun `defaults are on for basic and off for adaptive`() {
        val defaults = HomeCatalogSettingsUiState()
        assertTrue(defaults.hoverPreviewEnabledFor(HomeDisplayMode.Basic))
        assertFalse(defaults.hoverPreviewEnabledFor(HomeDisplayMode.Adaptive))
    }

    @Test
    fun `tv mode is off whatever is stored`() {
        val state = HomeCatalogSettingsUiState(
            hoverPreviewBasicEnabled = true,
            hoverPreviewAdaptiveEnabled = true,
        )
        assertFalse(state.hoverPreviewEnabledFor(HomeDisplayMode.TvMode))
    }

    @Test
    fun `each mode reads its own switch`() {
        val basicOnly = HomeCatalogSettingsUiState(
            hoverPreviewBasicEnabled = true,
            hoverPreviewAdaptiveEnabled = false,
        )
        val adaptiveOnly = HomeCatalogSettingsUiState(
            hoverPreviewBasicEnabled = false,
            hoverPreviewAdaptiveEnabled = true,
        )
        assertTrue(basicOnly.hoverPreviewEnabledFor(HomeDisplayMode.Basic))
        assertFalse(basicOnly.hoverPreviewEnabledFor(HomeDisplayMode.Adaptive))
        assertFalse(adaptiveOnly.hoverPreviewEnabledFor(HomeDisplayMode.Basic))
        assertTrue(adaptiveOnly.hoverPreviewEnabledFor(HomeDisplayMode.Adaptive))
    }

    @Test
    fun `ambient shares the adaptive switch`() {
        // Ambient is Adaptive's toggle, not a mode, so it reads the same switch.
        val adaptive = HomeCatalogSettingsUiState(adaptiveHeroEnabled = true, hoverPreviewAdaptiveEnabled = true)
        assertEquals(
            adaptive.hoverPreviewEnabledFor(),
            adaptive.copy(heroAmbientBackgroundEnabled = true).hoverPreviewEnabledFor(),
        )
    }

    @Test
    fun `the default mode argument follows the state's own flags`() {
        // The composable calls this with no argument, so the flags-to-mode step is part of the gate.
        val adaptiveState = HomeCatalogSettingsUiState(
            adaptiveHeroEnabled = true,
            hoverPreviewBasicEnabled = true,
            hoverPreviewAdaptiveEnabled = false,
        )
        assertFalse(adaptiveState.hoverPreviewEnabledFor())

        val tvState = HomeCatalogSettingsUiState(
            tvModeEnabled = true,
            hoverPreviewBasicEnabled = true,
            hoverPreviewAdaptiveEnabled = true,
        )
        assertFalse(tvState.hoverPreviewEnabledFor())

        val basicState = HomeCatalogSettingsUiState(hoverPreviewBasicEnabled = true)
        assertTrue(basicState.hoverPreviewEnabledFor())
    }

    @Test
    fun `tv mode with the hero off is drawn as basic and uses basic's switch`() {
        // HomeScreen lays out TV Mode only with the hero on; reading the stored TV Mode there switched the preview off.
        val state = HomeCatalogSettingsUiState(tvModeEnabled = true, heroEnabled = false, hoverPreviewBasicEnabled = true)
        assertEquals(HomeDisplayMode.TvMode, homeDisplayModeOf(state))
        assertEquals(HomeDisplayMode.Basic, homeShownDisplayModeOf(state))
        assertTrue(state.hoverPreviewEnabledFor())
        assertFalse(state.copy(heroEnabled = true).hoverPreviewEnabledFor())
        // Adaptive still draws as Adaptive without the hero.
        val adaptive = HomeCatalogSettingsUiState(adaptiveHeroEnabled = true, heroEnabled = false)
        assertEquals(HomeDisplayMode.Adaptive, homeShownDisplayModeOf(adaptive))
    }
}
