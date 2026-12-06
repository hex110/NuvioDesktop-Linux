package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.screensaver.SHOWCASE_DELAY_OPTIONS_MINUTES
import com.nuvio.app.features.screensaver.SHOWCASE_SOURCE_TRENDING
import com.nuvio.app.features.showcase.ShowcaseController
import androidx.compose.ui.Modifier
import com.nuvio.app.features.screensaver.SCREENSAVER_DIM_DELAY_OPTIONS_MINUTES
import com.nuvio.app.features.screensaver.SCREENSAVER_PLAYBACK_DIM_DELAY_OPTIONS_MINUTES
import com.nuvio.app.features.screensaver.SCREENSAVER_PLAYBACK_SHUTDOWN_DELAY_OPTIONS_MINUTES
import com.nuvio.app.features.screensaver.SCREENSAVER_SHUTDOWN_DELAY_OPTIONS_MINUTES
import com.nuvio.app.features.screensaver.ScreensaverSettings
import com.nuvio.app.features.screensaver.ScreensaverSettingsRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_screensaver_dim_amount
import nuvio.composeapp.generated.resources.settings_screensaver_dim_amount_description
import nuvio.composeapp.generated.resources.settings_screensaver_duration_hours
import nuvio.composeapp.generated.resources.settings_screensaver_duration_hours_minutes
import nuvio.composeapp.generated.resources.settings_screensaver_duration_minutes
import nuvio.composeapp.generated.resources.settings_screensaver_duration_one_hour
import nuvio.composeapp.generated.resources.settings_screensaver_duration_one_minute_testing
import nuvio.composeapp.generated.resources.settings_screensaver_during_playback
import nuvio.composeapp.generated.resources.settings_screensaver_during_playback_description
import nuvio.composeapp.generated.resources.settings_screensaver_enable
import nuvio.composeapp.generated.resources.settings_screensaver_enable_description
import nuvio.composeapp.generated.resources.settings_screensaver_idle_time
import nuvio.composeapp.generated.resources.settings_screensaver_idle_time_description
import nuvio.composeapp.generated.resources.settings_screensaver_playback_idle_time
import nuvio.composeapp.generated.resources.settings_screensaver_playback_idle_time_description
import nuvio.composeapp.generated.resources.settings_screensaver_playback_shutdown_idle_time
import nuvio.composeapp.generated.resources.settings_screensaver_playback_shutdown_idle_time_description
import nuvio.composeapp.generated.resources.settings_screensaver_section_shutdown
import nuvio.composeapp.generated.resources.settings_screensaver_section_title
import nuvio.composeapp.generated.resources.settings_screensaver_shutdown_enable
import nuvio.composeapp.generated.resources.settings_screensaver_shutdown_enable_description
import nuvio.composeapp.generated.resources.settings_screensaver_shutdown_idle_time
import nuvio.composeapp.generated.resources.settings_screensaver_shutdown_idle_time_description
import nuvio.composeapp.generated.resources.settings_screensaver_section_showcase
import nuvio.composeapp.generated.resources.settings_showcase_enable
import nuvio.composeapp.generated.resources.settings_showcase_enable_description
import nuvio.composeapp.generated.resources.settings_showcase_idle_time
import nuvio.composeapp.generated.resources.settings_showcase_idle_time_description
import nuvio.composeapp.generated.resources.settings_showcase_source
import nuvio.composeapp.generated.resources.settings_showcase_source_description
import nuvio.composeapp.generated.resources.settings_showcase_source_trending
import nuvio.composeapp.generated.resources.settings_showcase_sound
import nuvio.composeapp.generated.resources.settings_showcase_sound_description
import nuvio.composeapp.generated.resources.settings_showcase_start
import nuvio.composeapp.generated.resources.settings_showcase_start_action
import nuvio.composeapp.generated.resources.settings_showcase_start_description
import org.jetbrains.compose.resources.stringResource

/**
 * Screensaver: dim after idling, optionally shut the PC down after idling longer. The settings
 * are shared; the timer and the shade themselves are desktop-only (`DesktopScreensaver`).
 */
internal fun LazyListScope.screensaverSettingsContent(
    isTablet: Boolean,
    settings: ScreensaverSettings,
) {
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_screensaver_section_title),
            isTablet = isTablet,
        ) {
            SettingsGroup(
                isTablet = isTablet,
                modifier = Modifier.settingsSearchAnchors(
                    "screensaver-enable",
                    "screensaver-dim-delay",
                    "screensaver-dim-amount",
                    "screensaver-during-playback",
                    "screensaver-playback-dim-delay",
                ),
            ) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_screensaver_enable),
                    description = stringResource(Res.string.settings_screensaver_enable_description),
                    checked = settings.enabled,
                    isTablet = isTablet,
                    onCheckedChange = ScreensaverSettingsRepository::setEnabled,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsDropdownChoiceRow(
                    title = stringResource(Res.string.settings_screensaver_idle_time),
                    description = stringResource(Res.string.settings_screensaver_idle_time_description),
                    options = screensaverDelayOptions(SCREENSAVER_DIM_DELAY_OPTIONS_MINUTES, settings.dimDelayMinutes),
                    selectedValue = settings.dimDelayMinutes,
                    enabled = settings.enabled,
                    isTablet = isTablet,
                    onSelected = ScreensaverSettingsRepository::setDimDelayMinutes,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSliderRow(
                    title = stringResource(Res.string.settings_screensaver_dim_amount),
                    description = stringResource(Res.string.settings_screensaver_dim_amount_description),
                    value = settings.dimPercent,
                    valueText = "${settings.dimPercent}%",
                    valueTextForValue = { "$it%" },
                    valueRange = 10..100,
                    step = 5,
                    enabled = settings.enabled,
                    isTablet = isTablet,
                    onValueChange = ScreensaverSettingsRepository::setDimPercent,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_screensaver_during_playback),
                    description = stringResource(Res.string.settings_screensaver_during_playback_description),
                    checked = settings.activeDuringPlayback,
                    isTablet = isTablet,
                    onCheckedChange = ScreensaverSettingsRepository::setActiveDuringPlayback,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsDropdownChoiceRow(
                    title = stringResource(Res.string.settings_screensaver_playback_idle_time),
                    description = stringResource(Res.string.settings_screensaver_playback_idle_time_description),
                    options = screensaverDelayOptions(SCREENSAVER_PLAYBACK_DIM_DELAY_OPTIONS_MINUTES, settings.playbackDimDelayMinutes),
                    selectedValue = settings.playbackDimDelayMinutes,
                    enabled = settings.enabled && settings.activeDuringPlayback,
                    isTablet = isTablet,
                    onSelected = ScreensaverSettingsRepository::setPlaybackDimDelayMinutes,
                )
            }
        }
    }

    item {
        SettingsSection(
            title = stringResource(Res.string.settings_screensaver_section_showcase),
            isTablet = isTablet,
        ) {
            SettingsGroup(
                isTablet = isTablet,
                modifier = Modifier.settingsSearchAnchors(
                    "showcase-enable",
                    "showcase-delay",
                    "showcase-source",
                    "showcase-sound",
                    "showcase-start",
                ),
            ) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_showcase_enable),
                    description = stringResource(Res.string.settings_showcase_enable_description),
                    checked = settings.showcaseEnabled,
                    isTablet = isTablet,
                    onCheckedChange = ScreensaverSettingsRepository::setShowcaseEnabled,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsDropdownChoiceRow(
                    title = stringResource(Res.string.settings_showcase_idle_time),
                    description = stringResource(Res.string.settings_showcase_idle_time_description),
                    options = screensaverDelayOptions(SHOWCASE_DELAY_OPTIONS_MINUTES, settings.showcaseDelayMinutes),
                    selectedValue = settings.showcaseDelayMinutes,
                    enabled = settings.showcaseEnabled,
                    isTablet = isTablet,
                    onSelected = ScreensaverSettingsRepository::setShowcaseDelayMinutes,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsDropdownChoiceRow(
                    title = stringResource(Res.string.settings_showcase_source),
                    description = stringResource(Res.string.settings_showcase_source_description),
                    options = showcaseSourceOptions(settings.showcaseSource),
                    selectedValue = settings.showcaseSource,
                    isTablet = isTablet,
                    onSelected = ScreensaverSettingsRepository::setShowcaseSource,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_showcase_sound),
                    description = stringResource(Res.string.settings_showcase_sound_description),
                    checked = settings.showcaseSound,
                    isTablet = isTablet,
                    onCheckedChange = ScreensaverSettingsRepository::setShowcaseSound,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsActionRow(
                    title = stringResource(Res.string.settings_showcase_start),
                    description = stringResource(Res.string.settings_showcase_start_description),
                    isTablet = isTablet,
                ) {
                    SettingsGlassButton(
                        text = stringResource(Res.string.settings_showcase_start_action),
                        onClick = { ShowcaseController.start(ShowcaseController.Trigger.Manual) },
                        accent = true,
                    )
                }
            }
        }
    }

    item {
        SettingsSection(
            title = stringResource(Res.string.settings_screensaver_section_shutdown),
            isTablet = isTablet,
        ) {
            SettingsGroup(
                isTablet = isTablet,
                modifier = Modifier.settingsSearchAnchors(
                    "screensaver-shutdown-enable",
                    "screensaver-shutdown-delay",
                    "screensaver-playback-shutdown-delay",
                ),
            ) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_screensaver_shutdown_enable),
                    description = stringResource(Res.string.settings_screensaver_shutdown_enable_description),
                    checked = settings.shutdownEnabled,
                    isTablet = isTablet,
                    onCheckedChange = ScreensaverSettingsRepository::setShutdownEnabled,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsDropdownChoiceRow(
                    title = stringResource(Res.string.settings_screensaver_shutdown_idle_time),
                    description = stringResource(Res.string.settings_screensaver_shutdown_idle_time_description),
                    options = screensaverDelayOptions(SCREENSAVER_SHUTDOWN_DELAY_OPTIONS_MINUTES, settings.shutdownDelayMinutes),
                    selectedValue = settings.shutdownDelayMinutes,
                    enabled = settings.shutdownEnabled,
                    isTablet = isTablet,
                    onSelected = ScreensaverSettingsRepository::setShutdownDelayMinutes,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsDropdownChoiceRow(
                    title = stringResource(Res.string.settings_screensaver_playback_shutdown_idle_time),
                    description = stringResource(Res.string.settings_screensaver_playback_shutdown_idle_time_description),
                    options = screensaverDelayOptions(SCREENSAVER_PLAYBACK_SHUTDOWN_DELAY_OPTIONS_MINUTES, settings.playbackShutdownDelayMinutes),
                    selectedValue = settings.playbackShutdownDelayMinutes,
                    enabled = settings.shutdownEnabled && settings.activeDuringPlayback,
                    isTablet = isTablet,
                    onSelected = ScreensaverSettingsRepository::setPlaybackShutdownDelayMinutes,
                )
            }
        }
    }
}

/**
 * Trending, then every Home row that has films or shows in it. A stored row that is no longer on
 * Home stays listed under its key until another is picked; Showcase falls back to trending for it.
 */
@Composable
private fun showcaseSourceOptions(selected: String): List<SettingsChoiceOption<String>> {
    val home by HomeRepository.uiState.collectAsState()
    val rows = home.sections
        .filter { section -> section.items.any { it.type == "movie" || it.type == "series" } }
        .distinctBy { it.key }
        .map { SettingsChoiceOption(value = it.key, label = it.title) }
    val trending = SettingsChoiceOption(value = SHOWCASE_SOURCE_TRENDING, label = stringResource(Res.string.settings_showcase_source_trending))
    val missing = selected.takeIf { it != SHOWCASE_SOURCE_TRENDING && rows.none { row -> row.value == it } }
        ?.let { SettingsChoiceOption(value = it, label = it) }
    return listOf(trending) + rows + listOfNotNull(missing)
}

/**
 * The offered delays plus whatever is currently stored, so a value from a list that has since
 * changed (the testing entry, once it goes) still shows its own label instead of a blank.
 */
@Composable
private fun screensaverDelayOptions(offered: List<Int>, selected: Int): List<SettingsChoiceOption<Int>> =
    (offered + selected).distinct().sorted().map { minutes ->
        SettingsChoiceOption(value = minutes, label = screensaverDurationLabel(minutes))
    }

@Composable
private fun screensaverDurationLabel(minutes: Int): String = when {
    minutes == 1 -> stringResource(Res.string.settings_screensaver_duration_one_minute_testing)
    minutes < 60 -> stringResource(Res.string.settings_screensaver_duration_minutes, minutes)
    minutes == 60 -> stringResource(Res.string.settings_screensaver_duration_one_hour)
    minutes % 60 == 0 -> stringResource(Res.string.settings_screensaver_duration_hours, minutes / 60)
    else -> stringResource(Res.string.settings_screensaver_duration_hours_minutes, minutes / 60, minutes % 60)
}
