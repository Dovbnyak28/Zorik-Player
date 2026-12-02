package app.zorik.player.ui.channels

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.ads.AdPlacement
import app.zorik.player.ui.ads.BannerAdSlot
import app.zorik.player.core.settings.ChannelLayout
import app.zorik.player.core.settings.ListDensity
import app.zorik.player.epg.EpgUiState
import app.zorik.player.icons.IconPrefetchUiState
import app.zorik.player.playlist.ChannelGroup
import app.zorik.player.playlist.groupDisplayKey
import app.zorik.player.playlist.GroupedChannels
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.playlist.PlaylistError
import app.zorik.player.playlist.PlaylistUiState
import app.zorik.player.ui.epg.EpgGuideSheet
import app.zorik.player.ui.playlist.asUserMessage
import app.zorik.player.ui.components.EmptyState
import app.zorik.player.ui.components.IconTierBanner
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.ScreenHPadding
import app.zorik.player.ui.theme.GapM
import java.io.File
import java.util.IdentityHashMap

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelsScreen(
    playlistState: PlaylistUiState,
    onChannelSelected: (channels: List<M3uChannel>, startIndex: Int) -> Unit,
    epgState: EpgUiState,
    iconPrefetchState: IconPrefetchUiState,
    resolveIcon: suspend (M3uChannel) -> File?,
    density: ListDensity,
    layout: ChannelLayout,
    onChannelLayoutSelected: (ChannelLayout) -> Unit,
    isFavorite: (M3uChannel) -> Boolean,
    onToggleFavorite: (M3uChannel) -> Unit,
    isChannelLocked: (M3uChannel) -> Boolean,
    onLockChannel: (M3uChannel) -> Unit,
    onUnlockChannel: (M3uChannel) -> Unit,
    onRefreshPlaylist: () -> Unit,
    showIconTierBanner: Boolean,
    onEnableIcons: () -> Unit,
    onDismissIconTierBanner: () -> Unit,
    pinnedGroupKeys: Set<String>,
    hiddenGroupKeys: Set<String>,
    onPinGroup: (String) -> Unit,
    onHideGroup: (String) -> Unit,
    onClearGroupOverride: (String) -> Unit,
    onOpenAddPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    requestedGroupKey: String? = null,
    onGroupRequestHandled: () -> Unit = {},
) {
    val flatChannels = playlistState.channels
    val openChannel = rememberChannelOpener(flatChannels, onChannelSelected)
    var guideChannel by remember { mutableStateOf<M3uChannel?>(null) }
    // Long-press target for ChannelActionsSheet (Guide/Favorite/Lock) - separate from guideChannel,
    // which only opens once the sheet's "Guide" row is tapped.
    var channelActionsFor by remember { mutableStateOf<M3uChannel?>(null) }

    // Pack removal retires displayed files; completed downloads retry previously empty rows.
    val iconRefreshKey: Any = iconPrefetchState.refreshKey

    // Landing on a groups overview (like the rest of the bottom-nav tabs, this is per-tab UI state,
    // not app state - it deliberately resets to the overview on process death, unlike the playlist
    // itself). Storing the group's stable key (not the GroupedChannels/ChannelGroup value) keeps
    // this Saveable and lets the open group re-resolve against a reloaded playlist.
    var openGroupKey by rememberSaveable { mutableStateOf<String?>(null) }
    GroupRequestEffect(requestedGroupKey, { openGroupKey = it }, onGroupRequestHandled)

    // Lives here, above the overview/single-group switch below, so that opening a group does not
    // take the overview's scroll position with it - see GroupsOverviewGrid's `gridState`.
    val overviewGridState = rememberLazyGridState()
    val openGroup = remember(playlistState.groups, openGroupKey) {
        openGroupKey?.let { key -> playlistState.groups.firstOrNull { groupDisplayKey(it.group) == key } }
    }
    if (openGroupKey != null && openGroup == null) {
        openGroupKey = null
    }
    if (openGroup != null) {
        BackHandler { openGroupKey = null }
    }

    Column(modifier = modifier.fillMaxSize().padding(horizontal = ScreenHPadding)) {
        if (showIconTierBanner) {
            IconTierBanner(
                onEnableIcons = onEnableIcons,
                onDismiss = onDismissIconTierBanner,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }

        if (iconPrefetchState.isRunning) {
            val progress = if (iconPrefetchState.total > 0) {
                iconPrefetchState.completed.toFloat() / iconPrefetchState.total
            } else {
                0f
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }

        val content: @Composable (Modifier) -> Unit = { contentModifier ->
            ChannelsContent(
                modifier = contentModifier,
                playlistState = playlistState,
                openGroup = openGroup,
                overviewGridState = overviewGridState,
                epgState = epgState,
                iconRefreshKey = iconRefreshKey,
                resolveIcon = resolveIcon,
                density = density,
                layout = layout,
                onChannelLayoutSelected = onChannelLayoutSelected,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
                isChannelLocked = isChannelLocked,
                onOpenGroup = { openGroupKey = groupDisplayKey(it.group) },
                onCloseGroup = { openGroupKey = null },
                onOpenChannel = openChannel,
                onLongPressChannel = { channelActionsFor = it },
                onGuide = { guideChannel = it },
                pinnedGroupKeys = pinnedGroupKeys,
                hiddenGroupKeys = hiddenGroupKeys,
                onPinGroup = onPinGroup,
                onHideGroup = onHideGroup,
                onClearGroupOverride = onClearGroupOverride,
                onOpenAddPlaylist = onOpenAddPlaylist,
                onRefreshPlaylist = onRefreshPlaylist,
            )
        }

        // Only a URL-sourced playlist has anything to pull-to-refresh from; a file import would
        // just spin and settle back with nothing having happened, which reads as broken.
        if (playlistState.sourceUrl != null) {
            PullToRefreshBox(
                isRefreshing = playlistState.isLoading && playlistState.hasChannels,
                onRefresh = onRefreshPlaylist,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                content(Modifier)
            }
        } else {
            content(Modifier.weight(1f).fillMaxWidth())
        }
        if (playlistState.hasChannels) BannerAdSlot(AdPlacement.CHANNELS_BANNER,
            Modifier.fillMaxWidth().padding(vertical = GapM))
    }

    guideChannel?.let { channel ->
        EpgGuideSheet(
            channel = channel,
            epgData = epgState.data,
            isLoading = epgState.isLoading,
            hasError = epgState.hasError,
            nowMillis = epgState.nowMillis,
            onDismiss = { guideChannel = null },
        )
    }

    channelActionsFor?.let { channel ->
        ChannelActionsSheet(
            channelName = channel.displayName,
            isFavorite = isFavorite(channel),
            isLocked = isChannelLocked(channel),
            onOpenGuide = { guideChannel = channel },
            onToggleFavorite = { onToggleFavorite(channel) },
            onToggleLock = {
                if (isChannelLocked(channel)) onUnlockChannel(channel) else onLockChannel(channel)
            },
            onDismiss = { channelActionsFor = null },
        )
    }
}

@Composable
private fun GroupRequestEffect(key: String?, onOpen: (String) -> Unit, onHandled: () -> Unit) {
    LaunchedEffect(key) {
        key?.let { onOpen(it); onHandled() }
    }
}

/** Groups and search retain the original channel objects. Identity preserves distinct entries
 * sharing a URL (including different request headers) without a linear scan on every tap. */
@Composable
private fun rememberChannelOpener(
    flatChannels: List<M3uChannel>,
    onChannelSelected: (channels: List<M3uChannel>, startIndex: Int) -> Unit,
): (M3uChannel) -> Unit {
    val indices = remember(flatChannels) {
        IdentityHashMap<M3uChannel, Int>(flatChannels.size).apply {
            flatChannels.forEachIndexed { index, channel -> putIfAbsent(channel, index) }
        }
    }
    return remember(flatChannels, indices, onChannelSelected) {
        { channel -> indices[channel]?.let { onChannelSelected(flatChannels, it) } }
    }
}

@Composable
private fun ChannelsContent(
    playlistState: PlaylistUiState,
    openGroup: GroupedChannels?,
    overviewGridState: LazyGridState,
    epgState: EpgUiState,
    iconRefreshKey: Any,
    resolveIcon: suspend (M3uChannel) -> File?,
    density: ListDensity,
    layout: ChannelLayout,
    onChannelLayoutSelected: (ChannelLayout) -> Unit,
    isFavorite: (M3uChannel) -> Boolean,
    onToggleFavorite: (M3uChannel) -> Unit,
    isChannelLocked: (M3uChannel) -> Boolean,
    onOpenGroup: (GroupedChannels) -> Unit,
    onCloseGroup: () -> Unit,
    onOpenChannel: (M3uChannel) -> Unit,
    onLongPressChannel: (M3uChannel) -> Unit,
    onGuide: (M3uChannel) -> Unit,
    pinnedGroupKeys: Set<String>,
    hiddenGroupKeys: Set<String>,
    onPinGroup: (String) -> Unit,
    onHideGroup: (String) -> Unit,
    onClearGroupOverride: (String) -> Unit,
    onOpenAddPlaylist: () -> Unit,
    onRefreshPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val categoryState = rememberSaveableStateHolder()
    Box(modifier = modifier.fillMaxSize()) {
        when {
            // hasChannels wins over both isLoading and error: a reload in progress or one that
            // just failed must not hide channels already on screen - see applyPlaylistOutcome/
            // PlaylistOutcomeReducer, which deliberately preserve them for exactly this reason.
            playlistState.hasChannels -> {
                val group = openGroup
                if (group == null) {
                    categoryState.SaveableStateProvider("overview") {
                    GroupsOverviewGrid(
                        groups = playlistState.groups,
                        gridState = overviewGridState,
                        layout = layout,
                        onLayoutChange = onChannelLayoutSelected,
                        onGroupClick = onOpenGroup,
                        iconRefreshKey = iconRefreshKey,
                        resolveIcon = resolveIcon,
                        isFavorite = isFavorite,
                        onToggleFavorite = onToggleFavorite,
                        onChannelClick = onOpenChannel,
                        onGuide = onGuide,
                        epgState = epgState,
                        pinnedGroupKeys = pinnedGroupKeys,
                        hiddenGroupKeys = hiddenGroupKeys,
                        onPinGroup = onPinGroup,
                        onHideGroup = onHideGroup,
                        onClearGroupOverride = onClearGroupOverride,
                    )
                    }
                } else {
                    categoryState.SaveableStateProvider(groupDisplayKey(group.group)) {
                    SingleGroupChannelList(
                        grouped = group,
                        epgState = epgState,
                        iconRefreshKey = iconRefreshKey,
                        resolveIcon = resolveIcon,
                        density = density,
                        layout = layout,
                        onLayoutChange = onChannelLayoutSelected,
                        isFavorite = isFavorite,
                        onToggleFavorite = onToggleFavorite,
                        isLocked = isChannelLocked,
                        onBack = onCloseGroup,
                        onChannelClick = onOpenChannel,
                        onLongPressChannel = onLongPressChannel,
                        onGuide = onGuide,
                        categoryStrip = {
                            CinemaCategoryStrip(playlistState.groups, group.group, pinnedGroupKeys,
                                hiddenGroupKeys, onOpenGroup)
                        },
                    )
                    }
                }
            }
            // A skeleton, not a spinner: this branch only runs on a *first* load (hasChannels wins
            // above), which is exactly when the user has no idea what is about to appear.
            playlistState.isLoading -> GroupsSkeletonGrid(layout = layout)
            playlistState.error != null -> ErrorState(
                error = playlistState.error,
                retryExistingSource = playlistState.canRetryLoading,
                onRetry = if (playlistState.canRetryLoading) onRefreshPlaylist else onOpenAddPlaylist,
            )
            // No playlist loaded at all - unlike ErrorState (a load that failed) or the search's
            // NoSearchResults (a query with no matches), this dead end has no action button here:
            // that lives on Home (see HomeScreen's own empty state) rather than being duplicated.
            else -> EmptyState(
                icon = AppIcons.Channels,
                title = stringResource(R.string.channels_empty_message),
                subtitle = stringResource(R.string.channels_empty_subtitle),
                primaryActionLabel = stringResource(R.string.home_add_playlist_button),
                onPrimaryAction = onOpenAddPlaylist,
            )
        }
    }
}

@Composable
private fun ErrorState(error: PlaylistError, retryExistingSource: Boolean, onRetry: () -> Unit) {
    val message = error.asUserMessage()
    EmptyState(
        icon = AppIcons.HelpCircle,
        title = message,
        subtitle = stringResource(R.string.channels_error_subtitle),
        primaryActionLabel = stringResource(
            if (retryExistingSource) R.string.common_retry else R.string.home_add_playlist_button,
        ),
        onPrimaryAction = onRetry,
    )
}


/** Shared with SettingsScreen's hidden-groups list - not just ChannelsScreen's own use. */
@Composable
internal fun groupLabel(group: ChannelGroup): String = when (group) {
    is ChannelGroup.Known -> stringResource(group.labelRes())
    is ChannelGroup.Custom -> group.rawTitle
    ChannelGroup.Ungrouped -> stringResource(R.string.group_ungrouped)
}

private fun ChannelGroup.Known.labelRes(): Int = when (key) {
    ChannelGroup.KEY_MOVIES -> R.string.group_movies
    ChannelGroup.KEY_SERIES -> R.string.group_series
    ChannelGroup.KEY_NEWS -> R.string.group_news
    ChannelGroup.KEY_SPORTS -> R.string.group_sports
    ChannelGroup.KEY_KIDS -> R.string.group_kids
    ChannelGroup.KEY_MUSIC -> R.string.group_music
    ChannelGroup.KEY_DOCUMENTARY -> R.string.group_documentary
    ChannelGroup.KEY_ENTERTAINMENT -> R.string.group_entertainment
    ChannelGroup.KEY_SCIENCE -> R.string.group_science
    ChannelGroup.KEY_RELIGION -> R.string.group_religion
    ChannelGroup.KEY_REGIONAL -> R.string.group_regional
    else -> R.string.group_ungrouped
}
