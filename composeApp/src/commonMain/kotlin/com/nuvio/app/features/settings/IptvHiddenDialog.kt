package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioModalDialog
import com.nuvio.app.features.iptv.IptvPlaylistContent
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.iptv.IptvSettings
import com.nuvio.app.features.iptv.iptvErrorText
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.iptv_category_other
import nuvio.composeapp.generated.resources.iptv_hidden_channels
import nuvio.composeapp.generated.resources.iptv_hidden_filter
import nuvio.composeapp.generated.resources.iptv_hidden_group_channels
import nuvio.composeapp.generated.resources.iptv_hidden_group_gone
import nuvio.composeapp.generated.resources.iptv_hidden_groups
import nuvio.composeapp.generated.resources.iptv_hidden_loading
import nuvio.composeapp.generated.resources.iptv_hidden_playlist
import nuvio.composeapp.generated.resources.iptv_hidden_title
import org.jetbrains.compose.resources.stringResource

/*
 * fork:live-tv-hide - Settings > Live TV > Hidden groups and channels: every group of a playlist with a switch
 * (off = hidden from all of Live TV), then the single channels hidden from a channel's menu, to show them again.
 */
@Composable
internal fun IptvHiddenDialog(settings: IptvSettings, isTablet: Boolean, onDismiss: () -> Unit) {
    val playlists = settings.playlists
    if (playlists.isEmpty()) {
        // Not during composition: the caller's state change belongs in an effect.
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    var playlistId by remember { mutableStateOf(settings.lastPlaylistId?.takeIf { id -> playlists.any { it.id == id } } ?: playlists.first().id) }
    var filter by remember { mutableStateOf("") }
    val state by remember(playlistId) { IptvRepository.contentState(playlistId) }.collectAsStateWithLifecycle()
    // The list comes from the disk cache when Live TV has not loaded it. A playlist that was just
    // added or edited has none yet: then it is downloaded here, or the dialog would wait forever.
    LaunchedEffect(playlistId) {
        if (IptvRepository.contentForBackgroundUse(playlistId) == null) IptvRepository.refresh(playlistId)
    }
    // Off the Live TV tab, a list loaded for this dialog is released again a while later.
    DisposableEffect(Unit) { onDispose { IptvRepository.scheduleIdleEvictionIfOffTab() } }

    val hidden = settings.hidden[playlistId]
    val other = stringResource(Res.string.iptv_category_other)
    val groups = remember(playlistId, state.content, hidden) { IptvRepository.groupsForHiding(playlistId) }
    val shownGroups = remember(groups, filter, other) {
        val needle = filter.trim()
        if (needle.isEmpty()) groups else groups.filter { label(it.id, it.name, other).contains(needle, ignoreCase = true) }
    }
    val hiddenChannels = hidden?.channels.orEmpty().entries.sortedBy { it.value.lowercase() }

    NuvioModalDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.iptv_hidden_title),
        maxWidth = 640.dp,
        modifier = Modifier.width(640.dp),
        actions = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_done)) } },
    ) {
        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
            if (playlists.size > 1) {
                item(key = "playlist") {
                    SettingsChoiceRow(
                        title = stringResource(Res.string.iptv_hidden_playlist),
                        description = null,
                        options = playlists.map { SettingsChoiceOption(it.id, it.name.ifBlank { it.type.name }) },
                        selectedValue = playlistId,
                        isTablet = isTablet,
                        onSelected = {
                            playlistId = it
                            filter = ""
                        },
                    )
                }
            }
            if (hiddenChannels.isNotEmpty()) {
                item(key = "channels-head") {
                    SettingsSubtext(
                        text = stringResource(Res.string.iptv_hidden_channels),
                        isTablet = isTablet,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(hiddenChannels, key = { "channel:${it.key}" }) { (key, name) ->
                    SettingsSwitchRow(
                        title = name.ifBlank { key },
                        checked = false,
                        isTablet = isTablet,
                        onCheckedChange = { show -> if (show) IptvRepository.showChannel(playlistId, key) },
                    )
                }
            }
            item(key = "groups-head") {
                SettingsSubtext(
                    text = stringResource(Res.string.iptv_hidden_groups),
                    isTablet = isTablet,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item(key = "filter") {
                SettingsTextRow(
                    title = stringResource(Res.string.iptv_hidden_filter),
                    description = null,
                    value = filter,
                    isTablet = isTablet,
                    placeholder = stringResource(Res.string.iptv_hidden_filter),
                    onValueChange = { filter = it },
                )
            }
            if (state.content == null) {
                item(key = "loading") {
                    val error = state.error
                    SettingsSubtext(
                        text = if (error != null && !state.loading) {
                            iptvErrorText(error)
                        } else {
                            stringResource(Res.string.iptv_hidden_loading)
                        },
                        isTablet = isTablet,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            items(shownGroups, key = { "group:${it.id}" }) { group ->
                SettingsSwitchRow(
                    title = label(group.id, group.name, other),
                    description = group.channels?.let { stringResource(Res.string.iptv_hidden_group_channels, it) }
                        ?: stringResource(Res.string.iptv_hidden_group_gone),
                    checked = !group.hidden,
                    isTablet = isTablet,
                    onCheckedChange = { show ->
                        if (show) IptvRepository.showGroup(playlistId, group.id) else IptvRepository.hideGroup(playlistId, group.id, group.name)
                    },
                )
            }
        }
    }
}

private fun label(id: String, name: String, other: String): String =
    if (id == IptvPlaylistContent.OTHER_CATEGORY) other else name
