package com.nuvio.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.AccentGradientDirection
import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.BrowsePageBackgroundMode
import com.nuvio.app.core.ui.NAVIGATION_SOUND_MAX_VOLUME_PERCENT
import com.nuvio.app.core.ui.NAVIGATION_SOUND_MIN_VOLUME_PERCENT
import com.nuvio.app.core.ui.NavigationSoundEvent
import com.nuvio.app.core.ui.NavigationSoundMode
import com.nuvio.app.core.ui.NavigationSoundRepository
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.navigationSoundDisplayFileName
import com.nuvio.app.core.ui.nuvio
import kotlin.math.roundToInt
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeDisplayMode
import com.nuvio.app.features.home.adaptiveAmbientActive
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTextField
import com.nuvio.app.core.ui.systemFontFamilies
import com.nuvio.app.core.ui.systemFontFamilyOrNull
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.PosterCardStyleUiState
import com.nuvio.app.core.ui.ThemeColorPalette
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.labelRes
import com.nuvio.app.core.ui.ThemeColors
import com.nuvio.app.isDesktop
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_reset
import nuvio.composeapp.generated.resources.settings_appearance_sidebar_items
import nuvio.composeapp.generated.resources.settings_appearance_sidebar_items_centred
import nuvio.composeapp.generated.resources.settings_appearance_sidebar_items_centred_description
import nuvio.composeapp.generated.resources.settings_appearance_sidebar_items_top
import nuvio.composeapp.generated.resources.settings_appearance_sidebar_items_top_description
import nuvio.composeapp.generated.resources.settings_appearance_card_depth
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_accent
import nuvio.composeapp.generated.resources.settings_appearance_accent_gradient_direction
import nuvio.composeapp.generated.resources.settings_appearance_accent_gradient_direction_diagonal
import nuvio.composeapp.generated.resources.settings_appearance_accent_gradient_direction_diagonal_reverse
import nuvio.composeapp.generated.resources.settings_appearance_accent_gradient_direction_horizontal
import nuvio.composeapp.generated.resources.settings_appearance_accent_gradient_direction_vertical
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_accent_end
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_accent_end_hint
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_background
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_card
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_description
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_hex_example
import nuvio.composeapp.generated.resources.settings_appearance_custom_theme_raised
import nuvio.composeapp.generated.resources.cd_selected
import nuvio.composeapp.generated.resources.settings_appearance_app_font
import nuvio.composeapp.generated.resources.settings_appearance_app_font_default
import nuvio.composeapp.generated.resources.settings_appearance_app_font_no_matches
import nuvio.composeapp.generated.resources.settings_appearance_app_font_none_installed
import nuvio.composeapp.generated.resources.settings_appearance_app_font_player_note
import nuvio.composeapp.generated.resources.settings_appearance_app_font_scale
import nuvio.composeapp.generated.resources.settings_appearance_app_font_scale_description
import nuvio.composeapp.generated.resources.settings_appearance_app_font_search_placeholder
import nuvio.composeapp.generated.resources.settings_appearance_app_font_sheet_title
import nuvio.composeapp.generated.resources.settings_appearance_app_language
import nuvio.composeapp.generated.resources.settings_appearance_app_language_sheet_title
import nuvio.composeapp.generated.resources.settings_appearance_amoled_black
import nuvio.composeapp.generated.resources.settings_appearance_amoled_description
import nuvio.composeapp.generated.resources.settings_appearance_browse_background
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_ambient_active
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_styles
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_styles_description
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_styles_none
import nuvio.composeapp.generated.resources.settings_home_display_mode_adaptive
import nuvio.composeapp.generated.resources.settings_home_display_mode_basic
import nuvio.composeapp.generated.resources.settings_home_display_mode_tv
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_gradient
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_gradient_description
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_match
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_match_description
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_sky
import nuvio.composeapp.generated.resources.settings_appearance_browse_background_sky_description
import nuvio.composeapp.generated.resources.settings_appearance_app_ui_scale
import nuvio.composeapp.generated.resources.settings_appearance_app_ui_scale_details
import nuvio.composeapp.generated.resources.settings_appearance_app_ui_scale_details_description
import nuvio.composeapp.generated.resources.settings_appearance_liquid_glass
import nuvio.composeapp.generated.resources.settings_appearance_liquid_glass_description
import nuvio.composeapp.generated.resources.settings_appearance_desktop_discover_tab
import nuvio.composeapp.generated.resources.settings_appearance_nav_bar_glow
import nuvio.composeapp.generated.resources.settings_appearance_nav_bar_glow_description
import nuvio.composeapp.generated.resources.settings_appearance_desktop_discover_tab_description
import nuvio.composeapp.generated.resources.settings_appearance_desktop_navigation
import nuvio.composeapp.generated.resources.settings_appearance_desktop_top_bar_always_visible
import nuvio.composeapp.generated.resources.settings_appearance_desktop_top_bar_always_visible_description
import nuvio.composeapp.generated.resources.settings_appearance_section_display
import nuvio.composeapp.generated.resources.settings_appearance_section_sounds
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_description
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_off
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_official
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_custom
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_volume
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_volume_description
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_keyboard_only
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_keyboard_only_description
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_preview
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_preview_description
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_navigate
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_select
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_back
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_navigate_short
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_select_short
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_back_short
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_official_default
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_choose_file
import nuvio.composeapp.generated.resources.settings_appearance_nav_sounds_formats_note
import nuvio.composeapp.generated.resources.settings_appearance_start_windowed
import nuvio.composeapp.generated.resources.settings_appearance_start_windowed_description
import nuvio.composeapp.generated.resources.settings_appearance_close_to_tray
import nuvio.composeapp.generated.resources.settings_appearance_close_to_tray_description
import nuvio.composeapp.generated.resources.settings_appearance_section_theme
import nuvio.composeapp.generated.resources.settings_poster_card_style
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState

internal fun LazyListScope.appearanceSettingsContent(
    isTablet: Boolean,
    selectedTheme: AppTheme,
    onThemeSelected: (AppTheme) -> Unit,
    customTheme: CustomThemeSettings,
    amoledEnabled: Boolean,
    onAmoledToggle: (Boolean) -> Unit,
    liquidGlassNativeTabBarSupported: Boolean,
    liquidGlassNativeTabBarEnabled: Boolean,
    onLiquidGlassNativeTabBarToggle: (Boolean) -> Unit,
    desktopNavigationLayout: DesktopNavigationLayout = DesktopNavigationLayout.Default,
    onDesktopNavigationLayoutSelected: (DesktopNavigationLayout) -> Unit = {},
    desktopAppUiScalePercent: Int = 0,
    onDesktopAppUiScalePercentChange: (Int) -> Unit = {},
    desktopAppUiScaleAppliesToDetails: Boolean = false,
    onDesktopAppUiScaleAppliesToDetailsChange: (Boolean) -> Unit = {},
    selectedAppLanguage: AppLanguage,
    onAppLanguageSelected: (AppLanguage) -> Unit,
    posterCardStyleUiState: PosterCardStyleUiState,
) {
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_appearance_section_theme),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val themes = listOf(AppTheme.WHITE) + AppTheme.entries.filterNot { it == AppTheme.WHITE }
                val horizontalPadding = if (isTablet) 20.dp else 16.dp
                val verticalPadding = if (isTablet) 18.dp else 14.dp
                val themeSpacing = if (isTablet) 16.dp else 12.dp
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .settingsScrollAnchor(SettingsScrollAnchor.searchKey("theme"))
                        .padding(
                            horizontal = horizontalPadding,
                            vertical = verticalPadding,
                        ),
                ) {
                    val preferredColumns = if (isTablet) 4 else 3
                    val minThemeCellWidth = if (isTablet) 92.dp else 78.dp
                    val themeColumns = ((maxWidth + themeSpacing) / (minThemeCellWidth + themeSpacing))
                        .toInt()
                        .coerceAtLeast(1)
                        .coerceAtMost(preferredColumns)

                    Column(
                        verticalArrangement = Arrangement.spacedBy(themeSpacing),
                    ) {
                        themes.chunked(themeColumns).forEach { rowThemes ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(themeSpacing),
                            ) {
                                rowThemes.forEach { theme ->
                                    ThemeChip(
                                        theme = theme,
                                        palette = if (theme == AppTheme.CUSTOM) {
                                            customTheme.palette
                                        } else {
                                            ThemeColors.getColorPalette(theme)
                                        },
                                        isSelected = theme == selectedTheme,
                                        onClick = { onThemeSelected(theme) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(themeColumns - rowThemes.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    // Its own section rather than a block nested inside the theme picker: as a nested block it
    // carried an extra layer of horizontal padding on top of the padding each settings row already
    // applies, so every colour field sat indented relative to the rows in every other section.
    if (selectedTheme == AppTheme.CUSTOM) {
        item {
            SettingsSection(
                title = stringResource(Res.string.settings_appearance_custom_theme),
                isTablet = isTablet,
                actions = {
                    NuvioActionLabel(
                        text = stringResource(Res.string.action_reset),
                        onClick = ThemeSettingsRepository::resetCustomTheme,
                    )
                },
            ) {
                SettingsGroup(isTablet = isTablet) {
                    CustomThemeEditor(
                        customTheme = customTheme,
                        isTablet = isTablet,
                    )
                }
            }
        }
    }
    item {
        var showLanguageSheet by remember { mutableStateOf(false) }
        var showFontSheet by remember { mutableStateOf(false) }
        val appFontFamily by remember { ThemeSettingsRepository.appFontFamily }.collectAsState()
        val appFontScalePercent by remember { ThemeSettingsRepository.appFontScalePercent }.collectAsState()
        val startWindowed by remember {
            DesktopWindowStartupPreference.ensureLoaded()
            DesktopWindowStartupPreference.startWindowed
        }.collectAsState()
        val closeToTray by remember {
            DesktopWindowStartupPreference.ensureLoaded()
            DesktopWindowStartupPreference.closeToTray
        }.collectAsState()
        val desktopTopBarAlwaysVisible by remember {
            ThemeSettingsRepository.desktopTopBarAlwaysVisible
        }.collectAsState()
        val desktopDiscoverTabVisible by remember {
            ThemeSettingsRepository.desktopDiscoverTabVisible
        }.collectAsState()
        SettingsSection(
            title = stringResource(Res.string.settings_appearance_section_display),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                // App UI scale leads the section: it rescales everything below it, so it reads as
                // the parent control rather than an option buried under the colour toggles.
                if (isDesktop) {
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_appearance_app_ui_scale),
                        value = desktopAppUiScalePercent,
                        valueText = "${if (desktopAppUiScalePercent > 0) "+" else ""}$desktopAppUiScalePercent%",
                        valueTextForValue = { "${if (it > 0) "+" else ""}$it%" },
                        valueRange = -50..50,
                        step = 5,
                        isTablet = isTablet,
                        onValueChange = onDesktopAppUiScalePercentChange,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_appearance_app_ui_scale_details),
                        description = stringResource(Res.string.settings_appearance_app_ui_scale_details_description),
                        checked = desktopAppUiScaleAppliesToDetails,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("app-ui-scale-details")),
                        onCheckedChange = onDesktopAppUiScaleAppliesToDetailsChange,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    // Sits with the scale knob rather than the colour toggles: both are typography
                    // controls over the same text, and both restyle the whole app at once.
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_appearance_app_font),
                        description = if (appFontFamily.isBlank()) {
                            stringResource(Res.string.settings_appearance_app_font_default)
                        } else {
                            appFontFamily
                        },
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("app-font")),
                        onClick = { showFontSheet = true },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_appearance_app_font_scale),
                        description = stringResource(Res.string.settings_appearance_app_font_scale_description),
                        value = appFontScalePercent,
                        valueText = "$appFontScalePercent%",
                        valueTextForValue = { "$it%" },
                        valueRange = APP_FONT_SCALE_PERCENT_RANGE,
                        step = 5,
                        isTablet = isTablet,
                        // Only a swapped-in font is rescaled; the bundled one is the reference.
                        enabled = appFontFamily.isNotBlank(),
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("app-font-scale")),
                        onValueChange = ThemeSettingsRepository::setAppFontScalePercent,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_appearance_start_windowed),
                        description = stringResource(Res.string.settings_appearance_start_windowed_description),
                        checked = startWindowed,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("start-windowed")),
                        onCheckedChange = DesktopWindowStartupPreference::setStartWindowed,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_appearance_close_to_tray),
                        description = stringResource(Res.string.settings_appearance_close_to_tray_description),
                        checked = closeToTray,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("close-to-tray")),
                        onCheckedChange = DesktopWindowStartupPreference::setCloseToTray,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                }
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_appearance_amoled_black),
                    description = stringResource(Res.string.settings_appearance_amoled_description),
                    checked = amoledEnabled,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("amoled")),
                    onCheckedChange = onAmoledToggle,
                )
                SettingsGroupDivider(isTablet = isTablet)
                val browseBackgroundMode by remember {
                    ThemeSettingsRepository.browsePageBackgroundMode
                }.collectAsState()
                val homeSettingsForBrowseBg by remember {
                    HomeCatalogSettingsRepository.uiState
                }.collectAsState()
                val ambientBackgroundActive = homeSettingsForBrowseBg.adaptiveAmbientActive ||
                    (homeSettingsForBrowseBg.tvModeEnabled && homeSettingsForBrowseBg.tvAmbientBackgroundEnabled)
                val browseBackgroundDescription = if (ambientBackgroundActive) {
                    stringResource(Res.string.settings_appearance_browse_background_ambient_active)
                } else {
                    when (browseBackgroundMode) {
                        BrowsePageBackgroundMode.MatchBackground ->
                            stringResource(Res.string.settings_appearance_browse_background_match_description)
                        BrowsePageBackgroundMode.SettingsSky ->
                            stringResource(Res.string.settings_appearance_browse_background_sky_description)
                        BrowsePageBackgroundMode.AccentGradient ->
                            stringResource(Res.string.settings_appearance_browse_background_gradient_description)
                    }
                }
                SettingsChoiceRow(
                    title = stringResource(Res.string.settings_appearance_browse_background),
                    description = browseBackgroundDescription,
                    options = listOf(
                        SettingsChoiceOption(
                            BrowsePageBackgroundMode.MatchBackground,
                            stringResource(Res.string.settings_appearance_browse_background_match),
                        ),
                        SettingsChoiceOption(
                            BrowsePageBackgroundMode.SettingsSky,
                            stringResource(Res.string.settings_appearance_browse_background_sky),
                        ),
                        SettingsChoiceOption(
                            BrowsePageBackgroundMode.AccentGradient,
                            stringResource(Res.string.settings_appearance_browse_background_gradient),
                        ),
                    ),
                    selectedValue = browseBackgroundMode,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(
                        SettingsScrollAnchor.searchKey("x-appearance-browse-background"),
                    ),
                    onSelected = ThemeSettingsRepository::setBrowsePageBackgroundMode,
                )
                SettingsGroupDivider(isTablet = isTablet)
                val browseBackgroundHomeStyles by remember {
                    ThemeSettingsRepository.browsePageBackgroundHomeStyles
                }.collectAsState()
                // Which Home styles' browsing pages draw it. Settings, Live TV and the other panels
                // always do, so the row only greys out when there is no background to apply.
                SettingsMultiSelectRow(
                    title = stringResource(Res.string.settings_appearance_browse_background_styles),
                    description = stringResource(Res.string.settings_appearance_browse_background_styles_description),
                    options = listOf(
                        SettingsChoiceOption(
                            HomeDisplayMode.Basic,
                            stringResource(Res.string.settings_home_display_mode_basic),
                        ),
                        SettingsChoiceOption(
                            HomeDisplayMode.Adaptive,
                            stringResource(Res.string.settings_home_display_mode_adaptive),
                        ),
                        SettingsChoiceOption(
                            HomeDisplayMode.TvMode,
                            stringResource(Res.string.settings_home_display_mode_tv),
                        ),
                    ),
                    selectedValues = browseBackgroundHomeStyles,
                    emptyLabel = stringResource(Res.string.settings_appearance_browse_background_styles_none),
                    enabled = browseBackgroundMode != BrowsePageBackgroundMode.MatchBackground,
                    isTablet = isTablet,
                    maxSummaryItems = 3,
                    modifier = Modifier.settingsScrollAnchor(
                        SettingsScrollAnchor.searchKey("x-appearance-browse-background-styles"),
                    ),
                    onToggle = ThemeSettingsRepository::toggleBrowsePageBackgroundHomeStyle,
                )
                if (liquidGlassNativeTabBarSupported) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_appearance_liquid_glass),
                        description = stringResource(Res.string.settings_appearance_liquid_glass_description),
                        checked = liquidGlassNativeTabBarEnabled,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("liquid-glass")),
                        onCheckedChange = onLiquidGlassNativeTabBarToggle,
                    )
                }
                if (isDesktop) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsChoiceRow(
                        title = stringResource(Res.string.settings_appearance_desktop_navigation),
                        description = stringResource(desktopNavigationLayout.labelRes),
                        options = DesktopNavigationLayout.entries.map { layout ->
                            SettingsChoiceOption(layout, stringResource(layout.labelRes))
                        },
                        selectedValue = desktopNavigationLayout,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("desktop-navigation")),
                        onSelected = onDesktopNavigationLayoutSelected,
                    )
                    if (desktopNavigationLayout == DesktopNavigationLayout.Sidebar) {
                        val itemsTop by ThemeSettingsRepository.desktopSidebarItemsTop.collectAsState()
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsChoiceRow(
                            title = stringResource(Res.string.settings_appearance_sidebar_items),
                            description = stringResource(
                                if (itemsTop) Res.string.settings_appearance_sidebar_items_top_description
                                else Res.string.settings_appearance_sidebar_items_centred_description,
                            ),
                            options = listOf(
                                SettingsChoiceOption(false, stringResource(Res.string.settings_appearance_sidebar_items_centred)),
                                SettingsChoiceOption(true, stringResource(Res.string.settings_appearance_sidebar_items_top)),
                            ),
                            selectedValue = itemsTop,
                            isTablet = isTablet,
                            modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("sidebar-items")),
                            onSelected = ThemeSettingsRepository::setDesktopSidebarItemsTop,
                        )
                    }
                    SettingsGroupDivider(isTablet = isTablet)
                    var navigationOrderOpen by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("navigation-order")),
                    ) {
                        NavigationOrderRow(isTablet = isTablet, onClick = { navigationOrderOpen = true })
                    }
                    if (navigationOrderOpen) NavigationOrderDialog(onDismiss = { navigationOrderOpen = false })
                    SettingsGroupDivider(isTablet = isTablet)
                    val navBarGlowPercent by ThemeSettingsRepository.navBarGlowPercent.collectAsState()
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_appearance_nav_bar_glow),
                        description = stringResource(Res.string.settings_appearance_nav_bar_glow_description),
                        value = navBarGlowPercent,
                        valueText = "$navBarGlowPercent%",
                        valueTextForValue = { "$it%" },
                        valueRange = NAV_BAR_GLOW_PERCENT_RANGE,
                        step = 5,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("x-appearance-nav-bar-glow")),
                        onValueChange = ThemeSettingsRepository::setNavBarGlowPercent,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_appearance_desktop_discover_tab),
                        description = stringResource(
                            Res.string.settings_appearance_desktop_discover_tab_description,
                        ),
                        checked = desktopDiscoverTabVisible,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(
                            SettingsScrollAnchor.searchKey("desktop-discover-tab"),
                        ),
                        onCheckedChange = ThemeSettingsRepository::setDesktopDiscoverTabVisible,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_appearance_desktop_top_bar_always_visible),
                        description = stringResource(
                            Res.string.settings_appearance_desktop_top_bar_always_visible_description,
                        ),
                        checked = desktopTopBarAlwaysVisible,
                        isTablet = isTablet,
                        modifier = Modifier.settingsScrollAnchor(
                            SettingsScrollAnchor.searchKey("desktop-top-bar-always-visible"),
                        ),
                        onCheckedChange = ThemeSettingsRepository::setDesktopTopBarAlwaysVisible,
                    )
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsChoiceRow(
                    title = stringResource(Res.string.settings_appearance_app_language),
                    description = stringResource(selectedAppLanguage.labelRes),
                    options = AppLanguage.entries.map { language ->
                        SettingsChoiceOption(language, stringResource(language.labelRes))
                    },
                    selectedValue = selectedAppLanguage,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("app-language")),
                    onSelected = onAppLanguageSelected,
                    onMoreOptionsClick = { showLanguageSheet = true },
                )
            }
        }

        if (showFontSheet) {
            AppearanceFontBottomSheet(
                selectedFontFamily = appFontFamily,
                onFontFamilySelected = {
                    ThemeSettingsRepository.setAppFontFamily(it)
                    showFontSheet = false
                },
                onDismiss = { showFontSheet = false },
            )
        }

        if (showLanguageSheet) {
            AppearanceLanguageBottomSheet(
                selectedLanguage = selectedAppLanguage,
                onLanguageSelected = {
                    onAppLanguageSelected(it)
                    showLanguageSheet = false
                },
                onDismiss = { showLanguageSheet = false },
            )
        }
    }

    if (isDesktop && NavigationSoundRepository.supported) {
        item {
            NavigationSoundsSettingsSection(isTablet = isTablet)
        }
    }

    item {
        SettingsSection(
            title = stringResource(Res.string.settings_poster_card_style),
            isTablet = isTablet,
            actions = {
                NuvioActionLabel(
                    text = stringResource(Res.string.action_reset),
                    onClick = PosterCardStyleRepository::resetToDefaults,
                )
            },
        ) {
            SettingsGroup(isTablet = isTablet) {
                PosterCardStyleControls(
                    isTablet = isTablet,
                    widthDp = posterCardStyleUiState.widthDp,
                    cornerRadiusDp = posterCardStyleUiState.cornerRadiusDp,
                    catalogLandscapeModeEnabled = posterCardStyleUiState.catalogLandscapeModeEnabled,
                    collectionsPortraitPostersEnabled = posterCardStyleUiState.collectionsPortraitPostersEnabled,
                    landscapeTextTitlesEnabled = posterCardStyleUiState.landscapeTextTitlesEnabled,
                    landscapeRatingBadgeScale = posterCardStyleUiState.landscapeRatingBadgeScale,
                    portraitRatingBadgeScale = posterCardStyleUiState.portraitRatingBadgeScale,
                    posterHighlightMode = posterCardStyleUiState.posterHighlightMode,
                    hideLabelsEnabled = posterCardStyleUiState.hideLabelsEnabled,
                    zoomActionPreviewEnabled = posterCardStyleUiState.zoomActionPreviewEnabled,
                    watchlistBadgeEnabled = posterCardStyleUiState.watchlistBadgeEnabled,
                    onWidthSelected = PosterCardStyleRepository::setWidthDp,
                    onCornerRadiusSelected = PosterCardStyleRepository::setCornerRadiusDp,
                    onCatalogLandscapeModeChange = PosterCardStyleRepository::setCatalogLandscapeModeEnabled,
                    onCollectionsPortraitPostersChange = PosterCardStyleRepository::setCollectionsPortraitPostersEnabled,
                    onLandscapeTextTitlesChange = PosterCardStyleRepository::setLandscapeTextTitlesEnabled,
                    onLandscapeRatingBadgeScaleChange = PosterCardStyleRepository::setLandscapeRatingBadgeScale,
                    onPortraitRatingBadgeScaleChange = PosterCardStyleRepository::setPortraitRatingBadgeScale,
                    onHideLabelsChange = PosterCardStyleRepository::setHideLabelsEnabled,
                )
            }
        }
    }
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_appearance_card_depth),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                CardDepthControls(
                    isTablet = isTablet,
                    uiState = posterCardStyleUiState,
                )
            }
        }
    }
}

@Composable
private fun NavigationSoundsSettingsSection(isTablet: Boolean) {
    LaunchedEffect(Unit) { NavigationSoundRepository.ensureLoaded() }
    val state by remember { NavigationSoundRepository.uiState }.collectAsState()
    val scope = rememberCoroutineScope()
    val tokens = MaterialTheme.nuvio

    SettingsSection(
        title = stringResource(Res.string.settings_appearance_section_sounds),
        isTablet = isTablet,
        actions = {
            if (state.mode != NavigationSoundMode.Off) {
                NuvioActionLabel(
                    text = stringResource(Res.string.action_reset),
                    onClick = NavigationSoundRepository::resetToDefaults,
                )
            }
        },
    ) {
        SettingsGroup(isTablet = isTablet) {
            SettingsChoiceRow(
                title = stringResource(Res.string.settings_appearance_nav_sounds),
                description = stringResource(Res.string.settings_appearance_nav_sounds_description),
                options = listOf(
                    SettingsChoiceOption(
                        NavigationSoundMode.Off,
                        stringResource(Res.string.settings_appearance_nav_sounds_off),
                    ),
                    SettingsChoiceOption(
                        NavigationSoundMode.Official,
                        stringResource(Res.string.settings_appearance_nav_sounds_official),
                    ),
                    SettingsChoiceOption(
                        NavigationSoundMode.Custom,
                        stringResource(Res.string.settings_appearance_nav_sounds_custom),
                    ),
                ),
                selectedValue = state.mode,
                isTablet = isTablet,
                modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("x-appearance-nav-sounds")),
                onSelected = NavigationSoundRepository::setMode,
            )

            if (state.mode != NavigationSoundMode.Off) {
                SettingsGroupDivider(isTablet = isTablet)
                var volumeDraft by remember(state.volumePercent) { mutableStateOf(state.volumePercent.toFloat()) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .settingsScrollAnchor(SettingsScrollAnchor.searchKey("x-appearance-nav-sounds-volume"))
                        .padding(horizontal = if (isTablet) 16.dp else NuvioTokens.Space.s12, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = NuvioTokens.Space.s12),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val volumeTitle = stringResource(Res.string.settings_appearance_nav_sounds_volume)
                        Text(
                            text = volumeTitle,
                            modifier = settingsRowTitleAccentMask(volumeTitle),
                            style = if (isTablet) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                            color = settingsRowTitleColor(volumeTitle),
                            fontWeight = FontWeight.Medium,
                        )
                        SettingsSubtext(
                            text = stringResource(Res.string.settings_appearance_nav_sounds_volume_description),
                            isTablet = isTablet,
                        )
                    }
                    Row(
                        modifier = Modifier.width(if (isTablet) DesktopControlWidth else 220.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SettingsModernSlider(
                            value = volumeDraft,
                            onValueChange = { volumeDraft = (it / 5f).roundToInt() * 5f },
                            onValueChangeFinished = {
                                NavigationSoundRepository.setVolumePercent(volumeDraft.roundToInt())
                                NavigationSoundRepository.preview(NavigationSoundEvent.Navigate)
                            },
                            valueRange = NAVIGATION_SOUND_MIN_VOLUME_PERCENT.toFloat()..NAVIGATION_SOUND_MAX_VOLUME_PERCENT.toFloat(),
                            modifier = Modifier.weight(1f),
                            valueLabel = "${volumeDraft.roundToInt()}%",
                        )
                    }
                }

                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_appearance_nav_sounds_keyboard_only),
                    description = stringResource(Res.string.settings_appearance_nav_sounds_keyboard_only_description),
                    checked = state.keyboardAndGamepadOnly,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("x-appearance-nav-sounds-keyboard-only")),
                    onCheckedChange = NavigationSoundRepository::setKeyboardAndGamepadOnly,
                )

                if (state.mode == NavigationSoundMode.Official) {
                    SettingsGroupDivider(isTablet = isTablet)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (isTablet) 16.dp else NuvioTokens.Space.s12, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = NuvioTokens.Space.s12),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val previewTitle = stringResource(Res.string.settings_appearance_nav_sounds_preview)
                            Text(
                                text = previewTitle,
                                modifier = settingsRowTitleAccentMask(previewTitle),
                                style = if (isTablet) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                                color = settingsRowTitleColor(previewTitle),
                                fontWeight = FontWeight.Medium,
                            )
                            SettingsSubtext(
                                text = stringResource(Res.string.settings_appearance_nav_sounds_preview_description),
                                isTablet = isTablet,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(
                                NavigationSoundEvent.Navigate to stringResource(Res.string.settings_appearance_nav_sounds_navigate_short),
                                NavigationSoundEvent.Select to stringResource(Res.string.settings_appearance_nav_sounds_select_short),
                                NavigationSoundEvent.Back to stringResource(Res.string.settings_appearance_nav_sounds_back_short),
                            ).forEach { (event, label) ->
                                SettingsGlassButton(
                                    text = label,
                                    onClick = { NavigationSoundRepository.preview(event) },
                                    fillControlWidth = false,
                                    modifier = Modifier.widthIn(min = 86.dp),
                                )
                            }
                        }
                    }
                } else if (state.mode == NavigationSoundMode.Custom) {
                    val slots = listOf(
                        NavigationSoundEvent.Navigate to stringResource(Res.string.settings_appearance_nav_sounds_navigate),
                        NavigationSoundEvent.Select to stringResource(Res.string.settings_appearance_nav_sounds_select),
                        NavigationSoundEvent.Back to stringResource(Res.string.settings_appearance_nav_sounds_back),
                    )
                    slots.forEach { (event, title) ->
                        SettingsGroupDivider(isTablet = isTablet)
                        val storedPath = state.customPathFor(event)
                        val fileName = navigationSoundDisplayFileName(storedPath)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = if (isTablet) 16.dp else NuvioTokens.Space.s12, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f).padding(end = NuvioTokens.Space.s12),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = title,
                                    modifier = settingsRowTitleAccentMask(title),
                                    style = if (isTablet) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                                    color = settingsRowTitleColor(title),
                                    fontWeight = FontWeight.Medium,
                                )
                                SettingsSubtext(
                                    text = fileName ?: stringResource(Res.string.settings_appearance_nav_sounds_official_default),
                                    isTablet = isTablet,
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { NavigationSoundRepository.preview(event) },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(Res.string.settings_appearance_nav_sounds_preview),
                                        tint = tokens.colors.textPrimary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                if (fileName != null) {
                                    IconButton(
                                        onClick = { NavigationSoundRepository.clearCustomPath(event) },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = stringResource(Res.string.action_reset),
                                            tint = tokens.colors.textMuted,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                SettingsGlassButton(
                                    text = stringResource(Res.string.settings_appearance_nav_sounds_choose_file),
                                    onClick = {
                                        scope.launch { NavigationSoundRepository.pickCustomSound(event) }
                                    },
                                    fillControlWidth = false,
                                    modifier = Modifier.widthIn(min = 104.dp),
                                )
                            }
                        }
                    }
                    state.lastErrorMessage?.let { errorMessage ->
                        SettingsGroupDivider(isTablet = isTablet)
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(
                                horizontal = if (isTablet) 16.dp else NuvioTokens.Space.s12,
                                vertical = 10.dp,
                            ),
                        )
                    }
                }
            }
        }
        if (state.mode == NavigationSoundMode.Custom) {
            SettingsSectionNote(
                text = stringResource(Res.string.settings_appearance_nav_sounds_formats_note),
                isTablet = isTablet,
            )
        }
    }
}

/**
 * The installed-font picker. Every row previews its own family, which is the only way to tell what
 * a name like "Bahnschrift" actually looks like, and the list is filtered rather than paged: a
 * Windows install can carry several hundred families.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceFontBottomSheet(
    selectedFontFamily: String,
    onFontFamilySelected: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(Res.string.settings_appearance_app_font_sheet_title),
    note: String = stringResource(Res.string.settings_appearance_app_font_player_note),
    /** The "no system font" choice, which picking "" selects. */
    defaultLabel: String = stringResource(Res.string.settings_appearance_app_font_default),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    val installedFonts = remember { systemFontFamilies() }
    var query by remember { mutableStateOf("") }
    val matches = remember(installedFonts, query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            installedFonts
        } else {
            installedFonts.filter { it.contains(trimmed, ignoreCase = true) }
        }
    }
    val dismiss = {
        coroutineScope.launch {
            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
        }
        Unit
    }

    NuvioModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            item {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
                NuvioTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(Res.string.settings_appearance_app_font_search_placeholder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 8.dp),
                )
            }

            // Always reachable, and never filtered out by the query — it is the way back to the
            // bundled face once a system font has been picked.
            item {
                NuvioBottomSheetDivider()
                NuvioBottomSheetActionRow(
                    title = defaultLabel,
                    onClick = {
                        onFontFamilySelected("")
                        dismiss()
                    },
                    trailingContent = {
                        if (selectedFontFamily.isBlank()) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(Res.string.cd_selected),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                )
            }

            if (matches.isEmpty()) {
                item {
                    Text(
                        text = stringResource(
                            if (installedFonts.isEmpty()) {
                                Res.string.settings_appearance_app_font_none_installed
                            } else {
                                Res.string.settings_appearance_app_font_no_matches
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
                    )
                }
            }

            items(matches, key = { it }) { family ->
                NuvioBottomSheetDivider()
                NuvioBottomSheetActionRow(
                    title = family,
                    // Null for a family Skia will not resolve, which leaves the row in the app font
                    // — a name that cannot preview is also one that would not apply.
                    titleFontFamily = systemFontFamilyOrNull(family),
                    onClick = {
                        onFontFamilySelected(family)
                        dismiss()
                    },
                    trailingContent = {
                        if (family.equals(selectedFontFamily, ignoreCase = true)) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(Res.string.cd_selected),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                )
            }
        }
    }
}

private data class AppLanguageSheetOption(
    val language: AppLanguage,
    val labelRes: StringResource,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceLanguageBottomSheet(
    selectedLanguage: AppLanguage,
    onLanguageSelected: (AppLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    val options = remember {
        AppLanguage.entries.map { language ->
            AppLanguageSheetOption(
                language = language,
                labelRes = language.labelRes,
            )
        }
    }

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            item {
                Text(
                    text = stringResource(Res.string.settings_appearance_app_language_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }

            itemsIndexed(options) { index, option ->
                if (index > 0) {
                    NuvioBottomSheetDivider()
                }
                NuvioBottomSheetActionRow(
                    title = stringResource(option.labelRes),
                    onClick = {
                        onLanguageSelected(option.language)
                        coroutineScope.launch {
                            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                        }
                    },
                    trailingContent = {
                        if (option.language == selectedLanguage) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(Res.string.cd_selected),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                )
            }
        }
    }
}

/**
 * The custom theme's rows, emitted straight into a [SettingsGroup] so they line up with the rows in
 * every other section. The title and the reset action are the enclosing [SettingsSection]'s header
 * — this used to draw its own heading inside a padded [Column], which is what indented the rows.
 */
@Composable
private fun ColumnScope.CustomThemeEditor(
    customTheme: CustomThemeSettings,
    isTablet: Boolean,
) {
    val accentGradientDirection by remember {
        ThemeSettingsRepository.accentGradientDirection
    }.collectAsState()
    CustomThemeColorField(
        label = stringResource(Res.string.settings_appearance_custom_theme_accent),
        value = customTheme.accentHex,
        isTablet = isTablet,
        onValidHex = ThemeSettingsRepository::setCustomThemeAccent,
    )
    SettingsGroupDivider(isTablet = isTablet)
    CustomThemeColorField(
        label = stringResource(Res.string.settings_appearance_custom_theme_accent_end),
        value = customTheme.accentEndHex,
        isTablet = isTablet,
        description = stringResource(Res.string.settings_appearance_custom_theme_accent_end_hint),
        onValidHex = ThemeSettingsRepository::setCustomThemeAccentEnd,
    )
    // Only shown once the two accent stops actually differ: with a flat accent there is no
    // gradient for a direction to apply to, and the control would do nothing visible.
    if (customTheme.palette.accentGradientEnd != null) {
        SettingsGroupDivider(isTablet = isTablet)
        SettingsChoiceRow(
            title = stringResource(Res.string.settings_appearance_accent_gradient_direction),
            description = stringResource(accentGradientDirection.labelRes()),
            options = AccentGradientDirection.entries.map { direction ->
                SettingsChoiceOption(direction, stringResource(direction.labelRes()))
            },
            selectedValue = accentGradientDirection,
            isTablet = isTablet,
            modifier = Modifier.settingsScrollAnchor(
                SettingsScrollAnchor.searchKey("accent-gradient-direction"),
            ),
            onSelected = ThemeSettingsRepository::setAccentGradientDirection,
        )
    }
    SettingsGroupDivider(isTablet = isTablet)
    CustomThemeColorField(
        label = stringResource(Res.string.settings_appearance_custom_theme_background),
        value = customTheme.backgroundHex,
        isTablet = isTablet,
        onValidHex = ThemeSettingsRepository::setCustomThemeBackground,
    )
    SettingsGroupDivider(isTablet = isTablet)
    CustomThemeColorField(
        label = stringResource(Res.string.settings_appearance_custom_theme_raised),
        value = customTheme.elevatedHex,
        isTablet = isTablet,
        onValidHex = ThemeSettingsRepository::setCustomThemeElevated,
    )
    SettingsGroupDivider(isTablet = isTablet)
    CustomThemeColorField(
        label = stringResource(Res.string.settings_appearance_custom_theme_card),
        value = customTheme.cardHex,
        isTablet = isTablet,
        onValidHex = ThemeSettingsRepository::setCustomThemeCard,
    )
}

@Composable
private fun CustomThemeColorField(
    label: String,
    value: String,
    isTablet: Boolean,
    onValidHex: (String) -> Unit,
    description: String? = null,
) {
    SettingsTextInputRow(
        title = label,
        description = description ?: stringResource(Res.string.settings_appearance_custom_theme_hex_example),
        value = value,
        placeholder = "#1E88E5",
        isTablet = isTablet,
        normalize = { draft ->
            draft.trim().removePrefix("#").let { cleaned -> "#$cleaned" }
        },
        trailingContent = { draft, onDraftChange ->
            HexColorPickerSwatch(
                currentHex = draft,
                dialogTitle = label,
                onPicked = onDraftChange,
            )
        },
        onSave = { next ->
            if (next.isValidThemeHexInput()) onValidHex(next)
        },
    )
}

private fun String.isValidThemeHexInput(): Boolean =
    trim().removePrefix("#").let { cleaned ->
        cleaned.length == 6 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

@Composable
private fun ThemeChip(
    theme: AppTheme,
    palette: ThemeColorPalette,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .then(
                    if (isSelected) {
                        Modifier.border(
                            width = 1.5.dp,
                            color = palette.focusRing,
                            shape = RoundedCornerShape(14.dp),
                        )
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        palette.accentGradientEnd
                            ?.let { Brush.horizontalGradient(listOf(palette.secondary, it)) }
                            ?: SolidColor(palette.secondary),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = stringResource(Res.string.cd_selected),
                        tint = palette.onSecondary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = stringResource(theme.labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = if (isSelected) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(4.dp))

        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(palette.focusRing),
        )
    }
}

/**
 * Kept here rather than on [AccentGradientDirection] itself: the enum lives in `core/ui` because
 * the theme tokens build the brush from it, and it has no business depending on generated string
 * resources to stay usable there.
 */
private fun AccentGradientDirection.labelRes(): StringResource = when (this) {
    AccentGradientDirection.Horizontal -> Res.string.settings_appearance_accent_gradient_direction_horizontal
    AccentGradientDirection.Vertical -> Res.string.settings_appearance_accent_gradient_direction_vertical
    AccentGradientDirection.Diagonal -> Res.string.settings_appearance_accent_gradient_direction_diagonal
    AccentGradientDirection.DiagonalReverse ->
        Res.string.settings_appearance_accent_gradient_direction_diagonal_reverse
}
