package app.zorik.player.ui.epg
import app.zorik.player.ui.theme.UaTheme

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import app.zorik.player.ui.tv.TvDialogInputRegistration
import app.zorik.player.ui.tv.tvFocus
import app.zorik.player.ui.tv.LocalTvMode
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.zorik.player.R
import app.zorik.player.epg.DayScheduleBuilder
import app.zorik.player.epg.EpgData
import app.zorik.player.epg.EpgRetentionPolicy
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.ui.components.IconHeader
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.CaptionSemibold
import app.zorik.player.ui.theme.BodyText
import app.zorik.player.ui.theme.GapM
import app.zorik.player.ui.theme.ScreenHPadding
import app.zorik.player.ui.theme.Title
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Today's programme lineup for a single channel, reachable from the player's quick settings and
 * from a long-press on a channel row. Kept as a bottom sheet (rather than a full screen) since
 * it's a quick lookup, not a destination.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpgGuideSheet(
    channel: M3uChannel,
    epgData: EpgData?,
    nowMillis: Long,
    onDismiss: () -> Unit,
    isLoading: Boolean = false,
    hasError: Boolean = false,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val windowSize = LocalWindowInfo.current.containerSize
    val compact = with(LocalDensity.current) { windowSize.height.toDp() <= COMPACT_GUIDE_HEIGHT_DP.dp }
    val zoneId = rememberEpgTimeZone()
    val today = remember(nowMillis, zoneId) {
        Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
    }
    var dayOffset by rememberSaveable { mutableIntStateOf(0) }
    val selectedDate = remember(today, dayOffset) { today.plusDays(dayOffset.toLong()) }
    val programmes = remember(epgData, channel) {
        val epgChannel = epgData?.index?.match(channel) ?: return@remember null
        epgData.programmesByChannelId[epgChannel.id]
    }
    val previousDayFocus = remember { FocusRequester() }
    val nextDayFocus = remember { FocusRequester() }
    val television = LocalTvMode.current

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = UaTheme.palette.surface2,
        dragHandle = { if (!compact) BottomSheetDefaults.DragHandle() }) {
        TvDialogInputRegistration()
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding).padding(bottom = GapM)) {
            GuideChannelTitle(channel.displayName, compact)
            EpgDaySelector(
                selectedDate = selectedDate,
                today = today,
                zoneId = zoneId,
                dayOffset = dayOffset,
                onPrevious = { dayOffset = (dayOffset - 1).coerceAtLeast(0) },
                onNext = { dayOffset = (dayOffset + 1).coerceAtMost(LAST_DAY_OFFSET) },
                onToday = { dayOffset = 0 },
                compact = compact,
                previousFocus = previousDayFocus,
                nextFocus = nextDayFocus,
            )
            // Offered when the guide failed or has nothing for this channel, never while it loads.
            val retry = LocalEpgRefresh.current
                ?.takeIf { !isLoading && (hasError || programmes.isNullOrEmpty()) }
                ?.let { refresh ->
                    {
                        // The retry goes away while the guide loads, and on TV a removed control
                        // takes the focus with it: hand it to the day arrow that can be pressed.
                        if (television) {
                            (if (dayOffset < LAST_DAY_OFFSET) nextDayFocus else previousDayFocus).requestFocus()
                        }
                        refresh()
                    }
                }
            if (programmes.isNullOrEmpty()) {
                GuideMessage(epgGuideNotice(epgData != null, isLoading, hasError), compact, retry)
            } else {
                // A refresh over a schedule still kept: one line about it, and the schedule stays.
                if (isLoading || hasError) {
                    Text(
                        stringResource(if (isLoading) R.string.epg_guide_loading else R.string.epg_guide_error),
                        style = Caption,
                        color = UaTheme.palette.labelSecondary,
                    )
                }
                if (retry != null) TextButton(onClick = retry) { Text(stringResource(R.string.common_retry)) }
                val schedule = remember(programmes, nowMillis, zoneId, selectedDate) {
                    DayScheduleBuilder.build(programmes, nowMillis, zoneId, selectedDate)
                }
                ScheduleList(
                    schedule = schedule,
                    nowMillis = nowMillis,
                    zoneId = zoneId,
                    progressNowMillis = nowMillis.takeIf { selectedDate == today },
                )
            }
        }
    }
}

@Composable
private fun GuideChannelTitle(name: String, compact: Boolean) {
    Text(name, style = if (compact) CaptionSemibold else Title,
        color = UaTheme.palette.labelPrimary, maxLines = if (compact) 1 else 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = 4.dp).semantics { heading() })
}

/** The guide's card in place of a schedule, with the retry as its action rather than above it. */
@Composable
private fun GuideMessage(notice: EpgGuideNotice, compact: Boolean, onRetry: (() -> Unit)?) {
    val title = stringResource(notice.title)
    val hint = notice.hint?.let { stringResource(it) }
    val retryLabel = stringResource(R.string.common_retry)
    if (compact) {
        // A short window has no room for the card: the same words as plain text, the action under them.
        Column {
            Text(title, style = BodyText, color = UaTheme.palette.labelSecondary)
            if (hint != null) Text(hint, style = Caption, color = UaTheme.palette.labelSecondary)
            if (onRetry != null) TextButton(onClick = onRetry) { Text(retryLabel) }
        }
    } else {
        IconHeader(
            AppIcons.Tv,
            title,
            modifier = Modifier.fillMaxWidth(),
            subtitle = hint,
            primaryActionLabel = retryLabel.takeIf { onRetry != null },
            onPrimaryAction = onRetry,
        )
    }
}

@Composable
private fun EpgDaySelector(
    selectedDate: LocalDate,
    today: LocalDate,
    zoneId: ZoneId,
    dayOffset: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    compact: Boolean,
    previousFocus: FocusRequester,
    nextFocus: FocusRequester,
) {
    val locale = LocalLocale.current.platformLocale
    val dateLabel = if (selectedDate == today) {
        stringResource(R.string.epg_today)
    } else {
        remember(selectedDate, locale) {
            DateTimeFormatter.ofPattern("EEE, d MMM", locale).format(selectedDate)
        }
    }
    val canGoBack = dayOffset > 0
    val canGoForward = dayOffset < LAST_DAY_OFFSET
    val television = LocalTvMode.current
    var lastPressed by remember { mutableStateOf<DayControl?>(null) }
    // On TV the control that was just pressed holds the focus. An arrow switches itself off on the
    // edge day and "Today" disappears once it is today, and a control that cannot be pressed cannot
    // keep the focus either: without this the ring vanished and the next D-pad press started over.
    LaunchedEffect(dayOffset) {
        if (!television) return@LaunchedEffect
        when (lastPressed) {
            DayControl.PREVIOUS -> if (!canGoBack) nextFocus.requestFocus()
            DayControl.NEXT -> if (!canGoForward) previousFocus.requestFocus()
            DayControl.TODAY -> nextFocus.requestFocus()
            null -> Unit
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = if (compact) 0.dp else GapM)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DayArrowButton(R.string.epg_previous_day, canGoBack, previousFocus, onClick = {
                lastPressed = DayControl.PREVIOUS
                onPrevious()
            })
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                if (compact) Text("$dateLabel · ${zoneId.id}", style = Caption, color = UaTheme.palette.accentText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                else {
                    Text(text = dateLabel, style = Caption, color = UaTheme.palette.accentText)
                    Text(
                        text = stringResource(R.string.epg_timezone, zoneId.id),
                        style = Caption,
                        color = UaTheme.palette.labelSecondary,
                    )
                }
            }
            DayArrowButton(R.string.epg_next_day, canGoForward, nextFocus,
                iconRotationDegrees = NEXT_ARROW_ROTATION_DEGREES, onClick = {
                    lastPressed = DayControl.NEXT
                    onNext()
                })
        }
        if (dayOffset != 0) {
            TextButton(onClick = {
                lastPressed = DayControl.TODAY
                onToday()
            }, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.epg_jump_today), color = UaTheme.palette.accentText)
            }
        }
    }
}

@Composable
private fun DayArrowButton(
    @StringRes description: Int,
    enabled: Boolean,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
    iconRotationDegrees: Float = 0f,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .focusRequester(focusRequester)
            .alpha(if (enabled) 1f else DISABLED_ARROW_ALPHA)
            .tvFocus(enabled = enabled),
    ) {
        Icon(
            imageVector = AppIcons.ArrowBack,
            contentDescription = stringResource(description),
            tint = UaTheme.palette.accentText,
            modifier = Modifier.rotate(iconRotationDegrees),
        )
    }
}

private enum class DayControl { PREVIOUS, NEXT, TODAY }

/**
 * The last day the switcher offers, counting today as 0. The guide keeps nothing outside
 * [EpgRetentionPolicy.DAYS_KEPT]: earlier days and later ones are dropped while the feed is read,
 * so stepping onto one could only ever say there were no programmes. Today is the first day for
 * the same reason.
 */
private const val LAST_DAY_OFFSET = EpgRetentionPolicy.DAYS_KEPT - 1
private const val DISABLED_ARROW_ALPHA = 0.38f
private const val NEXT_ARROW_ROTATION_DEGREES = 180f
private const val COMPACT_GUIDE_HEIGHT_DP = 360
