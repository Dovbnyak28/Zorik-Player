@file:androidx.annotation.OptIn(markerClass = [UnstableApi::class])

package app.zorik.player.ui.player

import androidx.media3.common.util.UnstableApi
import app.zorik.player.player.PlayerUiState

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.guidedtour.GuidedTourKeys
import app.zorik.player.ui.guidedtour.guidedTourTarget
import app.zorik.player.player.PlayerCastStatusMessage
import app.zorik.player.core.cast.CodecDisplayName
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.ui.components.CastPeerIconGlyphSize
import app.zorik.player.ui.components.SecondaryButton
import app.zorik.player.ui.components.SmallRoundIconButton
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.GapL
import app.zorik.player.ui.theme.GapM
import app.zorik.player.ui.theme.RadiusCard
import app.zorik.player.ui.theme.ScreenHPadding
import app.zorik.player.ui.theme.Title
import app.zorik.player.ui.theme.UaTheme

private const val PLAYER_ASPECT_RATIO = 16f / 9f
private const val BUFFERING_PILL_RADIUS_DP = 999
private const val LANDSCAPE_VIDEO_HEIGHT_FRACTION = 0.45f

@Composable
internal fun InlinePlayerContent(
    content: PlayerScreenContent,
    actions: PlayerScreenActions,
    transientState: PlayerScreenTransientState,
    modifier: Modifier = Modifier,
    videoSurface: @Composable (Int, Modifier) -> Unit = { resizeMode, surfaceModifier ->
        VideoSurface(actions.viewModel, resizeMode, surfaceModifier)
    },
) {
    val uiState = content.uiState
    val currentChannel = uiState.currentChannel
    val isFile = currentChannel?.localVideo != null
    Column(
        modifier = modifier
            .fillMaxSize()
            .playerControlsInteraction(transientState)
            .background(UaTheme.palette.void)
            .windowInsetsPadding(WindowInsets.statusBars)
            .verticalScroll(rememberScrollState()),
    ) {
        InlinePlayerHeader(currentChannel, uiState.isCasting, content, actions, transientState)
        if (uiState.fatalError) {
            PlaybackFailureCard(
                localVideo = currentChannel?.localVideo != null,
                canGoNext = uiState.canGoNext,
                onRetry = actions.viewModel::retryCurrentChannel,
                onNext = actions.viewModel.navigation::requestNext,
                onExit = actions.onExit,
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = GapM),
            )
        } else {
            InlineVideoPanel(content, actions, transientState, videoSurface)
        }
        CastStatusBanner(uiState.castStatusMessage)
        ConnectedReceiverRow(content, actions)
        // The terminal error card already owns Retry/Next/Back. Keeping the ordinary navigation
        // row visible at the same time produced two identically named "Next channel" actions in
        // the accessibility tree and an ambiguous TalkBack destination.
        InlinePlaybackTimeline(content, actions)
        if (!uiState.fatalError && !isFile) ChannelNavigationRow(actions, uiState)
        currentChannel?.takeUnless { uiState.fatalError }?.let { channel ->
            ChannelInfoCard(
                channel = channel,
                badges = uiState.badges,
                iconRefreshKey = content.iconRefreshKey,
                resolveIcon = actions.resolveIcon,
            )
        }
        rememberPlayerProgramme(currentChannel, content.epgState)?.let {
            PlayerProgrammePanel(it, content.epgState?.nowMillis ?: 0L)
        }
        QuickSettingsRow(
            showGuide = !isFile,
            showAudio = !uiState.fatalError && !remotePlaybackOwnsControls(uiState, content.dlnaState),
            onAudioClick = { transientState.showAudioDialog = true },
            onGuideClick = { transientState.showGuideSheet = true },
            onMoreClick = { transientState.showActionsSheet = true },
        )
        if (uiState.nextChannelsPreview.isNotEmpty()) {
            NextChannelsRail(
                channels = uiState.nextChannelsPreview,
                iconRefreshKey = content.iconRefreshKey,
                resolveIcon = actions.resolveIcon,
                onSelect = { actions.viewModel.navigation.requestSwitch(it.index) },
                onViewAll = { transientState.showChannelsSheet = true },
            )
        }
        if (!uiState.fatalError && !isFile) {
            SecondaryButton(
                text = stringResource(R.string.player_back_to_channels),
                onClick = actions.onExit,
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = GapL),
            )
        }
        // Edge-to-edge: without this the last control scrolled to sit under the navigation bar.
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}

@Composable
private fun InlinePlayerHeader(
    currentChannel: M3uChannel?,
    isCasting: Boolean,
    content: PlayerScreenContent,
    actions: PlayerScreenActions,
    transientState: PlayerScreenTransientState,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < INLINE_HEADER_STACK_WIDTH || LocalDensity.current.fontScale > INLINE_HEADER_STACK_SCALE
        val title = if (currentChannel?.localVideo != null) stringResource(R.string.local_video_label)
            else currentChannel?.displayName ?: stringResource(R.string.app_name)
        Column(Modifier.fillMaxWidth()) {
            InlinePlayerHeaderButtons(currentChannel, isCasting, content, actions, transientState,
                if (stacked) null else title)
            if (stacked) InlinePlayerTitle(title,
                Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding).padding(bottom = 12.dp))
        }
    }
}

@Composable
private fun InlinePlayerHeaderButtons(
    currentChannel: M3uChannel?,
    isCasting: Boolean,
    content: PlayerScreenContent,
    actions: PlayerScreenActions,
    transientState: PlayerScreenTransientState,
    title: String?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = 12.dp),
        // Same gap as the fullscreen header; without it Favourite and Cast touched edge to edge.
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallRoundIconButton(
            icon = AppIcons.ArrowBack,
            onClick = actions.onExit,
            contentDescription = stringResource(R.string.common_back),
            iconSize = CastPeerIconGlyphSize,
        )
        if (title == null) Box(Modifier.weight(1f)) else InlinePlayerTitle(title, Modifier.weight(1f))
        currentChannel?.takeIf { it.localVideo == null }?.let { channel ->
            SmallRoundIconButton(
                icon = AppIcons.Favorites,
                onClick = { actions.onToggleFavorite(channel) },
                contentDescription = stringResource(
                    if (actions.isFavorite(channel)) R.string.channels_channel_remove_favorite
                    else R.string.channels_channel_add_favorite,
                ),
                tint = if (actions.isFavorite(channel)) {
                    UaTheme.palette.azure
                } else {
                    UaTheme.palette.labelPrimary
                },
                iconSize = CastPeerIconGlyphSize,
            )
        }
        val dlnaConnected = content.dlnaState.connectedDevice != null
        // On the page, not over video: the same surface as Back and Favourite, so the four header
        // controls share one look (the scrim fill is for the fullscreen overlay).
        // One row for both, so the Cast tip can spotlight the pair it explains.
        Row(
            modifier = Modifier.guidedTourTarget(GuidedTourKeys.CAST_BUTTON),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerCastButton(isCasting = isCasting, background = UaTheme.palette.surface1)
            OtherTvButton(dlnaConnected, { transientState.showDlnaSheet = true }, background = UaTheme.palette.surface1)
        }
    }
}

@Composable
private fun InlinePlayerTitle(title: String, modifier: Modifier) {
    val description = stringResource(R.string.player_now_playing, title)
    Text(title, style = Title, color = UaTheme.palette.labelPrimary, textAlign = TextAlign.Center,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.semantics { heading(); contentDescription = description })
}

private val INLINE_HEADER_STACK_WIDTH = 420.dp
private const val INLINE_HEADER_STACK_SCALE = 1.3f

@Composable
private fun InlineVideoPanel(
    content: PlayerScreenContent,
    actions: PlayerScreenActions,
    transientState: PlayerScreenTransientState,
    videoSurface: @Composable (Int, Modifier) -> Unit,
) {
    val uiState = content.uiState
    val windowSize = LocalWindowInfo.current.containerSize
    val maxVideoWidth = if (windowSize.width > windowSize.height) {
        with(LocalDensity.current) {
            windowSize.height.toDp() * LANDSCAPE_VIDEO_HEIGHT_FRACTION * PLAYER_ASPECT_RATIO
        }
    } else {
        Dp.Infinity
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .widthIn(max = maxVideoWidth)
                .fillMaxWidth()
                .aspectRatio(PLAYER_ASPECT_RATIO)
                .clip(RoundedCornerShape(RadiusCard))
                .background(Color.Black)
                // On a true-black page (Daylight/Midnight player, landscape) the frame was invisible
                // and the fullscreen button seemed to float; a hairline gives the video its edge.
                .border(1.dp, UaTheme.palette.hairline, RoundedCornerShape(RadiusCard))
                .guidedTourTarget(GuidedTourKeys.PLAYER_VIDEO)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.player_toggle_controls),
                    onClick = { transientState.controlsVisible = !transientState.controlsVisible },
                ),
        ) {
            videoSurface(content.videoResizeMode, Modifier.fillMaxSize())
            when {
                uiState.autoSkipRecovery != null -> AutoSkipRecoveryIndicator(
                    state = uiState.autoSkipRecovery,
                    onCancel = actions.viewModel::cancelAutoSkipRecovery,
                    modifier = Modifier.align(Alignment.Center),
                )
                uiState.isRecoveringPlayback -> RecoveringPlaybackIndicator(
                    attempt = uiState.stallRecoveryAttempt,
                    onPickAnotherChannel = actions.onExit,
                    modifier = Modifier.align(Alignment.Center),
                )
                uiState.isBuffering && !uiState.fatalError -> Text(
                    text = stringResource(R.string.player_buffering),
                    color = Color.White,
                    style = Caption,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(BUFFERING_PILL_RADIUS_DP.dp))
                        .background(UaTheme.palette.scrimBackground)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            if (transientState.showResizeModeToast) {
                ResizeModeToast(uiState.resizeMode, modifier = Modifier.align(Alignment.Center))
            }
            if (transientState.controlsVisible && !uiState.fatalError) {
                InlineVideoControls(
                    wantsToPlay = uiState.wantsToPlay,
                    canControlPlayback = uiState.canControlPlayback,
                    onPlayPause = actions.viewModel::togglePlayback,
                    onToggleFullscreen = { actions.onFullscreenChanged(true) },
                    // The recovery indicators sit in the centre too, with their own Cancel / pick
                    // another channel action; the big Play/Pause covered that action.
                    showPlayPause = uiState.autoSkipRecovery == null && !uiState.isRecoveringPlayback,
                )
            }
        }
    }
}

@Composable
private fun CastStatusBanner(status: PlayerCastStatusMessage?) {
    val message = when (status) {
        null -> null
        is PlayerCastStatusMessage.IncompatibleVideo -> stringResource(
            R.string.cast_incompatible_video_message,
            CodecDisplayName.of(status.codec),
        )
        PlayerCastStatusMessage.Recovering -> stringResource(R.string.cast_recovering_message)
        PlayerCastStatusMessage.ProxyUnavailableIpv4Only ->
            stringResource(R.string.cast_proxy_ipv4_unavailable_message)
        is PlayerCastStatusMessage.LikelyIncompatibleVideo -> stringResource(
            R.string.cast_likely_incompatible_video_message,
            CodecDisplayName.of(status.codec),
        )
        is PlayerCastStatusMessage.LikelyIncompatibleAudio -> stringResource(
            R.string.cast_likely_incompatible_audio_message,
            CodecDisplayName.of(status.codec),
        )
        PlayerCastStatusMessage.ReceiverLoadFailed -> stringResource(R.string.cast_receiver_load_failed_message)
    }
    message?.let {
        CastIncompatibilityBanner(
            message = it,
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = 4.dp),
        )
    }
}

@Composable
private fun ChannelNavigationRow(actions: PlayerScreenActions, uiState: PlayerUiState) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = GapM),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PillButton(
            icon = AppIcons.SkipPrevious,
            label = stringResource(R.string.player_previous),
            onClick = actions.viewModel.navigation::requestPrevious,
            enabled = uiState.canGoPrevious,
            modifier = Modifier.weight(1f),
        )
        PillButton(
            icon = AppIcons.SkipNext,
            label = stringResource(R.string.player_next),
            onClick = actions.viewModel.navigation::requestNext,
            enabled = uiState.canGoNext,
            modifier = Modifier.weight(1f),
            iconTrailing = true,
        )
    }
}
