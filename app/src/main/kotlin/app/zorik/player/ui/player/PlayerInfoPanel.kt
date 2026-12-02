package app.zorik.player.ui.player
import androidx.compose.material3.TextButton
import app.zorik.player.ui.theme.UaTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.core.settings.PlayerResizeMode
import app.zorik.player.player.IndexedChannel
import app.zorik.player.player.PlaybackBadgesState
import app.zorik.player.player.PlayerUiState
import app.zorik.player.player.ResizeModeCycle
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.ui.components.ChannelIcon
import app.zorik.player.ui.components.artworkWash
import app.zorik.player.ui.components.rememberArtworkTone
import app.zorik.player.ui.components.GradientPlayButton
import app.zorik.player.ui.components.SmallRoundIconButton
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.CaptionSemibold
import app.zorik.player.ui.theme.CardPadding
import app.zorik.player.ui.theme.DisplayName
import app.zorik.player.ui.theme.GapM
import app.zorik.player.ui.theme.QuickSettingLabelHeight
import app.zorik.player.ui.theme.RadiusCard
import app.zorik.player.ui.theme.ScreenHPadding
import app.zorik.player.ui.theme.Title
import app.zorik.player.ui.theme.raisedSurface
import java.io.File

private const val QUICK_SETTING_TONE_ALPHA = 0.16f
private val NEXT_CHANNEL_LOGO_SIZE = 96.dp

/** The non-fullscreen player's "info & quick actions" furniture, below the inline video: the
 * previous/next pill row, current-channel card, quick-settings row and next-channels rail, plus
 * the cast-incompatibility banner shown above them when relevant. Grouped together since they're
 * only ever composed as this one vertical stack in [PlayerScreen] and share no state with the
 * fullscreen [PlayerControlsOverlay]. */
@Composable
internal fun PillButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTrailing: Boolean = false,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .raisedSurface(RoundedCornerShape(RadiusCard), UaTheme.palette.surface1, shadow = false)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (enabled) UaTheme.palette.labelPrimary else UaTheme.palette.labelTertiary
        // The arrow carries the accent so the pair reads as transport controls, not plain labels.
        val iconTint = if (enabled) UaTheme.palette.azure else UaTheme.palette.labelTertiary
        if (!iconTrailing) {
            Icon(
                icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp).padding(end = 8.dp),
            )
        }
        Text(text = label, style = CaptionSemibold, color = tint)
        if (iconTrailing) {
            Icon(
                icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp).padding(start = 8.dp),
            )
        }
    }
}

/** Shown while casting has some reason it isn't reaching the receiver - either a codec
 * [app.zorik.player.core.cast.CastCompatibilityPolicy] flagged as incompatible, or the receiver
 * rejecting/erroring on the proxy fallback for any other reason. Local playback keeps playing
 * regardless, this only explains why the receiver isn't. Clears itself once the relevant
 * [PlayerUiState] field goes back to its default (new channel, cast disconnect, or - for a codec
 * incompatibility - the receiver recovering). */
@Composable
internal fun CastIncompatibilityBanner(message: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .raisedSurface(RoundedCornerShape(RadiusCard), UaTheme.palette.surface1, shadow = false)
            .padding(horizontal = CardPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            AppIcons.HelpCircle,
            contentDescription = null,
            tint = UaTheme.palette.routeAmber,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = Caption,
            color = UaTheme.palette.labelPrimary,
            modifier = Modifier.padding(start = GapM),
        )
    }
}

@Composable
internal fun ChannelInfoCard(
    channel: M3uChannel,
    badges: PlaybackBadgesState,
    iconRefreshKey: Any,
    resolveIcon: suspend (M3uChannel) -> File?,
) {
    channel.localVideo?.let { video -> FileInfoCard(video, badges); return }
    // Borrowed from the logo about to be drawn two lines below, so the card belongs to the channel
    // playing rather than being the same grey box for all 2863 of them. Skipped entirely on a theme
    // that paints no wallpaper texture: Midnight is true black on purpose, and any wash at all is
    // the one thing it exists not to have.
    val artworkTone = rememberArtworkTone(
        channel = channel,
        resolveIcon = resolveIcon,
        enabled = UaTheme.palette.wallpaperTexture,
        refreshKey = iconRefreshKey,
    )
    val cardShape = RoundedCornerShape(RadiusCard)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenHPadding)
            .raisedSurface(
                cardShape,
                UaTheme.palette.surface1,
                edgeColor = UaTheme.palette.hairline,
                shadow = true,
            )
            .artworkWash(tone = artworkTone, shape = cardShape)
            .padding(CardPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelIcon(channel = channel, resolveIcon = resolveIcon, size = 64.dp, refreshKey = iconRefreshKey)
        Column(modifier = Modifier.padding(start = GapM).weight(1f)) {
            Text(text = channel.displayName, style = DisplayName, color = UaTheme.palette.labelPrimary,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            BadgesRow(badges, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
internal fun QuickSettingsRow(
    onAudioClick: () -> Unit,
    onGuideClick: () -> Unit,
    onMoreClick: () -> Unit,
    showAudio: Boolean = true,
    showGuide: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = GapM),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showAudio) {
            QuickSettingItem(
                AppIcons.AudioTrack,
                stringResource(R.string.player_audio_track),
                onAudioClick,
                UaTheme.palette.routeGreen,
                Modifier.weight(1f),
            )
        }
        if (showGuide) {
            QuickSettingItem(
                AppIcons.Guide, stringResource(R.string.player_tv_guide), onGuideClick, UaTheme.palette.azure,
                Modifier.weight(1f),
            )
        }
        QuickSettingItem(
            AppIcons.More,
            stringResource(R.string.player_more_controls),
            onMoreClick,
            UaTheme.palette.routeAmber,
            Modifier.weight(1f),
        )
    }
}

@Composable
private fun RowScope.QuickSettingItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tone: Color,
    modifier: Modifier = Modifier,
) {
    // A whole tile per action, each with its own colour, instead of a small grey icon over a caption:
    // the three actions read as buttons at a glance and the whole tile is the touch target.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .raisedSurface(RoundedCornerShape(RadiusCard), UaTheme.palette.surface1, shadow = false)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(tone.copy(alpha = QUICK_SETTING_TONE_ALPHA)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tone, modifier = Modifier.size(28.dp))
        }
        Box(
            // A *minimum*, not a fixed height. Fixed, this reserved 32dp less the 6dp of top
            // padding - 26dp - while two lines of 12sp Caption need about 29dp, so the second line
            // was drawn into space that did not exist and its descenders were cut off: the
            // Ukrainian "Формат кадру" lost the tail of its "у". The point of the constant is to
            // keep one-line labels reserving the same space so the icons above them stay aligned,
            // and a minimum does that just as well while letting a two-line label have the room it
            // actually needs. Every item is top-aligned in its Column, so the icons stay in line
            // even when one label is taller than the rest.
            modifier = Modifier.heightIn(min = QuickSettingLabelHeight).padding(top = 6.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Text(
                text = label,
                style = CaptionSemibold,
                color = UaTheme.palette.labelPrimary,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
    }
}

@Composable
internal fun NextChannelsRail(
    channels: List<IndexedChannel>,
    iconRefreshKey: Any,
    resolveIcon: suspend (M3uChannel) -> File?,
    onSelect: (IndexedChannel) -> Unit,
    onViewAll: () -> Unit,
) {
    Column(modifier = Modifier.padding(top = GapM)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.player_next_channels_title),
                style = Title,
                color = UaTheme.palette.labelPrimary,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onViewAll) {
                Text(
                    text = stringResource(R.string.player_view_all),
                    style = Caption,
                    color = UaTheme.palette.accentText,
                )
            }
        }
        LazyRow(
            // contentPadding, not padding: cards scroll out to the screen edge instead of being cut
            // off 16dp short of it, while the first and last still line up with the page margin.
            modifier = Modifier.fillMaxWidth().padding(top = GapM),
            contentPadding = PaddingValues(horizontal = ScreenHPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(channels, key = { it.index }) { indexed ->
                Column(
                    // Inside a LazyRow - shadow = false, see docs/DESIGN_SYSTEM.md "§D Depth".
                    modifier = Modifier
                        .raisedSurface(RoundedCornerShape(RadiusCard), UaTheme.palette.surface1, shadow = false)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = indexed.channel.displayName,
                            onClick = { onSelect(indexed) },
                        )
                        // Thin margins: the logo fills the card instead of floating in its middle.
                        .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ChannelIcon(
                        channel = indexed.channel,
                        resolveIcon = resolveIcon,
                        size = NEXT_CHANNEL_LOGO_SIZE,
                        refreshKey = iconRefreshKey,
                    )
                    Text(
                        text = indexed.channel.displayName,
                        style = Caption,
                        color = UaTheme.palette.labelPrimary,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp).width(NEXT_CHANNEL_LOGO_SIZE),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** Transient pill shown after cycling the aspect ratio - same visual language as the buffering
 * pill, just centered instead of anchored to a corner since it isn't tied to a screen edge the
 * way the fullscreen brightness/volume bars are. */
@Composable
internal fun ResizeModeToast(mode: PlayerResizeMode, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(UaTheme.palette.scrimBackground)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.AspectRatio, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Text(
            text = stringResource(ResizeModeCycle.labelRes(mode)),
            color = Color.White,
            style = Caption,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
internal fun InlineVideoControls(
    wantsToPlay: Boolean,
    canControlPlayback: Boolean,
    onPlayPause: () -> Unit,
    onToggleFullscreen: () -> Unit,
    showPlayPause: Boolean = true,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        if (canControlPlayback && showPlayPause) GradientPlayButton(
            icon = if (wantsToPlay) AppIcons.Pause else AppIcons.Play,
            onClick = onPlayPause,
            enabled = canControlPlayback,
            contentDescription = playPauseLabel(wantsToPlay),
            modifier = Modifier.align(Alignment.Center),
        )
        SmallRoundIconButton(
            icon = AppIcons.Fullscreen,
            onClick = onToggleFullscreen,
            contentDescription = stringResource(R.string.player_fullscreen),
            background = UaTheme.palette.scrimBackground,
            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
        )
    }
}
