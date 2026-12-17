package app.zorik.player.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import app.zorik.player.R
import app.zorik.player.data.icons.IconPackChecker
import app.zorik.player.data.icons.IconPackCheckResult
import app.zorik.player.data.icons.IconPackSampleStatus
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.ui.theme.UaTheme
import app.zorik.player.ui.tv.TvDialogInputRegistration
import app.zorik.player.ui.tv.tvFocus
import kotlinx.coroutines.awaitCancellation

val LocalIconPackCheck = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun rememberIconPackCheckAction(channels: List<M3uChannel>): (String) -> Unit {
    var selected by remember { mutableStateOf<String?>(null) }
    selected?.let { source -> IconPackCheckDialog(source, channels, onDismiss = { selected = null }) }
    return { selected = it }
}

@Composable
internal fun IconPackCheckDialog(source: String, channels: List<M3uChannel>, onDismiss: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current.applicationContext
    var result by remember(source, channels) { mutableStateOf<IconPackCheckResult?>(null) }
    LaunchedEffect(source, channels, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (result == null) result = IconPackChecker(context).check(source, channels)
            awaitCancellation()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UaTheme.palette.surface2,
        title = { Text(stringResource(R.string.icon_pack_check_title)) },
        text = {
            TvDialogInputRegistration()
            val checked = result
            if (checked == null) CircularProgressIndicator(color = UaTheme.palette.azure)
            else IconPackCheckContent(checked)
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.tvFocus()) {
                // Cancel stops a check in flight; once the result is shown nothing is left to cancel.
                Text(stringResource(if (result == null) R.string.common_cancel else R.string.common_close))
            }
        },
    )
}

@Composable
internal fun IconPackCheckContent(result: IconPackCheckResult) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(pluralStringResource(
            R.plurals.icon_pack_check_summary,
            result.samples.size,
            result.samples.count { it.status == IconPackSampleStatus.FOUND },
            result.samples.size, result.plan.missingIds,
        ))
        Text(stringResource(R.string.icon_pack_check_hint))
        if (result.plan.total == 0) Text(stringResource(R.string.icon_pack_check_no_channels))
        result.samples.forEach { sample ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // A sample with no picture keeps the preview's slot, so every title lines up.
                val preview = Modifier.size(PREVIEW_SIZE)
                val bytes = sample.bytes
                if (bytes != null) AsyncImage(bytes, contentDescription = null, modifier = preview) else Spacer(preview)
                Column {
                    Text(sample.title)
                    Text(stringResource(sample.status.label()))
                }
            }
        }
    }
}

private val PREVIEW_SIZE = 48.dp

private fun IconPackSampleStatus.label(): Int = when (this) {
    IconPackSampleStatus.FOUND -> R.string.icon_pack_check_found
    IconPackSampleStatus.MISSING -> R.string.icon_pack_check_missing
    IconPackSampleStatus.NETWORK -> R.string.icon_pack_check_network
    IconPackSampleStatus.INVALID_IMAGE -> R.string.icon_pack_check_invalid
    IconPackSampleStatus.TOO_LARGE -> R.string.icon_pack_check_large
}
