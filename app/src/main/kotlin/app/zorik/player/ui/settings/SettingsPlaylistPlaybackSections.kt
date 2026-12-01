package app.zorik.player.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.core.settings.BufferSize
import app.zorik.player.core.settings.ChannelLayout
import app.zorik.player.core.settings.IconDisplayMode
import app.zorik.player.core.settings.ListDensity
import app.zorik.player.playlist.PlaylistUiState
import app.zorik.player.playlist.groupDisplayKey
import app.zorik.player.premium.Feature
import app.zorik.player.settings.CacheKind
import app.zorik.player.settings.SettingsUiState
import app.zorik.player.ui.channels.labelRes
import app.zorik.player.ui.components.SegmentedControl
import app.zorik.player.ui.premium.LocalFeatureGate
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.CaptionSemibold
import app.zorik.player.ui.theme.CardTitle
import app.zorik.player.ui.theme.RadiusItem
import app.zorik.player.ui.theme.UaTheme
import app.zorik.player.ui.theme.raisedSurface

internal data class PlaybackDisplayActions(
    val onIconDisplayModeSelected: (IconDisplayMode) -> Unit,
    val onListDensitySelected: (ListDensity) -> Unit,
    val onChannelLayoutSelected: (ChannelLayout) -> Unit,
    val onIconWifiOnlyChanged: (Boolean) -> Unit,
)

internal data class PlaybackBehaviorActions(
    val onBufferSizeSelected: (BufferSize) -> Unit,
    val onWrapAroundChanged: (Boolean) -> Unit,
    val onAutoSkipChanged: (Boolean) -> Unit,
)

internal data class IconSourceActions(
    val onAdd: (String) -> Unit,
    val onRemove: (String) -> Unit,
    val onDismissError: () -> Unit,
)

@Composable
internal fun PlaylistSettingsSection(
    playlistState: PlaylistUiState,
    hiddenGroupKeys: Set<String>,
    onOpenAddPlaylist: () -> Unit,
    onRestoreGroup: (String) -> Unit,
) {
    val gate = LocalFeatureGate.current
    SettingsSection(title = stringResource(R.string.settings_section_playlist), icon = AppIcons.Channels) {
        // An empty first install has no active source. Rendering the fallback name here used to
        // contradict Home and Channels, which correctly said there was no playlist at all.
        if (playlistState.hasChannels) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .raisedSurface(
                        RoundedCornerShape(RadiusItem),
                        UaTheme.palette.surface1,
                        edgeColor = UaTheme.palette.hairline,
                        shadow = true,
                    )
                    .padding(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.home_active_playlist_label),
                    style = CaptionSemibold,
                    color = UaTheme.palette.labelSecondary,
                )
                Text(
                    text = playlistState.displayName ?: stringResource(R.string.playlist_unnamed),
                    style = CardTitle,
                    color = UaTheme.palette.labelPrimary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        val addPlaylist = if (playlistState.hasChannels) {
            gate.guard(Feature.MULTI_PLAYLIST, onOpenAddPlaylist)
        } else {
            onOpenAddPlaylist
        }
        PlaylistActionRow(
            label = stringResource(R.string.home_add_playlist_button),
            icon = AppIcons.Plus,
            onClick = addPlaylist,
            modifier = if (playlistState.hasChannels) Modifier.padding(top = 12.dp) else Modifier,
        )
        HiddenGroupsControl(playlistState, hiddenGroupKeys, onRestoreGroup)
    }
}

@Composable
private fun HiddenGroupsControl(
    playlistState: PlaylistUiState,
    hiddenGroupKeys: Set<String>,
    onRestoreGroup: (String) -> Unit,
) {
    if (hiddenGroupKeys.isEmpty()) return
    var showHiddenGroups by rememberSaveable { mutableStateOf(false) }
    PlaylistActionRow(
        label = stringResource(R.string.settings_hidden_groups, hiddenGroupKeys.size),
        icon = AppIcons.Channels,
        onClick = { showHiddenGroups = true },
        modifier = Modifier.padding(top = 8.dp),
    )
    if (showHiddenGroups) {
        HiddenGroupsSheet(
            groups = playlistState.groups.filter { groupDisplayKey(it.group) in hiddenGroupKeys },
            onRestore = onRestoreGroup,
            onDismiss = { showHiddenGroups = false },
        )
    }
}

@Composable
internal fun DisplaySettingsSection(
    settingsState: SettingsUiState,
    iconWifiOnly: Boolean,
    displayActions: PlaybackDisplayActions,
    iconSourceActions: IconSourceActions,
) {
    val gate = LocalFeatureGate.current
    SettingsSection(title = stringResource(R.string.settings_visual_section), icon = AppIcons.Image) {
        SegmentedRow(stringResource(R.string.settings_detail_level_label), AppIcons.Image) {
            SegmentedControl(
                options = List(DETAIL_LEVEL_PRESETS.size) { stringResource(detailLevelLabelRes(it)) },
                selectedIndex = detailLevelIndex(settingsState.iconDisplayMode),
                onSelected = { index ->
                    val (mode, density) = DETAIL_LEVEL_PRESETS[index]
                    displayActions.onIconDisplayModeSelected(mode)
                    displayActions.onListDensitySelected(density)
                },
            )
        }
        Text(
            text = stringResource(R.string.settings_detail_level_hint),
            style = Caption,
            color = UaTheme.palette.labelSecondary,
        )
        if (settingsState.iconDisplayModeIsAutomatic) {
            Text(
                text = stringResource(R.string.settings_icon_display_mode_tier_default_hint),
                style = Caption,
                color = UaTheme.palette.labelSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        SwitchRow(
            stringResource(R.string.settings_icon_wifi_only_label),
            iconWifiOnly,
            displayActions.onIconWifiOnlyChanged,
        )
        SegmentedRow(stringResource(R.string.settings_channel_layout_label), AppIcons.GridView) {
            SegmentedControl(
                options = ChannelLayout.entries.map { stringResource(it.labelRes()) },
                selectedIndex = ChannelLayout.entries.indexOf(settingsState.channelLayout),
                onSelected = { displayActions.onChannelLayoutSelected(ChannelLayout.entries[it]) },
            )
        }
        IconSourcesSection(
            customSources = settingsState.customIconSources,
            addError = settingsState.iconSourceAddError,
            onAddSource = { url -> gate.guard(Feature.CUSTOM_ICON_SOURCES) { iconSourceActions.onAdd(url) }() },
            onRemoveSource = iconSourceActions.onRemove,
            onDismissError = iconSourceActions.onDismissError,
        )
    }
}

@Composable
internal fun PlaybackSettingsSection(
    settingsState: SettingsUiState,
    behaviorActions: PlaybackBehaviorActions,
    onOpenBatteryOptimizationHint: () -> Unit,
) {
    Column {
        SegmentedRow(stringResource(R.string.settings_buffer_size_label), AppIcons.Storage) {
            SegmentedControl(
                options = BufferSize.entries.map { stringResource(it.labelRes()) },
                selectedIndex = BufferSize.entries.indexOf(settingsState.bufferSize),
                onSelected = { behaviorActions.onBufferSizeSelected(BufferSize.entries[it]) },
            )
        }
        SwitchRow(
            stringResource(R.string.settings_wrap_around_label),
            settingsState.wrapAroundEnabled,
            behaviorActions.onWrapAroundChanged,
        )
        SwitchRow(
            stringResource(R.string.settings_auto_skip_label),
            settingsState.autoSkipDeadEnabled,
            behaviorActions.onAutoSkipChanged,
        )
        BatteryOptimizationRow(onOpenBatteryOptimizationHint)
    }
}

@Composable
internal fun CacheSettingsSection(settingsState: SettingsUiState, onClearCache: (CacheKind) -> Unit) {
    SettingsSection(title = stringResource(R.string.settings_section_cache), icon = AppIcons.Storage) {
        CacheRow(R.string.cache_playlist_label, settingsState.cacheSizes.playlistBytes) {
            onClearCache(CacheKind.PLAYLIST)
        }
        CacheRow(R.string.cache_epg_label, settingsState.cacheSizes.epgBytes) {
            onClearCache(CacheKind.EPG)
        }
        CacheRow(R.string.cache_icons_label, settingsState.cacheSizes.iconCacheBytes) {
            onClearCache(CacheKind.ICONS)
        }
        CacheRow(R.string.cache_coil_label, settingsState.cacheSizes.coilCacheBytes) {
            onClearCache(CacheKind.COIL)
        }
    }
}

private val DETAIL_LEVEL_PRESETS: List<Pair<IconDisplayMode, ListDensity>> = listOf(
    IconDisplayMode.CACHE to ListDensity.FULL,
    IconDisplayMode.CACHE_LIMITED to ListDensity.SIMPLE,
    IconDisplayMode.PLACEHOLDERS to ListDensity.MINIMAL,
)

private fun detailLevelIndex(iconDisplayMode: IconDisplayMode): Int = when (iconDisplayMode) {
    IconDisplayMode.CACHE -> 0
    IconDisplayMode.CACHE_LIMITED -> 1
    IconDisplayMode.PLACEHOLDERS -> 2
}

private fun detailLevelLabelRes(index: Int): Int = when (index) {
    0 -> R.string.settings_detail_level_full
    1 -> R.string.settings_detail_level_balanced
    else -> R.string.settings_detail_level_data_saver
}

private fun BufferSize.labelRes(): Int = when (this) {
    BufferSize.SMALL -> R.string.buffer_size_small
    BufferSize.MEDIUM -> R.string.buffer_size_medium
    BufferSize.LARGE -> R.string.buffer_size_large
}
