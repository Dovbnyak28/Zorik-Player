package app.zorik.player.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.data.playlist.withPlaylistCpu
import app.zorik.player.favorites.FavoriteKey
import app.zorik.player.playlist.GroupedChannels
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.playlist.PlaylistUiState
import app.zorik.player.playlist.groupDisplayKey
import app.zorik.player.premium.Feature
import app.zorik.player.ui.channels.groupLabel
import app.zorik.player.ui.components.SecondaryButton
import app.zorik.player.ui.components.SetPinDialog
import app.zorik.player.ui.premium.LocalFeatureGate
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.BodyRegular
import app.zorik.player.ui.theme.Title
import app.zorik.player.ui.theme.UaTheme
import app.zorik.player.ui.tv.TvDialogInputRegistration
import app.zorik.player.ui.tv.tvFocus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HiddenGroupsSheet(
    groups: List<GroupedChannels>,
    onRestore: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        // The window owns input even when its last actionable row disappears.
        TvDialogInputRegistration()
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Text(
                text = stringResource(R.string.settings_hidden_groups, groups.size),
                style = Title,
                color = UaTheme.palette.labelPrimary,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            // A list of its own that scrolls: see AccessRow.
            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                items(groups) { grouped ->
                    val key = groupDisplayKey(grouped.group)
                    AccessRow(
                        label = groupLabel(grouped.group),
                        actionLabel = stringResource(R.string.settings_hidden_groups_restore),
                        onClick = { onRestore(key) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun ParentalControlSection(
    playlistState: PlaylistUiState,
    lockedChannelKeys: Set<String>,
    parentalControlPinSet: Boolean,
    onSetParentalControlPin: suspend (String) -> Boolean,
    onResetParentalControl: () -> Unit,
    onUnlockChannel: (M3uChannel) -> Unit,
    requireParentalControlUnlock: (() -> Unit) -> Unit,
) {
    val pinScope = rememberCoroutineScope()
    if (!parentalControlPinSet) {
        SetUpParentalControl(pinScope = pinScope, onSetParentalControlPin = onSetParentalControlPin)
        return
    }

    var showManageLocked by remember { mutableStateOf(false) }
    var showChangePin by remember { mutableStateOf(false) }
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }

    PlaylistActionRow(
        label = stringResource(R.string.parental_control_manage_locked, lockedChannelKeys.size),
        icon = AppIcons.Lock,
        onClick = { requireParentalControlUnlock { showManageLocked = true } },
    )
    PlaylistActionRow(
        label = stringResource(R.string.parental_control_change_pin),
        icon = AppIcons.Lock,
        onClick = { requireParentalControlUnlock { showChangePin = true } },
        modifier = Modifier.padding(top = 8.dp),
    )
    PlaylistActionRow(
        label = stringResource(R.string.parental_control_reset),
        icon = AppIcons.Delete,
        onClick = { showResetConfirm = true },
        modifier = Modifier.padding(top = 8.dp),
    )

    if (showManageLocked) {
        val lockedChannels by produceState(emptyList(), playlistState.channels, lockedChannelKeys) {
            value = withPlaylistCpu {
                playlistState.channels.filter { FavoriteKey.of(it) in lockedChannelKeys }
            }
        }
        LockedChannelsSheet(lockedChannels, onUnlockChannel) { showManageLocked = false }
    }
    if (showChangePin) {
        SetPinDialog(
            onSubmit = { pin ->
                pinScope.launch { if (onSetParentalControlPin(pin)) showChangePin = false }
            },
            onDismiss = { showChangePin = false },
        )
    }
    if (showResetConfirm) {
        ResetParentalControlConfirmDialog(
            onConfirm = {
                onResetParentalControl()
                showResetConfirm = false
            },
            onDismiss = { showResetConfirm = false },
        )
    }
}

@Composable
private fun SetUpParentalControl(
    pinScope: CoroutineScope,
    onSetParentalControlPin: suspend (String) -> Boolean,
) {
    var showSetPin by rememberSaveable { mutableStateOf(false) }
    PlaylistActionRow(
        label = stringResource(R.string.parental_control_set_up),
        icon = AppIcons.Lock,
        onClick = LocalFeatureGate.current.guard(Feature.PARENTAL_CONTROL) { showSetPin = true },
    )
    if (showSetPin) {
        SetPinDialog(
            onSubmit = { pin -> pinScope.launch { if (onSetParentalControlPin(pin)) showSetPin = false } },
            onDismiss = { showSetPin = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LockedChannelsSheet(
    channels: List<M3uChannel>,
    onUnlock: (M3uChannel) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        TvDialogInputRegistration()
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Text(
                text = stringResource(R.string.parental_control_manage_locked, channels.size),
                style = Title,
                color = UaTheme.palette.labelPrimary,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            // A list of its own that scrolls: see AccessRow.
            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                items(channels) { channel ->
                    AccessRow(
                        label = channel.displayName,
                        actionLabel = stringResource(R.string.parental_control_unlock_action),
                        onClick = { onUnlock(channel) },
                    )
                }
            }
        }
    }
}

/**
 * One row of the hidden-groups or locked-channels sheet. Both sheets put their rows in a
 * [LazyColumn]: laid out in the sheet's own Column, which cannot grow past the screen and does
 * not scroll, the rows below the bottom edge were drawn off-screen, so a group or channel there
 * could be hidden or locked but never brought back from here. Ten rows on a small phone are
 * enough for that, a few at a large font. No item keys: two rows of the same channel are
 * possible, since a playlist can list one twice.
 */
@Composable
private fun AccessRow(label: String, actionLabel: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = BodyRegular,
            color = UaTheme.palette.labelPrimary,
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(text = actionLabel, onClick = onClick)
    }
}

@Composable
private fun ResetParentalControlConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UaTheme.palette.surface2,
        titleContentColor = UaTheme.palette.labelPrimary,
        textContentColor = UaTheme.palette.labelSecondary,
        title = { Text(stringResource(R.string.parental_control_reset_confirm_title)) },
        text = {
            TvDialogInputRegistration()
            Text(stringResource(R.string.parental_control_reset_confirm_message))
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.tvFocus()) {
                Text(stringResource(R.string.parental_control_reset), color = UaTheme.palette.routeRed)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.tvFocus()) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
