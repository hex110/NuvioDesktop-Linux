package com.nuvio.app.features.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.BrowsePageBackgroundMode
import com.nuvio.app.core.ui.browsePageBackground
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsUiState
import com.nuvio.app.features.home.HomeDisplayMode
import com.nuvio.app.features.home.adaptiveAmbientActive
import com.nuvio.app.features.home.adaptiveFullBackdropActive
import com.nuvio.app.features.home.homeShownDisplayModeOf

/**
 * The Home styles whose browsing pages draw the page background when nothing is stored: Basic only.
 * Adaptive's and TV Mode's hero covers most of the screen, so a backdrop behind it is mostly hidden
 * and what shows around the hero's edges looked out of place.
 */
internal val DefaultBrowsePageBackgroundHomeStyles: Set<HomeDisplayMode> = setOf(HomeDisplayMode.Basic)

/** Stored as comma-separated names. Nothing stored means the default; an empty string means none. */
internal fun parseBrowsePageBackgroundHomeStyles(stored: String?): Set<HomeDisplayMode> {
    if (stored == null) return DefaultBrowsePageBackgroundHomeStyles
    return stored.split(',')
        .mapNotNull { name -> HomeDisplayMode.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } }
        .toSet()
}

internal fun formatBrowsePageBackgroundHomeStyles(styles: Set<HomeDisplayMode>): String =
    HomeDisplayMode.entries.filter { it in styles }.joinToString(",") { it.name }

/**
 * What a browsing page (Home, Discover, Library, Search, catalogs, collections) draws: plain while
 * Adaptive or TV ambient background is active (ambient always wins) or while the current Home style
 * is not one of [homeStyles]; otherwise the chosen [mode].
 */
internal fun effectiveBrowsePageBackgroundMode(
    mode: BrowsePageBackgroundMode,
    homeStyles: Set<HomeDisplayMode>,
    homeSettings: HomeCatalogSettingsUiState,
): BrowsePageBackgroundMode {
    // Adaptive full backdrop is a picture behind the whole page too, so it overrides like ambient.
    val ambientActive = homeSettings.adaptiveAmbientActive || homeSettings.adaptiveFullBackdropActive ||
        (homeSettings.tvModeEnabled && homeSettings.heroEnabled && homeSettings.tvAmbientBackgroundEnabled)
    return when {
        ambientActive -> BrowsePageBackgroundMode.MatchBackground
        homeShownDisplayModeOf(homeSettings) !in homeStyles -> BrowsePageBackgroundMode.MatchBackground
        else -> mode
    }
}

/** [effectiveBrowsePageBackgroundMode] for the current settings, recomposing when any of them change. */
@Composable
internal fun rememberEffectiveBrowsePageBackgroundMode(): BrowsePageBackgroundMode {
    val mode by remember { ThemeSettingsRepository.browsePageBackgroundMode }.collectAsState()
    val homeStyles by remember { ThemeSettingsRepository.browsePageBackgroundHomeStyles }.collectAsState()
    val homeSettings by remember { HomeCatalogSettingsRepository.uiState }.collectAsState()
    return effectiveBrowsePageBackgroundMode(mode, homeStyles, homeSettings)
}

/**
 * The background of the app's other full-screen panels (Settings, Live TV, Music, the calendar, the
 * YouTube tab): the style picked under Settings > Layout > Page background, as chosen. Ambient
 * background and the Home style only concern Home's pages, so they never change what these draw.
 */
@Composable
internal fun Modifier.panelBackground(): Modifier {
    val mode by remember { ThemeSettingsRepository.browsePageBackgroundMode }.collectAsState()
    return browsePageBackground(mode, MaterialTheme.nuvio.colors)
}
