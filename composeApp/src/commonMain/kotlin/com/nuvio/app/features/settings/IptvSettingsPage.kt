package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioModalDialog
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.iptv.IptvAddonCatalogChoice
import com.nuvio.app.features.iptv.IptvAddonClient
import com.nuvio.app.features.iptv.IptvAddonUrls
import com.nuvio.app.features.iptv.IptvBrakeRules
import com.nuvio.app.features.iptv.IptvWeedRules
import com.nuvio.app.features.iptv.IptvDecide
import com.nuvio.app.features.iptv.IptvPlaylist
import com.nuvio.app.features.iptv.IptvPlaylistType
import com.nuvio.app.features.iptv.IptvRefreshPolicy
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.iptv.IptvSettings
import com.nuvio.app.features.iptv.IptvSourceException
import com.nuvio.app.features.iptv.IptvStreamFormat
import com.nuvio.app.features.iptv.IptvTestResult
import com.nuvio.app.features.iptv.StalkerIdentity
import com.nuvio.app.features.iptv.asIptvError
import com.nuvio.app.features.iptv.iptvErrorText
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.iptv_playlist_delete_confirm
import nuvio.composeapp.generated.resources.iptv_hidden_description
import nuvio.composeapp.generated.resources.iptv_hidden_summary
import nuvio.composeapp.generated.resources.iptv_hidden_title
import nuvio.composeapp.generated.resources.iptv_playlist_dialog_add_title
import nuvio.composeapp.generated.resources.iptv_playlist_dialog_edit_title
import nuvio.composeapp.generated.resources.iptv_playlist_device_id
import nuvio.composeapp.generated.resources.iptv_playlist_device_id2
import nuvio.composeapp.generated.resources.iptv_playlist_epg_url
import nuvio.composeapp.generated.resources.iptv_playlist_epg_url_description
import nuvio.composeapp.generated.resources.iptv_playlist_identity_description
import nuvio.composeapp.generated.resources.iptv_playlist_mac
import nuvio.composeapp.generated.resources.iptv_playlist_mac_description
import nuvio.composeapp.generated.resources.iptv_playlist_missing_addon
import nuvio.composeapp.generated.resources.iptv_playlist_missing_fields
import nuvio.composeapp.generated.resources.iptv_playlist_missing_stalker
import nuvio.composeapp.generated.resources.iptv_playlist_missing_url
import nuvio.composeapp.generated.resources.iptv_playlist_name
import nuvio.composeapp.generated.resources.iptv_playlist_name_placeholder
import nuvio.composeapp.generated.resources.iptv_playlist_password
import nuvio.composeapp.generated.resources.iptv_playlist_portal
import nuvio.composeapp.generated.resources.iptv_playlist_portal_description
import nuvio.composeapp.generated.resources.iptv_playlist_serial
import nuvio.composeapp.generated.resources.iptv_playlist_server
import nuvio.composeapp.generated.resources.iptv_playlist_server_description
import nuvio.composeapp.generated.resources.iptv_playlist_signature
import nuvio.composeapp.generated.resources.iptv_playlist_summary_channels
import nuvio.composeapp.generated.resources.iptv_playlist_summary_loading
import nuvio.composeapp.generated.resources.iptv_playlist_summary_not_loaded
import nuvio.composeapp.generated.resources.iptv_playlist_test
import nuvio.composeapp.generated.resources.iptv_playlist_testing
import nuvio.composeapp.generated.resources.iptv_playlist_type
import nuvio.composeapp.generated.resources.iptv_playlist_addon_catalog
import nuvio.composeapp.generated.resources.iptv_playlist_addon_catalog_description
import nuvio.composeapp.generated.resources.iptv_playlist_addon_all_lists
import nuvio.composeapp.generated.resources.iptv_playlist_addon_empty
import nuvio.composeapp.generated.resources.iptv_playlist_addon_missing
import nuvio.composeapp.generated.resources.iptv_playlist_type_addon
import nuvio.composeapp.generated.resources.iptv_playlist_type_m3u
import nuvio.composeapp.generated.resources.iptv_playlist_type_stalker
import nuvio.composeapp.generated.resources.iptv_playlist_type_xtream
import nuvio.composeapp.generated.resources.iptv_playlist_url
import nuvio.composeapp.generated.resources.iptv_playlist_url_description
import nuvio.composeapp.generated.resources.iptv_playlist_username
import nuvio.composeapp.generated.resources.iptv_settings_add_playlist
import nuvio.composeapp.generated.resources.iptv_settings_add_playlist_description
import nuvio.composeapp.generated.resources.iptv_settings_ask_ai
import nuvio.composeapp.generated.resources.iptv_settings_ask_ai_description
import nuvio.composeapp.generated.resources.iptv_settings_brakes
import nuvio.composeapp.generated.resources.iptv_settings_brakes_description
import nuvio.composeapp.generated.resources.iptv_settings_bring_back
import nuvio.composeapp.generated.resources.iptv_settings_bring_back_description
import nuvio.composeapp.generated.resources.iptv_settings_decide
import nuvio.composeapp.generated.resources.iptv_settings_decide_description
import nuvio.composeapp.generated.resources.iptv_settings_departure
import nuvio.composeapp.generated.resources.iptv_settings_departure_description
import nuvio.composeapp.generated.resources.iptv_settings_door_preview
import nuvio.composeapp.generated.resources.iptv_settings_door_preview_description
import nuvio.composeapp.generated.resources.iptv_settings_evening
import nuvio.composeapp.generated.resources.iptv_settings_evening_description
import nuvio.composeapp.generated.resources.iptv_settings_forget_watched
import nuvio.composeapp.generated.resources.iptv_settings_forget_watched_description
import nuvio.composeapp.generated.resources.iptv_settings_home_country
import nuvio.composeapp.generated.resources.iptv_settings_home_country_description
import nuvio.composeapp.generated.resources.iptv_settings_home_country_from_triage
import nuvio.composeapp.generated.resources.iptv_settings_lineup
import nuvio.composeapp.generated.resources.iptv_settings_lineup_description
import nuvio.composeapp.generated.resources.iptv_settings_live_subtitle_words
import nuvio.composeapp.generated.resources.iptv_settings_live_subtitle_words_description
import nuvio.composeapp.generated.resources.iptv_settings_live_subtitles
import nuvio.composeapp.generated.resources.iptv_settings_live_subtitles_description
import nuvio.composeapp.generated.resources.iptv_settings_on_demand
import nuvio.composeapp.generated.resources.iptv_settings_on_demand_description
import nuvio.composeapp.generated.resources.iptv_settings_section_general
import nuvio.composeapp.generated.resources.iptv_settings_show_in_navigation
import nuvio.composeapp.generated.resources.iptv_settings_show_in_navigation_description
import nuvio.composeapp.generated.resources.iptv_settings_weed
import nuvio.composeapp.generated.resources.iptv_settings_weed_description
import nuvio.composeapp.generated.resources.iptv_week_line
import nuvio.composeapp.generated.resources.iptv_settings_format_auto
import nuvio.composeapp.generated.resources.iptv_settings_format_hls
import nuvio.composeapp.generated.resources.iptv_settings_format_ts
import nuvio.composeapp.generated.resources.iptv_settings_intro
import nuvio.composeapp.generated.resources.iptv_settings_preferred_format
import nuvio.composeapp.generated.resources.iptv_settings_direct_hls
import nuvio.composeapp.generated.resources.iptv_settings_direct_hls_description
import nuvio.composeapp.generated.resources.iptv_settings_other_playlists
import nuvio.composeapp.generated.resources.iptv_settings_other_playlists_description
import nuvio.composeapp.generated.resources.iptv_settings_rewind
import nuvio.composeapp.generated.resources.iptv_settings_rewind_description
import nuvio.composeapp.generated.resources.iptv_settings_rewind_minutes
import nuvio.composeapp.generated.resources.iptv_settings_rewind_standard
import nuvio.composeapp.generated.resources.iptv_settings_preferred_format_description
import nuvio.composeapp.generated.resources.iptv_settings_refresh_every_launch
import nuvio.composeapp.generated.resources.iptv_settings_refresh_hours
import nuvio.composeapp.generated.resources.iptv_settings_refresh_interval
import nuvio.composeapp.generated.resources.iptv_settings_refresh_interval_description
import nuvio.composeapp.generated.resources.iptv_settings_refresh_now
import nuvio.composeapp.generated.resources.iptv_settings_refresh_now_description
import nuvio.composeapp.generated.resources.iptv_settings_section_playback
import nuvio.composeapp.generated.resources.iptv_settings_section_playlists
import nuvio.composeapp.generated.resources.iptv_settings_section_updates
import nuvio.composeapp.generated.resources.iptv_test_ok
import nuvio.composeapp.generated.resources.iptv_test_ok_account
import nuvio.composeapp.generated.resources.iptv_test_ok_account_expires
import nuvio.composeapp.generated.resources.iptv_test_ok_channels
import androidx.compose.ui.text.input.KeyboardType
import com.nuvio.app.features.iptv.IptvProxy
import com.nuvio.app.features.iptv.IptvProxyType
import nuvio.composeapp.generated.resources.iptv_settings_section_connection
import nuvio.composeapp.generated.resources.iptv_proxy
import nuvio.composeapp.generated.resources.iptv_proxy_description
import nuvio.composeapp.generated.resources.iptv_proxy_off
import nuvio.composeapp.generated.resources.iptv_proxy_http
import nuvio.composeapp.generated.resources.iptv_proxy_socks
import nuvio.composeapp.generated.resources.iptv_proxy_host
import nuvio.composeapp.generated.resources.iptv_proxy_host_description
import nuvio.composeapp.generated.resources.iptv_proxy_port
import nuvio.composeapp.generated.resources.iptv_proxy_username
import nuvio.composeapp.generated.resources.iptv_proxy_username_description
import nuvio.composeapp.generated.resources.iptv_proxy_password
import org.jetbrains.compose.resources.stringResource

/**
 * Live TV (IPTV) settings: the user's playlists, how often they refresh, and the stream format.
 * Playlists stay on this PC (per profile) because they hold the provider's password.
 */
internal fun LazyListScope.iptvSettingsContent(
    isTablet: Boolean,
) {
    item {
        val settings = rememberIptvSettings()
        SettingsSection(title = stringResource(Res.string.iptv_settings_section_general), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_show_in_navigation),
                    description = stringResource(Res.string.iptv_settings_show_in_navigation_description),
                    checked = settings.tabShown,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-in-navigation")),
                    onCheckedChange = IptvRepository::setTabEnabled,
                )
                // fork:live-tv-decide
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_decide),
                    description = stringResource(Res.string.iptv_settings_decide_description),
                    checked = settings.decide,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-decide")),
                    onCheckedChange = IptvRepository::setDecide,
                )
                // fork:live-tv-polish - the home country for the picks.
                SettingsGroupDivider(isTablet = isTablet)
                SettingsChoiceRow(
                    title = stringResource(Res.string.iptv_settings_home_country),
                    description = stringResource(Res.string.iptv_settings_home_country_description),
                    options = listOf(SettingsChoiceOption<String?>(null, stringResource(Res.string.iptv_settings_home_country_from_triage))) +
                        com.nuvio.app.features.iptv.IptvRegions.HOME_CHOICES.map { SettingsChoiceOption<String?>(it, com.nuvio.app.features.iptv.IptvRegions.countryName(it)) },
                    selectedValue = settings.homeRegion,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-home-region")),
                    onSelected = IptvRepository::setHomeRegion,
                )
                // fork:live-tv-front-door
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_door_preview),
                    description = stringResource(Res.string.iptv_settings_door_preview_description),
                    checked = settings.doorPreview,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-door-preview")),
                    onCheckedChange = IptvRepository::setDoorPreview,
                )
                // fork:live-tv-on-demand
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_on_demand),
                    description = stringResource(Res.string.iptv_settings_on_demand_description),
                    checked = settings.onDemand,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-on-demand")),
                    onCheckedChange = IptvRepository::setOnDemand,
                )
                // fork:live-tv-weed
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_weed),
                    description = stringResource(
                        Res.string.iptv_settings_weed_description,
                        settings.weeds.values.sumOf { IptvWeedRules.dead(it).size },
                    ),
                    checked = settings.weed,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-weed")),
                    onCheckedChange = IptvRepository::setWeed,
                )
                // fork:live-tv-evening
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_evening),
                    description = stringResource(Res.string.iptv_settings_evening_description),
                    checked = settings.evening,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-evening")),
                    onCheckedChange = IptvRepository::setEvening,
                )
                // fork:live-tv-ask-ai
                var askConsentFor by remember { mutableStateOf<AiConsentTarget?>(null) }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_ask_ai),
                    description = stringResource(Res.string.iptv_settings_ask_ai_description),
                    checked = settings.askAi,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-ask-ai")),
                    onCheckedChange = { on ->
                        val ai = com.nuvio.app.features.discover.DiscoverAiSettingsRepository.snapshot()
                        when {
                            !on -> IptvRepository.setAskAi(false)
                            ai.apiKey.isNotBlank() && !ai.consentGiven -> askConsentFor = AiConsentTarget.LiveTvAsk
                            else -> IptvRepository.setAskAi(true)
                        }
                    },
                )
                AiConsentDialog(target = askConsentFor, onDismiss = { askConsentFor = null })
                // fork:live-tv-brakes
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_brakes),
                    description = IptvBrakeRules.week(settings.tally, IptvDecide.nightOf(System.currentTimeMillis())).let { week ->
                        stringResource(
                            Res.string.iptv_settings_brakes_description,
                            stringResource(Res.string.iptv_week_line, IptvBrakeRules.hoursText(week.minutes), week.changes, week.finished),
                        )
                    },
                    checked = settings.brakes,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-brakes")),
                    onCheckedChange = IptvRepository::setBrakes,
                )
                // fork:live-tv-subtitles
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_live_subtitles),
                    description = stringResource(Res.string.iptv_settings_live_subtitles_description),
                    checked = settings.liveSubtitles,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-live-subtitles")),
                    onCheckedChange = IptvRepository::setLiveSubtitles,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_live_subtitle_words),
                    description = stringResource(Res.string.iptv_settings_live_subtitle_words_description),
                    checked = settings.liveSubtitleWords,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-live-subtitle-words")),
                    onCheckedChange = IptvRepository::setLiveSubtitleWords,
                )
                // fork:live-tv-views - the six extra views are always there: the Views chip on Live TV's strip picks one.
                // fork:live-tv-departure
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_departure),
                    description = stringResource(Res.string.iptv_settings_departure_description),
                    checked = settings.departure,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-departure")),
                    onCheckedChange = IptvRepository::setDeparture,
                )
                // fork:live-tv-lineup
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_lineup),
                    description = stringResource(Res.string.iptv_settings_lineup_description),
                    checked = settings.lineupOn,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-lineup")),
                    onCheckedChange = IptvRepository::setLineupOn,
                )
                // fork:live-tv-taste
                if (settings.titles.isNotEmpty()) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.iptv_settings_forget_watched),
                        description = stringResource(Res.string.iptv_settings_forget_watched_description, settings.titles.size),
                        isTablet = isTablet,
                        onClick = IptvRepository::forgetWatched,
                    )
                }
                if (settings.never.values.any { it.isNotEmpty() }) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.iptv_settings_bring_back),
                        description = stringResource(Res.string.iptv_settings_bring_back_description),
                        isTablet = isTablet,
                        onClick = IptvRepository::bringBackAll,
                    )
                }
            }
        }
    }

    item {
        IptvPlaylistsSection(isTablet = isTablet, settings = rememberIptvSettings())
    }

    item {
        val settings = rememberIptvSettings()
        SettingsSection(
            title = stringResource(Res.string.iptv_settings_section_updates),
            isTablet = isTablet,
        ) {
            SettingsGroup(
                isTablet = isTablet,
                modifier = Modifier.settingsSearchAnchors("iptv-refresh-interval", "iptv-refresh-now"),
            ) {
                val everyLaunch = stringResource(Res.string.iptv_settings_refresh_every_launch)
                SettingsChoiceRow(
                    title = stringResource(Res.string.iptv_settings_refresh_interval),
                    description = stringResource(Res.string.iptv_settings_refresh_interval_description),
                    options = IptvRefreshPolicy.OPTIONS.map { hours ->
                        SettingsChoiceOption(
                            value = hours,
                            label = if (hours == 0) everyLaunch else stringResource(Res.string.iptv_settings_refresh_hours, hours),
                        )
                    },
                    selectedValue = settings.refreshHours,
                    isTablet = isTablet,
                    onSelected = IptvRepository::setRefreshHours,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.iptv_settings_refresh_now),
                    description = stringResource(Res.string.iptv_settings_refresh_now_description),
                    enabled = settings.playlists.isNotEmpty(),
                    isTablet = isTablet,
                    onClick = { IptvRepository.refreshAllInBackground(force = true) },
                )
            }
        }
    }

    item {
        val settings = rememberIptvSettings()
        SettingsSection(
            title = stringResource(Res.string.iptv_settings_section_playback),
            isTablet = isTablet,
        ) {
            SettingsGroup(
                isTablet = isTablet,
                modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-preferred-format")),
            ) {
                SettingsChoiceRow(
                    title = stringResource(Res.string.iptv_settings_preferred_format),
                    description = stringResource(Res.string.iptv_settings_preferred_format_description),
                    options = listOf(
                        SettingsChoiceOption<String?>(null, stringResource(Res.string.iptv_settings_format_auto)),
                        SettingsChoiceOption<String?>(IptvStreamFormat.TS, stringResource(Res.string.iptv_settings_format_ts)),
                        SettingsChoiceOption<String?>(IptvStreamFormat.HLS, stringResource(Res.string.iptv_settings_format_hls)),
                    ),
                    selectedValue = settings.preferredFormat,
                    isTablet = isTablet,
                    onSelected = IptvRepository::setPreferredFormat,
                )
                SettingsGroupDivider(isTablet = isTablet)
                val standard = stringResource(Res.string.iptv_settings_rewind_standard)
                SettingsChoiceRow(
                    title = stringResource(Res.string.iptv_settings_rewind),
                    description = stringResource(Res.string.iptv_settings_rewind_description),
                    options = com.nuvio.app.features.iptv.IPTV_REWIND_OPTIONS.map { minutes ->
                        SettingsChoiceOption(
                            value = minutes,
                            label = if (minutes == 0) standard else stringResource(Res.string.iptv_settings_rewind_minutes, minutes),
                        )
                    },
                    selectedValue = settings.rewindMinutes,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-rewind")),
                    onSelected = IptvRepository::setRewindMinutes,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_direct_hls),
                    description = stringResource(Res.string.iptv_settings_direct_hls_description),
                    checked = settings.directHls,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-direct-hls")),
                    onCheckedChange = IptvRepository::setDirectHls,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.iptv_settings_other_playlists),
                    description = stringResource(Res.string.iptv_settings_other_playlists_description),
                    checked = settings.tryOtherPlaylists,
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("iptv-other-playlists")),
                    onCheckedChange = IptvRepository::setTryOtherPlaylists,
                )
            }
        }
    }

    item {
        IptvProxySection(isTablet = isTablet, proxy = rememberIptvSettings().proxy)
    }

    liveScoresSettingsContent(isTablet) // fork:live-scores
}

/**
 * Proxy for IPTV only, for providers the user's ISP blocks. Each field saves on its own, so the
 * rows below the type only appear once a type is chosen.
 */
@Composable
private fun IptvProxySection(isTablet: Boolean, proxy: IptvProxy) {
    SettingsSection(
        title = stringResource(Res.string.iptv_settings_section_connection),
        isTablet = isTablet,
    ) {
        SettingsGroup(
            isTablet = isTablet,
            modifier = Modifier.settingsSearchAnchors("iptv-proxy"),
        ) {
            SettingsChoiceRow(
                title = stringResource(Res.string.iptv_proxy),
                description = stringResource(Res.string.iptv_proxy_description),
                options = listOf(
                    SettingsChoiceOption(IptvProxyType.Off, stringResource(Res.string.iptv_proxy_off)),
                    SettingsChoiceOption(IptvProxyType.Http, stringResource(Res.string.iptv_proxy_http)),
                    SettingsChoiceOption(IptvProxyType.Socks, stringResource(Res.string.iptv_proxy_socks)),
                ),
                selectedValue = proxy.type,
                isTablet = isTablet,
                onSelected = { IptvRepository.setProxy(proxy.copy(type = it)) },
            )
            if (proxy.type == IptvProxyType.Off) return@SettingsGroup
            SettingsGroupDivider(isTablet = isTablet)
            SettingsTextInputRow(
                title = stringResource(Res.string.iptv_proxy_host),
                description = stringResource(Res.string.iptv_proxy_host_description),
                value = proxy.host,
                placeholder = "proxy.example.com",
                isTablet = isTablet,
                onSave = { raw ->
                    // A pasted host:port fills both fields.
                    val (host, port) = IptvProxy.parseHostAndPort(raw)
                    IptvRepository.setProxy(proxy.copy(host = host, port = if (port > 0) port else proxy.port))
                },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsTextInputRow(
                title = stringResource(Res.string.iptv_proxy_port),
                description = "",
                value = proxy.port.takeIf { it > 0 }?.toString().orEmpty(),
                placeholder = if (proxy.type == IptvProxyType.Socks) "1080" else "8080",
                isTablet = isTablet,
                keyboardType = KeyboardType.Number,
                normalize = { it.filter(Char::isDigit) },
                onSave = { raw -> IptvRepository.setProxy(proxy.copy(port = raw.toIntOrNull()?.coerceIn(0, 65535) ?: 0)) },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsTextInputRow(
                title = stringResource(Res.string.iptv_proxy_username),
                description = stringResource(Res.string.iptv_proxy_username_description),
                value = proxy.username,
                placeholder = stringResource(Res.string.iptv_proxy_username),
                isTablet = isTablet,
                onSave = { IptvRepository.setProxy(proxy.copy(username = it)) },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsTextInputRow(
                title = stringResource(Res.string.iptv_proxy_password),
                description = "",
                value = proxy.password,
                placeholder = stringResource(Res.string.iptv_proxy_password),
                isTablet = isTablet,
                secret = true,
                normalize = { it },
                onSave = { IptvRepository.setProxy(proxy.copy(password = it)) },
            )
        }
    }
}

/** The page reads its own state instead of having SettingsScreen thread it through both layouts. */
@Composable
private fun rememberIptvSettings(): IptvSettings {
    remember { IptvRepository.ensureLoaded() }
    val settings by IptvRepository.settings.collectAsStateWithLifecycle()
    return settings
}

/** The playlist list plus the add/edit dialog, which needs composable state of its own. */
@Composable
private fun IptvPlaylistsSection(isTablet: Boolean, settings: IptvSettings) {
    // null = closed; a playlist with a blank id = adding.
    var editing by remember { mutableStateOf<IptvPlaylist?>(null) }
    var hiding by remember { mutableStateOf(false) }

    SettingsSection(
        title = stringResource(Res.string.iptv_settings_section_playlists),
        isTablet = isTablet,
    ) {
        SettingsGroup(
            isTablet = isTablet,
            modifier = Modifier.settingsSearchAnchors("iptv-playlists", "iptv-add-playlist"),
        ) {
            if (settings.playlists.isEmpty()) {
                SettingsSubtext(
                    text = stringResource(Res.string.iptv_settings_intro),
                    isTablet = isTablet,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
                SettingsGroupDivider(isTablet = isTablet)
            }
            settings.playlists.forEach { playlist ->
                IptvPlaylistRow(playlist = playlist, isTablet = isTablet, onClick = { editing = playlist })
                SettingsGroupDivider(isTablet = isTablet)
            }
            // fork:live-tv-hide
            if (settings.playlists.isNotEmpty()) {
                val hiddenGroups = settings.hidden.values.sumOf { it.groups.size }
                val hiddenChannels = settings.hidden.values.sumOf { it.channels.size }
                SettingsNavigationRow(
                    title = stringResource(Res.string.iptv_hidden_title),
                    description = stringResource(Res.string.iptv_hidden_description) +
                        if (hiddenGroups + hiddenChannels > 0) " " + stringResource(Res.string.iptv_hidden_summary, hiddenGroups, hiddenChannels) else "",
                    isTablet = isTablet,
                    modifier = Modifier.settingsScrollAnchor(SettingsScrollAnchor.searchKey("x-iptv-hidden")),
                    onClick = { hiding = true },
                )
                SettingsGroupDivider(isTablet = isTablet)
            }
            SettingsNavigationRow(
                title = stringResource(Res.string.iptv_settings_add_playlist),
                description = stringResource(Res.string.iptv_settings_add_playlist_description),
                isTablet = isTablet,
                onClick = { editing = IptvPlaylist(id = "", type = IptvPlaylistType.Xtream, name = "") },
            )
        }
    }

    if (hiding) IptvHiddenDialog(settings = settings, isTablet = isTablet, onDismiss = { hiding = false })

    editing?.let { playlist ->
        IptvPlaylistDialog(
            initial = playlist,
            isTablet = isTablet,
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun IptvPlaylistRow(playlist: IptvPlaylist, isTablet: Boolean, onClick: () -> Unit) {
    val state by IptvRepository.contentState(playlist.id).collectAsStateWithLifecycle()
    val typeLabel = playlistTypeLabel(playlist.type)
    val where = playlistHost(playlist)?.let { "$typeLabel · $it" } ?: typeLabel
    val content = state.content
    val error = state.error
    val description = when {
        state.loading -> stringResource(Res.string.iptv_playlist_summary_loading, where)
        error != null -> iptvErrorText(error)
        content != null -> stringResource(Res.string.iptv_playlist_summary_channels, where, content.channels.size)
        else -> stringResource(Res.string.iptv_playlist_summary_not_loaded, where)
    }
    SettingsNavigationRow(
        title = playlist.name.ifBlank { where },
        description = description,
        isTablet = isTablet,
        onClick = onClick,
    )
}

@Composable
private fun playlistTypeLabel(type: IptvPlaylistType): String = when (type) {
    IptvPlaylistType.Xtream -> stringResource(Res.string.iptv_playlist_type_xtream)
    IptvPlaylistType.M3u -> stringResource(Res.string.iptv_playlist_type_m3u)
    IptvPlaylistType.Stalker -> stringResource(Res.string.iptv_playlist_type_stalker)
    IptvPlaylistType.Addon -> stringResource(Res.string.iptv_playlist_type_addon)
}

private fun playlistHost(playlist: IptvPlaylist): String? {
    val raw = (if (playlist.type == IptvPlaylistType.M3u || playlist.type == IptvPlaylistType.Addon) playlist.url else playlist.server)?.trim() ?: return null
    val withScheme = if ("://" in raw) raw else "http://$raw"
    return runCatching { URI(withScheme).host }.getOrNull()?.takeIf { it.isNotBlank() }
}

private sealed interface IptvDialogStatus {
    data object Testing : IptvDialogStatus
    data class Tested(val result: IptvTestResult) : IptvDialogStatus
    data class Failed(val error: IptvSourceException) : IptvDialogStatus
    data object MissingFields : IptvDialogStatus
}

@Composable
private fun IptvPlaylistDialog(
    initial: IptvPlaylist,
    isTablet: Boolean,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    val adding = initial.id.isBlank()

    var type by remember { mutableStateOf(initial.type) }
    var name by remember { mutableStateOf(initial.name) }
    var server by remember { mutableStateOf(initial.server.orEmpty()) }
    var username by remember { mutableStateOf(initial.username.orEmpty()) }
    var password by remember { mutableStateOf(initial.password.orEmpty()) }
    var url by remember { mutableStateOf(initial.url.orEmpty()) }
    var epgUrl by remember { mutableStateOf(initial.epgUrl.orEmpty()) }
    var serial by remember { mutableStateOf(initial.serial.orEmpty()) }
    var deviceId by remember { mutableStateOf(initial.deviceId.orEmpty()) }
    var deviceId2 by remember { mutableStateOf(initial.deviceId2.orEmpty()) }
    var signature by remember { mutableStateOf(initial.signature.orEmpty()) }
    var addonType by remember { mutableStateOf(initial.addonType.orEmpty()) }
    var addonCatalog by remember { mutableStateOf(initial.addonCatalog.orEmpty()) }
    // Normally loaded at start-up already; a no-op then.
    LaunchedEffect(Unit) { AddonRepository.initialize() }
    val addonsState by AddonRepository.uiState.collectAsStateWithLifecycle()
    val addonChoices = remember(addonsState.addons) { IptvAddonClient.pickerChoices(addonsState.addons) }
    var status by remember { mutableStateOf<IptvDialogStatus?>(null) }
    var confirmingDelete by remember { mutableStateOf(false) }

    fun pickAddonList(choice: IptvAddonCatalogChoice) {
        // The name follows the pick until the user types one of their own.
        val autoName = name.isBlank() || addonChoices.any { it.listName == name }
        url = choice.addon.manifestUrl
        addonType = choice.storedType
        addonCatalog = choice.storedCatalog
        if (autoName) name = choice.listName
        status = null
    }

    // A new add-on playlist starts on the first list offered, so the picker never shows an empty choice.
    LaunchedEffect(type, addonChoices) {
        if (type == IptvPlaylistType.Addon && addonCatalog.isBlank()) addonChoices.firstOrNull()?.let(::pickAddonList)
    }

    fun draft() = IptvPlaylist(
        id = initial.id,
        type = type,
        name = name,
        // Only the fields of the chosen type are kept, so switching type leaves nothing stale behind.
        server = server.takeIf { type == IptvPlaylistType.Xtream || type == IptvPlaylistType.Stalker },
        username = username.takeIf { type == IptvPlaylistType.Xtream || type == IptvPlaylistType.Stalker },
        password = password.takeIf { type == IptvPlaylistType.Xtream },
        url = url.takeIf { type == IptvPlaylistType.M3u || type == IptvPlaylistType.Addon },
        epgUrl = epgUrl,
        serial = serial.takeIf { type == IptvPlaylistType.Stalker },
        deviceId = deviceId.takeIf { type == IptvPlaylistType.Stalker },
        deviceId2 = deviceId2.takeIf { type == IptvPlaylistType.Stalker },
        signature = signature.takeIf { type == IptvPlaylistType.Stalker },
        addonType = addonType.takeIf { type == IptvPlaylistType.Addon },
        addonCatalog = addonCatalog.takeIf { type == IptvPlaylistType.Addon },
    )

    fun complete(): Boolean = when (type) {
        IptvPlaylistType.Xtream -> server.isNotBlank() && username.isNotBlank() && password.isNotEmpty()
        IptvPlaylistType.M3u -> url.isNotBlank()
        IptvPlaylistType.Stalker -> server.isNotBlank() && StalkerIdentity.normalizeMac(username) != null
        IptvPlaylistType.Addon -> url.isNotBlank() && addonType.isNotBlank() && addonCatalog.isNotBlank()
    }

    val testing = status == IptvDialogStatus.Testing
    val formScroll = rememberScrollState()
    // The message sits under the last field; in the taller Xtream form that is below the fold.
    LaunchedEffect(status) {
        if (status == null) return@LaunchedEffect
        withFrameNanos { } // let the message lay out first, or maxValue is the old bottom
        formScroll.animateScrollTo(formScroll.maxValue)
    }

    NuvioModalDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (adding) Res.string.iptv_playlist_dialog_add_title else Res.string.iptv_playlist_dialog_edit_title),
        maxWidth = 640.dp,
        modifier = Modifier.width(640.dp),
        actions = {
            if (!adding) {
                TextButton(
                    onClick = {
                        if (confirmingDelete) {
                            IptvRepository.removePlaylist(initial.id)
                            onDismiss()
                        } else {
                            confirmingDelete = true
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = tokens.colors.danger),
                ) {
                    Text(stringResource(if (confirmingDelete) Res.string.iptv_playlist_delete_confirm else Res.string.action_delete))
                }
            }
            TextButton(
                enabled = !testing,
                onClick = {
                    if (!complete()) {
                        status = IptvDialogStatus.MissingFields
                        return@TextButton
                    }
                    status = IptvDialogStatus.Testing
                    val toTest = draft()
                    scope.launch {
                        status = try {
                            IptvDialogStatus.Tested(IptvRepository.test(toTest))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            IptvDialogStatus.Failed(e.asIptvError())
                        }
                    }
                },
            ) {
                Text(stringResource(if (testing) Res.string.iptv_playlist_testing else Res.string.iptv_playlist_test))
            }
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
            TextButton(
                onClick = {
                    if (!complete()) {
                        status = IptvDialogStatus.MissingFields
                        return@TextButton
                    }
                    val id = if (adding) {
                        IptvRepository.addPlaylist(draft()).id
                    } else {
                        IptvRepository.updatePlaylist(draft())
                        initial.id
                    }
                    IptvRepository.refreshInBackground(id)
                    onDismiss()
                },
            ) { Text(stringResource(Res.string.action_save)) }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(formScroll)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Three types do not fit a settings row's control, so it takes the dialog's width.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(Res.string.iptv_playlist_type),
                    style = if (isTablet) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    color = settingsRowTitleColor(stringResource(Res.string.iptv_playlist_type)),
                    fontWeight = FontWeight.Medium,
                )
                SettingsSegmentedControl(
                    options = listOf(
                        SettingsChoiceOption(IptvPlaylistType.Xtream, stringResource(Res.string.iptv_playlist_type_xtream)),
                        SettingsChoiceOption(IptvPlaylistType.M3u, stringResource(Res.string.iptv_playlist_type_m3u)),
                        SettingsChoiceOption(IptvPlaylistType.Stalker, stringResource(Res.string.iptv_playlist_type_stalker)),
                        SettingsChoiceOption(IptvPlaylistType.Addon, stringResource(Res.string.iptv_playlist_type_addon)),
                    ),
                    selectedValue = type,
                    enabled = true,
                    isTablet = isTablet,
                    modifier = Modifier.fillMaxWidth(),
                    onSelected = {
                        type = it
                        status = null
                    },
                )
            }
            SettingsTextRow(
                title = stringResource(Res.string.iptv_playlist_name),
                description = null,
                value = name,
                isTablet = isTablet,
                placeholder = stringResource(Res.string.iptv_playlist_name_placeholder),
                onValueChange = { name = it },
            )
            when (type) {
                IptvPlaylistType.Xtream -> {
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_server),
                        description = stringResource(Res.string.iptv_playlist_server_description),
                        value = server,
                        isTablet = isTablet,
                        placeholder = "http://",
                        onValueChange = { server = it; status = null },
                    )
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_username),
                        description = null,
                        value = username,
                        isTablet = isTablet,
                        onValueChange = { username = it; status = null },
                    )
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_password),
                        description = null,
                        value = password,
                        isTablet = isTablet,
                        secret = true,
                        onValueChange = { password = it; status = null },
                    )
                }
                IptvPlaylistType.M3u -> {
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_url),
                        description = stringResource(Res.string.iptv_playlist_url_description),
                        value = url,
                        isTablet = isTablet,
                        placeholder = "https://",
                        onValueChange = { url = it; status = null },
                    )
                }
                IptvPlaylistType.Stalker -> {
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_portal),
                        description = stringResource(Res.string.iptv_playlist_portal_description),
                        value = server,
                        isTablet = isTablet,
                        placeholder = "http://",
                        onValueChange = { server = it; status = null },
                    )
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_mac),
                        description = stringResource(Res.string.iptv_playlist_mac_description),
                        value = username,
                        isTablet = isTablet,
                        placeholder = "00:1A:79:XX:XX:XX",
                        onValueChange = { username = it; status = null },
                    )
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_serial),
                        description = stringResource(Res.string.iptv_playlist_identity_description),
                        value = serial,
                        isTablet = isTablet,
                        onValueChange = { serial = it; status = null },
                    )
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_device_id),
                        description = null,
                        value = deviceId,
                        isTablet = isTablet,
                        onValueChange = { deviceId = it; status = null },
                    )
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_device_id2),
                        description = null,
                        value = deviceId2,
                        isTablet = isTablet,
                        onValueChange = { deviceId2 = it; status = null },
                    )
                    SettingsTextRow(
                        title = stringResource(Res.string.iptv_playlist_signature),
                        description = null,
                        value = signature,
                        isTablet = isTablet,
                        onValueChange = { signature = it; status = null },
                    )
                }
                IptvPlaylistType.Addon -> {
                    val selectedKey = IptvAddonUrls.choiceKey(url, addonType, addonCatalog)
                    // A saved playlist whose add-on is now off or uninstalled keeps its list as a choice of its own,
                    // so editing it neither blanks the picker nor quietly moves it to another add-on.
                    val missing = addonCatalog.isNotBlank() && addonChoices.none { it.key == selectedKey }
                    val allListsLabel = stringResource(Res.string.iptv_playlist_addon_all_lists)
                    val options = addonChoices.map { choice ->
                        val label = if (choice.allLists) allListsLabel else choice.listName
                        SettingsChoiceOption(choice.key, "$label (${choice.addonName})")
                    } + if (missing) {
                        val stored = if (addonCatalog == IptvAddonUrls.ALL_LISTS) allListsLabel else addonCatalog
                        listOf(SettingsChoiceOption(selectedKey, stringResource(Res.string.iptv_playlist_addon_missing, stored)))
                    } else {
                        emptyList()
                    }
                    if (addonChoices.isEmpty()) {
                        SettingsSubtext(
                            text = stringResource(Res.string.iptv_playlist_addon_empty),
                            isTablet = isTablet,
                            modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 8.dp),
                        )
                    }
                    if (options.isNotEmpty()) {
                        // Always the dropdown: SettingsChoiceRow turns two options into a half-width segmented
                        // control, too narrow for "Live Channels (Pengu Play)".
                        SettingsDropdownChoiceRow(
                            title = stringResource(Res.string.iptv_playlist_addon_catalog),
                            description = stringResource(Res.string.iptv_playlist_addon_catalog_description),
                            options = options,
                            selectedValue = selectedKey,
                            isTablet = isTablet,
                            onSelected = { key ->
                                addonChoices.firstOrNull { it.key == key }?.let(::pickAddonList)
                            },
                        )
                    }
                }
            }
            SettingsTextRow(
                title = stringResource(Res.string.iptv_playlist_epg_url),
                description = stringResource(Res.string.iptv_playlist_epg_url_description),
                value = epgUrl,
                isTablet = isTablet,
                placeholder = "https://",
                onValueChange = { epgUrl = it },
            )
            status?.let { current ->
                val (text, isError) = when (current) {
                    IptvDialogStatus.Testing -> stringResource(Res.string.iptv_playlist_testing) to false
                    IptvDialogStatus.MissingFields -> stringResource(
                        when (type) {
                            IptvPlaylistType.Xtream -> Res.string.iptv_playlist_missing_fields
                            IptvPlaylistType.M3u -> Res.string.iptv_playlist_missing_url
                            IptvPlaylistType.Stalker -> Res.string.iptv_playlist_missing_stalker
                            IptvPlaylistType.Addon -> Res.string.iptv_playlist_missing_addon
                        },
                    ) to true
                    is IptvDialogStatus.Failed -> iptvErrorText(current.error) to true
                    is IptvDialogStatus.Tested -> testResultText(current.result) to false
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) tokens.colors.danger else tokens.colors.textMuted,
                    modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun testResultText(result: IptvTestResult): String {
    result.channelCount?.let { return stringResource(Res.string.iptv_test_ok_channels, it) }
    val account = result.account ?: return stringResource(Res.string.iptv_test_ok)
    val status = account.status ?: "Active"
    val connections = account.maxConnections ?: return stringResource(Res.string.iptv_test_ok)
    val expires = account.expiresAtSeconds?.let {
        // Localised formats need locale data a native-image build may not carry; ISO is a fine fallback.
        val date = Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault())
        runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date) }
            .getOrElse { DateTimeFormatter.ISO_LOCAL_DATE.format(date) }
    }
    return if (expires != null) {
        stringResource(Res.string.iptv_test_ok_account_expires, status, connections, expires)
    } else {
        stringResource(Res.string.iptv_test_ok_account, status, connections)
    }
}
