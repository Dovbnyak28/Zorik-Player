package app.zorik.player.ui.legal
import app.zorik.player.ui.diagnostics.DiagnosticsPreviewDialog
import app.zorik.player.ui.diagnostics.sendDiagnostics
import app.zorik.player.ui.theme.UaTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.zorik.player.R
import app.zorik.player.ui.components.SecondaryButton
import app.zorik.player.core.concurrent.AppDispatchers
import app.zorik.player.ui.theme.GapM
import app.zorik.player.ui.theme.ScreenHPadding
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Static, "lite" Q&A-style help: what the app's main pieces are and how they relate, for a user who
 * has never seen it before. Deliberately not a first-run onboarding flow (nothing to dismiss/track
 * "seen" state for) - just a page reachable any time from Settings.
 */
@Composable
fun HelpScreen(
    onBackClick: () -> Unit,
    onBuildDiagnosticsReport: () -> String,
    modifier: Modifier = Modifier,
    ioDispatcher: CoroutineDispatcher = AppDispatchers.io,
) {
    val context = LocalContext.current
    var diagnosticsReport by remember { mutableStateOf<String?>(null) }
    // Hoisted out of the dialog block below, because building the report needs it too - see the
    // button's onClick. Bound to this composition, so leaving Help mid-build cancels the work.
    val diagnosticsScope = rememberCoroutineScope()

    // "How things work" first, in the order a new user meets them, then the three
    // troubleshooting entries, then where the data lives. The DLNA entry sits directly under the
    // Cast one because the two buttons sit side by side in the player and the question a user
    // actually has is "which of these two is mine?".
    val entries = listOf(
        R.string.help_q1_title to R.string.help_q1_body,
        R.string.help_q2_title to R.string.help_q2_body,
        R.string.help_q3_title to R.string.help_q3_body,
        R.string.help_dlna_title to R.string.help_dlna_body,
        R.string.help_q4_title to R.string.help_q4_body,
        R.string.help_q5_title to R.string.help_q5_body,
        R.string.help_q6_title to R.string.help_q6_body,
        R.string.help_q7_title to R.string.help_q7_body,
        R.string.help_playlist_errors_title to R.string.help_playlist_errors_body,
        R.string.help_channel_unavailable_title to R.string.help_channel_unavailable_body,
        R.string.help_cast_errors_title to R.string.help_cast_errors_body,
        R.string.help_q8_title to R.string.help_q8_body,
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(UaTheme.palette.void)
            // safeDrawing, not statusBars alone - same reason as TermsScreen: a full-bleed screen
            // with nothing above it to pad the bottom, so under edge-to-edge its last list row and
            // the diagnostics button ran under the navigation bar.
            .safeDrawingPadding(),
    ) {
        ReadingPageHeader(title = stringResource(R.string.help_title), onBackClick = onBackClick)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = ScreenHPadding),
            verticalArrangement = Arrangement.spacedBy(GapM),
        ) {
            items(entries, key = { it.first }) { (titleRes, bodyRes) ->
                ReadingCard(title = stringResource(titleRes), body = stringResource(bodyRes))
            }
        }

        SecondaryButton(
            text = stringResource(R.string.help_send_diagnostics_button),
            // Off the main thread: the report reads the crash file and the filesystem's free space,
            // and walks the whole guide to count its programmes. See SettingsScreen's copy of this.
            onClick = {
                diagnosticsScope.launch {
                    diagnosticsReport = withContext(ioDispatcher) { onBuildDiagnosticsReport() }
                }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = GapM),
        )
    }

    diagnosticsReport?.let { report ->
        // Read through stringResource, not context.getString: only the former is tied to the
        // composition, so a configuration change (the in-app language switch, most obviously)
        // re-reads it. Pulling it off LocalContext hands back whatever locale that Context was
        // created with, which is what Compose's own lint flags here.
        val chooserTitle = stringResource(R.string.diagnostics_share_chooser_title)
        DiagnosticsPreviewDialog(
            report = report,
            onCancel = { diagnosticsReport = null },
            onSend = {
                diagnosticsReport = null
                diagnosticsScope.launch { sendDiagnostics(context, report, chooserTitle) }
            },
        )
    }
}
