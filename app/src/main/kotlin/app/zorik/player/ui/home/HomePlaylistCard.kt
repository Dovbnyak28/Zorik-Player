package app.zorik.player.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.epg.EpgUiState
import app.zorik.player.playlist.PlaylistUiState
import app.zorik.player.ui.theme.BodyText
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.CardTitle
import app.zorik.player.ui.theme.GapM
import app.zorik.player.ui.theme.GapS
import app.zorik.player.ui.theme.SectionLabel
import app.zorik.player.ui.theme.Title
import app.zorik.player.ui.theme.UaTheme
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.panelSurface
import app.zorik.player.ui.tv.LocalTvMode
import app.zorik.player.ui.tv.tvFocus

/**
 * The active-playlist card: which playlist is loaded, its three counters, and the EPG's state.
 *
 * Extracted from [HomeScreen] rather than left inline - the screen was at its complexity ceiling,
 * and this is the largest self-contained piece of it. [HomeDashboardSkeleton] mirrors these
 * proportions.
 */
@Composable
internal fun HomePlaylistCard(
    playlistState: PlaylistUiState,
    epgState: EpgUiState,
    totalChannels: Int,
    favoriteCount: Int,
    onRefreshPlaylist: () -> Unit,
    onChangeSource: () -> Unit,
    onOpenEpgSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onRetryEpg: () -> Unit = {},
) {
    val detailsLabel = stringResource(R.string.home_details)
    // One name and a separate state: the toggle used to put the same words in both, so TalkBack
    // read "Fewer details, Fewer details" and never said whether the details were showing.
    val expandedState = stringResource(R.string.home_details_expanded)
    val collapsedState = stringResource(R.string.home_details_collapsed)
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .panelSurface(RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.home_active_playlist_label), style = SectionLabel,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = UaTheme.palette.labelSecondary)
                Text(playlistState.displayName ?: stringResource(R.string.playlist_unnamed), style = CardTitle,
                    color = UaTheme.palette.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onChangeSource, modifier = Modifier.size(48.dp).tvFocus()) {
                Icon(AppIcons.ChevronDown, stringResource(R.string.home_change_playlist), tint = UaTheme.palette.azure)
            }
            IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(48.dp).tvFocus().semantics {
                contentDescription = detailsLabel
                stateDescription = if (expanded) expandedState else collapsedState
            }) { Icon(AppIcons.Info, null, tint = UaTheme.palette.labelSecondary) }
        }
        if (expanded) {
            Row(modifier = Modifier.fillMaxWidth().padding(top = GapM)) {
                HomeStatCell(
                    count = totalChannels,
                    label = pluralStringResource(R.plurals.home_stat_channels, totalChannels),
                    modifier = Modifier.weight(1f),
                )
                HomeStatCell(
                    count = playlistState.groups.size,
                    label = pluralStringResource(R.plurals.home_stat_groups, playlistState.groups.size),
                    modifier = Modifier.weight(1f),
                )
                HomeStatCell(
                    count = favoriteCount,
                    label = pluralStringResource(R.plurals.home_stat_favorites, favoriteCount),
                    modifier = Modifier.weight(1f),
                )
            }
            val canRefresh = playlistState.sourceUrl != null
            HomePlaylistFreshness(
                restoredFromCache = playlistState.restoredFromCache,
                canRefresh = canRefresh,
                isLoading = playlistState.isLoading,
                onRefresh = onRefreshPlaylist,
            )
            // Refresh's touch target already leaves room under its label; a full gap on top of it
            // set the guide visibly further from the line above than from anything else.
            Column(modifier = Modifier.padding(top = if (canRefresh) GapS else GapM)) {
                Text(
                    text = stringResource(R.string.home_epg_label),
                    style = SectionLabel,
                    color = UaTheme.palette.labelSecondary,
                )
                Text(
                    text = stringResource(homeEpgStatus(epgState)),
                    style = BodyText,
                    color = UaTheme.palette.labelPrimary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            HomeEpgActions(epgState, onOpenEpgSettings, onRetryEpg)
        }
    }
}

/** Where the loaded list came from and how to get a fresh one, on one line below the counters.
 * "Restored from cache" used to sit straight under the channel count, where it read as that
 * counter's caption, and Refresh was an unlabelled icon alone on a row above the counters. */
@Composable
private fun HomePlaylistFreshness(
    restoredFromCache: Boolean,
    canRefresh: Boolean,
    isLoading: Boolean,
    onRefresh: () -> Unit,
) {
    if (!restoredFromCache && !canRefresh) return
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = GapS),
        horizontalArrangement = Arrangement.spacedBy(GapS),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (restoredFromCache) {
            Text(
                text = stringResource(R.string.home_restored_from_cache),
                style = Caption,
                color = UaTheme.palette.labelSecondary,
            )
        }
        if (canRefresh) RefreshPlaylistButton(isLoading = isLoading, onClick = onRefresh)
    }
}

/** Re-fetches the active playlist from its saved URL - see [PlaylistUiState.sourceUrl]. Its icon
 * turns into a spinner while a load is in flight, so the user can see their tap registered. The
 * name is the visible label, so TalkBack has it in both states - a spinner carries none. */
@Composable
private fun RefreshPlaylistButton(isLoading: Boolean, onClick: () -> Unit) {
    // A disabled button cannot hold focus, so on TV the press that started a load dropped the D-pad
    // out of the card until it finished. There the button stays focusable and ignores presses
    // instead; its semantics still say disabled, as a phone's do.
    val television = LocalTvMode.current
    TextButton(
        onClick = { if (!isLoading) onClick() },
        enabled = !isLoading || television,
        modifier = Modifier.tvFocus().semantics { if (isLoading) disabled() },
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = UaTheme.palette.azure,
                strokeWidth = 2.dp,
            )
        } else {
            Icon(AppIcons.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Text(stringResource(R.string.home_refresh_playlist), modifier = Modifier.padding(start = GapS))
    }
}

@Composable
private fun HomeStatCell(
    count: Int,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.Start) {
        Text(text = count.toString(), style = Title, color = UaTheme.palette.labelPrimary)
        Text(
            text = label, style = Caption, color = UaTheme.palette.labelSecondary,
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** The guide's actions side by side, wrapping on a narrow card, rather than a stack of two
 * full-height rows under one line of status. */
@Composable
private fun HomeEpgActions(state: EpgUiState, onConfigure: () -> Unit, onRetry: () -> Unit) {
    val television = LocalTvMode.current
    val configureFocus = remember { FocusRequester() }
    FlowRow(modifier = Modifier.fillMaxWidth()) {
        if (state.hasError && !state.customUrl.isNullOrBlank()) {
            // A retry clears the error at once, so this button leaves with the focus on it, and
            // Compose's own fallback lands elsewhere in the card - on Refresh when the playlist
            // has a URL. On TV, hand the focus to the settings button beside it instead.
            TextButton(
                onClick = {
                    if (television) configureFocus.requestFocus()
                    onRetry()
                },
                modifier = Modifier.tvFocus(),
            ) {
                Text(stringResource(R.string.common_retry))
            }
        }
        TextButton(onClick = onConfigure, modifier = Modifier.tvFocus().focusRequester(configureFocus)) {
            Text(stringResource(R.string.home_epg_configure))
        }
    }
}
