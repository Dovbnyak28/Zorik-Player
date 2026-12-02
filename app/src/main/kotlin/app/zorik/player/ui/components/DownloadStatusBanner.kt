package app.zorik.player.ui.components
import androidx.compose.material3.Text
import app.zorik.player.ui.theme.UaTheme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.epg.EpgUiState
import app.zorik.player.icons.IconPrefetchUiState
import app.zorik.player.ui.UiTestTags
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.AppThemePreviewParameter
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.TabLabel
import app.zorik.player.ui.theme.ZorikTheme

private const val MIN_PERCENT = 0
private const val MAX_PERCENT = 100
private const val EXPANDED_CHEVRON_DEGREES = 180f

/**
 * A dismissible, non-modal strip explaining why the app might look sparse or feel slow right
 * after a playlist is first added: channel logos and the TV guide are still downloading in the
 * background. Deliberately not a dialog - the user can keep navigating while this is visible.
 *
 * Dismissing only hides it for the current download; it reappears the next time icon prefetch or
 * an EPG load starts (tracked via [IconPrefetchUiState.isRunning]/[EpgUiState.isLoading] flipping
 * false-\>true again).
 *
 * Mounted inside [app.zorik.player.ui.nav.RootScaffold]'s top bar, so it takes part in layout and
 * pushes the screen down while it is visible. It is deliberately not an overlay: as one it covered
 * the screen title. That is also why it expands and shrinks rather than sliding - an animation that
 * only moves the banner would leave the content below it jumping to its new position in one frame.
 */
@Composable
fun DownloadStatusBanner(
    iconPrefetchState: IconPrefetchUiState,
    epgState: EpgUiState,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val isActive = iconPrefetchState.isRunning || epgState.isLoading
    // Saveable, so a dismissal is not undone by an Activity recreation while the same download is
    // still running - the banner reappearing on its own reads as it having ignored the dismissal.
    var dismissed by rememberSaveable { mutableStateOf(false) }
    var wasActive by rememberSaveable { mutableStateOf(isActive) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    // Keyed on [isActive], not on the two flags behind it. Keyed on the flags, this re-ran whenever
    // *either* changed while the other was still true - so with icons and the guide downloading
    // together, which is the exact situation this banner describes, dismissing it and then having
    // one of the two simply *finish* brought it straight back. A download ending is not a new
    // download starting, and only the latter is meant to undo a dismissal.
    LaunchedEffect(isActive) {
        if (isActive && !wasActive) {
            dismissed = false
            expanded = false
        }
        wasActive = isActive
    }

    AnimatedVisibility(
        visible = isActive && !dismissed,
        enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
        exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(UiTestTags.DOWNLOAD_STATUS_BANNER)
                // A no-op in the top bar, which applies and consumes the status-bar inset for the
                // whole subtree; kept so the banner is still correct if it is ever hosted somewhere
                // that does not (the @Preview below, for one).
                .statusBarsPadding()
                .clip(shape)
                .background(
                    brush = Brush.verticalGradient(colors = listOf(UaTheme.palette.surface1, UaTheme.palette.surface2)),
                    shape = shape,
                )
                .border(1.dp, UaTheme.palette.hairline, shape)
                .padding(horizontal = 16.dp, vertical = if (compact && !expanded) 0.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DownloadBannerHeader(compact, expanded, { expanded = !expanded }, { dismissed = true })
            if (iconPrefetchState.isRunning && (!compact || expanded)) {
                BannerProgressLine(
                    label = stringResource(R.string.download_banner_icons, iconPrefetchState.percent()),
                    fraction = iconPrefetchState.percent() / 100f,
                )
            }
            if (epgState.isLoading && (!compact || expanded)) {
                BannerProgressLine(
                    label = stringResource(R.string.download_banner_epg_processing),
                    fraction = null,
                )
            }
        }
    }
}

@Composable
private fun DownloadBannerHeader(compact: Boolean, expanded: Boolean, onExpand: () -> Unit, onDismiss: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.download_banner_title),
            color = UaTheme.palette.labelPrimary,
            style = TabLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (compact) {
            IconButton(onClick = onExpand) {
                Icon(
                    imageVector = AppIcons.ChevronDown,
                    contentDescription = stringResource(
                        if (expanded) R.string.download_banner_collapse else R.string.download_banner_expand,
                    ),
                    tint = UaTheme.palette.labelSecondary,
                    modifier = Modifier.size(20.dp).rotate(if (expanded) EXPANDED_CHEVRON_DEGREES else 0f),
                )
            }
        }
        IconButton(onClick = onDismiss) {
            Icon(
                imageVector = AppIcons.Close,
                contentDescription = stringResource(R.string.download_banner_dismiss),
                tint = UaTheme.palette.labelSecondary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** A label line with either a determinate ([fraction] non-null) or indeterminate progress bar. */
@Composable
private fun BannerProgressLine(label: String, fraction: Float?) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            color = UaTheme.palette.labelSecondary,
            style = Caption,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val barModifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(999.dp))
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = barModifier,
                color = UaTheme.palette.azure,
                trackColor = UaTheme.palette.hairline,
            )
        } else {
            LinearProgressIndicator(
                modifier = barModifier,
                color = UaTheme.palette.azure,
                trackColor = UaTheme.palette.hairline,
            )
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0B12L)
@Composable
private fun DownloadStatusBannerPreview(@PreviewParameter(AppThemePreviewParameter::class) theme: AppTheme) {
    ZorikTheme(theme) {
        DownloadStatusBanner(
            iconPrefetchState = IconPrefetchUiState(isRunning = true, completed = 42, total = 120),
            epgState = EpgUiState(isLoading = true),
        )
    }
}

private fun IconPrefetchUiState.percent(): Int =
    if (total > 0) {
        ((completed * MAX_PERCENT.toLong()) / total).toInt().coerceIn(MIN_PERCENT, MAX_PERCENT)
    } else {
        MIN_PERCENT
    }
